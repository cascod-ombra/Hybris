//! Catena del suono, uguale a quella di Android (AudioFx.kt): normalizzazione del volume,
//! equalizzatore a 10 bande e limitatore. Lavora sui campioni interleaved appena decodificati,
//! prima dell'anello verso la scheda audio. Tutto spento = campioni intatti (bit per bit).

/// Centri delle bande (Hz), un'ottava l'una dall'altra.
pub const BANDS: [f32; 10] = [31.0, 62.0, 125.0, 250.0, 500.0, 1000.0, 2000.0, 4000.0, 8000.0, 16000.0];
/// Escursione di ogni banda (dB).
pub const BAND_MAX_DB: f32 = 12.0;
/// La normalizzazione alza al massimo di tanto i brani bassi: oltre, il limitatore lavorerebbe
/// troppo sui brani con molta dinamica (classica, colonne sonore).
pub const MAX_BOOST_DB: f32 = 4.0;
/// Quanto abbassa al massimo un brano molto forte.
pub const MAX_CUT_DB: f32 = 20.0;
/// Soglia del limitatore: -0,3 dBFS.
const LIMIT: f64 = 0.966;
const Q: f64 = 1.41;

/// Preset uguali su Windows e Android: (chiave salvata nelle impostazioni, nome, guadagni).
pub const PRESETS: [(&str, &str, [f32; 10]); 8] = [
    ("flat", "Piatto", [0.0; 10]),
    ("bass", "Bassi", [6.0, 5.0, 4.0, 2.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0]),
    ("treble", "Alti", [0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 2.0, 4.0, 5.0, 6.0]),
    ("vocal", "Voce", [-2.0, -2.0, -1.0, 1.0, 3.0, 4.0, 3.0, 1.0, 0.0, -1.0]),
    ("rock", "Rock", [4.0, 3.0, 2.0, 0.0, -1.0, -1.0, 0.0, 2.0, 3.0, 4.0]),
    ("pop", "Pop", [-1.0, 0.0, 2.0, 3.0, 3.0, 2.0, 0.0, -1.0, -1.0, -1.0]),
    ("electronic", "Elettronica", [5.0, 4.0, 2.0, 0.0, -2.0, 0.0, 1.0, 2.0, 4.0, 5.0]),
    ("acoustic", "Acustica", [3.0, 2.0, 1.0, 1.0, 2.0, 2.0, 3.0, 3.0, 2.0, 1.0]),
];

/// Il preset con questi guadagni, se c'è (altrimenti è "Personalizzato").
pub fn preset_of(gains: &[f32; 10]) -> Option<usize> {
    PRESETS.iter().position(|p| p.2.iter().zip(gains).all(|(a, b)| (a - b).abs() < 0.01))
}

/// Guadagni da un elenco salvato (lunghezza sbagliata o valori assurdi: piatto).
pub fn gains_from(v: &[f32]) -> [f32; 10] {
    let mut g = [0.0; 10];
    if v.len() == 10 {
        for (o, x) in g.iter_mut().zip(v) {
            *o = if x.is_finite() { x.clamp(-BAND_MAX_DB, BAND_MAX_DB) } else { 0.0 };
        }
    }
    g
}

#[derive(Clone, Debug, PartialEq)]
pub struct FxSettings {
    pub normalize: bool,
    pub eq_on: bool,
    pub gains: [f32; 10],
}

impl Default for FxSettings {
    fn default() -> Self {
        FxSettings { normalize: true, eq_on: false, gains: [0.0; 10] }
    }
}

/// Guadagno della normalizzazione per un brano. `loudness_db` è il volume percepito rispetto
/// al riferimento di YouTube: positivo = più forte, quindi si abbassa di altrettanto.
pub fn norm_gain_db(loudness_db: Option<f32>) -> f32 {
    match loudness_db {
        Some(l) if l.is_finite() => (-l).clamp(-MAX_CUT_DB, MAX_BOOST_DB),
        _ => 0.0,
    }
}

/// Preamplificazione dell'equalizzatore: abbassa di quanto alza la banda più alta, così le bande
/// alzate non saturano (il limitatore resta per i picchi).
pub fn eq_preamp_db(gains: &[f32; 10]) -> f32 {
    -gains.iter().copied().fold(0.0f32, f32::max)
}

fn db_to_lin(db: f32) -> f64 {
    10f64.powf(db as f64 / 20.0)
}

/// Filtro a campana (RBJ), forma diretta trasposta II in f64 (le bande basse in f32 fanno rumore).
#[derive(Clone)]
struct Peak {
    b0: f64,
    b1: f64,
    b2: f64,
    a1: f64,
    a2: f64,
    /// Stato per canale: (z1, z2).
    z: Vec<(f64, f64)>,
}

impl Peak {
    fn new(f: f32, gain_db: f32, rate: u32, channels: usize) -> Peak {
        let a = 10f64.powf(gain_db as f64 / 40.0);
        let w0 = 2.0 * std::f64::consts::PI * f as f64 / rate as f64;
        let alpha = w0.sin() / (2.0 * Q);
        let c = w0.cos();
        let a0 = 1.0 + alpha / a;
        Peak {
            b0: (1.0 + alpha * a) / a0,
            b1: -2.0 * c / a0,
            b2: (1.0 - alpha * a) / a0,
            a1: -2.0 * c / a0,
            a2: (1.0 - alpha / a) / a0,
            z: vec![(0.0, 0.0); channels],
        }
    }

    /// Nuovi coefficienti tenendo lo stato (niente salto quando cambi preset mentre suona).
    fn retune(&mut self, f: f32, gain_db: f32, rate: u32) {
        let z = std::mem::take(&mut self.z);
        *self = Peak::new(f, gain_db, rate, 0);
        self.z = z;
    }

    #[inline]
    fn run(&mut self, c: usize, x: f64) -> f64 {
        let (z1, z2) = self.z[c];
        let y = self.b0 * x + z1;
        self.z[c] = (self.b1 * x - self.a1 * y + z2, self.b2 * x - self.a2 * y);
        y
    }
}

/// La catena di una sessione (un brano): frequenza e canali fissi.
pub struct Chain {
    rate: u32,
    channels: usize,
    /// Una banda per centro sotto 0,45 × frequenza di campionamento; None = guadagno 0 (saltata).
    bands: Vec<Option<Peak>>,
    eq_on: bool,
    /// Guadagno di ingresso voluto e quello attuale, che lo segue in ~30 ms (niente scatti).
    target: f64,
    cur: f64,
    smooth: f64,
    /// Inviluppo del limitatore (1 = non lavora) e coefficiente di rilascio (~150 ms).
    env: f64,
    release: f64,
}

impl Chain {
    pub fn new(rate: u32, channels: u16) -> Chain {
        let rate = rate.max(8000);
        let k = |s: f64| 1.0 - (-1.0 / (s * rate as f64)).exp();
        Chain {
            rate,
            channels: channels.max(1) as usize,
            bands: vec![None; BANDS.len()],
            eq_on: false,
            target: 1.0,
            cur: 1.0,
            smooth: k(0.03),
            env: 1.0,
            release: k(0.15),
        }
    }

    /// Applica impostazioni e volume del brano. Si può chiamare a brano in corso.
    pub fn configure(&mut self, fx: &FxSettings, loudness_db: Option<f32>) {
        let mut db = 0.0;
        if fx.normalize {
            db += norm_gain_db(loudness_db);
        }
        self.eq_on = fx.eq_on && fx.gains.iter().any(|g| g.abs() >= 0.05);
        if self.eq_on {
            db += eq_preamp_db(&fx.gains);
        }
        self.target = db_to_lin(db);
        for (i, slot) in self.bands.iter_mut().enumerate() {
            let (f, g) = (BANDS[i], fx.gains[i]);
            if !self.eq_on || g.abs() < 0.05 || f as f64 >= 0.45 * self.rate as f64 {
                *slot = None;
                continue;
            }
            match slot {
                Some(p) => p.retune(f, g, self.rate),
                None => *slot = Some(Peak::new(f, g, self.rate, self.channels)),
            }
        }
    }

    /// Niente da fare: i campioni passano intatti.
    pub fn idle(&self) -> bool {
        !self.eq_on && (self.target - 1.0).abs() < 1e-9 && (self.cur - 1.0).abs() < 1e-9 && self.env >= 1.0
    }

    pub fn process(&mut self, buf: &mut [f32]) {
        if self.idle() {
            return;
        }
        let ch = self.channels;
        let mut frame = [0f64; 8];
        for f in buf.chunks_exact_mut(ch) {
            self.cur += (self.target - self.cur) * self.smooth;
            if (self.cur - self.target).abs() < 1e-7 {
                self.cur = self.target;
            }
            let mut peak = 0f64;
            for (c, s) in f.iter().enumerate() {
                let mut x = *s as f64 * self.cur;
                for b in self.bands.iter_mut().flatten() {
                    x = b.run(c, x);
                }
                if c < frame.len() {
                    frame[c] = x;
                }
                peak = peak.max(x.abs());
            }
            // Limitatore: attacco istantaneo (mai sopra la soglia), rilascio lento.
            let want = if peak > LIMIT { LIMIT / peak } else { 1.0 };
            self.env = if want < self.env { want } else { self.env + (want - self.env) * self.release };
            if self.env > 0.999_999 {
                self.env = 1.0;
            }
            for (c, s) in f.iter_mut().enumerate() {
                let x = if c < frame.len() { frame[c] } else { *s as f64 * self.cur };
                *s = (x * self.env) as f32;
            }
        }
    }
}

// ------------------------------------------------------------------ Crossfade

/// Guadagno di dissolvenza a potenza costante: `t` da 0 a 1, entrata sin, uscita cos.
pub fn fade_in(t: f32) -> f32 {
    (t.clamp(0.0, 1.0) * std::f32::consts::FRAC_PI_2).sin()
}

pub fn fade_out(t: f32) -> f32 {
    (t.clamp(0.0, 1.0) * std::f32::consts::FRAC_PI_2).cos()
}

/// Secondi di crossfade che si possono scegliere (0 = spento), come su Android.
pub const CROSSFADE_STEPS: [u32; 6] = [0, 2, 4, 6, 8, 12];

/// Guadagno per la posizione della barra del volume (0–1). L'orecchio sente in decibel: con la
/// barra lineare metà corsa era appena -6 dB e il volume di sottofondo stava sul pelo dello zero.
/// Con la curva al cubo (come molti player) metà barra è -18 dB, un terzo circa -30 dB, e il
/// massimo resta il suono pieno.
pub fn volume_gain(v: f32) -> f32 {
    if !v.is_finite() {
        return 0.0;
    }
    v.clamp(0.0, 1.0).powi(3)
}

/// Il crossfade parte se il brano è abbastanza lungo: almeno tre volte la dissolvenza, così i
/// brani brevi (intro, interludi) non vengono mangiati.
pub fn crossfade_fits(duration_ms: u64, fade_ms: u64) -> bool {
    fade_ms > 0 && duration_ms >= fade_ms * 3
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sine(f: f32, rate: u32, secs: f32, amp: f32) -> Vec<f32> {
        let n = (rate as f32 * secs) as usize;
        (0..n).flat_map(|i| {
            let v = amp * (2.0 * std::f32::consts::PI * f * i as f32 / rate as f32).sin();
            [v, v]
        })
        .collect()
    }

    fn rms_tail(buf: &[f32]) -> f64 {
        let tail = &buf[buf.len() / 2..];
        (tail.iter().map(|x| (*x as f64).powi(2)).sum::<f64>() / tail.len() as f64).sqrt()
    }

    fn db(x: f64) -> f64 {
        20.0 * x.log10()
    }

    #[test]
    fn volume_bar_follows_the_ear() {
        let db = |v: f32| 20.0 * volume_gain(v).log10();
        assert_eq!(volume_gain(0.0), 0.0);
        assert_eq!(volume_gain(1.0), 1.0);
        assert_eq!(volume_gain(2.0), 1.0);
        assert_eq!(volume_gain(-1.0), 0.0);
        assert_eq!(volume_gain(f32::NAN), 0.0);
        assert!((db(0.5) + 18.06).abs() < 0.1, "{}", db(0.5));
        // Sottofondo (-30 dB): a un terzo della barra, non più sul pelo dello zero (prima 3 %).
        assert!((db(0.32) + 30.0).abs() < 0.5, "{}", db(0.32));
        let mut last = -1.0;
        for i in 0..=100 {
            let g = volume_gain(i as f32 / 100.0);
            assert!(g > last, "{i}");
            last = g;
        }
    }

    #[test]
    fn everything_off_leaves_samples_untouched() {
        let mut c = Chain::new(48_000, 2);
        c.configure(&FxSettings { normalize: false, eq_on: false, gains: [6.0; 10] }, Some(8.0));
        let src = sine(440.0, 48_000, 0.1, 1.2);
        let mut buf = src.clone();
        c.process(&mut buf);
        assert_eq!(buf, src, "spento = bit per bit, anche oltre 1.0");
        // Normalizzazione accesa ma volume sconosciuto: niente da fare.
        c.configure(&FxSettings::default(), None);
        c.process(&mut buf);
        assert_eq!(buf, src);
    }

    #[test]
    fn normalization_follows_youtube_loudness_with_limits() {
        assert_eq!(norm_gain_db(Some(6.76)), -6.76);
        assert_eq!(norm_gain_db(Some(-2.0)), 2.0);
        assert_eq!(norm_gain_db(Some(-15.0)), MAX_BOOST_DB);
        assert_eq!(norm_gain_db(Some(40.0)), -MAX_CUT_DB);
        assert_eq!(norm_gain_db(None), 0.0);
        assert_eq!(norm_gain_db(Some(f32::NAN)), 0.0);
        let mut c = Chain::new(48_000, 2);
        c.configure(&FxSettings::default(), Some(6.0));
        let mut buf = sine(1000.0, 48_000, 1.0, 0.5);
        c.process(&mut buf);
        let got = db(rms_tail(&buf) / (0.5 / 2f64.sqrt()));
        assert!((got + 6.0).abs() < 0.05, "{got} dB");
    }

    #[test]
    fn each_band_hits_its_gain_at_its_centre() {
        for rate in [44_100u32, 48_000] {
            for (i, f) in BANDS.iter().enumerate() {
                let mut gains = [0.0; 10];
                gains[i] = 6.0;
                let mut c = Chain::new(rate, 2);
                c.configure(&FxSettings { normalize: false, eq_on: true, gains }, None);
                // Ampiezza piccola: il limitatore non deve entrare.
                let amp = 0.1;
                let mut buf = sine(*f, rate, 2.0, amp);
                c.process(&mut buf);
                // +6 dB di banda, -6 dB di preamplificazione: al centro torna allo stesso livello.
                let got = db(rms_tail(&buf) / (amp as f64 / 2f64.sqrt()));
                assert!(got.abs() < 0.3, "{rate} Hz, banda {f} Hz: {got:.2} dB");
            }
        }
    }

    #[test]
    fn eq_shape_cuts_far_frequencies_by_the_preamp() {
        // Solo bassi a +6: a 4 kHz resta la preamplificazione (-6 dB).
        let mut gains = [0.0; 10];
        gains[0] = 6.0;
        let mut c = Chain::new(48_000, 2);
        c.configure(&FxSettings { normalize: false, eq_on: true, gains }, None);
        let mut buf = sine(4000.0, 48_000, 1.0, 0.1);
        c.process(&mut buf);
        let got = db(rms_tail(&buf) / (0.1 / 2f64.sqrt()));
        assert!((got + 6.0).abs() < 0.2, "{got:.2} dB");
    }

    #[test]
    fn limiter_never_lets_a_sample_over_the_threshold() {
        let mut c = Chain::new(48_000, 2);
        // Brano basso alzato di 4 dB con picchi a 0,95: senza limitatore arriverebbe a 1,5.
        c.configure(&FxSettings { normalize: true, eq_on: true, gains: [0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0, 0.0] }, Some(-10.0));
        let mut buf = sine(100.0, 48_000, 1.0, 0.95);
        c.process(&mut buf);
        let max = buf.iter().fold(0f32, |m, x| m.max(x.abs()));
        assert!(max as f64 <= LIMIT + 1e-6, "picco {max}");
        assert!(max > 0.9, "il limitatore non deve schiacciare troppo: {max}");
    }

    #[test]
    fn gain_changes_glide_instead_of_jumping() {
        let mut c = Chain::new(48_000, 1);
        c.configure(&FxSettings::default(), None);
        let mut buf = vec![0.5f32; 4800];
        c.process(&mut buf);
        // Il volume del brano arriva a metà (risolto in sottofondo): niente gradino.
        c.configure(&FxSettings::default(), Some(6.0));
        let mut buf = vec![0.5f32; 48_000];
        c.process(&mut buf);
        let biggest_step = buf.windows(2).map(|w| (w[1] - w[0]).abs()).fold(0f32, f32::max);
        assert!(biggest_step < 0.001, "{biggest_step}");
        assert!((buf[47_999] - 0.5 * 10f32.powf(-6.0 / 20.0)).abs() < 1e-4);
    }

    #[test]
    fn presets_and_saved_gains() {
        assert_eq!(preset_of(&[0.0; 10]), Some(0));
        assert_eq!(preset_of(&PRESETS[4].2), Some(4));
        let mut g = PRESETS[4].2;
        g[3] = 1.5;
        assert_eq!(preset_of(&g), None);
        assert_eq!(gains_from(&[1.0; 3]), [0.0; 10]);
        assert_eq!(gains_from(&[99.0; 10]), [BAND_MAX_DB; 10]);
        let mut bad = [0.0f32; 10];
        bad[2] = f32::NAN;
        assert_eq!(gains_from(&bad), [0.0; 10]);
        for (_, _, g) in PRESETS {
            assert!(g.iter().all(|x| x.abs() <= BAND_MAX_DB));
        }
    }

    #[test]
    fn crossfade_curves_keep_power_and_skip_short_tracks() {
        for i in 0..=10 {
            let t = i as f32 / 10.0;
            let p = fade_in(t).powi(2) + fade_out(t).powi(2);
            assert!((p - 1.0).abs() < 1e-5);
        }
        assert_eq!(fade_in(0.0), 0.0);
        assert_eq!(fade_out(1.5), fade_out(1.0));
        assert!(fade_out(1.0).abs() < 1e-6);
        assert!(crossfade_fits(180_000, 6_000));
        assert!(!crossfade_fits(15_000, 6_000));
        assert!(!crossfade_fits(180_000, 0));
        assert!(!crossfade_fits(0, 6_000));
    }
}
