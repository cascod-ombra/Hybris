//! Temi di Hybris. Chiavi e ordine di Theme.kt, colori e contrasti di Palettes.kt.

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Rgb(pub u8, pub u8, pub u8);

impl Rgb {
    const fn hex(v: u32) -> Rgb {
        Rgb((v >> 16) as u8, (v >> 8) as u8, v as u8)
    }

    /// Interpolazione sRGB per immagini e composizione con opacità.
    pub fn lerp(self, o: Rgb, t: f32) -> Rgb {
        let m = |a: u8, b: u8| (a as f32 + (b as f32 - a as f32) * t).round().clamp(0.0, 255.0) as u8;
        Rgb(m(self.0, o.0), m(self.1, o.1), m(self.2, o.2))
    }

    /// Come `animateColorAsState` di Compose: la sfumatura passa per lo spazio Oklab, così a metà
    /// strada tra due tinte lontane il colore resta luminoso invece di sporcarsi di grigio.
    pub fn lerp_oklab(self, o: Rgb, t: f32) -> Rgb {
        if self == o || t <= 0.0 { return self; }
        if t >= 1.0 { return o; }
        let (a, b) = (self.oklab(), o.oklab());
        let mix = |x: f64, y: f64| x + (y - x) * t as f64;
        Rgb::channels(Rgb::from_oklab([mix(a[0], b[0]), mix(a[1], b[1]), mix(a[2], b[2])]))
    }

    fn oklab(self) -> [f64; 3] {
        let lin = |c: u8| {
            let c = (c as f32 / 255.0) as f64;
            if c <= 0.04045 { c / 12.92 } else { ((c + 0.055) / 1.055).powf(2.4) }
        };
        let (r, g, b) = (lin(self.0), lin(self.1), lin(self.2));
        let l = (0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b).cbrt();
        let m = (0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b).cbrt();
        let s = (0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b).cbrt();
        [
            0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s,
            1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s,
            0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s,
        ]
    }

    fn from_oklab(c: [f64; 3]) -> [f64; 3] {
        let l = (c[0] + 0.3963377774 * c[1] + 0.2158037573 * c[2]).powi(3);
        let m = (c[0] - 0.1055613458 * c[1] - 0.0638541728 * c[2]).powi(3);
        let s = (c[0] - 0.0894841775 * c[1] - 1.2914855480 * c[2]).powi(3);
        let r = 4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s;
        let g = -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s;
        let b = -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s;
        [r, g, b].map(|x| if x <= 0.0031308 { 12.92 * x } else { 1.055 * x.powf(1.0 / 2.4) - 0.055 })
    }

    fn channels(rgb: [f64; 3]) -> Rgb {
        let [r, g, b] = rgb.map(|x| ((x as f32).clamp(0.0, 1.0) * 255.0).round() as u8);
        Rgb(r, g, b)
    }

    /// Compose memorizza anche l'opacità sRGB su otto bit.
    pub fn over(self, bg: Rgb, alpha: f32) -> Rgb {
        bg.lerp(self, (alpha * 255.0).round() / 255.0)
    }
}

const BLACK: Rgb = Rgb(0, 0, 0);
const WHITE: Rgb = Rgb(255, 255, 255);
pub const IDLE_COVER: Rgb = Rgb::hex(0xEE2A4A);

/// Fondo, card, rilievo, testo, secondario, accento. Gli Adattivi sono sempre scuri.
#[derive(Clone, Copy, Debug)]
pub enum Kind {
    Dark([u32; 6]),
    Light([u32; 6]),
    Full,
    Halo,
}

const SCURO: Kind = Kind::Dark([0x18181A, 0x262629, 0x3A3A3F, 0xFFFFFF, 0xAEAEB5, 0xFFFFFF]);
pub const DEFAULT_DARK: &str = "vetro";

pub const THEMES: [(&str, &str, Kind); 9] = [
    (DEFAULT_DARK, "Vetro", SCURO),
    ("scuro", "Scuro", SCURO),
    ("indigo", "Indaco", Kind::Dark([0x0B1220, 0x141F33, 0x23324E, 0xEEF3FC, 0xA0AEC8, 0x8FB8FF])),
    ("prugna", "Prugna", Kind::Dark([0x160F1B, 0x231829, 0x38283F, 0xF7F0FA, 0xB7A7C2, 0xE3A6F5])),
    ("bianco", "Bianco", Kind::Light([0xFFFFFF, 0xF1F1F4, 0xDEDEE4, 0x111114, 0x5E5E66, 0x111114])),
    ("rosa", "Rosa", Kind::Light([0xF8DFE0, 0xFDEFEF, 0xE9BFC3, 0x37131E, 0x74404D, 0xA3183F])),
    ("verde_chiaro", "Verde", Kind::Light([0xDDEBDD, 0xEFF7EE, 0xBFD6C1, 0x13271B, 0x445C4C, 0x1C613C])),
    ("adattivo_pieno", "Adattivo pieno", Kind::Full),
    ("adattivo", "Adattivo sfumato", Kind::Halo),
];

fn find(key: &str) -> Option<usize> {
    let key = match key {
        "lavanda" => "prugna",
        "verde" | "oro" | "emerald" | "cyan" | "amber" | "corallo" | "cremisi" | "ghiaccio" => "scuro",
        _ => key,
    };
    THEMES.iter().position(|t| t.0 == key)
}

pub fn index_of(key: &str) -> usize {
    find(key).unwrap_or(0)
}

pub fn from_key(key: &str) -> &'static str {
    THEMES[index_of(key)].0
}

/// Un vecchio colore senza equivalente può sostituire solo l'Adattivo iniziale.
pub fn from_restore_key(key: &str, current: &str) -> Option<&'static str> {
    let choice = THEMES[find(key)?].0;
    (choice != "scuro" || key == "scuro" || from_key(current) == "adattivo").then_some(choice)
}

pub fn is_adaptive(key: &str) -> bool {
    matches!(THEMES[index_of(key)].2, Kind::Full | Kind::Halo)
}

pub fn is_light(key: &str) -> bool {
    matches!(THEMES[index_of(key)].2, Kind::Light(_))
}

pub fn palette(key: &str) -> Palette {
    palette_with(key, None)
}

pub fn palette_with(key: &str, cover: Option<Rgb>) -> Palette {
    let (key, _, kind) = THEMES[index_of(key)];
    match kind {
        Kind::Dark(colors) => Palette {
            glass: key == "vetro",
            ..dark_palette(colors.map(Rgb::hex), None)
        },
        Kind::Light(colors) => light_palette(colors.map(Rgb::hex)),
        Kind::Full => full(cover.unwrap_or(IDLE_COVER)),
        Kind::Halo => halo(cover.unwrap_or(IDLE_COVER)),
    }
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Palette {
    pub light: bool,
    pub glass: bool,
    pub background: Rgb,
    pub dark_surface: Rgb,
    pub card_surface: Rgb,
    pub elevated_surface: Rgb,
    pub accent: Rgb,
    pub on_accent: Rgb,
    pub text_primary: Rgb,
    pub text_secondary: Rgb,
    pub outline: Rgb,
    pub danger: Rgb,
    pub on_danger: Rgb,
    pub halo: Option<Rgb>,
    pub accent_light: Rgb,
    pub accent_deep: Rgb,
    pub cta: [Rgb; 2],
    pub cta_ink: Rgb,
    pub story: [Rgb; 2],
}

pub fn dark_palette([bg, card, high, text, muted, accent]: [Rgb; 6], halo: Option<Rgb>) -> Palette {
    Palette {
        light: false, glass: false, background: bg, dark_surface: bg.lerp_oklab(card, 0.5),
        card_surface: card, elevated_surface: high, accent, on_accent: bg,
        text_primary: text, text_secondary: muted, outline: high.lerp_oklab(text, 0.12),
        danger: Rgb::hex(0xFF8F94), on_danger: Rgb::hex(0x3A0509), halo,
        accent_light: accent.lerp_oklab(WHITE, 0.25), accent_deep: accent.lerp_oklab(BLACK, 0.45),
        cta: [accent, accent.lerp_oklab(high, 0.18)], cta_ink: bg,
        story: [BLACK.lerp_oklab(accent, 0.22), accent.lerp_oklab(BLACK, 0.62)],
    }
}

pub fn light_palette(colors: [Rgb; 6]) -> Palette {
    let accent = colors[5];
    let deep = accent.lerp_oklab(BLACK, 0.3);
    Palette {
        light: true, on_accent: WHITE, danger: Rgb::hex(0xA81B14), on_danger: WHITE,
        accent_light: accent.lerp_oklab(BLACK, 0.12), accent_deep: deep,
        cta: [accent; 2], cta_ink: WHITE, story: [BLACK.lerp_oklab(accent, 0.22), deep],
        ..dark_palette(colors, None)
    }
}

impl Palette {
    pub fn dark_of(self) -> Self {
        if self.light { palette("scuro") } else { self }
    }

    pub fn bar_veil(self) -> f32 { if self.light { 0.78 } else { 0.82 } }
    pub fn bar_pill(self) -> f32 { if self.light { 0.13 } else { 0.22 } }
    pub fn bar_icon(self) -> Rgb { if self.light { self.accent } else { self.text_primary } }
    pub fn panel_veil(self) -> f32 { if self.light { 0.90 } else { 0.82 } }
    pub fn panel_dim(self) -> f32 { if self.light { 0.22 } else { 0.35 } }

    pub fn card_tint(self, tone: Rgb) -> Rgb {
        self.card_surface.lerp_oklab(tone, if self.light { 0.16 } else { 0.38 })
    }

    pub fn lerp(self, other: Self, t: f32) -> Self {
        let mix = |a: Rgb, b| a.lerp_oklab(b, t);
        Self {
            glass: other.glass,
            light: if t < 0.5 { self.light } else { other.light },
            background: mix(self.background, other.background),
            dark_surface: mix(self.dark_surface, other.dark_surface),
            card_surface: mix(self.card_surface, other.card_surface),
            elevated_surface: mix(self.elevated_surface, other.elevated_surface),
            accent: mix(self.accent, other.accent),
            on_accent: mix(self.on_accent, other.on_accent),
            text_primary: mix(self.text_primary, other.text_primary),
            text_secondary: mix(self.text_secondary, other.text_secondary),
            outline: mix(self.outline, other.outline),
            danger: mix(self.danger, other.danger),
            on_danger: mix(self.on_danger, other.on_danger),
            accent_light: mix(self.accent_light, other.accent_light),
            accent_deep: mix(self.accent_deep, other.accent_deep),
            cta_ink: mix(self.cta_ink, other.cta_ink),
            cta: std::array::from_fn(|i| mix(self.cta[i], other.cta[i])),
            story: std::array::from_fn(|i| mix(self.story[i], other.story[i])),
            halo: match (self.halo, other.halo) {
                (None, None) => None,
                (a, b) => Some(mix(a.unwrap_or(self.background), b.unwrap_or(other.background))),
            },
        }
    }
}

fn luminance(c: Rgb) -> f32 {
    let ch = |x: u8| {
        let x = x as f32 / 255.0;
        if x <= 0.03928 { x / 12.92 } else { ((x + 0.055) / 1.055).powf(2.4) }
    };
    0.2126 * ch(c.0) + 0.7152 * ch(c.1) + 0.0722 * ch(c.2)
}

pub fn contrast(a: Rgb, b: Rgb) -> f32 {
    let (la, lb) = (luminance(a), luminance(b));
    (la.max(lb) + 0.05) / (la.min(lb) + 0.05)
}

fn rgb_to_hsv(c: Rgb) -> (f32, f32, f32) {
    let (r, g, b) = (c.0 as f32 / 255.0, c.1 as f32 / 255.0, c.2 as f32 / 255.0);
    let (mx, mn) = (r.max(g).max(b), r.min(g).min(b));
    let d = mx - mn;
    let h = if d == 0.0 {
        0.0
    } else if mx == r {
        60.0 * ((g - b) / d).rem_euclid(6.0)
    } else if mx == g {
        60.0 * ((b - r) / d + 2.0)
    } else {
        60.0 * ((r - g) / d + 4.0)
    };
    (h, if mx == 0.0 { 0.0 } else { d / mx }, mx)
}

fn hsv(h: f32, s: f32, v: f32) -> Rgb {
    let channel = |n: f32| {
        let k = (n + h / 60.0) % 6.0;
        let x = v - v * s * k.min(4.0 - k).clamp(0.0, 1.0);
        (x * 255.0).round() as u8
    };
    Rgb(channel(5.0), channel(3.0), channel(1.0))
}

pub fn readable_on(color: Rgb, on: Rgb, min: f32) -> Rgb {
    let end = if luminance(on) > 0.18 { BLACK } else { WHITE };
    (0..=20).map(|i| color.lerp_oklab(end, i as f32 / 20.0))
        .find(|&c| contrast(c, on) >= min).unwrap_or(end)
}

pub fn on_color_for(color: Rgb) -> Rgb {
    if contrast(BLACK, color) >= contrast(WHITE, color) { BLACK } else { WHITE }
}

/// Riduce la cromaticità finché la tinta rientra nello spazio sRGB.
fn oklch(l: f64, mut c: f64, hue: f64) -> Rgb {
    let (sin, cos) = hue.sin_cos();
    loop {
        let rgb = Rgb::from_oklab([l, c.max(0.0) * cos, c.max(0.0) * sin]);
        if c <= 0.0 || rgb.iter().all(|v| (-0.002..=1.002).contains(v)) {
            return Rgb::channels(rgb);
        }
        c -= 0.004;
    }
}

fn tint_of(cover: Rgb) -> (f64, f64) {
    let [_, a, b] = cover.oklab();
    let (_, saturation, value) = rgb_to_hsv(cover);
    let strength = if value < 0.08 { 0.0 } else {
        (0.35 * (saturation / 0.10).min(1.0) as f64 + a.hypot(b) / 0.13).min(1.0)
    };
    (b.atan2(a), strength)
}

pub fn full(cover: Rgb) -> Palette {
    let (h, s) = tint_of(cover);
    let high = oklch(0.325, 0.055 * s, h);
    dark_palette([
        oklch(0.19, 0.036 * s, h), oklch(0.245, 0.045 * s, h), high,
        oklch(0.962, 0.012 * s, h),
        readable_on(oklch(0.75, 0.038 * s, h), high, 4.5),
        readable_on(oklch(0.80, 0.125 * s, h), high, 4.5),
    ], None)
}

pub fn halo(cover: Rgb) -> Palette {
    let (h, s) = tint_of(cover);
    let base = palette("scuro");
    let accent = readable_on(oklch(0.80, 0.125 * s, h), base.elevated_surface, 4.5);
    let mut l = 0.28;
    let mut top = oklch(l, 0.042 * s, h);
    while l > 0.20 && (contrast(base.text_secondary, top) < 4.6 || contrast(accent, top) < 4.6) {
        l -= 0.01;
        top = oklch(l, 0.042 * s, h);
    }
    dark_palette([
        base.background, oklch(0.27, 0.012 * s, h), oklch(0.35, 0.018 * s, h),
        base.text_primary, base.text_secondary, accent,
    ], Some(top))
}

/// Fondi delle pagine del Wrapped (StatsScreens.kt), con testo bianco in ogni tema. Le altre pagine
/// usano `story` della palette scura (StoryColors di Android).
pub const STORY_PURPLE: [Rgb; 2] = [Rgb::hex(0x2D0B59), Rgb::hex(0x7B2FF7)];
pub const STORY_PINK: [Rgb; 2] = [Rgb::hex(0x5B0632), Rgb::hex(0xF107A3)];
pub const STORY_ORANGE: [Rgb; 2] = [Rgb::hex(0x5A1A00), Rgb::hex(0xFF6B1A)];
pub const STORY_BLUE: [Rgb; 2] = [Rgb::hex(0x041C4A), Rgb::hex(0x2F6BFF)];
pub const STORY_DARK: [Rgb; 2] = [Rgb::hex(0x000000), Rgb::hex(0x282828)];

pub const CARD_SECONDARY: f32 = 0.85;
pub const MINI_VEIL: f32 = 0.82;
/// Opacità del testo bianco.
pub const MINI_SECONDARY: f32 = 0.90;
pub const PLAYER_SECONDARY: f32 = 0.74;

/// Luce di Vetro dalla media originale, senza la limitazione di luminosità del player.
pub fn glass_glow(cover: Rgb) -> Rgb {
    let (h, s, v) = rgb_to_hsv(cover);
    hsv(h, if s > 0.12 { s.max(0.60) } else { s }, v.max(0.85))
}

pub fn player_tone(cover: Rgb) -> Rgb {
    let (h, s, v) = rgb_to_hsv(cover);
    let s = s.min(0.70);
    let mut v = v.clamp(0.22, 0.40);
    let mut tone = hsv(h, s, v);
    while v > 0.10 && contrast(WHITE.over(tone, PLAYER_SECONDARY), tone) < 4.9 {
        v -= 0.01;
        tone = hsv(h, s, v);
    }
    tone
}

pub fn mini_tone(tone: Rgb) -> Rgb {
    tone.lerp_oklab(BLACK, 0.22)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn exact_android_palettes_in_display_order() {
        // Fondo, superficie, card, rilievo, testo, secondario, accento e bordo. Senza brano.
        let expected = [
            ("vetro", "Vetro", [0x18181A, 0x1F1F21, 0x262629, 0x3A3A3F, 0xFFFFFF, 0xAEAEB5, 0xFFFFFF, 0x4F4F53]),
            ("scuro", "Scuro", [0x18181A, 0x1F1F21, 0x262629, 0x3A3A3F, 0xFFFFFF, 0xAEAEB5, 0xFFFFFF, 0x4F4F53]),
            ("indigo", "Indaco", [0x0B1220, 0x0F1829, 0x141F33, 0x23324E, 0xEEF3FC, 0xA0AEC8, 0x8FB8FF, 0x384761]),
            ("prugna", "Prugna", [0x160F1B, 0x1C1322, 0x231829, 0x38283F, 0xF7F0FA, 0xB7A7C2, 0xE3A6F5, 0x4C3D53]),
            ("bianco", "Bianco", [0xFFFFFF, 0xF8F8F9, 0xF1F1F4, 0xDEDEE4, 0x111114, 0x5E5E66, 0x111114, 0xC2C2C8]),
            ("rosa", "Rosa", [0xF8DFE0, 0xFBE7E7, 0xFDEFEF, 0xE9BFC3, 0x37131E, 0x74404D, 0xA3183F, 0xD2A8AD]),
            ("verde_chiaro", "Verde", [0xDDEBDD, 0xE6F1E5, 0xEFF7EE, 0xBFD6C1, 0x13271B, 0x445C4C, 0x1C613C, 0xA8BFAB]),
            ("adattivo_pieno", "Adattivo pieno", [0x220D0D, 0x2A1212, 0x331718, 0x4D2829, 0xFBEFEF, 0xC5A5A4, 0xFEA0A0, 0x613D3E]),
            ("adattivo", "Adattivo sfumato", [0x18181A, 0x221E1F, 0x2C2424, 0x443737, 0xFFFFFF, 0xAEAEB5, 0xFEA0A0, 0x584C4C]),
        ];
        assert_eq!(THEMES.len(), expected.len());
        for (i, (key, name, colors)) in expected.into_iter().enumerate() {
            assert_eq!((THEMES[i].0, THEMES[i].1), (key, name));
            let p = palette(key);
            assert_eq!([p.background, p.dark_surface, p.card_surface, p.elevated_surface,
                p.text_primary, p.text_secondary, p.accent, p.outline], colors.map(Rgb::hex), "{key}");
            assert_eq!(p.light, (4..7).contains(&i));
            assert_eq!(p.glass, key == "vetro");
            assert_eq!(is_light(key), p.light);
            assert_eq!(is_adaptive(key), i >= 7);
            assert_eq!(p.halo, (i == 8).then_some(Rgb::hex(0x3B2020)));
            assert_eq!(p.on_accent, if p.light { WHITE } else { p.background });
            assert_eq!(p.cta_ink, p.on_accent);
            assert_eq!((p.danger, p.on_danger), if p.light {
                (Rgb::hex(0xA81B14), WHITE)
            } else {
                (Rgb::hex(0xFF8F94), Rgb::hex(0x3A0509))
            });
            assert_eq!(p.dark_of(), if p.light { palette("scuro") } else { p });
        }
    }

    #[test]
    fn vetro_is_scuro_with_glass_only() {
        assert_eq!(index_of("vetro"), 0);
        assert_eq!(palette("vetro"), Palette { glass: true, ..palette("scuro") });
        assert_eq!(from_restore_key("scuro", "vetro"), Some("scuro"));
        assert_eq!(from_restore_key("adattivo", "vetro"), Some("adattivo"));
        assert_eq!(from_restore_key("cyan", "vetro"), None);
    }

    #[test]
    fn old_keys_and_restore_rules() {
        for (key, ..) in THEMES {
            assert_eq!(from_key(key), key);
            assert_eq!(from_restore_key(key, "rosa"), Some(key));
        }
        for key in ["verde", "oro", "emerald", "cyan", "amber", "corallo", "cremisi", "ghiaccio"] {
            assert_eq!(from_key(key), "scuro");
            assert_eq!(from_restore_key(key, "adattivo"), Some("scuro"));
            for picked in ["rosa", "prugna", "adattivo_pieno"] {
                assert_eq!(from_restore_key(key, picked), None);
            }
        }
        assert_eq!(from_key("lavanda"), "prugna");
        assert_eq!(from_restore_key("lavanda", "rosa"), Some("prugna"));
        for key in ["", "boh", "ROSA"] {
            assert_eq!(from_key(key), "vetro");
            assert_eq!(from_restore_key(key, "adattivo"), None);
        }
    }

    fn covers() -> Vec<Rgb> {
        let mut covers = Vec::new();
        for h in (0..360).step_by(5) {
            for s in [0.08, 0.25, 0.6, 1.0] {
                for v in [0.05, 0.2, 0.5, 0.8, 1.0] {
                    covers.push(hsv(h as f32, s, v));
                }
            }
        }
        covers.extend((0..=10).map(|g| hsv(0.0, 0.0, g as f32 / 10.0)));
        assert_eq!(covers.len(), 1451);
        covers
    }

    fn check(fg: Rgb, bg: Rgb) {
        let c = contrast(fg, bg);
        assert!(c >= 4.5, "{fg:?} su {bg:?}: {c}");
    }

    #[test]
    fn every_surface_and_glass_on_the_whole_colour_wheel() {
        let samples = covers();
        for (key, ..) in THEMES {
            let count = if is_adaptive(key) { samples.len() } else { 0 };
            for cover in std::iter::once(None).chain(samples[..count].iter().copied().map(Some)) {
                let p = palette_with(key, cover);
                for bg in [p.background, p.dark_surface, p.card_surface].into_iter().chain(p.halo) {
                    for fg in [p.text_primary, p.text_secondary, p.accent, p.danger] {
                        check(fg, bg);
                    }
                }
                check(p.text_primary, p.elevated_surface);
                check(p.text_secondary, p.elevated_surface);
                check(p.on_accent, p.accent);
                check(p.on_danger, p.danger);
                for bg in p.cta { check(p.cta_ink, bg); }
                for bg in p.story { check(WHITE, bg); }
                for behind in [WHITE, BLACK, p.background] {
                    let bar = p.card_surface.over(behind, p.bar_veil());
                    let open = p.accent.over(bar, p.bar_pill());
                    check(p.text_primary, bar);
                    check(p.text_primary, open);
                    assert!(contrast(p.bar_icon(), open) >= 3.0);
                    let panel = p.card_surface.over(BLACK.over(behind, p.panel_dim()), p.panel_veil());
                    check(p.text_primary, panel);
                    check(p.text_secondary, panel);
                }
            }
        }
    }

    #[test]
    fn statistics_bars_and_remote_track_text_are_readable() {
        let samples = covers();
        for (key, ..) in THEMES {
            let count = if is_adaptive(key) { samples.len() } else { 0 };
            for cover in std::iter::once(None).chain(samples[..count].iter().copied().map(Some)) {
                let p = palette_with(key, cover);
                for bg in [p.background, p.dark_surface, p.card_surface].into_iter().chain(p.halo) {
                    assert!(contrast(p.text_secondary, bg) >= 3.0, "{key}: {bg:?}");
                    for row_bg in [bg, p.text_primary.over(bg, 0.08)] {
                        check(p.text_primary, row_bg);
                        check(p.text_secondary, row_bg);
                    }
                }
            }
        }
    }

    #[test]
    fn player_mini_and_top_result_on_the_whole_colour_wheel() {
        for cover in covers() {
            let tone = player_tone(cover);
            check(WHITE.over(tone, PLAYER_SECONDARY), tone);
            check(on_color_for(cover), cover);
            for behind in [WHITE, BLACK, Rgb::hex(0x808080)] {
                let glass = mini_tone(tone).over(behind, MINI_VEIL);
                check(WHITE, WHITE.over(glass, 0.06));
                check(WHITE.over(glass, MINI_SECONDARY), glass);
            }
            for (key, ..) in THEMES {
                let p = palette_with(key, Some(cover));
                let bg = p.card_tint(tone);
                check(p.text_primary, bg);
                check(p.text_primary.over(bg, CARD_SECONDARY), bg);
            }
        }
    }

    #[test]
    fn white_reads_on_every_wrapped_page() {
        for (key, ..) in THEMES {
            let count = if is_adaptive(key) { usize::MAX } else { 0 };
            for cover in std::iter::once(None).chain(covers().into_iter().take(count).map(Some)) {
                // Le pagine "del tema" prendono i colori dalla palette scura, anche coi temi chiari.
                for bg in palette_with(key, cover).dark_of().story {
                    check(WHITE, bg);
                }
            }
        }
        // Le pagine a tinta fissa di Android: al centro (dove sta il testo) almeno 4,5; il fondo
        // arancio in basso è più chiaro, come sul telefono.
        for [top, bottom] in [STORY_PURPLE, STORY_PINK, STORY_ORANGE, STORY_BLUE, STORY_DARK] {
            check(WHITE, top);
            check(WHITE, top.lerp(bottom, 0.5));
            assert!(contrast(WHITE, bottom) >= 2.8, "{bottom:?}");
        }
    }

    #[test]
    fn adaptive_tints_and_fade() {
        let spread = |Rgb(r, g, b): Rgb| r.max(g).max(b) - r.min(g).min(b);
        for (key, ..) in THEMES {
            let a = palette_with(key, Some(Rgb::hex(0xE05A47)));
            let b = palette_with(key, Some(Rgb::hex(0x2050C0)));
            assert_eq!(a != b, is_adaptive(key));
            if !is_adaptive(key) { continue; }
            assert_eq!(a.lerp(b, 0.0), a);
            assert_eq!(a.lerp(b, 1.0), b);
            let mid = a.lerp(b, 0.5);
            assert!(mid.accent != a.accent && mid.accent != b.accent);
            assert!(mid.card_surface != a.card_surface && mid.card_surface != b.card_surface);
            for g in [BLACK, WHITE, Rgb::hex(0x808080), Rgb(10, 5, 5)] {
                assert!(spread(palette_with(key, Some(g)).accent) < 8);
            }
            for c in [0x695F64, 0x403636, 0x2A3038] {
                assert!(spread(palette_with(key, Some(Rgb::hex(c))).accent) > 20);
            }
        }
        assert!((contrast(WHITE, BLACK) - 21.0).abs() < 1e-5);
        check(readable_on(BLACK, BLACK, 4.5), BLACK);
        check(readable_on(WHITE, WHITE, 4.5), WHITE);
    }
}
