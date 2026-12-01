//! Impostazioni salvate in %APPDATA%\Hybris\settings.json. Qualità audio (Alta o Risparmio dati,
//! come su Android), tema e volume. Un file illeggibile vale come impostazioni di base.

use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

use crate::extractor::AudioQuality;

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Settings {
    /// "HIGH" o "DATA_SAVER" (stessi nomi dell'app Android).
    pub audio_quality: String,
    /// Tema dell'app: "verde", "oro", "emerald", "indigo", "cyan", "amber" (chiavi di Android).
    pub theme: String,
    /// Volume 0..1, ricordato tra un avvio e l'altro.
    pub volume: f32,
    /// Spazio massimo della cache audio su disco, 0–2048 MB (0 = solo RAM), uno di store::STOPS_MB.
    pub cache_limit_mb: u64,
    /// Tema Adattivo già messo una volta (0.03): poi resta la scelta di chi usa l'app. Manca nei
    /// file delle versioni prima → false (non il true di un'installazione nuova).
    #[serde(default)]
    pub adattivo_once: bool,
    /// Ultimo accento del tema Adattivo (0xRRGGBB, 0 = nessuno): all'avvio l'app parte già col
    /// colore del brano, senza passare dal Verde mentre il brano si ricarica.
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
    /// AutoEQ (Hybris Pro): cuffie scelte e bande del loro profilo, per mostrarne il nome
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
}

impl Default for Settings {
    fn default() -> Self {
        Settings { audio_quality: "HIGH".into(), theme: "adattivo".into(), volume: 1.0, cache_limit_mb: crate::store::DEFAULT_MB, adattivo_once: true, last_accent: 0, side_panel: true, renderer: "software".into(), light_once: true, normalize: true, eq_on: false, eq_gains: vec![0.0; 10], autoeq_name: String::new(), autoeq_gains: Vec::new(), speed: 1.0, crossfade_s: 0, discord: false, volume_curve: true, language: String::new(), country: String::new() }
    }
}

impl Settings {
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
        let Some(mut s) = std::fs::read_to_string(p).ok().and_then(|t| serde_json::from_str::<Settings>(&t).ok()) else { return Settings::default() };
        // Come Android 1.21: colore Adattivo per tutti, una volta sola.
        if !s.adattivo_once {
            s.adattivo_once = true;
            s.theme = "adattivo".into();
            let _ = s.save_to(p);
        }
        // Dalla 0.07 la grafica di base è la Leggera: chi aveva la scheda video (la vecchia base)
        // passa alla Leggera una volta sola, poi può rimettere la scheda video in Aspetto.
        if !s.light_once {
            s.light_once = true;
            s.renderer = "software".into();
            let _ = s.save_to(p);
        }
        if !s.volume_curve {
            s.volume_curve = true;
            s.volume = s.volume.clamp(0.0, 1.0).cbrt();
            let _ = s.save_to(p);
        }
        s
    }

    /// Scrittura atomica: prima un file temporaneo, poi la sostituzione.
    pub fn save_to(&self, p: &Path) -> std::io::Result<()> {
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
        // Chi aveva un altro colore passa ad Adattivo una volta sola, poi la scelta resta.
        std::fs::write(&p, r#"{"theme":"indigo"}"#).unwrap();
        assert_eq!(Settings::load_from(&p).theme, "adattivo");
        let mut s = Settings::load_from(&p);
        s.theme = "cyan".into();
        s.save_to(&p).unwrap();
        assert_eq!(Settings::load_from(&p).theme, "cyan");
        // Installazione nuova: Leggera. Chi aveva la scheda video (file vecchio) passa alla
        // Leggera una volta sola; se poi rimette la scheda video, la scelta resta.
        assert!(!Settings::default().gpu());
        std::fs::write(&p, r#"{"renderer":"gpu","adattivoOnce":true}"#).unwrap();
        assert!(!Settings::load_from(&p).gpu());
        let mut s = Settings::load_from(&p);
        assert!(s.light_once);
        s.renderer = "gpu".into();
        s.save_to(&p).unwrap();
        assert!(Settings::load_from(&p).gpu());
        let _ = std::fs::remove_dir_all(dir);
    }
}
