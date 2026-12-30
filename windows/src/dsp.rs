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

/// Coefficienti di una campana RBJ (b0, b1, b2, a1, a2), già divisi per a0.
fn peak_coefs(f: f32, gain_db: f32, rate: u32) -> [f64; 5] {
    let a = 10f64.powf(gain_db as f64 / 40.0);
    let w0 = 2.0 * std::f64::consts::PI * f as f64 / rate as f64;
    let alpha = w0.sin() / (2.0 * Q);
    let c = w0.cos();
    let a0 = 1.0 + alpha / a;
    [(1.0 + alpha * a) / a0, -2.0 * c / a0, (1.0 - alpha * a) / a0, -2.0 * c / a0, (1.0 - alpha / a) / a0]
}

/// Bande usate a questa frequenza di campionamento (sotto 0,45 × rate).
fn band_live(i: usize, rate: u32) -> bool {
    (BANDS[i] as f64) < 0.45 * rate as f64
}

/// Risposta (dB) alla frequenza `f` delle campane con guadagni `filt`.
fn response_db(filt: &[f32; 10], f: f64, rate: u32) -> f64 {
    let w = 2.0 * std::f64::consts::PI * f / rate as f64;
    let (c1, s1, c2, s2) = (w.cos(), -w.sin(), (2.0 * w).cos(), -(2.0 * w).sin());
    let mut db = 0.0;
    for i in 0..BANDS.len() {
        if filt[i].abs() < 0.05 || !band_live(i, rate) {
            continue;
        }
        let [b0, b1, b2, a1, a2] = peak_coefs(BANDS[i], filt[i], rate);
        let (nr, ni) = (b0 + b1 * c1 + b2 * c2, b1 * s1 + b2 * s2);
        let (dr, di) = (1.0 + a1 * c1 + a2 * c2, a1 * s1 + a2 * s2);
        db += 10.0 * ((nr * nr + ni * ni) / (dr * dr + di * di)).log10();
    }
    db
}

/// Guadagni delle campane per ottenere davvero i guadagni dei cursori al centro di ogni banda.
/// Le campane vicine si sommano (fino alla 0.10 tutte a +6 davano +8,8 dB): qui si corregge in
/// qualche passo, così cursori, preset e AutoEQ suonano come dicono. Uguale su Android.
pub fn filter_gains(gains: &[f32; 10], rate: u32) -> [f32; 10] {
    let mut filt = *gains;
    if gains.iter().all(|g| g.abs() < 0.05) {
        return [0.0; 10];
    }
    for _ in 0..12 {
        let mut next = filt;
        for i in 0..BANDS.len() {
            if !band_live(i, rate) {
                continue;
            }
            let err = gains[i] as f64 - response_db(&filt, BANDS[i] as f64, rate);
            next[i] = (filt[i] as f64 + 0.9 * err).clamp(-24.0, 24.0) as f32;
        }
        filt = next;
    }
    filt
}

/// Preamplificazione dell'equalizzatore: abbassa di quanto alza davvero il punto più alto della
/// curva (campane sommate comprese), così le bande alzate non saturano; il limitatore resta per i
/// picchi. Dalla 0.11 si misura la curva: prima contava solo il cursore più alto.
pub fn eq_preamp_db(filt: &[f32; 10], rate: u32) -> f32 {
    let top = (rate as f64 * 0.45).min(20_000.0);
    let mut f = 20.0;
    let mut max = 0.0f64;
    while f <= top {
        max = max.max(response_db(filt, f, rate));
        f *= 2f64.powf(1.0 / 12.0);
    }
    -(max as f32)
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
        let [b0, b1, b2, a1, a2] = peak_coefs(f, gain_db, rate);
        Peak { b0, b1, b2, a1, a2, z: vec![(0.0, 0.0); channels] }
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
        let filt = if self.eq_on { filter_gains(&fx.gains, self.rate) } else { [0.0; 10] };
        if self.eq_on {
            db += eq_preamp_db(&filt, self.rate);
        }
        self.target = db_to_lin(db);
        for (i, slot) in self.bands.iter_mut().enumerate() {
            let (f, g) = (BANDS[i], filt[i]);
            if !self.eq_on || g.abs() < 0.05 || !band_live(i, self.rate) {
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

/// Il brano successivo può aprirsi in ritardo: la dissolvenza parte quando suona davvero, e se al
/// vecchio resta meno di `fade_ms` si accorcia a quello che resta (meno un margine), così il
/// vecchio non viene tagliato a metà. Mai sotto 300 ms. Uguale su Android (len in Crossfader).
pub const FADE_END_MARGIN_MS: u64 = 150;
pub const FADE_MIN_MS: u64 = 300;
pub fn fit_fade(fade_ms: u32, left_ms: u64) -> u32 {
    let room = left_ms.saturating_sub(FADE_END_MARGIN_MS).max(FADE_MIN_MS);
    (fade_ms as u64).min(room) as u32
}

/// Anticipo del crossfade imparato: quanto ha impiegato il brano nuovo a suonare, più mezzo secondo.
pub const LEAD_MIN_MS: u64 = 1_000;
pub const LEAD_MAX_MS: u64 = 4_000;
pub fn learn_lead(startup_ms: u64) -> u64 {
    (startup_ms + 500).clamp(LEAD_MIN_MS, LEAD_MAX_MS)
}

/// Bass swap del crossfade, come fanno i DJ: mai due linee di basso insieme. Il brano che esce
/// porta i bassi fino al 40 % della dissolvenza, quello che entra li prende entro il 60 %. La
/// potenza dei bassi resta costante: ogni lato ha la sua quota divisa per il proprio volume (al
/// massimo +3 dB, al minimo il taglio). Uguale su Android (AudioFx.bassIn / bassOut).
pub const SWAP_CUT_DB: f32 = -24.0;
pub const SWAP_MAX_DB: f32 = 3.0;
pub const SHELF_HZ: f32 = 180.0;

pub fn bass_in(t: f32) -> f32 {
    bass_in_at(t, t)
}

/// Bassi di chi entra con il passaggio dei bassi al punto `s` (di solito `s` = `t`).
pub fn bass_in_at(t: f32, s: f32) -> f32 {
    shelf_db(swap(s), fade_in(t))
}

/// Se il brano che esce si spegne (`GONE_DB` sotto la sua media) prima del passaggio dei bassi,
/// i bassi vanno subito a chi entra: in `SWAP_GLIDE_S` secondi, senza scatti.
pub const GONE_DB: f64 = 12.0;
pub const SWAP_GLIDE_S: f32 = 0.3;

pub fn forced_swap(t: f32, since_s: f32) -> f32 {
    t.max(0.4 + 0.2 * (since_s / SWAP_GLIDE_S).clamp(0.0, 1.0))
}

/// Se il brano che esce si spegne prima del tempo (finale che sfuma da solo), chi entra non deve
/// salire piano per tutto il crossfade: arriva al volume pieno in `FADE_RISE_S` secondi, così non
/// resta un buco in cui sono deboli tutti e due.
pub const FADE_RISE_S: f32 = 0.5;

pub fn forced_rise(t: f32, since_s: f32) -> f32 {
    t.max((since_s / FADE_RISE_S).clamp(0.0, 1.0))
}

pub fn bass_out(t: f32) -> f32 {
    shelf_db(1.0 - swap(t), fade_out(t))
}

fn shelf_db(share: f32, vol: f32) -> f32 {
    if share <= 0.0 || vol <= 1e-3 {
        return SWAP_CUT_DB;
    }
    (20.0 * (share.sqrt() / vol).log10()).clamp(SWAP_CUT_DB, SWAP_MAX_DB)
}

fn swap(t: f32) -> f32 {
    let x = ((t - 0.4) / 0.2).clamp(0.0, 1.0);
    x * x * (3.0 - 2.0 * x)
}

/// Filtro shelving sui bassi (RBJ, pendenza 1), per il bass swap.
pub struct Shelf {
    b0: f64,
    b1: f64,
    b2: f64,
    a1: f64,
    a2: f64,
    z: Vec<(f64, f64)>,
    db: f32,
}

impl Shelf {
    pub fn new(channels: usize) -> Shelf {
        Shelf { b0: 1.0, b1: 0.0, b2: 0.0, a1: 0.0, a2: 0.0, z: vec![(0.0, 0.0); channels], db: 0.0 }
    }

    /// Nuovo guadagno dei bassi, tenendo lo stato del filtro (niente scatti mentre cambia).
    pub fn tune(&mut self, gain_db: f32, rate: u32) {
        if (gain_db - self.db).abs() < 0.01 && self.db != 0.0 {
            return;
        }
        self.db = gain_db;
        let a = 10f64.powf(gain_db as f64 / 40.0);
        let w0 = 2.0 * std::f64::consts::PI * SHELF_HZ as f64 / rate as f64;
        let c = w0.cos();
        let sq = 2.0 * a.sqrt() * (w0.sin() / 2.0 * 2f64.sqrt());
        let a0 = (a + 1.0) + (a - 1.0) * c + sq;
        self.b0 = a * ((a + 1.0) - (a - 1.0) * c + sq) / a0;
        self.b1 = 2.0 * a * ((a - 1.0) - (a + 1.0) * c) / a0;
        self.b2 = a * ((a + 1.0) - (a - 1.0) * c - sq) / a0;
        self.a1 = -2.0 * ((a - 1.0) + (a + 1.0) * c) / a0;
        self.a2 = ((a + 1.0) + (a - 1.0) * c - sq) / a0;
    }

    #[inline]
    pub fn run(&mut self, c: usize, x: f32) -> f32 {
        let x = x as f64;
        let (z1, z2) = self.z[c];
        let y = self.b0 * x + z1;
        self.z[c] = (self.b1 * x - self.a1 * y + z2, self.b2 * x - self.a2 * y);
        y as f32
    }
}

/// Livello di un brano mentre esce, per capire quando il finale è davvero finito: una coda in
/// dissolvenza (molto sotto il livello medio del brano) o il silenzio. È così che le app da DJ
/// (Mixxx) e i vecchi plugin di crossfade scelgono il punto di attacco, invece di partire a un
/// tempo fisso dalla fine del file. Uguale su Android (LevelMeter).
pub struct LevelMeter {
    rate: u32,
    channels: usize,
    short: f64,
    sum: f64,
    frames: u64,
    /// Da quanti ms il livello è molto sotto la media del brano / sotto la soglia del silenzio.
    pub quiet_ms: u64,
    pub silent_ms: u64,
}

/// Coda "finita": 18 dB sotto la media del brano (una dissolvenza ben avviata).
pub const QUIET_BELOW_DB: f64 = 18.0;
pub const SILENT_DB: f64 = -50.0;
const SHORT_S: f64 = 0.15;

impl LevelMeter {
    pub fn new(rate: u32, channels: usize) -> LevelMeter {
        LevelMeter { rate: rate.max(8000), channels: channels.max(1), short: 0.0, sum: 0.0, frames: 0, quiet_ms: 0, silent_ms: 0 }
    }

    /// Un blocco di campioni interleaved, anche spezzato in due parti (come le legge l'anello).
    pub fn feed(&mut self, a: &[f32], b: &[f32]) {
        let n = a.len() + b.len();
        let f = n / self.channels;
        if f == 0 {
            return;
        }
        let e: f64 = a.iter().chain(b.iter()).map(|x| (*x as f64) * (*x as f64)).sum();
        let ms = e / n as f64;
        let dur = f as u64 * 1000 / self.rate as u64;
        self.short += (ms - self.short) * (1.0 - (-(f as f64 / self.rate as f64) / SHORT_S).exp());
        self.sum += ms * f as f64;
        self.frames += f as u64;
        let short_db = level_db(self.short);
        let track_db = level_db(self.sum / self.frames as f64);
        self.quiet_ms = if self.frames > self.rate as u64 * 10 && short_db < track_db - QUIET_BELOW_DB { self.quiet_ms + dur } else { 0 };
        self.silent_ms = if self.frames > self.rate as u64 * 2 && short_db < SILENT_DB { self.silent_ms + dur } else { 0 };
    }

    /// Di quanti dB il livello di adesso è sotto la media del brano (0 nei primi 10 s).
    pub fn drop_db(&self) -> f64 {
        if self.frames <= self.rate as u64 * 10 {
            return 0.0;
        }
        level_db(self.sum / self.frames as f64) - level_db(self.short)
    }
}

fn level_db(ms: f64) -> f64 {
    if ms <= 1e-12 { -120.0 } else { 10.0 * ms.log10() }
}

/// Sotto -50 dBFS il brano che entra è ancora silenzio.
pub const LEAD_LEVEL: f32 = 0.003_16;

/// Frame iniziali di silenzio (campioni interleaved), al massimo `max`; true se dopo c'è suono.
pub fn leading_silence<'a>(mut samples: impl Iterator<Item = &'a f32>, channels: usize, max: usize) -> (usize, bool) {
    let mut frames = 0;
    while frames < max {
        let mut loud = false;
        for _ in 0..channels.max(1) {
            match samples.next() {
                Some(x) => loud |= x.abs() > LEAD_LEVEL,
                None => return (frames, false),
            }
        }
        if loud {
            return (frames, true);
        }
        frames += 1;
    }
    (frames, false)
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
    fn neighbouring_bands_do_not_add_up() {
        // Tutte a +6: fino alla 0.10 la curva arrivava a +8,8 dB e il preamp toglieva solo 6.
        // Ora a ogni centro si sente lo stesso livello di partenza (+6 di curva, -6 di preamp).
        for gains in [[6.0f32; 10], [12.0; 10], [3.0, 2.0, 1.0, 1.0, 2.0, 2.0, 3.0, 3.0, 2.0, 1.0]] {
            for rate in [44_100u32, 48_000] {
                let filt = filter_gains(&gains, rate);
                for (i, f) in BANDS.iter().enumerate() {
                    let got = response_db(&filt, *f as f64, rate);
                    assert!((got - gains[i] as f64).abs() < 0.15, "{rate} Hz, {f} Hz: {got:.2} invece di {}", gains[i]);
                }
                let max = gains.iter().copied().fold(0f32, f32::max);
                let pre = eq_preamp_db(&filt, rate);
                assert!((pre + max).abs() < 0.3, "preamp {pre} per un massimo di {max}");
            }
        }
        let mut c = Chain::new(48_000, 2);
        c.configure(&FxSettings { normalize: false, eq_on: true, gains: [6.0; 10] }, None);
        let mut buf = sine(1000.0, 48_000, 2.0, 0.1);
        c.process(&mut buf);
        let got = db(rms_tail(&buf) / (0.1 / 2f64.sqrt()));
        assert!(got.abs() < 0.3, "tutte a +6, a 1 kHz: {got:.2} dB");
        assert_eq!(filter_gains(&[0.0; 10], 48_000), [0.0; 10]);
        assert_eq!(eq_preamp_db(&[0.0; 10], 48_000), 0.0);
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

    #[test]
    fn late_start_shortens_the_fade_and_lead_is_learned() {
        assert_eq!(fit_fade(8_000, 20_000), 8_000);
        assert_eq!(fit_fade(8_000, 5_150), 5_000);
        assert_eq!(fit_fade(8_000, 100), 300, "mai sotto il minimo");
        assert_eq!(fit_fade(200, 100), 200, "la dissolvenza breve resta com'è");
        assert_eq!(learn_lead(0), 1_000);
        assert_eq!(learn_lead(2_000), 2_500);
        assert_eq!(learn_lead(60_000), 4_000);
    }

    /// Bassi davvero suonati da un lato: volume del crossfade per guadagno dello shelving.
    fn bass_power(vol: f32, db: f32) -> f64 {
        let g = vol as f64 * 10f64.powf(db as f64 / 20.0);
        g * g
    }

    #[test]
    fn bass_swap_never_stacks_two_basslines_and_keeps_the_bass_steady() {
        for i in 0..=100 {
            let t = i as f32 / 100.0;
            let pin = bass_power(fade_in(t), bass_in(t));
            let pout = bass_power(fade_out(t), bass_out(t));
            if t <= 0.4 {
                assert!(pin <= 1e-2 * pout + 1e-4, "t={t}");
            }
            if t >= 0.6 {
                assert!(pout <= 1e-2 * pin + 1e-4, "t={t}");
            }
            assert!((10.0 * (pin + pout).log10()).abs() < 0.6, "t={t}: {}", 10.0 * (pin + pout).log10());
        }
    }

    #[test]
    fn bass_goes_to_the_incoming_track_when_the_outgoing_one_stops() {
        // Prima del 40 %: normalmente i bassi di chi entra sono tagliati del tutto.
        assert_eq!(bass_in_at(0.2, 0.2), SWAP_CUT_DB);
        // Chi esce si è spento: in 0,3 s i bassi sono tutti di chi entra, senza salti.
        let mut last = bass_in_at(0.2, forced_swap(0.2, 0.0));
        for i in 1..=30 {
            let db = bass_in_at(0.2, forced_swap(0.2, i as f32 * 0.01));
            // Come un DJ che gira la manopola dei bassi: passi piccoli in ampiezza.
            let step = 10f32.powf(db / 20.0) - 10f32.powf(last / 20.0);
            assert!(db >= last && step < 0.25, "{i}: {last} → {db}");
            last = db;
        }
        assert_eq!(last, bass_in_at(0.2, 1.0));
        assert!(last > 0.0);
        // Dopo il passaggio normale non cambia niente.
        assert_eq!(forced_swap(0.7, 0.0), 0.7);
        let mut m = LevelMeter::new(48_000, 2);
        let b = sine(220.0, 48_000, 12.0, 0.5);
        m.feed(&b, &[]);
        assert!(m.drop_db().abs() < 1.0);
        m.feed(&sine(220.0, 48_000, 1.0, 0.05), &[]);
        assert!(m.drop_db() > GONE_DB, "{}", m.drop_db());
    }

    #[test]
    fn incoming_track_rises_quickly_when_the_outgoing_one_is_gone() {
        // Senza "spento" resta la curva normale; dopo, in mezzo secondo si arriva a 1, senza salti.
        assert_eq!(forced_rise(0.2, 0.0), 0.2);
        assert!((forced_rise(0.2, 0.25) - 0.5).abs() < 1e-6);
        assert_eq!(forced_rise(0.2, FADE_RISE_S), 1.0);
        assert_eq!(forced_rise(0.9, 0.1), 0.9);
        assert!((fade_in(forced_rise(0.1, 1.0)) - 1.0).abs() < 1e-6);
    }

    #[test]
    fn shelf_cuts_the_bass_and_leaves_the_voice() {
        for (f, want_max, want_min) in [(50.0, -20.0, -40.0), (2000.0, 0.5, -0.5)] {
            let mut s = Shelf::new(2);
            s.tune(-24.0, 48_000);
            let mut b = sine(f, 48_000, 1.0, 0.5);
            for (i, x) in b.iter_mut().enumerate() {
                *x = s.run(i % 2, *x);
            }
            let g = db(rms_tail(&b) / (0.5 / 2f64.sqrt()));
            assert!(g < want_max && g > want_min, "{f} Hz: {g} dB");
        }
    }

    #[test]
    fn meter_finds_a_fading_or_silent_ending() {
        let mut m = LevelMeter::new(48_000, 2);
        let mut feed = |m: &mut LevelMeter, amp: f32, secs: f32| {
            let b = sine(220.0, 48_000, secs, amp);
            for c in b.chunks(960) {
                let (x, y) = c.split_at(c.len() / 3 * 2 / 2 * 2);
                m.feed(x, y);
            }
        };
        feed(&mut m, 0.5, 30.0);
        assert_eq!(m.quiet_ms, 0);
        feed(&mut m, 0.3, 2.0);
        assert_eq!(m.quiet_ms, 0, "un passaggio più piano non è il finale");
        feed(&mut m, 0.04, 2.0);
        assert!((1_000..=2_000).contains(&m.quiet_ms), "quiet {}", m.quiet_ms);
        assert_eq!(m.silent_ms, 0);
        feed(&mut m, 0.0005, 1.5);
        assert!((500..=1_200).contains(&m.silent_ms), "silent {}", m.silent_ms);
        feed(&mut m, 0.5, 0.5);
        assert_eq!((m.quiet_ms, m.silent_ms), (0, 0));
    }

    #[test]
    fn leading_silence_is_counted_up_to_the_limit() {
        let mut b = vec![0.0f32; 2 * 1000];
        b.extend(sine(440.0, 48_000, 0.01, 0.5).into_iter().skip(2));
        assert_eq!(leading_silence(b.iter(), 2, 96_000), (1000, true));
        assert_eq!(leading_silence(b.iter(), 2, 300), (300, false));
        assert_eq!(leading_silence([0.5f32, 0.5].iter(), 2, 10), (0, true));
        assert_eq!(leading_silence([0.0f32; 6].iter(), 2, 10), (3, false), "tutto silenzio: si aspetta altro");
    }
}
