//! I tuoi file audio sul PC: cartelle seguite e file singoli, come PersonalFiles.kt su Android.
//!
//! Ogni file diventa un brano con id `local-<impronta>` (prime 16 cifre esadecimali dello SHA-1
//! di "<nome in minuscolo>|<byte>"): lo stesso file sul telefono ha lo stesso id, così playlist e
//! preferiti sincronizzati lo ritrovano. Un brano personale che su questo PC non c'è resta in
//! elenco ma grigio ("solo sull'altro dispositivo") e diventa suonabile appena si aggiunge lo
//! stesso file.
//!
//! L'indice sta in %LOCALAPPDATA%\Hybris\personal_files.json (i percorsi valgono solo su questo
//! PC), le copertine incorporate in personal_art\<id>.jpg. I brani vanno anche nella libreria,
//! così preferiti, playlist, statistiche e cronologia funzionano come per gli altri.

use std::collections::{HashMap, VecDeque};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU64, Ordering};
use std::sync::{Mutex, OnceLock, RwLock};

use serde::{Deserialize, Serialize};
use sha1::{Digest, Sha1};

use crate::diag;
use crate::i18n::tr;

pub const PREFIX: &str = "local-";
/// Copertina incorporata di un file personale, come "indirizzo" per il caricatore delle
/// copertine (covers.rs): niente percorsi negli indirizzi, solo l'id.
pub const ART_SCHEME: &str = "hybris-art:";
const MAX_FILES: usize = 20_000;
const MAX_DIRS: usize = 5_000;
/// Copertine incorporate oltre questa misura si ignorano (file sbagliati o immagini enormi).
const MAX_ART_BYTES: usize = 16 * 1024 * 1024;
/// Formati che il PC sa leggere (symphonia): niente WMA né ALAC, che resterebbero muti.
const AUDIO_EXT: &[&str] = &["mp3", "flac", "m4a", "aac", "ogg", "oga", "opus", "wav", "aiff", "aif", "webm", "mka"];

#[derive(Clone, Debug, Serialize, Deserialize, PartialEq, Eq)]
pub struct Source {
    pub path: String,
    pub folder: bool,
    pub name: String,
}

#[derive(Clone, Debug, Serialize, Deserialize, Default, PartialEq)]
pub struct Entry {
    pub id: String,
    pub path: String,
    pub name: String,
    pub size: u64,
    /// Ultima modifica (secondi): con percorso e dimensione dice se i tag vanno riletti.
    #[serde(default)]
    pub modified: u64,
    pub title: String,
    pub artist: String,
    pub duration_sec: u64,
    /// true se c'è la copertina incorporata in personal_art.
    #[serde(default)]
    pub art: bool,
    /// Da quale cartella o file scelto viene.
    #[serde(default)]
    pub source: String,
}

#[derive(Clone, Debug, Serialize, Deserialize, Default)]
pub struct Index {
    #[serde(default)]
    pub sources: Vec<Source>,
    #[serde(default)]
    pub entries: Vec<Entry>,
}

fn base() -> PathBuf {
    crate::store::base()
}

fn index_path() -> PathBuf {
    base().join("personal_files.json")
}

pub fn art_dir() -> PathBuf {
    base().join("personal_art")
}

static INDEX: OnceLock<RwLock<Index>> = OnceLock::new();
/// Cresce a ogni cambio dell'indice: l'interfaccia ridisegna quando lo vede cambiare.
static GEN: AtomicU64 = AtomicU64::new(1);
static SCANNING: AtomicBool = AtomicBool::new(false);
/// Una scansione alla volta (aggiunte e rimozioni ripartono dopo quella in corso).
static SCAN_LOCK: Mutex<()> = Mutex::new(());

fn index() -> &'static RwLock<Index> {
    INDEX.get_or_init(|| RwLock::new(load(&index_path())))
}

fn load(p: &Path) -> Index {
    std::fs::read(p).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default()
}

fn save(ix: &Index) {
    let p = index_path();
    let tmp = p.with_extension("json.tmp");
    let r = serde_json::to_vec(ix).map_err(|e| e.to_string()).and_then(|b| {
        if let Some(d) = p.parent() {
            std::fs::create_dir_all(d).map_err(|e| e.to_string())?;
        }
        std::fs::write(&tmp, b).map_err(|e| e.to_string())?;
        std::fs::rename(&tmp, &p).map_err(|e| e.to_string())
    });
    if let Err(e) = r {
        diag::log(format!("File personali: indice non salvato ({e})"));
    }
}

fn set(ix: Index) {
    save(&ix);
    *index().write().unwrap() = ix;
    GEN.fetch_add(1, Ordering::SeqCst);
}

pub fn generation() -> u64 {
    GEN.load(Ordering::SeqCst)
}

pub fn scanning() -> bool {
    SCANNING.load(Ordering::SeqCst)
}

pub fn snapshot() -> Index {
    index().read().unwrap().clone()
}

/// All'avvio (primo giro del timer): se ci sono cartelle seguite, le si rilegge in sottofondo
/// per trovare file nuovi o spariti. Le volte dopo non fa niente.
pub fn start() {
    static ONCE: std::sync::Once = std::sync::Once::new();
    ONCE.call_once(|| {
        if has_sources() {
            std::thread::spawn(rescan);
        }
    });
}

pub fn has_sources() -> bool {
    !index().read().unwrap().sources.is_empty()
}

pub fn is_personal(id: &str) -> bool {
    id.strip_prefix(PREFIX).is_some_and(|h| h.len() == 16 && h.bytes().all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c)))
}

/// Id del brano da nome e dimensione del file (uguale su telefono e PC).
pub fn id_for(name: &str, size: u64) -> String {
    let d = Sha1::digest(format!("{}|{size}", name.to_lowercase()).as_bytes());
    let hex: String = d.iter().map(|b| format!("{b:02x}")).collect();
    format!("{PREFIX}{}", &hex[..16])
}

pub fn is_audio_name(name: &str) -> bool {
    Path::new(name).extension().and_then(|e| e.to_str()).is_some_and(|e| AUDIO_EXT.contains(&e.to_ascii_lowercase().as_str()))
}

/// "01 - Artista - Titolo.flac" → "01 - Artista - Titolo".
pub fn title_from_name(name: &str) -> String {
    match name.rfind('.') {
        Some(i) if i > 0 => name[..i].to_string(),
        _ => name.to_string(),
    }
}

/// Il file di questo PC per il brano, se c'è ed esiste ancora.
pub fn path_for(id: &str) -> Option<PathBuf> {
    if !is_personal(id) {
        return None;
    }
    let p = index().read().unwrap().entries.iter().find(|e| e.id == id).map(|e| PathBuf::from(&e.path))?;
    p.is_file().then_some(p)
}

/// true se il brano personale è su questo PC (per i brani di YouTube sempre true).
pub fn is_here(id: &str) -> bool {
    !is_personal(id) || index().read().unwrap().entries.iter().any(|e| e.id == id)
}

/// Indirizzo della copertina incorporata (per covers.rs), o vuoto.
pub fn art_url(e: &Entry) -> String {
    if e.art { format!("{ART_SCHEME}{}", e.id) } else { String::new() }
}

/// Byte della copertina incorporata di un brano personale ("hybris-art:<id>").
pub fn art_bytes(url: &str) -> Option<Vec<u8>> {
    let id = url.strip_prefix(ART_SCHEME)?;
    if !is_personal(id) {
        return None;
    }
    std::fs::read(art_dir().join(format!("{id}.img"))).ok()
}

pub fn to_track(e: &Entry) -> crate::queue::Track {
    crate::queue::Track {
        id: e.id.clone(),
        title: e.title.clone(),
        artists: e.artist.clone(),
        duration: if e.duration_sec > 0 { crate::queue::format_duration(e.duration_sec) } else { String::new() },
        thumbnail: art_url(e),
        ..Default::default()
    }
}

/// Aggiunge cartelle o file e rilegge tutto. Va chiamata fuori dal thread dell'interfaccia.
pub fn add(paths: &[PathBuf], folder: bool) -> usize {
    let mut ix = snapshot();
    let before = ix.sources.len();
    for p in paths {
        let path = p.to_string_lossy().to_string();
        if ix.sources.iter().any(|s| s.path.eq_ignore_ascii_case(&path)) {
            continue;
        }
        let name = p.file_name().map(|n| n.to_string_lossy().to_string()).unwrap_or_else(|| path.clone());
        ix.sources.push(Source { path, folder, name });
    }
    let added = ix.sources.len() - before;
    if added > 0 {
        let _g = SCAN_LOCK.lock().unwrap();
        let mut cur = snapshot();
        cur.sources = ix.sources;
        set(cur);
    }
    rescan();
    added
}

/// Toglie una cartella o un file: i brani restano in playlist e preferiti, grigi finché tornano.
pub fn remove(path: &str) {
    {
        let _g = SCAN_LOCK.lock().unwrap();
        let mut ix = snapshot();
        ix.sources.retain(|s| s.path != path);
        set(ix);
    }
    rescan();
}

/// Rilegge cartelle e file: i nuovi entrano, quelli spariti escono. I tag si leggono solo per i
/// file nuovi o cambiati (stesso percorso, dimensione e data = già noto).
pub fn rescan() {
    let _g = SCAN_LOCK.lock().unwrap();
    SCANNING.store(true, Ordering::SeqCst);
    GEN.fetch_add(1, Ordering::SeqCst);
    let old = snapshot();
    let known: HashMap<(String, u64, u64), Entry> = old.entries.iter().map(|e| ((e.path.clone(), e.size, e.modified), e.clone())).collect();
    let mut seen = std::collections::HashSet::new();
    let mut entries = Vec::new();
    for src in &old.sources {
        let files = if src.folder { list_tree(Path::new(&src.path)) } else { single(Path::new(&src.path)).into_iter().collect() };
        for f in files {
            if entries.len() >= MAX_FILES {
                break;
            }
            let key = (f.path.to_string_lossy().to_string(), f.size, f.modified);
            let e = match known.get(&key) {
                Some(e) => Entry { source: src.path.clone(), ..e.clone() },
                None => read(&f, &src.path),
            };
            if seen.insert(e.id.clone()) {
                entries.push(e);
            }
        }
    }
    // Copertine di file che non ci sono più.
    let keep: std::collections::HashSet<String> = entries.iter().filter(|e| e.art).map(|e| format!("{}.img", e.id)).collect();
    if let Ok(rd) = std::fs::read_dir(art_dir()) {
        for f in rd.flatten() {
            if !keep.contains(&f.file_name().to_string_lossy().to_string()) {
                let _ = std::fs::remove_file(f.path());
            }
        }
    }
    let n = entries.len();
    set(Index { sources: old.sources, entries });
    SCANNING.store(false, Ordering::SeqCst);
    GEN.fetch_add(1, Ordering::SeqCst);
    diag::log(format!("File personali: {n} brani"));
}

struct Found {
    path: PathBuf,
    name: String,
    size: u64,
    modified: u64,
}

fn found(path: PathBuf, m: &std::fs::Metadata) -> Option<Found> {
    let name = path.file_name()?.to_string_lossy().to_string();
    let modified = m.modified().ok().and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok()).map(|d| d.as_secs()).unwrap_or(0);
    Some(Found { path, name, size: m.len(), modified })
}

/// File audio della cartella e delle sottocartelle (senza seguire i collegamenti).
fn list_tree(root: &Path) -> Vec<Found> {
    let mut out = Vec::new();
    let mut pending = VecDeque::from([root.to_path_buf()]);
    let mut visited = 0;
    while let Some(dir) = pending.pop_front() {
        visited += 1;
        if visited > MAX_DIRS {
            break;
        }
        let Ok(rd) = std::fs::read_dir(&dir) else { continue };
        let mut items: Vec<_> = rd.flatten().collect();
        items.sort_by_key(|e| e.file_name());
        for e in items {
            let Ok(ft) = e.file_type() else { continue };
            if ft.is_symlink() {
                continue;
            }
            if ft.is_dir() {
                pending.push_back(e.path());
            } else if ft.is_file() && is_audio_name(&e.file_name().to_string_lossy()) && out.len() < MAX_FILES {
                if let Some(f) = e.metadata().ok().and_then(|m| found(e.path(), &m)) {
                    out.push(f);
                }
            }
        }
    }
    out
}

fn single(p: &Path) -> Option<Found> {
    let m = std::fs::metadata(p).ok().filter(|m| m.is_file())?;
    found(p.to_path_buf(), &m)
}

/// Titolo, artista, durata e copertina dai tag; senza tag il nome del file.
fn read(f: &Found, source: &str) -> Entry {
    let id = id_for(&f.name, f.size);
    let tags = read_tags(&f.path);
    let mut art = false;
    if let Some(bytes) = tags.as_ref().and_then(|t| t.art.as_ref()) {
        let dir = art_dir();
        art = std::fs::create_dir_all(&dir).and_then(|_| std::fs::write(dir.join(format!("{id}.img")), bytes)).is_ok();
    }
    let (title, artist, dur) = tags.map(|t| (t.title, t.artist, t.duration_sec)).unwrap_or_default();
    Entry {
        id,
        path: f.path.to_string_lossy().to_string(),
        name: f.name.clone(),
        size: f.size,
        modified: f.modified,
        title: if title.trim().is_empty() { title_from_name(&f.name) } else { title.trim().to_string() },
        artist: if artist.trim().is_empty() { tr("File personale").into() } else { artist.trim().to_string() },
        duration_sec: dur,
        art,
        source: source.to_string(),
    }
}

#[derive(Default)]
struct Tags {
    title: String,
    artist: String,
    duration_sec: u64,
    art: Option<Vec<u8>>,
}

fn read_tags(path: &Path) -> Option<Tags> {
    use symphonia::core::codecs::CodecParameters;
    use symphonia::core::formats::probe::Hint;
    use symphonia::core::formats::{FormatOptions, TrackType};
    use symphonia::core::io::{MediaSourceStream, MediaSourceStreamOptions};
    use symphonia::core::meta::{MetadataOptions, StandardTag, StandardVisualKey};

    let file = std::fs::File::open(path).ok()?;
    let mut hint = Hint::new();
    if let Some(ext) = path.extension().and_then(|e| e.to_str()) {
        hint.with_extension(ext);
    }
    let mss = MediaSourceStream::new(Box::new(file), MediaSourceStreamOptions::default());
    let mut format = symphonia::default::get_probe().probe(&hint, mss, FormatOptions::default(), MetadataOptions::default()).ok()?;
    let mut t = Tags::default();
    let mut artist_fallback = String::new();
    let mut front: Option<Vec<u8>> = None;
    let mut any: Option<Vec<u8>> = None;
    let track = format.default_track(TrackType::Audio).map(|tr| (tr.id, tr.num_frames, tr.codec_params.clone()));
    if let Some((_, Some(n), Some(CodecParameters::Audio(p)))) = &track {
        if let Some(rate) = p.sample_rate.filter(|r| *r > 0) {
            t.duration_sec = n / rate as u64;
        }
    }
    let track_id = track.as_ref().map(|t| u64::from(t.0));
    // pop() non restituisce mai l'ultima revisione (resta come "corrente"): la si aggiunge a mano.
    let mut md = format.metadata();
    let mut revs = Vec::new();
    while let Some(rev) = md.pop() {
        revs.push(rev);
    }
    revs.extend(md.current().cloned());
    for rev in revs.iter().rev() {
        let per_track = rev.per_track.iter().filter(|p| Some(p.track_id) == track_id || track_id.is_none()).map(|p| &p.metadata);
        for c in std::iter::once(&rev.media).chain(per_track) {
            for tag in &c.tags {
                match &tag.std {
                    Some(StandardTag::TrackTitle(s)) if t.title.is_empty() => t.title = s.to_string(),
                    Some(StandardTag::Artist(s)) if t.artist.is_empty() => t.artist = s.to_string(),
                    Some(StandardTag::AlbumArtist(s)) if artist_fallback.is_empty() => artist_fallback = s.to_string(),
                    _ => {}
                }
            }
            for v in &c.visuals {
                if v.data.is_empty() || v.data.len() > MAX_ART_BYTES {
                    continue;
                }
                if matches!(v.usage, Some(StandardVisualKey::FrontCover)) && front.is_none() {
                    front = Some(v.data.to_vec());
                } else if any.is_none() {
                    any = Some(v.data.to_vec());
                }
            }
        }
    }
    if t.artist.is_empty() {
        t.artist = artist_fallback;
    }
    t.art = front.or(any);
    Some(t)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn id_matches_android() {
        // Stesso vettore di PersonalFilesTest su Android.
        assert_eq!(id_for("01 - prova è.flac", 123456789), "local-4f92bbe82ecdce41");
        assert_eq!(id_for("01 - PROVA È.FLAC", 123456789), id_for("01 - prova è.flac", 123456789));
        assert_ne!(id_for("01 - prova è.flac", 123456788), id_for("01 - prova è.flac", 123456789));
    }

    #[test]
    fn personal_ids() {
        assert!(is_personal("local-4f92bbe82ecdce41"));
        assert!(!is_personal("local-4f92bbe82ecdce4"));
        assert!(!is_personal("local-4F92BBE82ECDCE41"));
        assert!(!is_personal("dQw4w9WgXcQ"));
        assert!(!is_personal("local-../../x.jpg00000"));
    }

    #[test]
    fn names() {
        assert!(is_audio_name("a.FLAC"));
        assert!(is_audio_name("b.mp3"));
        assert!(!is_audio_name("c.wma"));
        assert!(!is_audio_name("cover.jpg"));
        assert!(!is_audio_name("flac"));
        assert_eq!(title_from_name("01 - A - B.flac"), "01 - A - B");
        assert_eq!(title_from_name(".flac"), ".flac");
        assert_eq!(title_from_name("senza"), "senza");
    }

    /// Prova a mano sui file veri: HYBRIS_TEST_AUDIO=<cartella> cargo test -- --ignored reads_real_files
    #[test]
    #[ignore]
    fn reads_real_files() {
        let Some(dir) = std::env::var_os("HYBRIS_TEST_AUDIO") else { return };
        let tmp = std::env::temp_dir().join("hybris-personal-test");
        // SAFETY: test a mano, eseguito da solo; nessun altro thread legge l'ambiente.
        unsafe { std::env::set_var("LOCALAPPDATA", &tmp) };
        for f in list_tree(Path::new(&dir)) {
            let e = read(&f, "x");
            println!("{} | {} | {} | {} s | art={} | {}", e.name, e.title, e.artist, e.duration_sec, e.art, e.id);
        }
    }

    #[test]
    fn art_urls_never_reach_other_files() {
        assert!(art_bytes("hybris-art:../secret").is_none());
        assert!(art_bytes("https://x/y.jpg").is_none());
    }
}
