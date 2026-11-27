//! Audio su disco, come su Android (AudioCacheProvider e OfflineDownloadManager):
//! - cache dei brani ascoltati: un file per brano e qualità, con un limite in MB (100–2000, a
//!   passi di 100); quando è piena si eliminano i brani usati meno di recente;
//! - brani offline scaricati: non contano nella cache e non si eliminano mai da soli.
//! I file stanno in %LOCALAPPDATA%\Hybris (dati locali del PC, non sincronizzati col profilo).

use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, SystemTime};

use crate::diag;
use crate::extractor::{AudioQuality, Extractor};

pub const DEFAULT_MB: u64 = 500;
pub const MIN_MB: u64 = 100;
pub const MAX_MB: u64 = 2000;
pub const STEP_MB: u64 = 100;

static LIMIT_MB: AtomicU64 = AtomicU64::new(DEFAULT_MB);

/// Limite valido più vicino, a passi di 100 MB (clampCache su Android).
pub fn clamp_mb(mb: i64) -> u64 {
    let c = mb.clamp(MIN_MB as i64, MAX_MB as i64) as u64;
    (c + STEP_MB / 2) / STEP_MB * STEP_MB
}

fn base() -> PathBuf {
    std::env::var_os("LOCALAPPDATA").map(|p| PathBuf::from(p).join("Hybris")).unwrap_or_else(diag::data_dir)
}

pub fn cache_dir() -> PathBuf {
    base().join("audio_cache")
}

pub fn offline_dir() -> PathBuf {
    base().join("offline_audio")
}

fn qtag(q: AudioQuality) -> &'static str {
    match q {
        AudioQuality::High => "high",
        AudioQuality::DataSaver => "saver",
    }
}

fn ext(opus: bool) -> &'static str {
    if opus { "webm" } else { "m4a" }
}

/// Un brano su disco: dove sta, se è Opus (webm) o AAC (m4a), se è un download offline.
#[derive(Clone, Debug, PartialEq)]
pub struct Local {
    pub path: PathBuf,
    pub opus: bool,
    pub offline: bool,
}

fn non_empty(p: &Path) -> bool {
    std::fs::metadata(p).is_ok_and(|m| m.is_file() && m.len() > 0)
}

fn offline_in(dir: &Path, id: &str) -> Option<Local> {
    [true, false].into_iter().map(|opus| (dir.join(format!("{id}.{}", ext(opus))), opus)).find(|(p, _)| non_empty(p)).map(|(path, opus)| Local { path, opus, offline: true })
}

fn cached_in(dir: &Path, id: &str, q: AudioQuality) -> Option<Local> {
    [true, false]
        .into_iter()
        .map(|opus| (dir.join(format!("{id}.{}.{}", qtag(q), ext(opus))), opus))
        .find(|(p, _)| non_empty(p))
        .map(|(path, opus)| Local { path, opus, offline: false })
}

/// Il brano su disco, se c'è: prima il download offline (qualunque qualità), poi la cache della
/// qualità scelta. Un brano preso dalla cache diventa il più recente (LRU).
pub fn find(id: &str, q: AudioQuality) -> Option<Local> {
    if let Some(l) = offline_in(&offline_dir(), id) {
        return Some(l);
    }
    let l = cached_in(&cache_dir(), id, q)?;
    touch(&l.path);
    Some(l)
}

pub fn is_offline(id: &str) -> bool {
    offline_in(&offline_dir(), id).is_some()
}

fn touch(p: &Path) {
    if let Ok(f) = std::fs::File::options().write(true).open(p) {
        let _ = f.set_modified(SystemTime::now());
    }
}

/// File (non temporanei) di una cartella: percorso, byte, ultima modifica.
fn files(dir: &Path) -> Vec<(PathBuf, u64, SystemTime)> {
    let Ok(rd) = std::fs::read_dir(dir) else { return Vec::new() };
    rd.filter_map(Result::ok)
        .filter(|e| !e.file_name().to_string_lossy().ends_with(".tmp"))
        .filter_map(|e| {
            let m = e.metadata().ok()?;
            m.is_file().then(|| (e.path(), m.len(), m.modified().unwrap_or(SystemTime::UNIX_EPOCH)))
        })
        .collect()
}

pub fn cache_bytes() -> u64 {
    files(&cache_dir()).iter().map(|f| f.1).sum()
}

pub fn offline_bytes() -> u64 {
    files(&offline_dir()).iter().map(|f| f.1).sum()
}

pub fn limit_mb() -> u64 {
    LIMIT_MB.load(Ordering::Relaxed)
}

/// Nuovo limite: lo spazio in eccesso si libera subito.
pub fn set_limit_mb(mb: u64) {
    LIMIT_MB.store(clamp_mb(mb as i64), Ordering::Relaxed);
    evict_in(&cache_dir(), limit_mb() * 1024 * 1024);
}

/// Toglie i file usati meno di recente finché la cartella sta nel limite.
fn evict_in(dir: &Path, limit: u64) -> usize {
    let mut all = files(dir);
    let mut used: u64 = all.iter().map(|f| f.1).sum();
    if used <= limit {
        return 0;
    }
    all.sort_by_key(|f| f.2);
    let mut removed = 0;
    for (p, len, _) in all {
        if used <= limit {
            break;
        }
        if std::fs::remove_file(&p).is_ok() {
            used -= len;
            removed += 1;
        }
    }
    removed
}

fn write_atomic(dir: &Path, name: &str, data: &[u8]) -> std::io::Result<PathBuf> {
    std::fs::create_dir_all(dir)?;
    let target = dir.join(name);
    let tmp = dir.join(format!("{name}.tmp"));
    std::fs::write(&tmp, data)?;
    std::fs::rename(&tmp, &target)?;
    Ok(target)
}

/// Brano ascoltato fino in fondo al download: resta in cache per i prossimi ascolti.
pub fn put_cache(id: &str, q: AudioQuality, opus: bool, data: &[u8]) {
    if data.is_empty() || is_offline(id) {
        return;
    }
    let limit = limit_mb() * 1024 * 1024;
    if data.len() as u64 > limit {
        return;
    }
    let dir = cache_dir();
    match write_atomic(&dir, &format!("{id}.{}.{}", qtag(q), ext(opus)), data) {
        Ok(_) => {
            evict_in(&dir, limit);
        }
        Err(e) => diag::log(format!("Cache audio: {id} non salvato ({e})")),
    }
}

pub fn clear_cache() {
    for (p, _, _) in files(&cache_dir()) {
        let _ = std::fs::remove_file(p);
    }
}

/// ID dei brani offline, dal più recente.
pub fn offline_ids() -> Vec<String> {
    let mut all = files(&offline_dir());
    all.sort_by(|a, b| b.2.cmp(&a.2));
    all.into_iter().filter_map(|(p, _, _)| p.file_stem().map(|s| s.to_string_lossy().to_string())).collect()
}

pub fn delete_offline(id: &str) -> bool {
    let mut any = false;
    for opus in [true, false] {
        any |= std::fs::remove_file(offline_dir().join(format!("{id}.{}", ext(opus)))).is_ok();
    }
    any
}

const CHUNK: u64 = 1024 * 1024;

static DOWNLOADING: std::sync::Mutex<Vec<String>> = std::sync::Mutex::new(Vec::new());

pub fn is_downloading(id: &str) -> bool {
    DOWNLOADING.lock().unwrap().iter().any(|x| x == id)
}

pub fn set_downloading(id: &str, on: bool) {
    let mut v = DOWNLOADING.lock().unwrap();
    v.retain(|x| x != id);
    if on {
        v.push(id.to_string());
    }
}

/// Scarica il solo audio del brano (a blocchi da 1 MB con Range, come il player) nei brani
/// offline. Se è già in cache nella stessa qualità si copia il file, senza rete.
pub fn download_offline(ex: &Extractor, http: &ureq::Agent, id: &str, q: AudioQuality) -> Result<u64, String> {
    if is_offline(id) {
        return Ok(0);
    }
    let dir = offline_dir();
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    if let Some(c) = cached_in(&cache_dir(), id, q) {
        let target = dir.join(format!("{id}.{}", ext(c.opus)));
        let n = std::fs::copy(&c.path, &target).map_err(|e| e.to_string())?;
        let _ = std::fs::remove_file(&c.path);
        diag::log(format!("Offline: {id} dalla cache ({n} byte)"));
        return Ok(n);
    }
    // Il brano dell'album al posto del videoclip vale anche per i download.
    let r = ex.resolve(id, q).map_err(|e| e.to_string())?;
    let opus = r.format.is_opus();
    let tmp = dir.join(format!("{id}.tmp"));
    let res = fetch_to(http, &r.format.url, &tmp);
    let n = match res {
        Ok(n) if n > 0 => n,
        Ok(_) => {
            let _ = std::fs::remove_file(&tmp);
            return Err("il file scaricato è vuoto".into());
        }
        Err(e) => {
            let _ = std::fs::remove_file(&tmp);
            return Err(e);
        }
    };
    std::fs::rename(&tmp, dir.join(format!("{id}.{}", ext(opus)))).map_err(|e| e.to_string())?;
    diag::log(format!("Offline: {id} scaricato ({n} byte, {})", if opus { "Opus" } else { "AAC" }));
    Ok(n)
}

fn fetch_to(http: &ureq::Agent, url: &str, path: &Path) -> Result<u64, String> {
    let mut out = std::fs::File::create(path).map_err(|e| e.to_string())?;
    let mut pos = 0u64;
    let mut total: Option<u64> = None;
    let mut retries = 0;
    let mut buf = vec![0u8; 64 * 1024];
    while total.is_none_or(|t| pos < t) {
        let end = pos + CHUNK - 1;
        let mut resp = match http.get(url).header("Range", &format!("bytes={pos}-{end}")).call() {
            Ok(r) => r,
            Err(e) => {
                retries += 1;
                if retries > 5 {
                    return Err(format!("rete: {e}"));
                }
                std::thread::sleep(Duration::from_secs(1 << retries.min(3)));
                continue;
            }
        };
        let code = resp.status().as_u16();
        if code == 416 {
            break;
        }
        if code != 206 && code != 200 {
            return Err(format!("HTTP {code}"));
        }
        if code == 206 {
            total = resp.headers().get("content-range").and_then(|v| v.to_str().ok()).and_then(|s| s.rsplit('/').next()?.trim().parse().ok()).or(total);
        } else {
            // Il server ha ignorato il Range e manda il file intero.
            pos = 0;
            out.set_len(0).map_err(|e| e.to_string())?;
            use std::io::Seek;
            out.seek(std::io::SeekFrom::Start(0)).map_err(|e| e.to_string())?;
        }
        let mut reader = resp.body_mut().as_reader();
        let mut got = 0u64;
        loop {
            match reader.read(&mut buf) {
                Ok(0) => break,
                Ok(n) => {
                    out.write_all(&buf[..n]).map_err(|e| e.to_string())?;
                    got += n as u64;
                }
                Err(e) => {
                    retries += 1;
                    if retries > 5 {
                        return Err(format!("download interrotto: {e}"));
                    }
                    break;
                }
            }
        }
        pos += got;
        if code == 200 {
            total = Some(pos);
        }
        if got == 0 && total.is_none() {
            total = Some(pos);
        }
    }
    out.flush().map_err(|e| e.to_string())?;
    Ok(pos)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn limits_round_like_android() {
        assert_eq!(clamp_mb(0), 100);
        assert_eq!(clamp_mb(149), 100);
        assert_eq!(clamp_mb(150), 200);
        assert_eq!(clamp_mb(9999), 2000);
    }

    #[test]
    fn eviction_drops_least_recently_used() {
        let dir = std::env::temp_dir().join(format!("hybris-store-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        let old = SystemTime::now() - Duration::from_secs(100);
        for (name, age) in [("a.high.webm", 3u64), ("b.high.webm", 2), ("c.high.webm", 1)] {
            let p = dir.join(name);
            std::fs::write(&p, vec![0u8; 400]).unwrap();
            std::fs::File::options().write(true).open(&p).unwrap().set_modified(old + Duration::from_secs(10 - age)).unwrap();
        }
        std::fs::write(dir.join("x.tmp"), vec![0u8; 900]).unwrap();
        // "a" usato adesso: diventa il più recente, quindi esce "b".
        touch(&dir.join("a.high.webm"));
        assert_eq!(evict_in(&dir, 800), 1);
        assert!(!dir.join("b.high.webm").exists());
        assert!(dir.join("a.high.webm").exists() && dir.join("c.high.webm").exists());
        assert!(dir.join("x.tmp").exists());
        assert_eq!(cached_in(&dir, "a", AudioQuality::High).map(|l| l.opus), Some(true));
        assert!(cached_in(&dir, "a", AudioQuality::DataSaver).is_none());
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn offline_files_are_found_by_id() {
        let dir = std::env::temp_dir().join(format!("hybris-offline-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("abc.m4a"), b"x").unwrap();
        std::fs::write(dir.join("empty.webm"), b"").unwrap();
        assert_eq!(offline_in(&dir, "abc").map(|l| (l.opus, l.offline)), Some((false, true)));
        assert!(offline_in(&dir, "empty").is_none());
        let _ = std::fs::remove_dir_all(dir);
    }
}
