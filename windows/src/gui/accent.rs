//! Colore della copertina in riproduzione, come MainScreen di Android 1.23+: la copertina deve
//! restare la stessa per 0,7 s, poi fondo del mini player e (tema Adattivo) accento di tutta l'app
//! scivolano insieme verso il nuovo colore in 1,2 s. Senza brano si torna al Cremisi dopo 1,5 s
//! (12 s all'avvio se c'è un colore salvato, il tempo che il brano ripristinato si ricarichi).

use super::{apply_palette, with_app, App};
use crate::theme::{self, Rgb};
use slint::ComponentHandle;
use std::time::{Duration, Instant};

pub const SETTLE_MS: u64 = 700;
pub const TINT_MS: u64 = 1200;
const TO_GREEN_MS: u64 = 1500;
const TO_GREEN_AT_START_MS: u64 = 12_000;
const FRAME: Duration = Duration::from_millis(16);

/// Accento di Adattivo senza copertina (Cremisi dalla 0.11).
pub fn idle() -> Rgb {
    theme::THEMES[0].2
}

/// Colore richiesto: accento Adattivo e tono del mini player (None = senza copertina).
#[derive(Clone, Copy, PartialEq, Debug)]
pub struct Target {
    pub accent: Option<Rgb>,
    pub tint: Option<Rgb>,
}

pub struct AccentAnim {
    /// Accento mostrato ora (Cremisi senza copertina).
    pub shown: Rgb,
    from: Rgb,
    to: Rgb,
    started: Option<Instant>,
    pending: Option<(Target, Instant)>,
    asked: Option<Target>,
    saved: bool,
    cover_seen: bool,
    pub timer: slint::Timer,
}

impl AccentAnim {
    /// `last`: ultimo accento salvato (0 = nessuno).
    pub fn new(last: u32) -> AccentAnim {
        let saved = (last != 0).then(|| Rgb((last >> 16) as u8, (last >> 8) as u8, last as u8));
        let shown = saved.unwrap_or_else(idle);
        AccentAnim { shown, from: shown, to: shown, started: None, pending: None, asked: None, saved: saved.is_some(), cover_seen: false, timer: slint::Timer::default() }
    }

    /// Nuovo colore richiesto; restituisce true se serve far partire il timer.
    pub fn ask(&mut self, t: Target, now: Instant) -> bool {
        if self.asked == Some(t) {
            return false;
        }
        self.asked = Some(t);
        let wait = if t.accent.is_some() {
            self.cover_seen = true;
            SETTLE_MS
        } else if self.saved && !self.cover_seen {
            TO_GREEN_AT_START_MS
        } else {
            TO_GREEN_MS
        };
        self.pending = Some((t, now + Duration::from_millis(wait)));
        true
    }

    /// Un fotogramma: (tono da mettere ora al mini player, accento cambiato, animazione finita
    /// in questo fotogramma, c'è ancora da fare).
    pub fn step(&mut self, now: Instant) -> Step {
        let mut out = Step::default();
        if let Some((t, at)) = self.pending {
            if now >= at {
                self.pending = None;
                out.fired = Some(t);
                let to = t.accent.unwrap_or_else(idle);
                if to != self.shown {
                    self.from = self.shown;
                    self.to = to;
                    self.started = Some(now);
                }
            }
        }
        if let Some(s) = self.started {
            let p = (now.duration_since(s).as_secs_f32() / (TINT_MS as f32 / 1000.0)).min(1.0);
            self.shown = self.from.lerp_oklab(self.to, fast_out_slow_in(p));
            out.accent_changed = true;
            if p >= 1.0 {
                self.shown = self.to;
                self.started = None;
                out.finished = true;
            }
        }
        out.busy = self.pending.is_some() || self.started.is_some();
        out
    }

    /// Salta subito al colore richiesto (scelta del tema, niente animazione).
    pub fn jump(&mut self) {
        if let Some(t) = self.asked {
            self.shown = t.accent.unwrap_or_else(idle);
        }
        self.started = None;
    }

    pub fn packed(&self) -> u32 {
        match self.asked.and_then(|t| t.accent) {
            Some(a) => ((a.0 as u32) << 16) | ((a.1 as u32) << 8) | a.2 as u32,
            None => 0,
        }
    }
}

#[derive(Default, Debug)]
pub struct Step {
    pub fired: Option<Target>,
    pub accent_changed: bool,
    pub finished: bool,
    pub busy: bool,
}

/// FastOutSlowInEasing di Compose: cubic-bezier(0.4, 0, 0.2, 1).
pub fn fast_out_slow_in(x: f32) -> f32 {
    let (x1, y1, x2, y2) = (0.4f32, 0.0f32, 0.2f32, 1.0f32);
    let bez = |t: f32, a: f32, b: f32| 3.0 * (1.0 - t) * (1.0 - t) * t * a + 3.0 * (1.0 - t) * t * t * b + t * t * t;
    let (mut lo, mut hi) = (0.0f32, 1.0f32);
    for _ in 0..30 {
        let mid = (lo + hi) / 2.0;
        if bez(mid, x1, x2) < x {
            lo = mid;
        } else {
            hi = mid;
        }
    }
    bez((lo + hi) / 2.0, y1, y2)
}

impl App {
    /// Colore della copertina in riproduzione cambiato (o tolto).
    pub fn ask_accent(&self, t: Target) {
        let start = self.accent.borrow_mut().ask(t, Instant::now());
        if start && !self.accent.borrow().timer.running() {
            self.accent.borrow().timer.start(slint::TimerMode::Repeated, FRAME, || with_app(|app| app.accent_frame()));
        }
    }

    fn accent_frame(&mut self) {
        let step = self.accent.borrow_mut().step(Instant::now());
        rec_frame(&self.ui, self.accent.borrow().shown, step.accent_changed);
        if let Some(t) = step.fired {
            let np = self.ui.global::<crate::gui::NowPlaying>();
            match t.tint {
                Some(c) => {
                    np.set_tint(slint::Color::from_rgb_u8(c.0, c.1, c.2));
                    np.set_has_tint(true);
                }
                None => np.set_has_tint(false),
            }
            let packed = self.accent.borrow().packed();
            if self.settings.last_accent != packed {
                self.settings.last_accent = packed;
                let _ = self.settings.save_to(&crate::settings::Settings::path());
            }
        }
        if step.accent_changed && theme::is_adaptive(self.theme_key()) {
            // Ogni fotogramma i colori; l'icona della finestra solo alla fine (costa di più). Niente
            // render() a fine sfumatura: i blocchi prendono i colori dal tema (anche il banner del
            // Wrapped), così sfumano tutti insieme e alla fine non scatta niente.
            self.ui.global::<super::Theme>().set_fading(!step.finished);
            apply_palette(&self.ui, &self.palette(), step.finished);
        }
        if !step.busy {
            self.accent.borrow().timer.stop();
        }
    }

    /// Palette mostrata ora: con Adattivo quella del colore della copertina.
    pub fn palette(&self) -> theme::Palette {
        if theme::is_adaptive(self.theme_key()) {
            let a = self.accent.borrow().shown;
            theme::derived(a, theme::on_accent(a))
        } else {
            theme::palette(self.theme_key())
        }
    }
}

/// Prova: HYBRIS_ACCENT_REC=cartella → tempo e colore di ogni fotogramma della
/// sfumatura in `frames.txt` e un'istantanea della finestra ogni 100 ms circa.
fn rec_frame(ui: &super::AppWindow, shown: Rgb, changed: bool) {
    use std::cell::Cell;
    use std::io::Write;
    thread_local! {
        static T0: Cell<Option<Instant>> = const { Cell::new(None) };
        static LAST_SHOT: Cell<Option<Instant>> = const { Cell::new(None) };
        static N: Cell<u32> = const { Cell::new(0) };
    }
    let Some(dir) = std::env::var_os("HYBRIS_ACCENT_REC").map(std::path::PathBuf::from) else { return };
    if !changed {
        return;
    }
    let now = Instant::now();
    let t0 = T0.with(|c| match c.get() {
        Some(t) => t,
        None => {
            let _ = std::fs::create_dir_all(&dir);
            c.set(Some(now));
            now
        }
    });
    let ms = now.duration_since(t0).as_millis();
    if let Ok(mut f) = std::fs::OpenOptions::new().create(true).append(true).open(dir.join("frames.txt")) {
        let _ = writeln!(f, "{ms} {} {} {}", shown.0, shown.1, shown.2);
    }
    let due = std::env::var_os("HYBRIS_ACCENT_REC_NOSHOT").is_none() && LAST_SHOT.with(|c| c.get().is_none_or(|l| now.duration_since(l).as_millis() >= 100));
    if due {
        LAST_SHOT.with(|c| c.set(Some(now)));
        let n = N.with(|c| { c.set(c.get() + 1); c.get() });
        if let Ok(buf) = ui.window().take_snapshot() {
            if let Some(img) = image::RgbaImage::from_raw(buf.width(), buf.height(), buf.as_bytes().to_vec()) {
                let _ = img.save(dir.join(format!("f{n:03}-{ms}.png")));
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn easing_ends_and_is_monotonic() {
        assert!(fast_out_slow_in(0.0).abs() < 1e-3);
        assert!((fast_out_slow_in(1.0) - 1.0).abs() < 1e-3);
        let mut prev = 0.0;
        for i in 1..=20 {
            let v = fast_out_slow_in(i as f32 / 20.0);
            assert!(v >= prev);
            prev = v;
        }
        // Parte veloce: a metà tempo è già oltre metà strada.
        assert!(fast_out_slow_in(0.5) > 0.7);
    }

    #[test]
    fn waits_then_fades_and_goes_green_later() {
        let t0 = Instant::now();
        let mut a = AccentAnim::new(0);
        let red = Rgb(230, 60, 60);
        assert!(a.ask(Target { accent: Some(red), tint: None }, t0));
        // Stessa richiesta: niente di nuovo.
        assert!(!a.ask(Target { accent: Some(red), tint: None }, t0));
        let s = a.step(t0 + Duration::from_millis(600));
        assert!(s.fired.is_none() && a.shown == idle() && s.busy);
        let s = a.step(t0 + Duration::from_millis(SETTLE_MS));
        assert!(s.fired.is_some() && s.busy);
        a.step(t0 + Duration::from_millis(SETTLE_MS + 600));
        assert!(a.shown != idle() && a.shown != red);
        let s = a.step(t0 + Duration::from_millis(SETTLE_MS + TINT_MS));
        assert!(s.finished && !s.busy && a.shown == red);
        // Senza brano: Cremisi dopo 1,5 s, non prima.
        let t1 = t0 + Duration::from_secs(10);
        a.ask(Target { accent: None, tint: None }, t1);
        a.step(t1 + Duration::from_millis(1400));
        assert_eq!(a.shown, red);
        a.step(t1 + Duration::from_millis(1500));
        a.step(t1 + Duration::from_millis(1500 + TINT_MS));
        assert_eq!(a.shown, idle());
    }

    #[test]
    fn saved_accent_waits_longer_at_start() {
        let t0 = Instant::now();
        let mut a = AccentAnim::new(0x3366FF);
        assert_eq!(a.shown, Rgb(0x33, 0x66, 0xFF));
        a.ask(Target { accent: None, tint: None }, t0);
        a.step(t0 + Duration::from_secs(5));
        assert_eq!(a.shown, Rgb(0x33, 0x66, 0xFF));
        assert!(a.step(t0 + Duration::from_secs(12)).fired.is_some());
    }
}
