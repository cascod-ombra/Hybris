//! Volume percepito dei brani (loudnessDb di YouTube), ricordato per ID in
//! %LOCALAPPDATA%\Hybris\loudness.json: così la normalizzazione vale anche per i brani in cache
//! e offline, che non chiedono niente a YouTube.

use std::collections::HashMap;
use std::path::PathBuf;
use std::sync::{Mutex, OnceLock};

/// Oltre questi brani si tengono quelli visti per ultimi (il file resta piccolo, ~40 byte l'uno).
const MAX_ENTRIES: usize = 20_000;

struct Store {
    map: HashMap<String, (f32, u64)>,
    seq: u64,
}

fn file() -> PathBuf {
    crate::store::cache_dir().with_file_name("loudness.json")
}

fn store() -> &'static Mutex<Store> {
    static S: OnceLock<Mutex<Store>> = OnceLock::new();
    S.get_or_init(|| {
        let map: HashMap<String, f32> = if cfg!(test) {
            HashMap::new()
        } else {
            std::fs::read_to_string(file()).ok().and_then(|t| serde_json::from_str(&t).ok()).unwrap_or_default()
        };
        let map = map.into_iter().filter(|(_, v)| v.is_finite()).map(|(k, v)| (k, (v, 0))).collect();
        Mutex::new(Store { map, seq: 1 })
    })
}

pub fn get(id: &str) -> Option<f32> {
    store().lock().unwrap().map.get(id).map(|v| v.0)
}

/// Ricorda il volume di un brano; scrive il file solo se il valore è nuovo o cambiato.
pub fn remember(id: &str, loudness_db: Option<f32>) {
    let Some(v) = loudness_db.filter(|v| v.is_finite()) else { return };
    let mut s = store().lock().unwrap();
    s.seq += 1;
    let seq = s.seq;
    let changed = s.map.get(id).is_none_or(|old| (old.0 - v).abs() > 0.005);
    s.map.insert(id.to_string(), (v, seq));
    if !changed {
        return;
    }
    if s.map.len() > MAX_ENTRIES {
        let mut by_age: Vec<(u64, String)> = s.map.iter().map(|(k, v)| (v.1, k.clone())).collect();
        by_age.sort();
        for (_, k) in by_age.into_iter().take(s.map.len() - MAX_ENTRIES) {
            s.map.remove(&k);
        }
    }
    if cfg!(test) {
        return;
    }
    let plain: HashMap<&str, f32> = s.map.iter().map(|(k, v)| (k.as_str(), v.0)).collect();
    let p = file();
    let tmp = p.with_extension("json.tmp");
    let ok = std::fs::create_dir_all(p.parent().unwrap_or(&p)).is_ok()
        && std::fs::write(&tmp, serde_json::to_string(&plain).unwrap_or_default()).is_ok()
        && std::fs::rename(&tmp, &p).is_ok();
    if !ok {
        crate::diag::log("Volume dei brani non salvato su disco");
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn remembers_and_ignores_missing_values() {
        remember("loudTest001", Some(6.5));
        assert_eq!(get("loudTest001"), Some(6.5));
        remember("loudTest001", None);
        assert_eq!(get("loudTest001"), Some(6.5), "un valore mancante non cancella quello noto");
        remember("loudTest002", Some(f32::NAN));
        assert_eq!(get("loudTest002"), None);
        remember("loudTest001", Some(-1.25));
        assert_eq!(get("loudTest001"), Some(-1.25));
    }
}
