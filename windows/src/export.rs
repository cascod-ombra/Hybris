//! Esporta i brani scaricati (Libreria › Offline) in una cartella scelta, con nomi leggibili
//! ("Artista - Titolo.webm" o ".m4a"): da lì si aprono con VLC o si convertono in MP3. Uguale su
//! Android (data/download/OfflineExport.kt).

use std::collections::HashSet;
use std::path::{Path, PathBuf};

/// Nomi che Windows non accetta come file, qualunque estensione abbiano.
const RESERVED: [&str; 22] = [
    "con", "prn", "aux", "nul", "com1", "com2", "com3", "com4", "com5", "com6", "com7", "com8", "com9", "lpt1", "lpt2", "lpt3", "lpt4", "lpt5", "lpt6", "lpt7", "lpt8", "lpt9",
];
const MAX_STEM: usize = 120;

fn clean(s: &str) -> String {
    let s: String = s.chars().map(|c| if c.is_control() || "\\/:*?\"<>|".contains(c) { ' ' } else { c }).collect();
    s.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// "Artista - Titolo.ext" valido su Windows, Android e chiavette FAT; `taken` (minuscolo) evita i
/// doppioni nella stessa esportazione: il secondo diventa "… (2).ext".
pub fn file_name(artist: &str, title: &str, ext: &str, taken: &mut HashSet<String>) -> String {
    let (a, t) = (clean(artist), clean(title));
    let mut stem = match (a.is_empty(), t.is_empty()) {
        (false, false) => format!("{a} - {t}"),
        (true, false) => t,
        (false, true) => a,
        (true, true) => "Brano".to_string(),
    };
    if stem.chars().count() > MAX_STEM {
        stem = stem.chars().take(MAX_STEM).collect();
    }
    let mut stem = stem.trim_end_matches(['.', ' ']).to_string();
    if stem.is_empty() {
        stem = "Brano".into();
    }
    if RESERVED.contains(&stem.to_lowercase().as_str()) {
        stem.push('_');
    }
    let ext = ext.trim_start_matches('.');
    let mut name = format!("{stem}.{ext}");
    let mut n = 2;
    while !taken.insert(name.to_lowercase()) {
        name = format!("{stem} ({n}).{ext}");
        n += 1;
    }
    name
}

#[derive(Debug, Default, PartialEq)]
pub struct Report {
    pub copied: usize,
    /// Già nella cartella, uguali (stessa grandezza): non si ricopiano.
    pub already: usize,
    pub failed: usize,
}

/// Copia ogni (artista, titolo, file) in `dir`. Un file con lo stesso nome e la stessa grandezza
/// c'è già: si salta; con grandezza diversa si sceglie un altro nome.
pub fn export(items: &[(String, String, PathBuf)], dir: &Path) -> Report {
    let mut r = Report::default();
    let mut taken = HashSet::new();
    for (artist, title, src) in items {
        let ext = src.extension().and_then(|e| e.to_str()).unwrap_or("webm");
        let Ok(len) = std::fs::metadata(src).map(|m| m.len()) else {
            r.failed += 1;
            continue;
        };
        let mut dest = dir.join(file_name(artist, title, ext, &mut taken));
        loop {
            match std::fs::metadata(&dest) {
                Ok(m) if m.len() == len => break,
                Ok(_) => dest = dir.join(file_name(artist, title, ext, &mut taken)),
                Err(_) => break,
            }
        }
        if std::fs::metadata(&dest).is_ok_and(|m| m.len() == len) {
            r.already += 1;
            continue;
        }
        // Prima in un file temporaneo: un'esportazione interrotta non lascia brani a metà.
        let tmp = dest.with_extension("part");
        match std::fs::copy(src, &tmp).and_then(|_| std::fs::rename(&tmp, &dest)) {
            Ok(()) => r.copied += 1,
            Err(e) => {
                let _ = std::fs::remove_file(&tmp);
                crate::diag::log(format!("Esportazione di {} non riuscita: {e}", src.display()));
                r.failed += 1;
            }
        }
    }
    r
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn names_are_valid_everywhere() {
        let mut t = HashSet::new();
        assert_eq!(file_name("Måneskin", "Beggin'", "webm", &mut t), "Måneskin - Beggin'.webm");
        assert_eq!(file_name("AC/DC", "Who Made Who?", ".m4a", &mut t), "AC DC - Who Made Who.m4a");
        assert_eq!(file_name("  ", "\"Quoted\" <title>|x", "webm", &mut t), "Quoted title x.webm");
        assert_eq!(file_name("", "", "webm", &mut t), "Brano.webm");
        assert_eq!(file_name("", "con", "webm", &mut t), "con_.webm");
        assert_eq!(file_name("Artist", "Title...", "webm", &mut t), "Artist - Title.webm");
        let long = "x".repeat(300);
        let n = file_name(&long, "y", "webm", &mut t);
        assert_eq!(n.chars().count(), MAX_STEM + 5);
    }

    #[test]
    fn duplicates_get_a_number() {
        let mut t = HashSet::new();
        assert_eq!(file_name("A", "B", "webm", &mut t), "A - B.webm");
        assert_eq!(file_name("a", "b", "webm", &mut t), "a - b (2).webm");
        assert_eq!(file_name("A", "B", "webm", &mut t), "A - B (3).webm");
        assert_eq!(file_name("A", "B", "m4a", &mut t), "A - B.m4a");
    }

    #[test]
    fn export_copies_once_and_skips_what_is_there() {
        let base = std::env::temp_dir().join(format!("hybris_export_test_{}", std::process::id()));
        let (src_dir, out) = (base.join("src"), base.join("out"));
        let _ = std::fs::remove_dir_all(&base);
        std::fs::create_dir_all(&src_dir).unwrap();
        std::fs::create_dir_all(&out).unwrap();
        let a = src_dir.join("id1.webm");
        let b = src_dir.join("id2.m4a");
        std::fs::write(&a, b"opus data").unwrap();
        std::fs::write(&b, b"aac data!!").unwrap();
        let items = vec![
            ("Artist".to_string(), "Song".to_string(), a.clone()),
            ("Artist".to_string(), "Other".to_string(), b.clone()),
            ("Gone".to_string(), "Missing".to_string(), src_dir.join("nope.webm")),
        ];
        assert_eq!(export(&items, &out), Report { copied: 2, already: 0, failed: 1 });
        assert_eq!(std::fs::read(out.join("Artist - Song.webm")).unwrap(), b"opus data");
        assert_eq!(std::fs::read(out.join("Artist - Other.m4a")).unwrap(), b"aac data!!");
        // Di nuovo: niente copie doppie.
        assert_eq!(export(&items, &out), Report { copied: 0, already: 2, failed: 1 });
        // Un file diverso con lo stesso nome non si sovrascrive.
        std::fs::write(out.join("Artist - Song.webm"), b"something else entirely").unwrap();
        assert_eq!(export(&items[..1], &out), Report { copied: 1, already: 0, failed: 0 });
        assert_eq!(std::fs::read(out.join("Artist - Song (2).webm")).unwrap(), b"opus data");
        assert!(std::fs::read_dir(&out).unwrap().all(|e| !e.unwrap().file_name().to_string_lossy().ends_with(".part")));
        let _ = std::fs::remove_dir_all(&base);
    }
}
