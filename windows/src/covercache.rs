//! Cache su disco delle copertine, come la cache di Coil su Android (100 MB, `cover_cache`):
//! i byte scaricati così come arrivano (JPEG, WebP o PNG), uno per indirizzo, in
//! %LOCALAPPDATA%\Hybris\cover_cache. Così all'avvio le copertine si leggono dal disco invece di
//! riscaricarle tutte, e si vedono anche offline.
//! - Le copertine non scadono (come su Android, che ignora le intestazioni di cache): gli indirizzi
//!   di YouTube Music cambiano quando cambia l'immagine.
//! - Oltre il limite si cancellano le meno usate di recente: la data di modifica del file si
//!   aggiorna quando si legge (al massimo una volta al giorno), e si scende al 90 %.
//! - Un 404 (il fotogramma grande "maxresdefault" che molti video non hanno) si ricorda per 7 giorni
//!   con un file vuoto ".404", così non si chiede di nuovo a ogni avvio prima del ripiego.
//! - Si scrive su un file temporaneo e poi si rinomina: un file a metà non diventa mai una copertina.
//! La RAM non cambia: i byte letti dal disco sono gli stessi che arriverebbero dalla rete.

use std::fs;
use std::io::Write;
use std::path::{Path, PathBuf};
use std::sync::Mutex;
use std::sync::atomic::{AtomicU32, AtomicU64, Ordering};
use std::time::{Duration, SystemTime};

use sha2::{Digest, Sha256};

/// Limite della cartella, lo stesso della cache delle copertine di Android.
pub const LIMIT_BYTES: u64 = 100 * 1024 * 1024;
/// Ogni quante scritture si ricontrolla lo spazio (oltre che all'avvio).
const TRIM_EVERY: u32 = 200;
/// Per quanto si ricorda che un indirizzo non esiste.
const MISSING_FOR: Duration = Duration::from_secs(7 * 24 * 3600);
/// Una lettura aggiorna la data di modifica solo se è più vecchia di così.
const TOUCH_AFTER: Duration = Duration::from_secs(24 * 3600);
/// I file temporanei rimasti da un arresto improvviso si cancellano dopo un'ora.
const TMP_STALE: Duration = Duration::from_secs(3600);

pub struct DiskCache {
    dir: PathBuf,
    limit: u64,
    writes: AtomicU32,
    seq: AtomicU64,
    trimming: Mutex<()>,
}

impl DiskCache {
    pub fn new(dir: PathBuf, limit: u64) -> DiskCache {
        if !crate::diag::shots() {
            let _ = fs::create_dir_all(&dir);
        }
        DiskCache { dir, limit, writes: AtomicU32::new(0), seq: AtomicU64::new(0), trimming: Mutex::new(()) }
    }

    /// Nome del file: SHA-256 dell'indirizzo (i primi 128 bit), uguale tra un avvio e l'altro.
    fn path(&self, url: &str) -> PathBuf {
        let h = Sha256::digest(url.as_bytes());
        let name: String = h[..16].iter().map(|b| format!("{b:02x}")).collect();
        self.dir.join(name)
    }

    fn missing_path(&self, url: &str) -> PathBuf {
        self.path(url).with_extension("404")
    }

    /// I byte salvati per questo indirizzo, se ci sono (mai un file vuoto).
    pub fn get(&self, url: &str) -> Option<Vec<u8>> {
        let path = self.path(url);
        let bytes = fs::read(&path).ok().filter(|b| !b.is_empty())?;
        let old = fs::metadata(&path)
            .and_then(|m| m.modified())
            .ok()
            .and_then(|t| SystemTime::now().duration_since(t).ok())
            .is_some_and(|age| age > TOUCH_AFTER);
        if old && !crate::diag::shots() {
            touch(&path);
        }
        Some(bytes)
    }

    /// Salva i byte di una copertina (già controllati: si decodificano).
    pub fn put(&self, url: &str, bytes: &[u8]) {
        if bytes.is_empty() || crate::diag::shots() {
            return;
        }
        let path = self.path(url);
        if write_atomic(&path, bytes, self.seq.fetch_add(1, Ordering::Relaxed)) {
            let _ = fs::remove_file(self.missing_path(url));
            if self.writes.fetch_add(1, Ordering::Relaxed) % TRIM_EVERY == TRIM_EVERY - 1 {
                self.trim();
            }
        }
    }

    /// Toglie una copertina che non si decodifica più (file rovinato).
    pub fn remove(&self, url: &str) {
        if crate::diag::shots() { return; }
        let _ = fs::remove_file(self.path(url));
    }

    /// L'indirizzo ha risposto 404 di recente: non serve richiederlo.
    pub fn known_missing(&self, url: &str) -> bool {
        fs::metadata(self.missing_path(url))
            .and_then(|m| m.modified())
            .ok()
            .and_then(|t| SystemTime::now().duration_since(t).ok())
            .is_some_and(|age| age < MISSING_FOR)
    }

    /// Ricorda che l'indirizzo ha risposto 404.
    pub fn mark_missing(&self, url: &str) {
        if crate::diag::shots() { return; }
        let _ = fs::File::create(self.missing_path(url));
    }

    /// Se la cartella supera il limite, cancella i file usati meno di recente fino al 90 %.
    /// Toglie anche i ".404" scaduti e i temporanei rimasti. Restituisce (file, byte) rimasti.
    pub fn trim(&self) -> (usize, u64) {
        if crate::diag::shots() { return (0, 0); }
        let Ok(_g) = self.trimming.try_lock() else { return (0, 0) };
        let now = SystemTime::now();
        let age = |t: SystemTime| now.duration_since(t).unwrap_or_default();
        let mut files: Vec<(SystemTime, u64, PathBuf)> = Vec::new();
        for e in fs::read_dir(&self.dir).into_iter().flatten().flatten() {
            let Ok(m) = e.metadata() else { continue };
            if !m.is_file() {
                continue;
            }
            let p = e.path();
            let modified = m.modified().unwrap_or(now);
            match p.extension().and_then(|x| x.to_str()) {
                Some("404") => {
                    if age(modified) >= MISSING_FOR {
                        let _ = fs::remove_file(&p);
                    }
                }
                Some("tmp") => {
                    if age(modified) >= TMP_STALE {
                        let _ = fs::remove_file(&p);
                    }
                }
                _ => files.push((modified, m.len(), p)),
            }
        }
        let mut total: u64 = files.iter().map(|f| f.1).sum();
        if total > self.limit {
            files.sort_by_key(|f| f.0);
            let target = self.limit / 10 * 9;
            let mut removed = 0;
            for (_, len, p) in &files {
                if total <= target {
                    break;
                }
                if fs::remove_file(p).is_ok() {
                    total -= len;
                    removed += 1;
                }
            }
            files.drain(..removed.min(files.len()));
        }
        (files.len(), total)
    }
}

fn touch(path: &Path) {
    if let Ok(f) = fs::OpenOptions::new().write(true).open(path) {
        let _ = f.set_modified(SystemTime::now());
    }
}

/// Scrive su "<nome>.<n>.tmp" e rinomina: chi legge vede il file vecchio o quello completo.
fn write_atomic(path: &Path, bytes: &[u8], n: u64) -> bool {
    let tmp = path.with_extension(format!("{}.{n}.tmp", std::process::id(), n = n));
    let ok = fs::File::create(&tmp).and_then(|mut f| f.write_all(bytes)).is_ok() && fs::rename(&tmp, path).is_ok();
    if !ok {
        let _ = fs::remove_file(&tmp);
    }
    ok
}

#[cfg(test)]
mod tests {
    use super::*;

    fn temp(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("hybris-covercache-{name}-{}", std::process::id()));
        let _ = fs::remove_dir_all(&d);
        d
    }

    fn set_age(p: &Path, secs: u64) {
        let f = fs::OpenOptions::new().write(true).open(p).unwrap();
        f.set_modified(SystemTime::now() - Duration::from_secs(secs)).unwrap();
    }

    #[test]
    fn put_get_remove_and_stable_names() {
        let d = temp("basic");
        let c = DiskCache::new(d.clone(), LIMIT_BYTES);
        assert_eq!(c.get("https://a/1"), None);
        c.put("https://a/1", b"abc");
        c.put("https://a/2", b"");
        assert_eq!(c.get("https://a/1").as_deref(), Some(&b"abc"[..]));
        assert_eq!(c.get("https://a/2"), None, "i byte vuoti non si salvano");
        // Stesso nome in un'altra istanza (cioè al prossimo avvio).
        let c2 = DiskCache::new(d.clone(), LIMIT_BYTES);
        assert_eq!(c2.get("https://a/1").as_deref(), Some(&b"abc"[..]));
        c2.put("https://a/1", b"nuovo");
        assert_eq!(c.get("https://a/1").as_deref(), Some(&b"nuovo"[..]), "si sovrascrive");
        c.remove("https://a/1");
        assert_eq!(c.get("https://a/1"), None);
        let names: Vec<String> = fs::read_dir(&d).unwrap().flatten().map(|e| e.file_name().to_string_lossy().into_owned()).collect();
        // Solo i nostri: altri programmi (antivirus) possono lasciare per un attimo un loro .tmp.
        let ours = format!(".{}.", std::process::id());
        assert!(names.iter().all(|n| !(n.ends_with(".tmp") && n.contains(&ours))), "nessun temporaneo rimasto: {names:?}");
        // Un file vuoto (scrittura interrotta da fuori) non vale come copertina.
        fs::write(c.path("https://a/3"), b"").unwrap();
        assert_eq!(c.get("https://a/3"), None);
        let _ = fs::remove_dir_all(&d);
    }

    #[test]
    fn missing_marker_expires_and_is_cleared_by_put() {
        let d = temp("missing");
        let c = DiskCache::new(d.clone(), LIMIT_BYTES);
        let u = "https://i.ytimg.com/vi/x/maxresdefault.jpg";
        assert!(!c.known_missing(u));
        c.mark_missing(u);
        assert!(c.known_missing(u));
        set_age(&c.missing_path(u), 8 * 24 * 3600);
        assert!(!c.known_missing(u), "dopo 7 giorni si riprova");
        c.trim();
        assert!(!c.missing_path(u).exists(), "trim toglie i 404 scaduti");
        c.mark_missing(u);
        c.put(u, b"ora c'e'");
        assert!(!c.known_missing(u));
        let _ = fs::remove_dir_all(&d);
    }

    #[test]
    fn trim_drops_least_recently_used_down_to_90_percent() {
        let d = temp("trim");
        let c = DiskCache::new(d.clone(), 1000);
        // 12 file da 100 byte: il più vecchio è il 0. Il 5, letto adesso, torna recente.
        for i in 0..12u64 {
            let u = format!("u{i}");
            c.put(&u, &[i as u8; 100]);
            set_age(&c.path(&u), 10 * 24 * 3600 - i * 3600);
        }
        assert!(c.get("u5").is_some());
        fs::write(d.join("vecchio.1.tmp"), b"x").unwrap();
        set_age(&d.join("vecchio.1.tmp"), 2 * 3600);
        let (n, bytes) = c.trim();
        assert_eq!((n, bytes), (9, 900), "da 1200 a 900 byte (90 % di 1000)");
        for gone in ["u0", "u1", "u2"] {
            assert!(c.get(gone).is_none(), "{gone} doveva andare via");
        }
        assert!(c.get("u5").is_some(), "letto di recente: resta");
        assert!(c.get("u3").is_some(), "a 900 byte ci si ferma: il 3 resta");
        assert!(!d.join("vecchio.1.tmp").exists());
        // Sotto il limite non si tocca niente.
        assert_eq!(c.trim(), (9, 900));
        let _ = fs::remove_dir_all(&d);
    }
}
