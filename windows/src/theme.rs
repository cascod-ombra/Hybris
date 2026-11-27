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
}

const BLACK: Rgb = Rgb(0, 0, 0);
const WHITE: Rgb = Rgb(255, 255, 255);
/// Fondo dell'app: quasi nero (#050505).
pub const BASE_DARK: Rgb = Rgb::hex(0x050505);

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
pub const THEMES: [(&str, &str, Rgb, Rgb); 6] = [
    ("verde", "Verde", Rgb::hex(0x1DB954), BLACK),
    ("oro", "Oro", Rgb::hex(0xD8B25A), BLACK),
    ("emerald", "Smeraldo", Rgb::hex(0x10B981), BLACK),
    ("indigo", "Indaco", Rgb::hex(0x6366F1), WHITE),
    ("cyan", "Ciano", Rgb::hex(0x06B6D4), BLACK),
    ("amber", "Ambra", Rgb::hex(0xF59E0B), BLACK),
];

/// Chiave → indice in [THEMES]; Smeraldo se manca o non è valida.
pub fn index_of(key: &str) -> usize {
    THEMES.iter().position(|t| t.0 == key).unwrap_or(2)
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
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn keys_and_derived_colours() {
        assert_eq!(index_of("indigo"), 3);
        assert_eq!(index_of("boh"), 2);
        let p = palette("emerald");
        assert_eq!(p.accent, Rgb(0x10, 0xB9, 0x81));
        assert_eq!(p.on_accent, BLACK);
        // 0x10 + (0 - 0x10) * 0.3 = 11.2 → 11
        assert_eq!(p.accent_deep, Rgb(11, 130, 90));
        assert_eq!(palette("indigo").cta_ink, WHITE);
        assert_eq!(palette("oro").card_surface, Rgb(0x1A, 0x16, 0x11));
        assert_eq!(palette("nessuno"), palette("emerald"));
    }
}
