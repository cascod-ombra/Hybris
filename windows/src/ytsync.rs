//! Playlist importate da YouTube / YouTube Music tenute aggiornate (YtPlaylistSync su Android).
//!
//! Unione a tre vie tra la playlist online (remota), la copia nel PC (locale) e l'elenco
//! online visto all'ultima lettura (base, in %APPDATA%\Hybris\yt_sync.json):
//! - brani comparsi online dall'ultima volta → in fondo alla locale, se non ci sono già;
//! - brani spariti online → tolti dalla locale, solo se c'erano anche nella base;
//! - quello che si è aggiunto o tolto a mano nel PC resta com'è;
//! - senza base (playlist importate prima) si aggiungono solo i mancanti, non si toglie niente;
//! - remota vuota → nessun cambio (lettura fallita o playlist diventata privata).

use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::atomic::AtomicBool;
use std::time::Duration;

use serde::{Deserialize, Serialize};

/// Ogni quanto si ricontrollano tutte, con l'app aperta.
pub const PERIOD: Duration = Duration::from_secs(30 * 60);
/// Aprendo una playlist si ricontrolla se l'ultima lettura ha più di così.
pub const ON_OPEN_MIN: Duration = Duration::from_secs(2 * 60);

/// Un solo aggiornamento alla volta.
pub static RUNNING: AtomicBool = AtomicBool::new(false);

#[derive(Debug, Default, PartialEq)]
pub struct Plan {
    pub add: Vec<String>,
    pub remove: Vec<String>,
}

impl Plan {
    pub fn is_empty(&self) -> bool {
        self.add.is_empty() && self.remove.is_empty()
    }
}

fn distinct(v: &[String]) -> Vec<String> {
    let mut seen = HashSet::new();
    v.iter().filter(|x| seen.insert(x.as_str())).cloned().collect()
}

pub fn plan(base: Option<&[String]>, remote: &[String], local: &[String]) -> Plan {
    if remote.is_empty() {
        return Plan::default();
    }
    let local_set: HashSet<&str> = local.iter().map(String::as_str).collect();
    let remote_set: HashSet<&str> = remote.iter().map(String::as_str).collect();
    let base_set: Option<HashSet<&str>> = base.map(|b| b.iter().map(String::as_str).collect());
    let add = distinct(remote)
        .into_iter()
        .filter(|id| !local_set.contains(id.as_str()) && base_set.as_ref().is_none_or(|b| !b.contains(id.as_str())))
        .collect();
    let remove = base
        .map(|b| distinct(b).into_iter().filter(|id| !remote_set.contains(id.as_str()) && local_set.contains(id.as_str())).collect())
        .unwrap_or_default();
    Plan { add, remove }
}

/// I Mix ("RD…", tranne le playlist editoriali "RDCLAK") cambiano a ogni lettura: non si seguono.
pub fn is_followable(list_id: &str) -> bool {
    !list_id.starts_with("RD") || list_id.starts_with("RDCLAK")
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct Entry {
    pub ids: Vec<String>,
    /// Ultima lettura riuscita, ms da epoca.
    pub at: i64,
}

#[derive(Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct Bases {
    #[serde(default)]
    pub lists: HashMap<String, Entry>,
}

pub fn path() -> PathBuf {
    crate::diag::data_dir().join("yt_sync.json")
}

impl Bases {
    pub fn load(p: &Path) -> Bases {
        std::fs::read_to_string(p).ok().and_then(|s| serde_json::from_str(&s).ok()).unwrap_or_default()
    }

    pub fn save(&self, p: &Path) {
        let Ok(text) = serde_json::to_string(self) else { return };
        let tmp = p.with_extension("json.tmp");
        if std::fs::write(&tmp, text).is_ok() && std::fs::rename(&tmp, p).is_err() {
            let _ = std::fs::remove_file(&tmp);
        }
    }

    /// Da rileggere: mai letta, o letta più di `min` fa.
    pub fn due(&self, uid: &str, now_ms: i64, min: Duration) -> bool {
        self.lists.get(uid).is_none_or(|e| now_ms - e.at >= min.as_millis() as i64)
    }

    pub fn remember(&mut self, uid: &str, ids: Vec<String>, now_ms: i64) {
        self.lists.insert(uid.to_string(), Entry { ids, at: now_ms });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn v(x: &[&str]) -> Vec<String> {
        x.iter().map(|s| s.to_string()).collect()
    }

    #[test]
    fn remote_changes_arrive() {
        let p = plan(Some(&v(&["a", "b", "c"])), &v(&["a", "c", "d", "e"]), &v(&["a", "b", "c"]));
        assert_eq!(p.add, v(&["d", "e"]));
        assert_eq!(p.remove, v(&["b"]));
    }

    #[test]
    fn local_edits_are_kept_and_no_duplicates() {
        assert!(plan(Some(&v(&["a", "b"])), &v(&["a", "b"]), &v(&["a", "x"])).is_empty());
        let p = plan(Some(&v(&["a"])), &v(&["a", "d", "d", "e"]), &v(&["a", "d"]));
        assert_eq!(p.add, v(&["e"]));
        assert!(p.remove.is_empty());
    }

    #[test]
    fn no_base_only_adds_and_empty_remote_changes_nothing() {
        let p = plan(None, &v(&["a", "n"]), &v(&["a", "mine"]));
        assert_eq!(p.add, v(&["n"]));
        assert!(p.remove.is_empty());
        assert!(plan(Some(&v(&["a", "b"])), &[], &v(&["a", "b"])).is_empty());
    }

    #[test]
    fn mixes_are_not_followed() {
        assert!(!is_followable("RDdQw4w9WgXcQ"));
        assert!(is_followable("RDCLAK5uy_abc"));
        assert!(is_followable("PLabc"));
    }

    #[test]
    fn bases_round_trip_and_due() {
        let dir = std::env::temp_dir().join(format!("hybris-ytsync-{}", std::process::id()));
        let _ = std::fs::create_dir_all(&dir);
        let p = dir.join("yt_sync.json");
        let mut b = Bases::default();
        assert!(b.due("u", 1_000_000, ON_OPEN_MIN));
        b.remember("u", v(&["a"]), 1_000_000);
        assert!(!b.due("u", 1_000_000 + 60_000, ON_OPEN_MIN));
        assert!(b.due("u", 1_000_000 + 120_000, ON_OPEN_MIN));
        b.save(&p);
        assert_eq!(Bases::load(&p), b);
        std::fs::write(&p, "rotto").unwrap();
        assert_eq!(Bases::load(&p), Bases::default(), "un file illeggibile vale come vuoto");
        let _ = std::fs::remove_dir_all(&dir);
    }
}
