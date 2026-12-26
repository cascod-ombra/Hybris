//! Copertine scelte a mano per le playlist (come PlaylistCoverStore di Android).
//!
//! Un file per playlist in %LOCALAPPDATA%\Hybris\playlist_covers, `<uid>_<istante>.jpg`: l'istante
//! nel nome cambia a ogni nuova copertina, così la cache delle copertine non mostra quella vecchia.
//! Senza file la playlist torna alla copertina automatica (quella del primo brano). Le copertine
//! restano su questo PC: non vanno nel backup né agli altri dispositivi.

use std::collections::HashMap;
use std::path::{Path, PathBuf};
use std::sync::Mutex;

/// Prefisso degli indirizzi delle copertine scelte a mano (letti da disco in covers.rs).
pub const SCHEME: &str = "hybris-pcover:";
/// Lato massimo salvato, come su Android.
const MAX_PX: u32 = 1080;

static CACHE: Mutex<Option<HashMap<String, String>>> = Mutex::new(None);

fn dir() -> PathBuf {
    crate::store::base().join("playlist_covers")
}

/// uid dal nome del file: `<uid>_<istante>.jpg`.
fn uid_of(name: &str) -> Option<&str> {
    let stem = name.strip_suffix(".jpg")?;
    let (uid, when) = stem.rsplit_once('_')?;
    (!uid.is_empty() && !when.is_empty() && when.bytes().all(|b| b.is_ascii_digit())).then_some(uid)
}

/// uid → nome del file più recente.
fn latest(names: impl Iterator<Item = String>) -> HashMap<String, String> {
    let mut out: HashMap<String, String> = HashMap::new();
    for n in names {
        let Some(uid) = uid_of(&n) else { continue };
        let newer = out.get(uid).is_none_or(|old| stamp(&n) > stamp(old));
        if newer {
            out.insert(uid.to_string(), n.clone());
        }
    }
    out
}

fn stamp(name: &str) -> u64 {
    name.strip_suffix(".jpg").and_then(|s| s.rsplit_once('_')).and_then(|(_, t)| t.parse().ok()).unwrap_or(0)
}

fn scan(d: &Path) -> HashMap<String, String> {
    let names = std::fs::read_dir(d).into_iter().flatten().flatten().filter_map(|e| e.file_name().into_string().ok());
    latest(names).into_iter().map(|(uid, n)| (uid, format!("{SCHEME}{}", d.join(n).display()))).collect()
}

fn files_of(d: &Path, uid: &str) -> Vec<PathBuf> {
    std::fs::read_dir(d)
        .into_iter()
        .flatten()
        .flatten()
        .filter(|e| e.file_name().to_str().and_then(uid_of) == Some(uid))
        .map(|e| e.path())
        .collect()
}

/// Indirizzo della copertina scelta a mano, se c'è.
pub fn get(uid: &str) -> Option<String> {
    let mut c = CACHE.lock().unwrap_or_else(|e| e.into_inner());
    c.get_or_insert_with(|| scan(&dir())).get(uid).cloned()
}

/// Un uid fatto solo di lettere, cifre e trattini: finisce nel nome di un file.
fn safe(uid: &str) -> bool {
    !uid.is_empty() && uid.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-')
}

/// Salva la copertina da un'immagine qualsiasi: ritaglio quadrato centrale, al massimo 1080 px.
pub fn set(uid: &str, image: &Path) -> Result<(), String> {
    if crate::diag::shots() {
        // Il loader legge solo il file indicato esplicitamente per la prova.
        let mut c = CACHE.lock().unwrap_or_else(|e| e.into_inner());
        c.get_or_insert_with(|| scan(&dir())).insert(uid.to_string(), format!("{SCHEME}shots"));
        return Ok(());
    }
    set_in(&dir(), uid, image, crate::timeutil::now_ms())
}

fn set_in(d: &Path, uid: &str, image: &Path, now: i64) -> Result<(), String> {
    if !safe(uid) {
        return Err("playlist senza uid".into());
    }
    let bytes = std::fs::read(image).map_err(|e| e.to_string())?;
    let img = image::load_from_memory(&bytes).map_err(|e| e.to_string())?;
    let side = img.width().min(img.height());
    if side == 0 {
        return Err("immagine vuota".into());
    }
    let mut sq = img.crop_imm((img.width() - side) / 2, (img.height() - side) / 2, side, side);
    if side > MAX_PX {
        sq = sq.resize_exact(MAX_PX, MAX_PX, image::imageops::FilterType::Lanczos3);
    }
    std::fs::create_dir_all(d).map_err(|e| e.to_string())?;
    let dest = d.join(format!("{uid}_{now}.jpg"));
    let tmp = d.join(format!("{uid}_{now}.jpg.part"));
    let write = || -> Result<(), String> {
        let f = std::fs::File::create(&tmp).map_err(|e| e.to_string())?;
        let mut w = std::io::BufWriter::new(f);
        image::codecs::jpeg::JpegEncoder::new_with_quality(&mut w, 92).encode_image(&sq.to_rgb8()).map_err(|e| e.to_string())?;
        drop(w);
        std::fs::rename(&tmp, &dest).map_err(|e| e.to_string())
    };
    let r = write();
    let _ = std::fs::remove_file(&tmp);
    r?;
    for f in files_of(d, uid).into_iter().filter(|f| *f != dest) {
        let _ = std::fs::remove_file(f);
    }
    refresh(d);
    Ok(())
}

/// Torna alla copertina automatica.
pub fn clear(uid: &str) {
    if crate::diag::shots() { return; }
    let d = dir();
    if safe(uid) {
        for f in files_of(&d, uid) {
            let _ = std::fs::remove_file(f);
        }
    }
    refresh(&d);
}

fn refresh(d: &Path) {
    *CACHE.lock().unwrap_or_else(|e| e.into_inner()) = Some(scan(d));
}

/// Byte del file dietro un indirizzo [`SCHEME`] (solo dentro la cartella delle copertine).
pub fn bytes(url: &str) -> Option<Vec<u8>> {
    let p = PathBuf::from(url.strip_prefix(SCHEME)?);
    if p == Path::new("shots") && crate::diag::shots() {
        return std::fs::read(std::env::var_os("HYBRIS_SHOTS_COVER")?).ok();
    }
    if p.parent()? != dir() {
        return None;
    }
    std::fs::read(p).ok()
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_pick_latest_and_ignore_others() {
        let names = ["abc_10.jpg", "abc_200.jpg", "abc_30.jpg", "x.jpg", "def_5.jpg.part", "d_e_7.jpg", "_9.jpg", "q_.jpg"];
        let m = latest(names.iter().map(|s| s.to_string()));
        assert_eq!(m.get("abc").map(String::as_str), Some("abc_200.jpg"));
        assert_eq!(m.get("d_e").map(String::as_str), Some("d_e_7.jpg"));
        assert_eq!(m.len(), 2);
    }

    #[test]
    fn set_crops_square_replaces_old_and_clear_removes() {
        let d = std::env::temp_dir().join(format!("hybris-pcover-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        let src = d.join("in.png");
        image::RgbImage::from_pixel(1600, 1200, image::Rgb([200, 30, 30])).save(&src).unwrap();
        set_in(&d, "abc", &src, 1).unwrap();
        set_in(&d, "abc", &src, 2).unwrap();
        let files = files_of(&d, "abc");
        assert_eq!(files.len(), 1, "solo l'ultima resta: {files:?}");
        let out = image::open(&files[0]).unwrap();
        assert_eq!((out.width(), out.height()), (1080, 1080));
        assert!(scan(&d)["abc"].ends_with("abc_2.jpg"));
        // Immagine non valida: errore, la copertina di prima resta.
        let bad = d.join("bad.png");
        std::fs::write(&bad, b"non immagine").unwrap();
        assert!(set_in(&d, "abc", &bad, 3).is_err());
        assert!(set_in(&d, "../x", &src, 4).is_err());
        assert_eq!(files_of(&d, "abc").len(), 1);
        for f in files_of(&d, "abc") {
            std::fs::remove_file(f).unwrap();
        }
        assert!(scan(&d).is_empty());
        let _ = std::fs::remove_dir_all(&d);
    }
}
