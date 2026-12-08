//! I sei temi di Android (Theme.kt): Verde e Oro con le palette storiche, gli altri derivati da un
//! solo colore con le stesse mescolanze.

#[derive(Clone, Copy, Debug, PartialEq)]
pub struct Rgb(pub u8, pub u8, pub u8);

impl Rgb {
    const fn hex(v: u32) -> Rgb {
        Rgb((v >> 16) as u8, (v >> 8) as u8, v as u8)
    }

    /// Come `lerp` di Compose sui canali sRGB.
    pub fn lerp(self, o: Rgb, t: f32) -> Rgb {
        let m = |a: u8, b: u8| (a as f32 + (b as f32 - a as f32) * t).round().clamp(0.0, 255.0) as u8;
        Rgb(m(self.0, o.0), m(self.1, o.1), m(self.2, o.2))
    }

    /// Come `animateColorAsState` di Compose: la sfumatura passa per lo spazio Oklab, così a metà
    /// strada tra due tinte lontane il colore resta luminoso invece di sporcarsi di grigio.
    pub fn lerp_oklab(self, o: Rgb, t: f32) -> Rgb {
        let (a, b) = (self.oklab(), o.oklab());
        let mix = |x: f32, y: f32| x + (y - x) * t;
        Rgb::from_oklab([mix(a[0], b[0]), mix(a[1], b[1]), mix(a[2], b[2])])
    }

    fn oklab(self) -> [f32; 3] {
        let lin = |c: u8| {
            let c = c as f32 / 255.0;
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

    fn from_oklab(c: [f32; 3]) -> Rgb {
        let l = (c[0] + 0.3963377774 * c[1] + 0.2158037573 * c[2]).powi(3);
        let m = (c[0] - 0.1055613458 * c[1] - 0.0638541728 * c[2]).powi(3);
        let s = (c[0] - 0.0894841775 * c[1] - 1.2914855480 * c[2]).powi(3);
        let r = 4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s;
        let g = -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s;
        let b = -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s;
        let enc = |x: f32| {
            let x = x.clamp(0.0, 1.0);
            let v = if x <= 0.0031308 { 12.92 * x } else { 1.055 * x.powf(1.0 / 2.4) - 0.055 };
            (v * 255.0).round().clamp(0.0, 255.0) as u8
        };
        Rgb(enc(r), enc(g), enc(b))
    }
}

const BLACK: Rgb = Rgb(0, 0, 0);
const WHITE: Rgb = Rgb(255, 255, 255);
/// Fondo dell'app: nero pieno (#000000).
pub const BASE_DARK: Rgb = Rgb::hex(0x000000);

#[derive(Clone, Debug, PartialEq)]
pub struct Palette {
    pub background: Rgb,
    pub dark_surface: Rgb,
    pub card_surface: Rgb,
    pub elevated_surface: Rgb,
    pub accent: Rgb,
    pub on_accent: Rgb,
    pub accent_light: Rgb,
    pub accent_deep: Rgb,
    pub text_secondary: Rgb,
    pub outline: Rgb,
    pub cta: [Rgb; 2],
    pub cta_ink: Rgb,
    pub story: [Rgb; 2],
}

/// (chiave salvata, nome mostrato, colore base, testo sopra il colore pieno).
/// Adattivo segue la copertina in riproduzione (Cremisi se non suona niente, dalla 0.11; prima
/// Verde), come Android.
pub const THEMES: [(&str, &str, Rgb, Rgb); 10] = [
    ("adattivo", "Adattivo", Rgb::hex(0xEE2A4A), BLACK),
    ("verde", "Verde", Rgb::hex(0x1DB954), BLACK),
    ("oro", "Oro", Rgb::hex(0xD8B25A), BLACK),
    ("emerald", "Smeraldo", Rgb::hex(0x10B981), BLACK),
    ("indigo", "Indaco", Rgb::hex(0x6366F1), WHITE),
    ("cyan", "Ciano", Rgb::hex(0x06B6D4), BLACK),
    ("amber", "Ambra", Rgb::hex(0xF59E0B), BLACK),
    // Colori per chi sostiene Hybris (licenza del backup OneDrive), uguali su Android.
    ("corallo", "Corallo", Rgb::hex(0xFF7A59), BLACK),
    ("lavanda", "Lavanda", Rgb::hex(0xA78BFA), BLACK),
    // Cremisi al posto di Ghiaccio dalla 0.08: "ghiaccio" salvato passa a Cremisi ([canon]).
    ("cremisi", "Cremisi", Rgb::hex(0xEE2A4A), BLACK),
];

/// Colori riservati a chi ha la licenza del backup OneDrive. Adattivo e gli altri restano liberi.
pub const PREMIUM: [&str; 3] = ["corallo", "lavanda", "cremisi"];

/// Chiave salvata da una versione vecchia → chiave di oggi (Ghiaccio è diventato Cremisi).
pub fn canon(key: &str) -> &str {
    if key == "ghiaccio" { "cremisi" } else { key }
}

pub fn is_premium(key: &str) -> bool {
    PREMIUM.contains(&canon(key))
}

/// Tema da mostrare: un colore riservato senza licenza diventa Adattivo (la scelta salvata resta,
/// così torna quando la licenza si riattiva).
pub fn effective(key: &str, unlocked: bool) -> &str {
    if is_premium(key) && !unlocked { "adattivo" } else { canon(key) }
}

/// Chiave → indice in [THEMES]; Smeraldo se manca o non è valida.
pub fn index_of(key: &str) -> usize {
    THEMES.iter().position(|t| t.0 == canon(key)).unwrap_or(3)
}

/// Colori dell'app tra cui scegliere: Oro tolto nella 1.21 di Android (resta per chi l'aveva).
pub fn app_choices() -> Vec<usize> {
    (0..THEMES.len()).filter(|&i| THEMES[i].0 != "oro").collect()
}

pub fn is_adaptive(key: &str) -> bool {
    key == "adattivo"
}

/// Palette del tema `key`; per Adattivo con l'accento della copertina (Cremisi senza).
pub fn palette_with(key: &str, cover_accent: Option<Rgb>) -> Palette {
    match (is_adaptive(key), cover_accent) {
        (true, Some(a)) => derived(a, on_accent(a)),
        (true, None) => palette("cremisi"),
        _ => palette(key),
    }
}

// ------------------------------------------------------------------ Adattivo (AdaptiveAccent.kt)

/// Sotto questa saturazione la copertina è "grigia" e l'accento è neutro (0,10 dalla 1.22).
pub const MIN_SATURATION: f32 = 0.10;
const NEUTRAL_VALUE: f32 = 0.86;

/// Accento del tema Adattivo dal colore medio (pesato sulla saturazione) di una copertina:
/// un colore vivo e leggibile sul fondo quasi nero (contrasto ≥ 4,5:1); copertine grigie, nere o
/// bianche → grigio chiaro con appena la loro tinta (mai Verde se il mini player non lo è).
pub fn adaptive_accent(avg: Rgb) -> Rgb {
    let (h, s0, v0) = rgb_to_hsv(avg);
    if s0 < MIN_SATURATION || v0 < 0.08 {
        return hsv(h, if v0 < 0.08 { 0.0 } else { s0.min(MIN_SATURATION) }, NEUTRAL_VALUE);
    }
    let (mut s, mut v) = (s0.clamp(0.45, 0.80), v0.clamp(0.80, 0.95));
    let mut c = hsv(h, s, v);
    // I blu e i viola puri sono scuri anche a luminosità piena: prima si alza la luminosità,
    // poi si toglie saturazione (verso il pastello) finché il contrasto col fondo basta.
    while contrast(c, BASE_DARK) < 4.5 {
        if v < 1.0 {
            v = (v + 0.05).min(1.0);
        } else if s > 0.05 {
            s = (s - 0.05).max(0.05);
        } else {
            break;
        }
        c = hsv(h, s, v);
    }
    c
}

/// Nero o bianco sopra l'accento pieno, il più leggibile.
pub fn on_accent(a: Rgb) -> Rgb {
    if contrast(a, BLACK) >= contrast(a, WHITE) { BLACK } else { WHITE }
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
    let c = v * s;
    let x = c * (1.0 - ((h / 60.0).rem_euclid(2.0) - 1.0).abs());
    let m = v - c;
    let (r, g, b) = if h < 60.0 {
        (c, x, 0.0)
    } else if h < 120.0 {
        (x, c, 0.0)
    } else if h < 180.0 {
        (0.0, c, x)
    } else if h < 240.0 {
        (0.0, x, c)
    } else if h < 300.0 {
        (x, 0.0, c)
    } else {
        (c, 0.0, x)
    };
    let u = |f: f32| ((f + m).clamp(0.0, 1.0) * 255.0).round() as u8;
    Rgb(u(r), u(g), u(b))
}

pub fn palette(key: &str) -> Palette {
    match key {
        "verde" => Palette {
            background: BASE_DARK,
            dark_surface: Rgb::hex(0x0D0D0D),
            card_surface: Rgb::hex(0x161616),
            elevated_surface: Rgb::hex(0x242424),
            accent: Rgb::hex(0x1DB954),
            on_accent: BLACK,
            accent_light: Rgb::hex(0x1ED760),
            accent_deep: Rgb::hex(0x168D40),
            text_secondary: Rgb::hex(0xB3B3B3),
            outline: Rgb::hex(0x3E3E3E),
            cta: [Rgb::hex(0x7B2FF7), Rgb::hex(0xF107A3)],
            cta_ink: WHITE,
            story: [Rgb::hex(0x06331A), Rgb::hex(0x1DB954)],
        },
        "oro" => Palette {
            background: BASE_DARK,
            dark_surface: Rgb::hex(0x100E0B),
            card_surface: Rgb::hex(0x1A1611),
            elevated_surface: Rgb::hex(0x27211A),
            accent: Rgb::hex(0xD8B25A),
            on_accent: BLACK,
            accent_light: Rgb::hex(0xEBCD82),
            accent_deep: Rgb::hex(0xB0832C),
            text_secondary: Rgb::hex(0xA9A091),
            outline: Rgb::hex(0x4D4537),
            cta: [Rgb::hex(0xEBCD82), Rgb::hex(0xB0832C)],
            cta_ink: BLACK,
            story: [Rgb::hex(0x3A2A08), Rgb::hex(0xB0832C)],
        },
        _ => {
            let (_, _, a, on) = THEMES[index_of(key)];
            derived(a, on)
        }
    }
}

/// Tutte le varianti da un solo colore (derivedPalette di Android).
pub fn derived(a: Rgb, on: Rgb) -> Palette {
            Palette {
                background: BASE_DARK,
                dark_surface: Rgb::hex(0x0D0D0D).lerp(a, 0.025),
                card_surface: Rgb::hex(0x161616).lerp(a, 0.035),
                elevated_surface: Rgb::hex(0x242424).lerp(a, 0.05),
                accent: a,
                on_accent: on,
                accent_light: a.lerp(WHITE, 0.25),
                accent_deep: a.lerp(BLACK, 0.3),
                text_secondary: Rgb::hex(0xB3B3B3),
                outline: Rgb::hex(0x3E3E3E),
                cta: [a.lerp(WHITE, 0.2), a.lerp(BLACK, 0.35)],
                cta_ink: on,
                story: [BASE_DARK.lerp(a, 0.22), a.lerp(BLACK, 0.3)],
            }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keys_and_derived_colours() {
        assert_eq!(THEMES[index_of("indigo")].0, "indigo");
        assert_eq!(THEMES[index_of("boh")].0, "emerald");
        let p = palette("emerald");
        assert_eq!(p.accent, Rgb(0x10, 0xB9, 0x81));
        assert_eq!(p.on_accent, BLACK);
        // 0x10 + (0 - 0x10) * 0.3 = 11.2 → 11
        assert_eq!(p.accent_deep, Rgb(11, 130, 90));
        assert_eq!(palette("indigo").cta_ink, WHITE);
        assert_eq!(palette("oro").card_surface, Rgb(0x1A, 0x16, 0x11));
        assert_eq!(palette("nessuno"), palette("emerald"));
        assert_eq!(palette_with("adattivo", None), palette("cremisi"));
        assert_eq!(palette_with("indigo", Some(Rgb(255, 0, 0))), palette("indigo"));
        assert!(!app_choices().iter().any(|&i| THEMES[i].0 == "oro"));
        assert_eq!(THEMES[app_choices()[0]].0, "adattivo");
    }

    #[test]
    fn premium_colours_need_the_licence() {
        for k in PREMIUM {
            assert_eq!(THEMES[index_of(k)].0, k, "{k} è nella lista dei temi");
            assert!(app_choices().contains(&index_of(k)), "{k} si vede nella scelta");
            assert_eq!(effective(k, false), "adattivo");
            assert_eq!(effective(k, true), k);
            let p = palette(k);
            assert!(contrast(p.accent, BASE_DARK) >= 4.5, "{k} leggibile sul fondo");
            assert_eq!(p.on_accent, on_accent(p.accent), "{k}: testo sopra il colore pieno leggibile");
        }
        // Ghiaccio è diventato Cremisi (0.08): chi l'aveva scelto vede Cremisi, sempre riservato.
        assert_eq!(THEMES[index_of("ghiaccio")].0, "cremisi");
        assert!(is_premium("ghiaccio"));
        assert_eq!(effective("ghiaccio", false), "adattivo");
        assert_eq!(effective("ghiaccio", true), "cremisi");
        for free in ["adattivo", "verde", "emerald", "indigo", "cyan", "amber"] {
            assert!(!is_premium(free));
            assert_eq!(effective(free, false), free);
        }
        // I colori riservati vengono dopo quelli liberi.
        let c = app_choices();
        assert!(c.iter().position(|&i| is_premium(THEMES[i].0)).unwrap() > c.iter().position(|&i| THEMES[i].0 == "amber").unwrap());
    }

    #[test]
    fn adaptive_accent_is_readable_and_neutral_for_grey() {
        // Copertina grigia → grigio chiaro (non Verde).
        let g = adaptive_accent(Rgb(120, 120, 120));
        assert_eq!((g.0, g.1, g.2), (219, 219, 219));
        // Copertina quasi nera → grigio chiaro senza tinta.
        assert_eq!(adaptive_accent(Rgb(10, 5, 5)), Rgb(219, 219, 219));
        // Blu scuro: si schiarisce fino a contrasto 4,5:1.
        for c in [Rgb(20, 20, 160), Rgb(90, 10, 120), Rgb(200, 30, 30), Rgb(30, 160, 60)] {
            let a = adaptive_accent(c);
            assert!(contrast(a, BASE_DARK) >= 4.5, "{c:?} → {a:?}");
            assert_ne!(a, Rgb(219, 219, 219));
        }
        assert_eq!(on_accent(Rgb(219, 219, 219)), BLACK);
        assert_eq!(on_accent(Rgb(20, 20, 120)), WHITE);
    }
}
