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
    /// Spazio massimo della cache audio su disco, 100–2000 MB a passi di 100 (come su Android).
    pub cache_limit_mb: u64,
}

impl Default for Settings {
    fn default() -> Self {
        Settings { audio_quality: "HIGH".into(), theme: "emerald".into(), volume: 1.0, cache_limit_mb: crate::store::DEFAULT_MB }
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

    pub fn path() -> PathBuf {
        crate::diag::data_dir().join("settings.json")
    }

    pub fn load_from(p: &Path) -> Settings {
        std::fs::read_to_string(p).ok().and_then(|t| serde_json::from_str(&t).ok()).unwrap_or_default()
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
        let _ = std::fs::remove_dir_all(dir);
    }
}
