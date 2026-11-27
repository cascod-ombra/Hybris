//! Videoclip → brano di YouTube Music.
//!
//! Molte playlist e il primo risultato della ricerca puntano al videoclip ufficiale (OMV) o a un
//! video caricato da utenti (UGC): l'audio ha intro, scene parlate e finali diversi, quindi dura
//! di più e il testo sincronizzato va fuori tempo. YouTube Music ha quasi sempre anche il brano
//! "solo audio" (ATV, la copertina dell'album): Patient Zero è 5:12 come video e 3:46 come brano.
//! Qui si capisce il tipo con il player di WEB_REMIX (pochi KB, risponde anche se non dà l'audio)
//! e, per i video, si cerca tra i Brani quello con lo stesso titolo e lo stesso artista.
//! L'ID del brano in coda non cambia (preferiti, ascolti, testo): cambia solo da dove arriva l'audio.

use std::collections::{HashMap, HashSet};
use std::sync::Mutex;

use serde_json::Value;

use crate::diag;
use crate::importer::strip_feat;
use crate::innertube::InnerTube;
use crate::queue::Track;
use crate::ytmusic::YtMusic;

/// Un brano può durare un po' più del video solo per arrotondamenti: oltre, è un'altra versione.
const LONGER_TOLERANCE_SEC: u64 = 20;

/// Parole che nei titoli dei video non fanno parte del titolo del brano.
const NOISE: [&str; 16] = [
    "official", "video", "music", "audio", "lyric", "lyrics", "visualizer", "visualiser", "mv", "hd", "4k", "clip", "videoclip", "ufficiale", "testo", "vevo",
];

#[derive(Clone, Debug, PartialEq)]
pub struct VideoInfo {
    pub kind: String,
    pub title: String,
    pub author: String,
    pub length_sec: u64,
}

impl VideoInfo {
    /// Videoclip o video di utenti: l'audio non è quello del disco.
    pub fn is_video(&self) -> bool {
        self.kind == "MUSIC_VIDEO_TYPE_OMV" || self.kind == "MUSIC_VIDEO_TYPE_UGC"
    }
}

pub fn parse_info(v: &Value) -> Option<VideoInfo> {
    let d = v.get("videoDetails")?;
    let s = |k: &str| d.get(k).and_then(Value::as_str).unwrap_or("").to_string();
    Some(VideoInfo {
        kind: s("musicVideoType"),
        title: s("title"),
        author: s("author"),
        length_sec: s("lengthSeconds").parse().unwrap_or(0),
    })
}

/// Minuscole senza accenti, solo lettere e cifre di ogni alfabeto (i titoli in cirillico o thai
/// contano come gli altri).
pub(crate) fn normalize(text: &str) -> String {
    let folded = crate::sort::fold(text).to_lowercase();
    let cleaned: String = folded.chars().map(|c| if c.is_alphanumeric() { c } else { ' ' }).collect();
    cleaned.split_whitespace().collect::<Vec<_>>().join(" ")
}

fn tokens(text: &str) -> HashSet<String> {
    normalize(text).split(' ').filter(|t| !t.is_empty()).map(str::to_string).collect()
}

/// Titolo del video senza "(Official Video)", "[4K]" e simili e senza "Artista - " davanti.
fn clean_title(title: &str, author: &str) -> String {
    let re = regex_lite::Regex::new(r"[\(\[【「]([^\)\]】」]*)[\)\]】」]").unwrap();
    let mut t = re
        .replace_all(title, |c: &regex_lite::Captures| {
            let inner = normalize(&c[1]);
            if inner.split(' ').any(|w| NOISE.contains(&w)) { String::new() } else { c[0].to_string() }
        })
        .to_string();
    if let Some((head, tail)) = t.split_once(" - ") {
        if !author.is_empty() && normalize(head).contains(&normalize(author)) {
            t = tail.to_string();
        }
    }
    t.trim().to_string()
}

/// Gli artisti del video, uno per nome: "Mitta Ror e Swara Verma" → [mitta ror], [swara verma].
/// Si confrontano nomi interi, altrimenti la "e" o "the" bastano per un artista "in comune".
fn artist_names(author: &str) -> Vec<HashSet<String>> {
    let sep = regex_lite::Regex::new(r"(?i)\s*(?:,|&|\+|/|\|)\s*|\s+(?:e|and|y|x|feat\.?|ft\.?|con|with)\s+").unwrap();
    sep.split(author)
        .map(|n| tokens(n).into_iter().filter(|t| !matches!(t.as_str(), "vevo" | "official" | "topic")).collect::<HashSet<_>>())
        .filter(|n| !n.is_empty())
        .collect()
}

/// Il primo dei risultati (l'ordine di YouTube Music mette prima l'originale) con lo stesso titolo,
/// almeno un artista in comune e una durata non più lunga del video.
pub fn pick_song<'a>(video: &VideoInfo, cands: &'a [Track], video_id: &str) -> Option<&'a Track> {
    let core = tokens(&strip_feat(&clean_title(&video.title, &video.author)));
    if core.is_empty() {
        return None;
    }
    let seed_all: HashSet<String> = tokens(&format!("{} {}", video.title, video.author));
    let artists = artist_names(&video.author);
    cands.iter().find(|c| {
        if c.id == video_id {
            return false;
        }
        let ct = tokens(&strip_feat(&c.title));
        let ca = tokens(&c.artists);
        let same_title = !ct.is_empty() && core.iter().all(|t| ct.contains(t)) && ct.iter().all(|t| seed_all.contains(t) || ca.contains(t));
        let same_artist = artists.is_empty() || artists.iter().any(|n| n.iter().all(|t| ca.contains(t)));
        let d = c.duration_sec();
        let length_ok = video.length_sec == 0 || d == 0 || d <= video.length_sec + LONGER_TOLERANCE_SEC;
        same_title && same_artist && length_ok
    })
}

/// Il risultato principale di YouTube Music è spesso il videoclip, che non sta tra i Brani:
/// al suo posto il brano con lo stesso titolo e artista (None se è già un brano o non c'è).
pub fn top_song<'a>(top: &Track, songs: &'a [Track]) -> Option<&'a Track> {
    if songs.iter().any(|s| s.id == top.id) {
        return None;
    }
    let info = VideoInfo { kind: "MUSIC_VIDEO_TYPE_OMV".into(), title: top.title.clone(), author: top.artists.clone(), length_sec: top.duration_sec() };
    pick_song(&info, songs, &top.id)
}

/// Scambi appena decisi (ID del video, brano), da mostrare: l'interfaccia li raccoglie con
/// `take_looks` e mette copertina e durata del brano al posto di quelle del videoclip.
static LOOKS: Mutex<Vec<(String, Track)>> = Mutex::new(Vec::new());

pub fn take_looks() -> Vec<(String, Track)> {
    std::mem::take(&mut *LOOKS.lock().unwrap())
}

/// Decisioni già prese, per ID del video: Some(brano) se va scambiato, None se resta com'è.
#[derive(Default)]
pub struct SongSwap {
    decided: Mutex<HashMap<String, Option<Track>>>,
}

impl SongSwap {
    /// Decisione già presa per questo ID (None = ancora da capire).
    pub fn known(&self, video_id: &str) -> Option<Option<Track>> {
        self.decided.lock().unwrap().get(video_id).cloned()
    }

    /// Capisce se `video_id` è un video e trova il brano da suonare al suo posto.
    /// Senza rete o senza un brano sicuro si tiene l'audio originale (e non si memorizza l'errore).
    pub fn lookup(&self, it: &InnerTube, video_id: &str) -> Option<Track> {
        if let Some(d) = self.known(video_id) {
            return d;
        }
        let info = match it.music("player", serde_json::json!({"videoId": video_id})) {
            Ok(v) => parse_info(&v),
            Err(e) => {
                diag::log(format!("Tipo di {video_id} non verificato: {e}"));
                return None;
            }
        };
        let Some(info) = info else { return None };
        let swap = if info.is_video() {
            let query = format!("{} {}", clean_title(&info.title, &info.author), info.author);
            match (YtMusic { it }).search_songs(&query, 10) {
                Ok(cands) => match pick_song(&info, &cands, video_id) {
                    Some(t) => {
                        diag::log(format!(
                            "{video_id} è un video ({}, {} s): uso il brano {} \"{}\" di {} ({})",
                            info.kind, info.length_sec, t.id, t.title, t.artists, t.duration
                        ));
                        Some(t.clone())
                    }
                    None => {
                        let seen: Vec<String> = cands.iter().take(3).map(|t| format!("\"{}\" di {} ({})", t.title, t.artists, t.duration)).collect();
                        diag::log(format!(
                            "{video_id} è un video ({}, {} s) ma tra i brani non c'è \"{}\" di {}: tengo il video (primi brani: {})",
                            info.kind,
                            info.length_sec,
                            info.title,
                            info.author,
                            seen.join("; ")
                        ));
                        None
                    }
                },
                Err(e) => {
                    diag::log(format!("Ricerca del brano per {video_id} non riuscita: {e}"));
                    return None;
                }
            }
        } else {
            None
        };
        self.decided.lock().unwrap().insert(video_id.to_string(), swap.clone());
        if let Some(t) = &swap {
            LOOKS.lock().unwrap().push((video_id.to_string(), t.clone()));
        }
        swap
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn t(id: &str, title: &str, artists: &str, duration: &str) -> Track {
        Track { id: id.into(), title: title.into(), artists: artists.into(), duration: duration.into(), ..Default::default() }
    }

    fn omv(title: &str, author: &str, len: u64) -> VideoInfo {
        VideoInfo { kind: "MUSIC_VIDEO_TYPE_OMV".into(), title: title.into(), author: author.into(), length_sec: len }
    }

    #[test]
    fn top_video_becomes_the_song() {
        let songs = vec![t("A1", "Patient Zero", "Taylor Swift", "3:46"), t("B2", "Patient Zero", "Robert Ruth", "4:00")];
        // Il videoclip in cima (5:12) lascia il posto al brano dell'album.
        assert_eq!(top_song(&t("V9", "Patient Zero", "Taylor Swift", "5:12"), &songs).map(|s| s.id.as_str()), Some("A1"));
        // Se il primo risultato è già tra i Brani resta com'è.
        assert!(top_song(&songs[0], &songs).is_none());
        // Senza un brano corrispondente resta il video.
        assert!(top_song(&t("V8", "Cruel Summer", "Taylor Swift", "3:00"), &songs).is_none());
    }

    #[test]
    fn picks_the_album_song_not_the_remix() {
        // Risultati veri del filtro Brani per "patient zero" (27/11/2026), in ordine.
        let cands = vec![
            t("V-uIp-WuD60", "Patient Zero", "Taylor Swift", "3:46"),
            t("1RGaaqFEfwU", "Patient Zero (Slowed Reverb)", "Nawrras Music, Cover Time e Project WHO", "2:55"),
            t("KaqYxbhgjwY", "Patient Zero", "The Devil Wears Nada", "3:32"),
        ];
        let v = omv("Patient Zero", "Taylor Swift", 312);
        assert_eq!(pick_song(&v, &cands, "omv").map(|t| t.id.as_str()), Some("V-uIp-WuD60"));
        // Stesso titolo ma altro artista: niente scambio.
        assert_eq!(pick_song(&omv("Patient Zero", "Olivia Rodrigo", 312), &cands[..1], "omv"), None);
        // Il remix rallentato non è il brano anche se è l'unico risultato.
        assert_eq!(pick_song(&v, &cands[1..2], "omv"), None);
    }

    #[test]
    fn cleans_video_titles_and_rejects_longer_versions() {
        let cands = vec![t("a", "drop dead", "Olivia Rodrigo", "3:23"), t("b", "drop dead (extended)", "Olivia Rodrigo", "6:30")];
        let v = omv("Olivia Rodrigo - drop dead (Official Music Video)", "Olivia Rodrigo", 250);
        assert_eq!(clean_title(&v.title, &v.author), "drop dead");
        assert_eq!(pick_song(&v, &cands, "x").map(|t| t.id.as_str()), Some("a"));
        // Un brano molto più lungo del video è un'altra versione.
        let long = vec![t("c", "drop dead", "Olivia Rodrigo", "6:30")];
        assert_eq!(pick_song(&v, &long, "x"), None);
        // Lo stesso ID non è uno scambio.
        assert_eq!(pick_song(&v, &cands[..1], "a"), None);
    }

    #[test]
    fn handles_italian_featuring_and_other_alphabets() {
        // Con hl=it YouTube scrive "(con ...)" al posto di "(feat. ...)".
        let v = omv("See You Again (con Charlie Puth)", "Wiz Khalifa", 237);
        let c = vec![t("s", "See You Again (feat. Charlie Puth)", "Wiz Khalifa", "3:50")];
        assert_eq!(pick_song(&v, &c, "x").map(|t| t.id.as_str()), Some("s"));
        // Cirillico: prima i token restavano vuoti e il video non veniva mai sostituito.
        let v = omv("Пешта", "Xamdam Sobirov", 181);
        let c = vec![t("p", "Пешта", "Xamdam Sobirov", "2:58"), t("q", "Пешта (Remix)", "Xamdam Sobirov", "2:40")];
        assert_eq!(pick_song(&v, &c, "x").map(|t| t.id.as_str()), Some("p"));
        assert_eq!(clean_title("เด๋อ「Official MV」", "JOEY PHUWASIT"), "เด๋อ");
    }

    #[test]
    fn needs_a_whole_artist_name_in_common() {
        // Caso vero: la "e" in comune bastava a scambiare due brani diversi con lo stesso titolo.
        let v = omv("Sheesha", "Mitta Ror e Swara Verma", 200);
        let wrong = vec![t("w", "Sheesha", "Raj Mawar e AK Jatti", "2:59")];
        assert_eq!(pick_song(&v, &wrong, "x"), None);
        let right = vec![t("r", "Sheesha", "Swara Verma e Mitta Ror", "3:10")];
        assert_eq!(pick_song(&v, &right, "x").map(|t| t.id.as_str()), Some("r"));
        assert_eq!(artist_names("Shakira & Burna Boy, SPINALL").len(), 3);
    }

    #[test]
    fn reads_the_type_from_the_music_player() {
        let v = serde_json::json!({"videoDetails": {"musicVideoType": "MUSIC_VIDEO_TYPE_OMV", "title": "drop dead", "author": "Olivia Rodrigo", "lengthSeconds": "250"}});
        let i = parse_info(&v).unwrap();
        assert!(i.is_video());
        assert_eq!(i.length_sec, 250);
        let atv = serde_json::json!({"videoDetails": {"musicVideoType": "MUSIC_VIDEO_TYPE_ATV"}});
        assert!(!parse_info(&atv).unwrap().is_video());
        assert_eq!(parse_info(&serde_json::json!({})), None);
    }
}
