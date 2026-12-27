//! Audio su disco, come su Android (AudioCacheProvider e OfflineDownloadManager):
//! - cache dei brani ascoltati: un file per brano e qualità, con un limite in MB (0–2048, uno di
//!   [`STOPS_MB`]); quando è piena si eliminano i brani usati meno di recente. A 0 MB non si
//!   scrive niente: l'audio resta solo in RAM;
//! - brani offline scaricati: non contano nella cache e non si eliminano mai da soli.
//! I file stanno in %LOCALAPPDATA%\Hybris (dati locali del PC, non sincronizzati col profilo).
//! Il nome dice da dove viene l'audio: "{id}" è l'audio del video stesso, "{id}~{brano}" quello
//! del brano di YouTube Music che sostituisce il videoclip (vedi songswap.rs). Un file "{id}"
//! salvato prima che lo scambio fosse deciso si scarta appena si scopre che è un videoclip.

use std::collections::HashSet;
use std::sync::{Arc, Mutex};
use std::io::{Read, Write};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicU64, Ordering};
use std::time::{Duration, SystemTime};

use crate::diag;
use crate::extractor::{AudioQuality, Extractor};
use crate::i18n::tr;

pub const DEFAULT_MB: u64 = 100;
pub const MIN_MB: u64 = 0;
pub const MAX_MB: u64 = 2048;
/// Valori ammessi, gli stessi del cursore di Android (CACHE_STOPS_MB): fitti in basso, larghi in alto.
pub const STOPS_MB: &[u64] = &[0, 50, 100, 150, 200, 250, 300, 400, 500, 600, 700, 800, 900, 1000, 1200, 1400, 1600, 1800, 2048];

static LIMIT_MB: AtomicU64 = AtomicU64::new(DEFAULT_MB);

/// Limite valido più vicino (a parità il più piccolo), come clampCache su Android.
pub fn clamp_mb(mb: i64) -> u64 {
    let c = mb.clamp(MIN_MB as i64, MAX_MB as i64) as u64;
    *STOPS_MB.iter().min_by_key(|s| s.abs_diff(c)).unwrap()
}

/// Valore successivo (o precedente) della scala, per i pulsanti + e −.
pub fn step_mb(cur: u64, up: bool) -> u64 {
    let i = STOPS_MB.iter().position(|s| *s == clamp_mb(cur as i64)).unwrap_or(0);
    let j = if up { (i + 1).min(STOPS_MB.len() - 1) } else { i.saturating_sub(1) };
    STOPS_MB[j]
}

pub(crate) fn base() -> PathBuf {
    std::env::var_os("LOCALAPPDATA").map(|p| PathBuf::from(p).join("Hybris")).unwrap_or_else(diag::data_dir)
}

pub fn cache_dir() -> PathBuf {
    base().join("audio_cache")
}

/// Cache su disco delle copertine (covercache.rs).
pub fn cover_cache_dir() -> PathBuf {
    base().join("cover_cache")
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

/// Un brano su disco: dove sta, se è Opus (webm) o AAC (m4a), se è un download offline e l'ID
/// da cui viene l'audio (lo stesso del brano, o il brano che sostituisce il videoclip).
#[derive(Clone, Debug, PartialEq)]
pub struct Local {
    pub path: PathBuf,
    pub opus: bool,
    pub offline: bool,
    pub src: String,
}

impl Local {
    /// Audio del video stesso: va bene solo se il video non va sostituito da un brano.
    pub fn is_original(&self, id: &str) -> bool {
        self.src == id
    }
}

fn non_empty(p: &Path) -> bool {
    std::fs::metadata(p).is_ok_and(|m| m.is_file() && m.len() > 0)
}

fn stem(id: &str, src: &str) -> String {
    if src.is_empty() || src == id { id.to_string() } else { format!("{id}~{src}") }
}

/// File di `dir` del brano `id` che finiscono con `suffix` (".webm", ".high.m4a"...), con l'ID
/// da cui viene l'audio; prima quelli del brano sostitutivo.
fn variants(dir: &Path, id: &str, suffix: &str) -> Vec<(PathBuf, String)> {
    let Ok(rd) = std::fs::read_dir(dir) else { return Vec::new() };
    let swapped = format!("{id}~");
    let mut v: Vec<(PathBuf, String)> = rd
        .filter_map(Result::ok)
        .filter_map(|e| {
            let name = e.file_name().to_string_lossy().to_string();
            let rest = name.strip_suffix(suffix)?;
            let src = if rest == id { id.to_string() } else { rest.strip_prefix(&swapped)?.to_string() };
            (!src.is_empty() && !src.contains('.')).then(|| (e.path(), src))
        })
        .collect();
    v.sort_by_key(|(_, src)| src == id);
    v
}

fn local_in(dir: &Path, id: &str, suffix: impl Fn(bool) -> String, offline: bool) -> Option<Local> {
    [true, false].into_iter().find_map(|opus| {
        variants(dir, id, &suffix(opus)).into_iter().find(|(p, _)| non_empty(p)).map(|(path, src)| Local { path, opus, offline, src })
    })
}

fn offline_in(dir: &Path, id: &str) -> Option<Local> {
    local_in(dir, id, |opus| format!(".{}", ext(opus)), true)
}

fn cached_in(dir: &Path, id: &str, q: AudioQuality) -> Option<Local> {
    local_in(dir, id, |opus| format!(".{}.{}", qtag(q), ext(opus)), false)
}

/// Toglie i file del brano con l'audio del video stesso (cache e offline), salvati prima che si
/// sapesse che è un videoclip. true se c'era un download offline.
pub fn drop_original(id: &str) -> bool {
    let mut offline = false;
    for opus in [true, false] {
        for q in [AudioQuality::High, AudioQuality::DataSaver] {
            let _ = std::fs::remove_file(cache_dir().join(format!("{id}.{}.{}", qtag(q), ext(opus))));
        }
        offline |= std::fs::remove_file(offline_dir().join(format!("{id}.{}", ext(opus)))).is_ok();
    }
    if offline {
        invalidate_offline();
    }
    offline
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

/// File del download offline di `id` (per esportarlo).
pub fn offline_file(id: &str) -> Option<PathBuf> {
    offline_in(&offline_dir(), id).map(|l| l.path)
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
    files_checked(dir).0
}

/// Come `files`, e dice se la lettura è completa (cartella o file che manca non è un errore).
fn files_checked(dir: &Path) -> (Vec<(PathBuf, u64, SystemTime)>, bool) {
    let missing = |e: &std::io::Error| e.kind() == std::io::ErrorKind::NotFound;
    let rd = match std::fs::read_dir(dir) {
        Ok(rd) => rd,
        Err(e) => return (Vec::new(), missing(&e)),
    };
    let (mut all, mut complete) = (Vec::new(), true);
    for e in rd {
        match e.and_then(|e| Ok((e.metadata()?, e))) {
            Ok((m, e)) if m.is_file() && !e.file_name().to_string_lossy().ends_with(".tmp") => {
                all.push((e.path(), m.len(), m.modified().unwrap_or(SystemTime::UNIX_EPOCH)));
            }
            Ok(_) => {}
            Err(e) => complete &= missing(&e),
        }
    }
    (all, complete)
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
    if limit_mb() == 0 {
        // Solo RAM: via subito tutto, anche i file temporanei rimasti.
        clear_cache();
    } else {
        evict_in(&cache_dir(), limit_mb() * 1024 * 1024);
    }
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
/// `src` è l'ID da cui viene davvero l'audio (il brano, se ha sostituito il videoclip).
/// Restituisce il file scritto (None se il brano resta solo in memoria).
pub fn put_cache(id: &str, src: &str, q: AudioQuality, opus: bool, data: &[u8]) -> Option<PathBuf> {
    if data.is_empty() || is_offline(id) {
        return None;
    }
    let limit = limit_mb() * 1024 * 1024;
    if data.len() as u64 > limit {
        return None;
    }
    let dir = cache_dir();
    for o in [true, false] {
        for (old, _) in variants(&dir, id, &format!(".{}.{}", qtag(q), ext(o))) {
            let _ = std::fs::remove_file(old);
        }
    }
    match write_atomic(&dir, &format!("{}.{}.{}", stem(id, src), qtag(q), ext(opus)), data) {
        Ok(path) => {
            evict_in(&dir, limit);
            Some(path)
        }
        Err(e) => {
            diag::log(format!("Cache audio: {id} non salvato ({e})"));
            None
        }
    }
}

pub fn clear_cache() {
    for (p, _, _) in files(&cache_dir()) {
        let _ = std::fs::remove_file(p);
    }
}

/// Un solo indice per elenco (più recenti prima), righe e download in blocco.
#[derive(Default)]
pub struct OfflineIndex {
    pub ids: Vec<String>,
    pub set: HashSet<String>,
}

static OFFLINE: Mutex<Option<Arc<OfflineIndex>>> = Mutex::new(None);

pub fn offline_index() -> Arc<OfflineIndex> {
    let mut cache = OFFLINE.lock().unwrap();
    if let Some(index) = &*cache {
        return index.clone();
    }
    let (index, complete) = scan_offline(&offline_dir());
    let index = Arc::new(index);
    // Lettura fallita o a metà: questo elenco vale solo per questa volta.
    if complete {
        *cache = Some(index.clone());
    }
    index
}

fn invalidate_offline() {
    *OFFLINE.lock().unwrap() = None;
}

/// Indice riletto dal disco: un file può essere stato tolto fuori da Hybris.
pub fn rescan_offline() -> Arc<OfflineIndex> {
    invalidate_offline();
    offline_index()
}

fn scan_offline(dir: &Path) -> (OfflineIndex, bool) {
    let (mut all, complete) = files_checked(dir);
    all.sort_by(|a, b| b.2.cmp(&a.2));
    let mut index = OfflineIndex::default();
    for (p, bytes, _) in all {
        if bytes == 0 || !matches!(p.extension().and_then(|e| e.to_str()), Some("webm" | "m4a")) {
            continue;
        }
        let Some(s) = p.file_stem() else { continue };
        let id = s.to_string_lossy().split('~').next().unwrap_or("").to_string();
        if !id.is_empty() && index.set.insert(id.clone()) {
            index.ids.push(id);
        }
    }
    (index, complete)
}

pub fn delete_offline(id: &str) -> bool {
    let mut any = false;
    for opus in [true, false] {
        for (p, _) in variants(&offline_dir(), id, &format!(".{}", ext(opus))) {
            any |= std::fs::remove_file(p).is_ok();
        }
    }
    // Anche se il file non c'era già più: l'indice poteva ancora averlo.
    invalidate_offline();
    any
}

const CHUNK: u64 = 1024 * 1024;

static DOWNLOADING: std::sync::LazyLock<Mutex<HashSet<String>>> = std::sync::LazyLock::new(Default::default);

pub fn is_downloading(id: &str) -> bool {
    DOWNLOADING.lock().unwrap().contains(id)
}

pub fn set_downloading(id: &str, on: bool) {
    let mut v = DOWNLOADING.lock().unwrap();
    if on {
        v.insert(id.to_string());
    } else {
        v.remove(id);
    }
}

/// Scarica il solo audio del brano (a blocchi da 1 MB con Range, come il player) nei brani
/// offline. Se è già in cache nella stessa qualità si copia il file, senza rete.
pub fn download_offline(ex: &Extractor, http: &ureq::Agent, id: &str, q: AudioQuality) -> Result<u64, String> {
    if is_offline(id) {
        invalidate_offline();
        return Ok(0);
    }
    let dir = offline_dir();
    std::fs::create_dir_all(&dir).map_err(|e| e.to_string())?;
    if let Some(c) = cached_in(&cache_dir(), id, q).filter(|c| !c.is_original(id) || ex.swap_known(id) == Some(None)) {
        let target = dir.join(format!("{}.{}", stem(id, &c.src), ext(c.opus)));
        let n = std::fs::copy(&c.path, &target).map_err(|e| e.to_string())?;
        let _ = std::fs::remove_file(&c.path);
        invalidate_offline();
        diag::log(format!("Offline: {id} dalla cache ({n} byte)"));
        return Ok(n);
    }
    // Il brano dell'album al posto del videoclip vale anche per i download.
    let tmp = dir.join(format!("{id}.tmp"));
    // Se il server audio rifiuta l'URL (403) si rinnova la sessione o si cambia client, come per
    // l'ascolto, e si ricomincia da capo: l'altro client può dare un altro formato.
    let mut attempt = 0;
    let (r, res) = loop {
        let r = ex.resolve(id, q).map_err(|e| e.to_string())?;
        let res = fetch_to(http, &r.format.url, &tmp);
        attempt += 1;
        if res.as_ref().is_err_and(|e| e == REJECTED) && attempt < crate::extractor::MAX_REJECTIONS {
            ex.on_stream_rejected(id, &r.format.url, r.resolved_at);
            continue;
        }
        break (r, res);
    };
    let src = ex.audio_source(id);
    let opus = r.format.is_opus();
    let n = match res {
        Ok(n) if n > 0 => n,
        Ok(_) => {
            let _ = std::fs::remove_file(&tmp);
            return Err(tr("il file scaricato è vuoto").into());
        }
        Err(e) => {
            let _ = std::fs::remove_file(&tmp);
            return Err(e);
        }
    };
    std::fs::rename(&tmp, dir.join(format!("{}.{}", stem(id, &src), ext(opus)))).map_err(|e| e.to_string())?;
    invalidate_offline();
    diag::log(format!("Offline: {id} scaricato ({n} byte, {})", if opus { "Opus" } else { "AAC" }));
    Ok(n)
}

/// Errore di [`fetch_to`] quando il server audio rifiuta l'URL.
const REJECTED: &str = "HTTP 403";

fn fetch_to(http: &ureq::Agent, url: &str, path: &Path) -> Result<u64, String> {
    let mut out = std::fs::File::create(path).map_err(|e| e.to_string())?;
    let mut pos = 0u64;
    let mut total: Option<u64> = None;
    let mut retries = 0;
    let mut buf = vec![0u8; 64 * 1024];
    while total.is_none_or(|t| pos < t) {
        let end = pos + CHUNK - 1;
        let mut resp = match http.get(url).header("Range", &format!("bytes={pos}-{end}", pos = pos, end = end)).call() {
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
                        return Err(tf!("download interrotto: {e}"; e = e));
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
        assert_eq!(clamp_mb(0), 0);
        assert_eq!(clamp_mb(-5), 0);
        assert_eq!(clamp_mb(24), 0);
        assert_eq!(clamp_mb(25), 0, "a parità il più piccolo");
        assert_eq!(clamp_mb(26), 50);
        assert_eq!(clamp_mb(149), 150);
        assert_eq!(clamp_mb(2000), 2048, "il vecchio massimo diventa 2 GB");
        assert_eq!(clamp_mb(1100), 1000);
        assert_eq!(clamp_mb(9999), 2048);
        assert_eq!(clamp_mb(DEFAULT_MB as i64), 100);
        assert_eq!(step_mb(0, false), 0);
        assert_eq!(step_mb(0, true), 50);
        assert_eq!(step_mb(100, false), 50);
        assert_eq!(step_mb(1800, true), 2048);
        assert_eq!(step_mb(2048, true), 2048);
        assert_eq!(step_mb(1100, true), 1200, "un valore vecchio fuori scala parte dal più vicino");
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
    fn offline_index_reused_until_invalidated() {
        let first = offline_index();
        assert!(Arc::ptr_eq(&first, &offline_index()));
        invalidate_offline();
        assert!(!Arc::ptr_eq(&first, &offline_index()));
    }

    #[test]
    fn offline_files_are_found_by_id() {
        let dir = std::env::temp_dir().join(format!("hybris-offline-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("abc.m4a"), b"x").unwrap();
        std::fs::write(dir.join("empty.webm"), b"").unwrap();
        assert_eq!(offline_in(&dir, "abc").map(|l| (l.opus, l.offline)), Some((false, true)));
        assert!(offline_in(&dir, "empty").is_none());
        std::fs::write(dir.join("abc~other.webm"), b"1").unwrap();
        std::fs::write(dir.join("partial.tmp"), b"1").unwrap();
        let (index, complete) = scan_offline(&dir);
        assert_eq!(index.ids, ["abc"]);
        assert!(index.set.contains("abc") && complete);
        assert!(scan_offline(&dir.join("mai creata")).1, "cartella che manca: nessun download");
        assert!(!scan_offline(&dir.join("abc.m4a")).1, "non leggibile come cartella");
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn names_say_where_the_audio_comes_from() {
        let dir = std::env::temp_dir().join(format!("hybris-src-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        std::fs::create_dir_all(&dir).unwrap();
        assert_eq!(stem("vid", "vid"), "vid");
        assert_eq!(stem("vid", "song"), "vid~song");
        std::fs::write(dir.join("vid.high.webm"), b"x").unwrap();
        let l = cached_in(&dir, "vid", AudioQuality::High).unwrap();
        assert!(l.is_original("vid"));
        // Con anche il file del brano sostitutivo vince quello.
        std::fs::write(dir.join("vid~song.high.m4a"), b"y").unwrap();
        std::fs::write(dir.join("vid~song.high.webm"), b"y").unwrap();
        let l = cached_in(&dir, "vid", AudioQuality::High).unwrap();
        assert_eq!((l.src.as_str(), l.opus), ("song", true));
        // Un altro brano con l'ID che comincia allo stesso modo non si confonde.
        std::fs::write(dir.join("vidX.high.webm"), b"z").unwrap();
        assert_eq!(variants(&dir, "vid", ".high.webm").len(), 2);
        assert!(cached_in(&dir, "vi", AudioQuality::High).is_none());
        let _ = std::fs::remove_dir_all(dir);
    }
}
