//! Stato del backup su cartella su questo PC: %APPDATA%\Hybris\cloud.json.

use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

use crate::connect::crypto::{hex, random};

fn yes() -> bool {
    true
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct CloudState {
    /// Identificativo di questo PC per il nome del file (casuale, non dice niente del PC).
    pub device_id: String,
    /// Cartella del backup scelta (percorso di Windows); vuota = nessuna.
    pub folder: String,
    pub linked_at: i64,
    pub last_backup_at: i64,
    pub last_hash: String,
    /// Ultimo errore (frase già pronta), vuoto se l'ultima operazione è riuscita.
    pub last_error: String,
    pub last_error_at: i64,
    #[serde(default = "yes")]
    pub auto: bool,
    /// Ultimo giorno (locale, "AAAA-MM-GG") con una copia giornaliera salvata: il primo
    /// salvataggio di un giorno nuovo pulisce le copie vecchie.
    pub version_day: String,
    /// Ripristino alla prima scelta della cartella già proposto su questo dispositivo (una volta sola).
    pub restore_offered: bool,
}

impl CloudState {
    pub fn path(dir: &Path) -> PathBuf {
        dir.join("cloud.json")
    }

    pub fn load(dir: &Path) -> CloudState {
        let mut s: CloudState = std::fs::read_to_string(Self::path(dir)).ok().and_then(|t| serde_json::from_str(&t).ok()).unwrap_or(CloudState { auto: true, ..Default::default() });
        if s.device_id.len() != 32 || !s.device_id.chars().all(|c| c.is_ascii_hexdigit()) {
            s.device_id = hex(&random::<16>());
            s.save(dir);
        }
        s
    }

    pub fn save(&self, dir: &Path) {
        let Ok(t) = serde_json::to_vec_pretty(self) else { return };
        let path = Self::path(dir);
        let tmp = path.with_extension("tmp");
        let r = std::fs::create_dir_all(dir).and_then(|_| std::fs::write(&tmp, &t)).and_then(|_| std::fs::rename(&tmp, &path));
        if let Err(e) = r {
            crate::diag::log(format!("Backup: stato non salvato ({e})"));
        }
    }

    pub fn linked(&self) -> bool {
        !self.folder.is_empty()
    }

    /// Ricorda la cartella scelta.
    pub fn set_folder(&mut self, folder: &str, now: i64) {
        self.folder = folder.into();
        self.linked_at = now;
        self.last_hash.clear();
        self.last_error.clear();
    }

    /// Dimentica la cartella (i file già salvati restano dove sono).
    pub fn unlink(&mut self) {
        self.folder.clear();
        self.linked_at = 0;
        self.last_hash.clear();
    }

    pub fn file_name(&self) -> String {
        super::file::file_name(super::file::PLATFORM, &self.device_id)
    }

    pub fn set_error(&mut self, msg: &str, now: i64) {
        self.last_error = msg.into();
        self.last_error_at = now;
    }
}
