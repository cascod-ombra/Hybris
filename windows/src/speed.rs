//! Velocità di riproduzione (gratis), come PlaybackSpeed.kt di Android: da 0,5× a 2× con il tono
//! invariato. Il tempo si allunga o accorcia con WSOLA: pezzi di 20 ms presi più avanti o più
//! indietro nell'originale, ognuno spostato di poco (fino a 12 ms) dove somiglia di più alla
//! continuazione naturale del pezzo precedente, e uniti in dissolvenza. A 1× il pezzo più simile
//! è proprio quello che segue, quindi l'uscita è l'ingresso tale e quale.

pub const STEPS: [f32; 7] = [0.5, 0.75, 1.0, 1.25, 1.5, 1.75, 2.0];

/// Il passo più vicino: valori salvati strani tornano a uno valido.
pub fn clamp(x: f32) -> f32 {
    if !x.is_finite() {
        return 1.0;
    }
    *STEPS.iter().min_by(|a, b| (*a - x).abs().total_cmp(&(*b - x).abs())).unwrap()
}

/// "1,5×" con la virgola (come le altre cifre dell'app in italiano, francese e spagnolo).
pub fn label(x: f32) -> String {
    let s = format!("{x}");
    let s = if crate::i18n::current() == "en" { s } else { s.replace('.', ",") };
    format!("{s}×")
}

pub struct Stretcher {
    ch: usize,
    /// Lunghezza della dissolvenza = passo d'uscita (frame).
    ov: usize,
    /// Quanto si cerca attorno alla posizione nominale (frame).
    search: usize,
    /// Ingresso non ancora consumato (interleaved).
    inb: Vec<f32>,
    /// Posizione nominale del prossimo pezzo nell'ingresso (frame, con la parte frazionaria).
    nominal: f64,
    /// Inizio del pezzo usato per ultimo (frame nell'ingresso), None all'inizio.
    prev: Option<usize>,
    /// Il WSOLA è partito: da qui in poi tutto passa di qui (anche a 1×) fino a `reset`.
    pub active: bool,
}

impl Stretcher {
    pub fn new(rate: u32, channels: u16) -> Self {
        let ov = (rate as usize / 50).max(64); // 20 ms
        Stretcher { ch: channels.max(1) as usize, ov, search: (rate as usize * 12 / 1000).max(16), inb: Vec::new(), nominal: 0.0, prev: None, active: false }
    }

    /// Seek, brano nuovo: si riparte da zero.
    pub fn reset(&mut self) {
        self.inb.clear();
        self.nominal = 0.0;
        self.prev = None;
        self.active = false;
    }

    fn frames(&self) -> usize {
        self.inb.len() / self.ch
    }

    /// Somiglianza (correlazione normalizzata, sul mono e un campione su 4) tra due pezzi lunghi `ov`.
    fn similarity(&self, a: usize, b: usize) -> f32 {
        let (ch, mut xy, mut xx, mut yy) = (self.ch, 0.0f32, 0.0f32, 0.0f32);
        let mut k = 0;
        while k < self.ov {
            let (mut x, mut y) = (0.0, 0.0);
            for c in 0..ch {
                x += self.inb[(a + k) * ch + c];
                y += self.inb[(b + k) * ch + c];
            }
            xy += x * y;
            xx += x * x;
            yy += y * y;
            k += 4;
        }
        if xx <= 1e-12 || yy <= 1e-12 { if xx <= 1e-12 && yy <= 1e-12 { 1.0 } else { 0.0 } } else { xy / (xx * yy).sqrt() }
    }

    /// Aggiunge `input` e mette in `out` quello che si può già suonare alla velocità `speed`.
    pub fn process(&mut self, input: &[f32], speed: f32, out: &mut Vec<f32>) {
        self.active = true;
        let speed = clamp(speed) as f64;
        let (ch, ov, s) = (self.ch, self.ov, self.search);
        self.inb.extend_from_slice(input);
        loop {
            let a = self.nominal.round() as usize;
            // Serve l'ingresso fino alla fine della ricerca, e la continuazione del pezzo di prima.
            let need = (a + s + ov).max(self.prev.map_or(0, |p| p + 2 * ov));
            if self.frames() < need + 1 {
                break;
            }
            let pos = match self.prev {
                None => a,
                Some(p) => {
                    // La continuazione naturale del pezzo di prima: dove somiglia di più.
                    let target = p + ov;
                    let lo = a.saturating_sub(s);
                    let mut best = (a, f32::MIN);
                    let mut d = lo;
                    while d <= a + s {
                        let v = self.similarity(d, target);
                        // A pari merito vince il più vicino alla posizione nominale.
                        if v > best.1 + 1e-6 || ((v - best.1).abs() <= 1e-6 && d.abs_diff(a) < best.0.abs_diff(a)) {
                            best = (d, v);
                        }
                        d += 2;
                    }
                    if target >= lo && target <= a + s && (target - lo) % 2 == 1 {
                        // Il passo di 2 salterebbe proprio la continuazione esatta: la si prova sempre.
                        let v = self.similarity(target, target);
                        if v > best.1 + 1e-6 {
                            best = (target, v);
                        }
                    }
                    best.0
                }
            };
            match self.prev {
                None => out.extend_from_slice(&self.inb[pos * ch..(pos + ov) * ch]),
                Some(p) => {
                    let tail = p + ov;
                    for k in 0..ov {
                        let w = (k as f32 + 0.5) / ov as f32;
                        // Dissolvenza a potenza costante solo se i pezzi non coincidono.
                        let (wi, wo) = if pos == tail { (1.0, 0.0) } else { ((w * std::f32::consts::FRAC_PI_2).sin(), (w * std::f32::consts::FRAC_PI_2).cos()) };
                        for c in 0..ch {
                            out.push(self.inb[(tail + k) * ch + c] * wo + self.inb[(pos + k) * ch + c] * wi);
                        }
                    }
                }
            }
            self.prev = Some(pos);
            self.nominal += ov as f64 * speed;
            // Via l'ingresso che non servirà più (né per la ricerca né per la continuazione).
            let keep_from = self.prev.unwrap().min((self.nominal as usize).saturating_sub(s + 1));
            if keep_from > 4 * ov {
                self.inb.drain(..keep_from * ch);
                self.nominal -= keep_from as f64;
                self.prev = self.prev.map(|p| p - keep_from);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn sine(rate: u32, hz: f32, secs: f32, ch: usize) -> Vec<f32> {
        let n = (rate as f32 * secs) as usize;
        (0..n).flat_map(|i| std::iter::repeat_n((i as f32 * hz * std::f32::consts::TAU / rate as f32).sin() * 0.5, ch)).collect()
    }

    fn run(input: &[f32], speed: f32, rate: u32, ch: u16) -> Vec<f32> {
        let mut st = Stretcher::new(rate, ch);
        let mut out = Vec::new();
        for block in input.chunks(1024 * ch as usize) {
            st.process(block, speed, &mut out);
        }
        out
    }

    /// Frequenza da quante volte il canale sinistro passa per lo zero salendo.
    fn freq(x: &[f32], rate: u32, ch: usize) -> f32 {
        let left: Vec<f32> = x.iter().step_by(ch).copied().collect();
        let ups = left.windows(2).filter(|w| w[0] < 0.0 && w[1] >= 0.0).count();
        ups as f32 * rate as f32 / left.len() as f32
    }

    #[test]
    fn steps_and_labels() {
        assert_eq!(clamp(1.4), 1.5);
        assert_eq!(clamp(9.0), 2.0);
        assert_eq!(clamp(f32::NAN), 1.0);
        assert_eq!(clamp(0.0), 0.5);
    }

    #[test]
    fn normal_speed_is_the_input_untouched() {
        let rate = 48_000;
        let x = sine(rate, 440.0, 1.0, 2);
        let y = run(&x, 1.0, rate, 2);
        assert!(y.len() > x.len() * 9 / 10, "{} {}", y.len(), x.len());
        assert!(y.iter().zip(&x).all(|(a, b)| (a - b).abs() < 1e-6));
    }

    #[test]
    fn speed_changes_length_not_pitch() {
        let rate = 44_100;
        let x = sine(rate, 440.0, 4.0, 2);
        for sp in [0.5f32, 0.75, 1.25, 1.5, 2.0] {
            let y = run(&x, sp, rate, 2);
            let want = x.len() as f32 / sp;
            let ratio = y.len() as f32 / want;
            assert!((0.95..=1.01).contains(&ratio), "{sp}: {} invece di {want}", y.len());
            let f = freq(&y, rate, 2);
            assert!((f - 440.0).abs() < 8.0, "{sp}: {f} Hz");
            // Niente salti: tra un campione e il successivo al massimo quanto un seno a 440 Hz.
            let max_step = y.iter().step_by(2).collect::<Vec<_>>().windows(2).map(|w| (w[1] - w[0]).abs()).fold(0.0f32, f32::max);
            assert!(max_step < 0.5 * 440.0 * std::f32::consts::TAU / rate as f32 * 1.6, "{sp}: salto {max_step}");
        }
    }

    #[test]
    fn memory_stays_small_and_reset_clears() {
        let rate = 48_000;
        let mut st = Stretcher::new(rate, 2);
        let mut out = Vec::new();
        let x = sine(rate, 220.0, 0.1, 2);
        for _ in 0..300 {
            st.process(&x, 0.5, &mut out);
            out.clear();
        }
        assert!(st.inb.len() < 12 * st.ov * 2, "{}", st.inb.len());
        st.reset();
        assert!(st.inb.is_empty() && !st.active);
    }

    #[test]
    fn silence_stays_silence() {
        let y = run(&vec![0.0; 48_000 * 2], 1.5, 48_000, 2);
        assert!(!y.is_empty() && y.iter().all(|v| *v == 0.0));
    }
}
