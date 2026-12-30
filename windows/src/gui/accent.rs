//! Colore della copertina in riproduzione, come MainScreen di Android 1.23+: la copertina deve
//! restare la stessa per 0,7 s, poi fondo del mini player e (tema Adattivo) accento di tutta l'app
//! scivolano insieme verso il nuovo colore in 1,2 s. Senza brano si torna al Cremisi dopo 1,5 s
//! (12 s all'avvio se c'è un colore salvato, il tempo che il brano ripristinato si ricarichi).

use super::{with_app, App};
use crate::theme::{self, Palette, Rgb};
use slint::ComponentHandle;
use std::time::{Duration, Instant};

pub const SETTLE_MS: u64 = 700;
pub const TINT_MS: u64 = 1200;
const TO_GREEN_MS: u64 = 1500;
const TO_GREEN_AT_START_MS: u64 = 12_000;
const FRAME: Duration = Duration::from_millis(16);

/// Accento di Adattivo senza copertina (Cremisi dalla 0.11).
pub fn idle() -> Rgb {
    theme::IDLE_COVER
}

/// Colore richiesto: media della copertina per gli Adattivi e tono del mini player (None = senza copertina).
#[derive(Clone, Copy, PartialEq, Debug)]
pub struct Target {
    pub accent: Option<Rgb>,
    pub tint: Option<Rgb>,
}

pub struct AccentAnim {
    /// Palette mostrata ora (con gli Adattivi quella della copertina, anche a metà sfumatura).
    pub shown: Palette,
    from: Palette,
    /// Colore medio a cui si va o si è arrivati (Cremisi senza copertina).
    cover: Rgb,
    started: Option<Instant>,
    pending: Option<(Target, Instant)>,
    asked: Option<Target>,
    saved: bool,
    cover_seen: bool,
    pub timer: slint::Timer,
}

impl AccentAnim {
    /// `last`: ultimo accento salvato (0 = nessuno). `key`: il tema in uso.
    pub fn new(last: u32, key: &str) -> AccentAnim {
        let saved = (last != 0).then(|| Rgb((last >> 16) as u8, (last >> 8) as u8, last as u8));
        let cover = saved.unwrap_or_else(idle);
        let shown = theme::palette_with(key, Some(cover));
        AccentAnim { shown, from: shown, cover, started: None, pending: None, asked: None, saved: saved.is_some(), cover_seen: false, timer: slint::Timer::default() }
    }

    /// Colore medio della copertina a cui si è arrivati (o si sta andando).
    pub fn cover(&self) -> Rgb {
        self.cover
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

    /// Un fotogramma: (tono da mettere ora al mini player, colori cambiati, animazione finita
    /// in questo fotogramma, c'è ancora da fare). Come `rememberFading` di Android: si sfuma dalla
    /// palette mostrata a quella d'arrivo; una copertina nuova a metà riparte da quella mostrata.
    pub fn step(&mut self, now: Instant, key: &str) -> Step {
        let mut out = Step::default();
        if let Some((t, at)) = self.pending {
            if now >= at {
                self.pending = None;
                out.fired = Some(t);
                let cover = t.accent.unwrap_or_else(idle);
                if cover != self.cover {
                    self.cover = cover;
                    // Stessa palette (tema fisso, grigi): niente da animare.
                    let moves = theme::palette_with(key, Some(cover)) != self.shown;
                    self.from = self.shown;
                    self.started = moves.then_some(now);
                }
            }
        }
        if let Some(s) = self.started {
            let p = (now.duration_since(s).as_secs_f32() / (TINT_MS as f32 / 1000.0)).min(1.0);
            let to = theme::palette_with(key, Some(self.cover));
            self.shown = self.from.lerp(to, fast_out_slow_in(p));
            out.accent_changed = true;
            if p >= 1.0 {
                self.shown = to;
                self.started = None;
                out.finished = true;
            }
        }
        out.busy = self.pending.is_some() || self.started.is_some();
        out
    }

    /// Salta subito al colore richiesto (scelta del tema, niente animazione).
    pub fn jump(&mut self, key: &str) {
        self.shown = theme::palette_with(key, Some(self.cover));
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
        // Il ritardo per tornare al Cremisi riguarda solo gli Adattivi.
        if t.accent.is_none() {
            self.ui.global::<super::Theme>().set_cover_glow(Default::default());
        }
        let start = self.accent.borrow_mut().ask(t, Instant::now());
        if start && !self.accent.borrow().timer.running() {
            self.accent.borrow().timer.start(slint::TimerMode::Repeated, FRAME, || with_app(|app| app.accent_frame()));
        }
    }

    fn accent_frame(&mut self) {
        let key = self.theme_key();
        let step = self.accent.borrow_mut().step(Instant::now(), key);
        rec_frame(&self.ui, self.accent.borrow().shown.accent, step.accent_changed);
        if let Some(t) = step.fired {
            // Anche cambiando tema a brano avviato serve la media già stabilizzata.
            let glow = t.accent.map(theme::glass_glow).map(super::color).unwrap_or_default();
            self.ui.global::<super::Theme>().set_cover_glow(glow);
            let np = self.ui.global::<crate::gui::NowPlaying>();
            match t.tint {
                Some(c) => super::set_player_tone(&np, c),
                None => np.set_has_tint(false),
            }
            let packed = self.accent.borrow().packed();
            if self.settings.last_accent != packed {
                self.settings.last_accent = packed;
                let _ = self.settings.save_to(&crate::settings::Settings::path());
            }
            // Le anteprime degli Adattivi in Aspetto seguono la copertina.
            if self.on_appearance() {
                self.render();
            }
        }
        if step.accent_changed && theme::is_adaptive(self.theme_key()) {
            // Ogni fotogramma i colori; l'icona della finestra solo alla fine (costa di più). I
            // blocchi prendono i colori dal tema (anche il banner del Wrapped), così sfumano tutti
            // insieme; fa eccezione la scheda del risultato principale, che li ha calcolati in Rust
            // (tinted) e si rifà una volta sola, alla fine.
            self.ui.global::<super::Theme>().set_fading(!step.finished);
            self.apply_colors(step.finished);
            if step.finished && self.page.data.iter().any(|b| b.kind == super::BlockKind::Top) {
                self.render();
            }
        }
        if !step.busy {
            self.accent.borrow().timer.stop();
        }
    }

    /// Palette del tema mostrata ora: con gli Adattivi quella della copertina (anche a metà sfumatura).
    pub fn palette(&self) -> Palette {
        let key = self.theme_key();
        if theme::is_adaptive(key) { self.accent.borrow().shown } else { theme::palette(key) }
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

    fn want(c: Rgb) -> Target {
        Target { accent: Some(c), tint: None }
    }

    #[test]
    fn waits_then_fades_and_goes_green_later() {
        for key in ["adattivo_pieno", "adattivo"] {
            let of = |c| theme::palette_with(key, Some(c));
            let t0 = Instant::now();
            let ms = |n| t0 + Duration::from_millis(n);
            let mut a = AccentAnim::new(0, key);
            let red = Rgb(230, 60, 60);
            assert!(a.ask(want(red), t0));
            // Stessa richiesta: niente di nuovo.
            assert!(!a.ask(want(red), t0));
            let s = a.step(ms(600), key);
            assert!(s.fired.is_none() && a.shown == of(idle()) && s.busy);
            let s = a.step(ms(SETTLE_MS), key);
            assert!(s.fired.is_some() && s.busy);
            a.step(ms(SETTLE_MS + 600), key);
            // A metà tutta la palette è tra le due.
            assert_eq!(a.shown, of(idle()).lerp(of(red), fast_out_slow_in(0.5)));
            assert!(a.shown != of(idle()) && a.shown != of(red));
            let s = a.step(ms(SETTLE_MS + TINT_MS), key);
            assert!(s.finished && !s.busy && a.shown == of(red));
            // Senza brano: Cremisi dopo 1,5 s, non prima.
            let t1 = t0 + Duration::from_secs(10);
            a.ask(Target { accent: None, tint: None }, t1);
            a.step(t1 + Duration::from_millis(1400), key);
            assert_eq!(a.shown, of(red));
            a.step(t1 + Duration::from_millis(1500), key);
            a.step(t1 + Duration::from_millis(1500 + TINT_MS), key);
            assert_eq!(a.shown, of(idle()));
        }
    }

    #[test]
    fn new_cover_halfway_starts_from_what_is_shown_and_then_rests() {
        let key = "adattivo_pieno";
        let t0 = Instant::now();
        let ms = |n| t0 + Duration::from_millis(n);
        let mut a = AccentAnim::new(0, key);
        a.ask(want(Rgb(230, 60, 60)), t0);
        a.step(ms(SETTLE_MS), key);
        a.ask(want(Rgb(40, 90, 220)), ms(SETTLE_MS));
        a.step(ms(SETTLE_MS + 600), key);
        let half = a.shown;
        assert!(half != theme::palette_with(key, Some(idle())) && half != theme::palette_with(key, Some(Rgb(230, 60, 60))));
        // Il nuovo colore parte da quello mostrato: nessun salto.
        a.step(ms(2 * SETTLE_MS), key);
        assert_eq!(a.shown, half);
        let s = a.step(ms(2 * SETTLE_MS + TINT_MS), key);
        assert!(s.finished && !s.busy);
        assert_eq!(a.shown, theme::palette_with(key, Some(Rgb(40, 90, 220))));
        let s = a.step(ms(60_000), key);
        assert!(!s.accent_changed && !s.busy && s.fired.is_none());
    }

    #[test]
    fn fixed_theme_never_animates_and_jump_takes_the_new_key() {
        let t0 = Instant::now();
        let mut a = AccentAnim::new(0, "bianco");
        let red = Rgb(230, 60, 60);
        a.ask(want(red), t0);
        let s = a.step(t0 + Duration::from_millis(SETTLE_MS), "bianco");
        assert!(s.fired.is_some() && !s.accent_changed && !s.busy);
        assert_eq!(a.shown, theme::palette("bianco"));
        a.jump("adattivo");
        assert_eq!(a.shown, theme::palette_with("adattivo", Some(red)));
        assert_eq!(a.cover(), red);
    }

    #[test]
    fn jump_keeps_settled_cover_until_pending_target_fires() {
        let t0 = Instant::now();
        let key = "adattivo";
        let saved = Rgb(0x33, 0x66, 0xFF);
        let next = Rgb(230, 60, 60);
        let mut a = AccentAnim::new(0x3366FF, "bianco");
        a.ask(want(next), t0);
        a.jump(key);
        assert_eq!(a.cover(), saved);
        assert_eq!(a.shown, theme::palette_with(key, Some(saved)));
        assert!(a.step(t0 + Duration::from_millis(SETTLE_MS - 1), key).fired.is_none());
        assert_eq!(a.step(t0 + Duration::from_millis(SETTLE_MS), key).fired, Some(want(next)));
        assert_eq!(a.cover(), next);
        a.jump(key);
        assert_eq!(a.shown, theme::palette_with(key, Some(next)));
        assert!(!a.step(t0 + Duration::from_millis(SETTLE_MS + 1), key).busy);
    }

    #[test]
    fn saved_accent_waits_longer_at_start() {
        let t0 = Instant::now();
        let key = "adattivo";
        let mut a = AccentAnim::new(0x3366FF, key);
        let saved = theme::palette_with(key, Some(Rgb(0x33, 0x66, 0xFF)));
        assert_eq!(a.shown, saved);
        a.ask(Target { accent: None, tint: None }, t0);
        a.step(t0 + Duration::from_secs(5), key);
        assert_eq!(a.shown, saved);
        assert!(a.step(t0 + Duration::from_secs(12), key).fired.is_some());
    }
}
