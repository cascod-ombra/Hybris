//! Impostazioni salvate in %APPDATA%\Hybris\settings.json. Qualità audio (Alta o Risparmio dati,
//! come su Android), tema e volume. Un file illeggibile vale come impostazioni di base.

use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

use crate::extractor::AudioQuality;
use crate::theme;

fn upgrade_theme() -> String {
    "scuro".into()
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Settings {
    /// "HIGH" o "DATA_SAVER" (stessi nomi dell'app Android).
    pub audio_quality: String,
    /// Chiave originale, anche delle vecchie versioni. Si converte solo per mostrarla o esportarla.
    #[serde(default = "upgrade_theme")]
    pub theme: String,
    #[serde(rename = "theme_follow_system", alias = "themeFollowSystem")]
    pub theme_follow_system: bool,
    #[serde(rename = "theme_dark", alias = "themeDark")]
    pub theme_dark: String,
    #[serde(rename = "theme_light", alias = "themeLight")]
    pub theme_light: String,
    /// Volume 0..1, ricordato tra un avvio e l'altro.
    pub volume: f32,
    /// Spazio massimo della cache audio su disco, 0–2048 MB (0 = solo RAM), uno di store::STOPS_MB.
    pub cache_limit_mb: u64,
    /// Conservato per le vecchie versioni che altrimenti forzerebbero Adattivo.
    pub adattivo_once: bool,
    /// Ultima media della copertina (prima, accento Adattivo), 0xRRGGBB o 0 se assente.
    /// Serve all'avvio mentre si ricarica il brano.
    pub last_accent: u32,
    /// Pannello In riproduzione a destra (finestra larga): aperto finché non lo chiudi.
    pub side_panel: bool,
    /// Grafica: "software" (Leggera, disegna il processore, quella di base) o "gpu" (scheda video,
    /// OpenGL). Con la scheda video il driver OpenGL resta caricato nel processo: misurato nello
    /// stesso giro di pagine 265 MB di RAM privata contro 52 MB, a parità di processore.
    pub renderer: String,
    /// Leggera già messa una volta (0.07): poi resta la scelta di chi usa l'app. Manca nei file
    /// delle versioni prima → false (non il true di un'installazione nuova).
    #[serde(default)]
    pub light_once: bool,
    /// Normalizzazione del volume (col volume percepito di YouTube): accesa di base, come su YouTube Music.
    pub normalize: bool,
    /// Equalizzatore acceso e guadagni delle 10 bande in dB (dsp::BANDS).
    pub eq_on: bool,
    pub eq_gains: Vec<f32>,
    /// AutoEQ: cuffie scelte e bande del loro profilo, per mostrarne il nome
    /// finché i cursori restano quelli.
    #[serde(default)]
    pub autoeq_name: String,
    #[serde(default)]
    pub autoeq_gains: Vec<f32>,
    /// Velocità di riproduzione (speed.rs), 1.0 = normale.
    pub speed: f32,
    /// Crossfade in secondi (0 = spento), uno di dsp::CROSSFADE_STEPS.
    pub crossfade_s: u32,
    /// Stato su Discord ("Sta ascoltando"): spento finché non lo accendi tu.
    pub discord: bool,
    /// `volume` è la posizione della barra con la curva di dsp::volume_gain (0.07). Prima era
    /// il guadagno lineare: si converte una volta, così il volume resta quello che era.
    #[serde(default)]
    pub volume_curve: bool,
    /// Lingua dell'app: "" = quella di Windows (inglese se non è tra le nostre), oppure "it", "en", "fr", "es".
    #[serde(default)]
    pub language: String,
    /// Paese delle Tendenze in Home: "" = dalla lingua, oppure "IT", "US", "FR", "ES".
    #[serde(default)]
    pub country: String,
    /// Libreria › Playlist a griglia (come Android, di base) o a elenco. Manca nei file delle
    /// versioni prima → griglia.
    pub library_grid: bool,
}

impl Default for Settings {
    fn default() -> Self {
        Settings {
            audio_quality: "HIGH".into(),
            theme: "adattivo".into(),
            theme_follow_system: false,
            theme_dark: "scuro".into(),
            theme_light: "bianco".into(),
            volume: 1.0,
            cache_limit_mb: crate::store::DEFAULT_MB,
            adattivo_once: true,
            last_accent: 0,
            side_panel: true,
            renderer: "software".into(),
            light_once: true,
            normalize: true,
            eq_on: false,
            eq_gains: vec![0.0; 10],
            autoeq_name: String::new(),
            autoeq_gains: Vec::new(),
            speed: 1.0,
            crossfade_s: 0,
            discord: false,
            volume_curve: true,
            language: String::new(),
            country: String::new(),
            library_grid: true,
        }
    }
}

impl Settings {
    /// Come Appearance.loadAppTheme: la scelta manuale prevale nella sua fascia.
    fn theme_for_mode(&self, light: bool) -> &'static str {
        let picked = theme::from_key(&self.theme);
        if theme::is_light(picked) == light {
            return picked;
        }
        let saved = if light { &self.theme_light } else { &self.theme_dark };
        theme::from_restore_key(saved, "adattivo")
            .filter(|key| theme::is_light(key) == light)
            .unwrap_or(if light { "bianco" } else { "scuro" })
    }

    pub fn active_theme(&self, system_dark: bool) -> &'static str {
        if self.theme_follow_system { self.theme_for_mode(!system_dark) } else { theme::from_key(&self.theme) }
    }

    pub fn pick_theme(&mut self, key: &str) {
        let key = theme::from_key(key);
        self.theme_dark = if theme::is_light(key) { self.theme_for_mode(false) } else { key }.into();
        self.theme_light = if theme::is_light(key) { key } else { self.theme_for_mode(true) }.into();
        self.theme = key.into();
    }

    pub fn restore_theme(&mut self, key: &str) -> bool {
        let current = theme::from_key(&self.theme);
        if let Some(new) = theme::from_restore_key(key, current).filter(|&k| k != current) {
            self.pick_theme(new);
            return true;
        }
        false
    }

    pub fn quality(&self) -> AudioQuality {
        if self.audio_quality == "DATA_SAVER" { AudioQuality::DataSaver } else { AudioQuality::High }
    }

    pub fn set_quality(&mut self, q: AudioQuality) {
        self.audio_quality = match q {
            AudioQuality::High => "HIGH",
            AudioQuality::DataSaver => "DATA_SAVER",
        }
        .into();
    }

    /// Grafica con la scheda video (solo se scelta; di base è la Leggera).
    pub fn gpu(&self) -> bool {
        self.renderer == "gpu"
    }

    /// Normalizzazione ed equalizzatore come li usa il player.
    pub fn fx(&self) -> crate::dsp::FxSettings {
        crate::dsp::FxSettings { normalize: self.normalize, eq_on: self.eq_on, gains: crate::dsp::gains_from(&self.eq_gains) }
    }

    pub fn path() -> PathBuf {
        crate::diag::data_dir().join("settings.json")
    }

    pub fn load_from(p: &Path) -> Settings {
        let mut s = match std::fs::read_to_string(p) {
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => return Self::default(),
            data => {
                let Some(s) = data.ok().and_then(|t| serde_json::from_str::<Self>(&t).ok()) else {
                    return Self { theme: upgrade_theme(), ..Self::default() };
                };
                s
            }
        };
        s.adattivo_once = true;
        // La grafica scelta in Aspetto resta com'è: niente più passaggio forzato alla Leggera
        // (0.07), che a ogni aggiornamento poteva rimettere la Leggera a chi aveva la scheda video.
        if !s.volume_curve {
            s.volume_curve = true;
            s.volume = s.volume.clamp(0.0, 1.0).cbrt();
            let _ = s.save_to(p);
        }
        s
    }

    /// Scrittura atomica: prima un file temporaneo, poi la sostituzione.
    pub fn save_to(&self, p: &Path) -> std::io::Result<()> {
        if crate::diag::shots() {
            return Ok(());
        }
        let tmp = p.with_extension("json.tmp");
        std::fs::write(&tmp, serde_json::to_string_pretty(self).expect("json"))?;
        std::fs::rename(tmp, p)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn old_volume_keeps_sounding_the_same_with_the_new_bar() {
        let dir = std::env::temp_dir().join(format!("hybris-volume-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let p = dir.join("settings.json");
        // File di prima: niente volume_curve, guadagno lineare 0,03 (sottofondo sul pelo dello zero).
        std::fs::write(&p, r#"{"volume": 0.03, "theme": "adattivo", "adattivoOnce": true}"#).unwrap();
        let s = Settings::load_from(&p);
        assert!(s.volume_curve);
        assert!((crate::dsp::volume_gain(s.volume) - 0.03).abs() < 1e-4, "{}", s.volume);
        assert!((0.3..0.32).contains(&s.volume));
        // Una volta sola: alla riapertura non si converte di nuovo.
        assert_eq!(Settings::load_from(&p).volume, s.volume);
        assert_eq!(Settings::default().volume, 1.0);
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn old_theme_files_and_new_install() {
        let dir = std::env::temp_dir().join(format!("hybris-theme-{}", std::process::id()));
        std::fs::create_dir(&dir).unwrap();
        let p = dir.join("settings.json");
        assert_eq!(Settings::load_from(&p).theme, "adattivo");
        for old in ["{}", "{bad", r#"{"theme":null}"#] {
            std::fs::write(&p, old).unwrap();
            assert_eq!(Settings::load_from(&p).theme, "scuro");
        }
        let old = r#"{"theme":"lavanda","volumeCurve":true,"audioQuality":"DATA_SAVER"}"#;
        std::fs::write(&p, old).unwrap();
        let mut s = Settings::load_from(&p);
        assert_eq!(std::fs::read_to_string(&p).unwrap(), old);
        assert_eq!(s.quality(), AudioQuality::DataSaver);
        assert!(!s.theme_follow_system);
        assert_eq!(s.active_theme(false), "prugna");
        assert!(!s.restore_theme("prugna"));
        assert!(!s.restore_theme("cyan"));
        s.theme_follow_system = true;
        assert_eq!(s.active_theme(false), "bianco");
        assert_eq!(s.active_theme(true), "prugna");
        s.save_to(&p).unwrap();
        let mut s = Settings::load_from(&p);
        assert_eq!(s.theme, "lavanda");
        s.pick_theme("rosa");
        assert_eq!(s.theme_dark, "prugna");
        s.pick_theme("adattivo_pieno");
        s.save_to(&p).unwrap();
        let s = Settings::load_from(&p);
        assert_eq!(s.active_theme(false), "rosa");
        assert_eq!(s.active_theme(true), "adattivo_pieno");
        std::fs::remove_file(p).unwrap();
        std::fs::remove_dir(dir).unwrap();
    }

    #[test]
    fn library_view_is_saved_and_old_files_get_the_grid() {
        let dir = std::env::temp_dir().join(format!("hybris-libreria-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let p = dir.join("settings.json");
        // File nuovo, assente o illeggibile: griglia, come Android.
        assert!(Settings::load_from(&p).library_grid);
        std::fs::write(&p, "{non json").unwrap();
        assert!(Settings::load_from(&p).library_grid);
        // File di una versione precedente, senza la chiave: griglia, e il resto resta com'era.
        std::fs::write(&p, r#"{"theme":"cyan","volumeCurve":true,"language":"fr","sidePanel":false}"#).unwrap();
        let mut s = Settings::load_from(&p);
        assert!(s.library_grid);
        assert_eq!((s.theme.as_str(), s.language.as_str(), s.side_panel), ("cyan", "fr", false));
        // La scelta dell'elenco si salva e si rilegge; poi di nuovo griglia.
        for grid in [false, true] {
            s.library_grid = grid;
            s.save_to(&p).unwrap();
            assert!(std::fs::read_to_string(&p).unwrap().contains(&format!("\"libraryGrid\": {grid}")));
            s = Settings::load_from(&p);
            assert_eq!(s.library_grid, grid);
        }
        std::fs::remove_dir_all(&dir).ok();
    }

    #[test]
    fn invalid_system_slots_and_repeated_restore() {
        let mut s = Settings::default();
        assert!(!s.restore_theme("unknown"));
        assert!(s.restore_theme("cyan"));
        assert!(!s.restore_theme("cyan"));
        assert_eq!(s.theme, "scuro");
        s.theme_follow_system = true;
        s.theme_light = "indigo".into();
        assert_eq!(s.active_theme(false), "bianco");
        assert!(s.restore_theme("rosa"));
        s.theme_dark = "verde_chiaro".into();
        assert_eq!(s.active_theme(true), "scuro");
        assert!(!s.restore_theme("oro"));
        assert!(s.restore_theme("lavanda"));
        assert_eq!(s.active_theme(true), "prugna");
        assert_eq!(s.active_theme(false), "rosa");
    }

    #[test]
    fn round_trip_and_bad_files() {
        let dir = std::env::temp_dir().join(format!("hybris-settings-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let p = dir.join("settings.json");
        assert_eq!(Settings::load_from(&p).quality(), AudioQuality::High);
        let mut s = Settings::default();
        s.set_quality(AudioQuality::DataSaver);
        s.save_to(&p).unwrap();
        assert_eq!(Settings::load_from(&p).quality(), AudioQuality::DataSaver);
        std::fs::write(&p, "{non json").unwrap();
        assert_eq!(Settings::load_from(&p).quality(), AudioQuality::High);
        std::fs::write(&p, r#"{"audioQuality":"ULTRA"}"#).unwrap();
        assert_eq!(Settings::load_from(&p).quality(), AudioQuality::High);
        // Anche senza adattivoOnce si conserva la scelta originale.
        std::fs::write(&p, r#"{"theme":"indigo"}"#).unwrap();
        assert_eq!(Settings::load_from(&p).theme, "indigo");
        let mut s = Settings::load_from(&p);
        s.theme = "cyan".into();
        s.save_to(&p).unwrap();
        assert_eq!(Settings::load_from(&p).theme, "cyan");
        // Installazione nuova: Leggera. La scheda video scelta resta, anche nei file di prima
        // della 0.07 (senza lightOnce) e dopo un aggiornamento.
        assert!(!Settings::default().gpu());
        std::fs::write(&p, r#"{"renderer":"gpu","adattivoOnce":true}"#).unwrap();
        assert!(Settings::load_from(&p).gpu());
        let mut s = Settings::load_from(&p);
        s.renderer = "software".into();
        s.save_to(&p).unwrap();
        assert!(!Settings::load_from(&p).gpu());
        s.renderer = "gpu".into();
        s.save_to(&p).unwrap();
        assert!(Settings::load_from(&p).gpu());
        let _ = std::fs::remove_dir_all(dir);
    }
}
