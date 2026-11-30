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

/// Quanto il brano può durare più del video: la versione del disco è spesso più lunga del
/// montaggio del videoclip (Africa: 4:31 il video, 4:56 il brano; NON METTERCI BECCO: 2:40 e
/// 3:03). Oltre il 20% (e almeno 30 s) è un'altra versione.
fn longer_tolerance(video_sec: u64) -> u64 {
    (video_sec / 5).max(30)
}

/// Parole dei titoli dei video che non fanno parte del titolo del brano: possono mancare nel brano.
const NOISE: [&str; 30] = [
    "official", "oficial", "ofical", "officiel", "officielle", "offizielles", "video", "music", "audio", "lyric", "lyrics", "lyrical", "visualizer", "visualiser",
    "visual", "performance", "mv", "hd", "4k", "8k", "clip", "videoclip", "ufficiale", "testo", "vevo", "full", "song", "new", "premiere", "explicit",
];

/// Parole che indicano un'altra incisione: tra parentesi restano nel titolo e devono esserci
/// anche nel brano ("Training Season (Live)" non è il brano dell'album).
const VERSION: [&str; 34] = [
    "remix", "rmx", "mix", "edit", "live", "vivo", "acoustic", "acustico", "acustica", "unplugged", "version", "versione", "cover", "slowed", "sped", "reverb",
    "nightcore", "instrumental", "strumentale", "karaoke", "extended", "session", "sessions", "demo", "medley", "mashup", "piano", "orchestral", "8d", "lofi",
    "boosted", "tribute", "rework", "bootleg",
];

#[derive(Clone, Debug, PartialEq)]
pub struct VideoInfo {
    pub kind: String,
    pub title: String,
    pub author: String,
    pub length_sec: u64,
    /// Copertina più grande data dal player (quadrata per i brani, fotogramma per i video).
    pub thumb: Option<String>,
}

impl VideoInfo {
    /// Videoclip o video di utenti: l'audio non è quello del disco.
    pub fn is_video(&self) -> bool {
        self.kind == "MUSIC_VIDEO_TYPE_OMV" || self.kind == "MUSIC_VIDEO_TYPE_UGC"
    }

    /// Puntata di un podcast: non è musica (fuori da statistiche e Wrapped).
    pub fn is_podcast(&self) -> bool {
        self.kind == "MUSIC_VIDEO_TYPE_PODCAST_EPISODE"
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
        thumb: d
            .pointer("/thumbnail/thumbnails")
            .and_then(Value::as_array)
            .and_then(|a| a.last())
            .and_then(|t| t.get("url"))
            .and_then(Value::as_str)
            .map(str::to_string),
    })
}

/// Nome del canale senza "VEVO", "- Topic", "Official", "Music", "TV" in fondo:
/// "Sfera Ebbasta VEVO" → "Sfera Ebbasta", "Marracash - Topic" → "Marracash".
pub fn clean_author(author: &str) -> String {
    let re = regex_lite::Regex::new(r"(?i)\s*(?:-\s*topic|vevo|official|officiel|ufficiale|music|tv)\s*$").unwrap();
    let mut a = author.trim().to_string();
    loop {
        let next = re.replace(&a, "").trim().to_string();
        if next == a || next.is_empty() {
            return a;
        }
        a = next;
    }
}

/// Copertine quadrate di YouTube Music (brani) contro i fotogrammi dei video (i.ytimg.com).
pub fn is_song_cover(url: &str) -> bool {
    url.contains("googleusercontent.com") || url.contains("ggpht.com")
}

/// Aspetto del brano `video_id` stesso: la sua copertina quadrata al posto del fotogramma.
fn self_look(video_id: &str, v: &VideoInfo, thumb: &str) -> Track {
    let size = regex_lite::Regex::new(r"=w(\d+)-h(\d+)[^/]*$").unwrap();
    let small = if size.is_match(thumb) { size.replace(thumb, "=w226-h226-l90-rj").to_string() } else { thumb.to_string() };
    Track { id: video_id.into(), title: v.title.clone(), artists: v.author.clone(), thumbnail: small, ..Default::default() }
}

/// Minuscole senza accenti, solo lettere e cifre di ogni alfabeto (i titoli in cirillico o thai
/// contano come gli altri).
pub(crate) fn normalize(text: &str) -> String {
    // I segni diacritici staccati ("C" + U+0327 invece di "Ç", come nel titolo di ÇOK GÜZEL
    // GÜLÜYORSUN) si tolgono, altrimenti diventano spazi e spezzano la parola.
    let joined: String = text.chars().filter(|c| !matches!(*c as u32, 0x300..=0x36F | 0x1AB0..=0x1AFF | 0x1DC0..=0x1DFF | 0x20D0..=0x20FF | 0xFE20..=0xFE2F)).collect();
    let folded = crate::sort::fold(&joined).to_lowercase();
    let cleaned: String = folded.chars().map(|c| if c.is_alphanumeric() { c } else { ' ' }).collect();
    cleaned.split_whitespace().collect::<Vec<_>>().join(" ")
}

fn tokens(text: &str) -> HashSet<String> {
    normalize(text).split(' ').filter(|t| !t.is_empty()).map(str::to_string).collect()
}

fn is_version(text: &str) -> bool {
    normalize(text).split(' ').any(|w| VERSION.contains(&w))
}

/// Titolo senza le parentesi che non indicano un'altra versione ("(Official Video)", "[4K]",
/// "(Visual)", "(Sanremo 2025)", "(Telugu)"), senza i pezzi dopo " | " (attori, regista, canale),
/// senza " ft. ..." e senza "Artista - " davanti quando l'artista è chi ha caricato il video.
fn clean_title(title: &str, author: &str) -> String {
    let re = regex_lite::Regex::new(r"[\(\[【「]([^\)\]】」]*)[\)\]】」]").unwrap();
    let t = re.replace_all(title, |c: &regex_lite::Captures| if is_version(&c[1]) { c[0].to_string() } else { String::new() }).to_string();
    let bar = regex_lite::Regex::new(r"\s*[|｜]\s*").unwrap();
    let mut segs = bar.split(&t);
    let main = segs.next().unwrap_or("").to_string();
    // "Postinho De Gasolina | Ao Vivo Em Goiânia": il pezzo con la versione resta.
    let extra: Vec<&str> = segs.filter(|s| is_version(s)).collect();
    let feat = regex_lite::Regex::new(r"(?i)\s+(?:feat\.?|ft\.?|featuring)\s.*$").unwrap();
    let mut parts: Vec<String> = main.split(" - ").map(|p| feat.replace(p, "").trim().to_string()).filter(|p| !p.is_empty()).collect();
    if parts.len() > 1 && !author.is_empty() && normalize(&parts[0]).contains(&normalize(author)) {
        parts.remove(0);
    }
    let mut out = parts.join(" - ");
    for e in extra {
        out.push(' ');
        out.push_str(e);
    }
    out.trim().to_string()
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
/// almeno un artista in comune e una durata non troppo più lunga del video.
pub fn pick_song<'a>(video: &VideoInfo, cands: &'a [Track], video_id: &str) -> Option<&'a Track> {
    let core = tokens(&strip_feat(&clean_title(&video.title, &video.author)));
    if core.is_empty() {
        return None;
    }
    let title_all = tokens(&video.title);
    let seed_all: HashSet<String> = title_all.union(&tokens(&video.author)).cloned().collect();
    let artists = artist_names(&video.author);
    cands.iter().find(|c| {
        if c.id == video_id {
            return false;
        }
        let ct = tokens(&strip_feat(&clean_title(&c.title, "")));
        let ca = tokens(&c.artists);
        // Le parole del titolo del video che il brano deve avere: non contano quelle di contorno
        // ("Rathinamo - Official Music Video") né il nome dell'artista ("K/DA - FIRESTARTER"
        // caricato da League of Legends). Se resta vuoto, si torna al titolo intero.
        let without_noise: HashSet<String> = core.iter().filter(|t| !NOISE.contains(&t.as_str())).cloned().collect();
        let without_artist: HashSet<String> = without_noise.iter().filter(|t| !ca.contains(*t)).cloned().collect();
        let required = [without_artist, without_noise, core.clone()].into_iter().find(|s| !s.is_empty()).unwrap_or_default();
        let same_title = !ct.is_empty() && required.iter().all(|t| ct.contains(t)) && ct.iter().all(|t| seed_all.contains(t) || ca.contains(t));
        // Artista in comune con chi ha caricato il video, oppure scritto nel titolo fuori dal nome
        // del brano ("Perdóname - La Factoría" caricato da panamamusic).
        let title_extra: HashSet<&String> = title_all.iter().filter(|t| !ct.contains(*t)).collect();
        let same_artist = artists.is_empty()
            || artists.iter().any(|n| n.iter().all(|t| ca.contains(t)))
            || artist_names(&c.artists).iter().any(|n| n.iter().all(|t| title_extra.contains(t)));
        let d = c.duration_sec();
        let length_ok = video.length_sec == 0 || d == 0 || d <= video.length_sec + longer_tolerance(video.length_sec);
        same_title && same_artist && length_ok
    })
}

/// Il risultato principale di YouTube Music è spesso il videoclip, che non sta tra i Brani:
/// al suo posto il brano con lo stesso titolo e artista (None se è già un brano o non c'è).
pub fn top_song<'a>(top: &Track, songs: &'a [Track]) -> Option<&'a Track> {
    if songs.iter().any(|s| s.id == top.id) {
        return None;
    }
    let info = VideoInfo { kind: "MUSIC_VIDEO_TYPE_OMV".into(), title: top.title.clone(), author: top.artists.clone(), length_sec: top.duration_sec(), thumb: None };
    pick_song(&info, songs, &top.id)
}

/// Scambi appena decisi (ID del video, brano), da mostrare: l'interfaccia li raccoglie con
/// `take_looks` e mette copertina e durata del brano al posto di quelle del videoclip.
static LOOKS: Mutex<Vec<(String, Track)>> = Mutex::new(Vec::new());

pub fn take_looks() -> Vec<(String, Track)> {
    std::mem::take(&mut *LOOKS.lock().unwrap())
}

/// Puntate di podcast riconosciute dal player: la finestra le segna in libreria (`take_podcasts`).
static PODCASTS: Mutex<Vec<String>> = Mutex::new(Vec::new());

pub fn take_podcasts() -> Vec<String> {
    std::mem::take(&mut *PODCASTS.lock().unwrap())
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
        if info.is_podcast() {
            diag::log(format!("{video_id} è una puntata di podcast: fuori da statistiche e Wrapped"));
            PODCASTS.lock().unwrap().push(video_id.to_string());
        }
        if !info.is_video() {
            if let Some(t) = info.thumb.as_deref().filter(|t| is_song_cover(t)) {
                // Già un brano: copertina quadrata al posto del fotogramma 480x360 di i.ytimg.com
                // che hanno libreria e playlist importate.
                LOOKS.lock().unwrap().push((video_id.to_string(), self_look(video_id, &info, t)));
            }
        }
        let swap = if info.is_video() {
            // Più tentativi (come Android 1.24): titolo pulito con chi ha caricato il video, poi col
            // nome dell'artista senza "VEVO"/"Official"/"- Topic", poi senza feat, poi il titolo da solo.
            let clean = clean_title(&info.title, &info.author);
            let author = clean_author(&info.author);
            let mut queries: Vec<String> = Vec::new();
            for q in [format!("{clean} {}", info.author), format!("{clean} {author}"), format!("{} {author}", strip_feat(&clean)), clean.clone()] {
                let q = q.trim().to_string();
                if !q.is_empty() && !queries.contains(&q) {
                    queries.push(q);
                }
            }
            let mut first: Vec<Track> = Vec::new();
            let mut found: Option<Track> = None;
            for (n, q) in queries.iter().enumerate() {
                let cands = match (YtMusic { it }).search_songs(q, 10) {
                    Ok(c) => c,
                    Err(e) => {
                        diag::log(format!("Ricerca del brano per {video_id} non riuscita: {e}"));
                        if n == 0 {
                            return None;
                        }
                        break;
                    }
                };
                found = pick_song(&info, &cands, video_id).cloned();
                if first.is_empty() {
                    first = cands;
                }
                if found.is_some() {
                    break;
                }
            }
            match found {
                Some(t) => {
                    diag::log(format!(
                        "{video_id} è un video ({}, {} s): uso il brano {} \"{}\" di {} ({})",
                        info.kind, info.length_sec, t.id, t.title, t.artists, t.duration
                    ));
                    Some(t)
                }
                None => {
                    let seen: Vec<String> = first.iter().take(3).map(|t| format!("\"{}\" di {} ({})", t.title, t.artists, t.duration)).collect();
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
        VideoInfo { kind: "MUSIC_VIDEO_TYPE_OMV".into(), title: title.into(), author: author.into(), length_sec: len, thumb: None }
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
    fn clean_author_drops_channel_suffixes() {
        assert_eq!(clean_author("Sfera Ebbasta VEVO"), "Sfera Ebbasta");
        assert_eq!(clean_author("Marracash - Topic"), "Marracash");
        assert_eq!(clean_author("Lazza Official Music"), "Lazza");
        assert_eq!(clean_author("Music"), "Music");
        assert_eq!(clean_author("Shiva"), "Shiva");
    }

    #[test]
    fn song_covers_are_recognised_and_resized() {
        assert!(is_song_cover("https://lh3.googleusercontent.com/abc=w544-h544-l90-rj"));
        assert!(!is_song_cover("https://i.ytimg.com/vi/x/hqdefault.jpg"));
        let v = VideoInfo { kind: "MUSIC_VIDEO_TYPE_ATV".into(), title: "T".into(), author: "A".into(), length_sec: 200, thumb: None };
        let t = self_look("id1", &v, "https://lh3.googleusercontent.com/abc=w544-h544-l90-rj");
        assert_eq!(t.thumbnail, "https://lh3.googleusercontent.com/abc=w226-h226-l90-rj");
        assert!(t.duration.is_empty());
        let info = parse_info(&serde_json::json!({"videoDetails": {"musicVideoType": "MUSIC_VIDEO_TYPE_ATV", "title": "T", "author": "A", "lengthSeconds": "200",
            "thumbnail": {"thumbnails": [{"url": "small"}, {"url": "https://lh3.googleusercontent.com/big=w544-h544"}]}}})).unwrap();
        assert_eq!(info.thumb.as_deref(), Some("https://lh3.googleusercontent.com/big=w544-h544"));
    }

    #[test]
    fn cleans_video_titles_and_rejects_longer_versions() {
        let cands = vec![t("a", "drop dead", "Olivia Rodrigo", "3:23"), t("b", "drop dead (extended)", "Olivia Rodrigo", "6:30")];
        let v = omv("Olivia Rodrigo - drop dead (Official Music Video)", "Olivia Rodrigo", 250);
        assert_eq!(clean_title(&v.title, &v.author), "drop dead");
        assert_eq!(pick_song(&v, &cands, "x").map(|t| t.id.as_str()), Some("a"));
        // Un brano molto più lungo del video è un'altra versione.
        let long = vec![t("c", "drop dead", "Olivia Rodrigo", "5:30")];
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

    /// Casi veri dal diagnostics.log del 28/11/2026: video, primi brani trovati, brano giusto.
    #[test]
    fn swaps_real_videos_that_were_kept() {
        let id = |v: VideoInfo, c: Vec<Track>| pick_song(&v, &c, "x").map(|t| t.id.clone());
        // Il brano del disco dura più del montaggio del video.
        assert_eq!(id(omv("Africa", "Toto", 271), vec![t("a", "Africa", "Toto", "4:56"), t("r", "Rosanna", "Toto", "5:32")]), Some("a".into()));
        assert_eq!(id(omv("NON METTERCI BECCO", "Sfera Ebbasta e Shiva", 160), vec![t("n", "NON METTERCI BECCO", "Sfera Ebbasta e Shiva", "3:03")]), Some("n".into()));
        let dh = "DHURANDHAR THE REVENGE (Official Playlist): Ranveer Singh | Aditya Dhar | Shashwat Sachdev";
        assert_eq!(
            id(omv("Vaari Jaavan", dh, 220), vec![t("v", "Vaari Jaavan (From \"Dhurandhar The Revenge\") (con Reble)", "Shashwat Sachdev, Jyoti Nooran e Jasmine Sandlas", "4:10")]),
            Some("v".into())
        );
        // Parentesi che non sono un'altra versione.
        assert_eq!(id(omv("TU MI HAI CAPITO (Visual)", "Madame e Sfera Ebbasta", 212), vec![t("m", "TU MI HAI CAPITO", "Madame e Sfera Ebbasta", "3:32")]), Some("m".into()));
        assert_eq!(id(omv("La Mia Parola (Sanremo 2025)", "Shablo, Guè e Joshua", 170), vec![t("p", "La Mia Parola", "Shablo, Guè, Joshua e Tormento", "2:51")]), Some("p".into()));
        assert_eq!(id(omv("Gabriela (Performance)", "KATSEYE", 198), vec![t("g", "Gabriela", "KATSEYE", "3:18")]), Some("g".into()));
        assert_eq!(
            id(omv("Yeshanagula", "Singer Prabha, Jangi Reddy, Anirudh Ravichander e Kasarla Shyam", 204), vec![t("y", "Yeshanagula (From \"The Paradise\") (Telugu)", "Anirudh Ravichander, Singer Prabha", "3:09")]),
            Some("y".into())
        );
        assert_eq!(
            id(omv("All I Want for Christmas Is You (Make My Wish Come True Edition)", "Mariah Carey", 243), vec![t("c", "All I Want for Christmas Is You", "Mariah Carey", "4:02")]),
            Some("c".into())
        );
        // Artista nel titolo, caricato da un altro canale.
        assert_eq!(
            id(
                omv("K/DA - FIRESTARTER ft. MIYEON and SOYEON of i-dle, Sophie Powers, Mimi Webb (Official Music Video)", "League of Legends", 207),
                vec![t("k", "FIRESTARTER (con Sophie Powers, MIYEON e SOYEON)", "K/DA, League of Legends, i-dle e Mimi Webb", "3:08")]
            ),
            Some("k".into())
        );
        assert_eq!(
            id(omv("Perdóname - La Factoría ft. Eddy Lover (Video Ofical HD)", "panamamusic", 226), vec![t("f", "Perdóname", "LA FACTORIA e Eddy Lover", "4:03")]),
            Some("f".into())
        );
        assert_eq!(
            id(omv("Aeroplane Lyric Video | SCENE | Suriya | Sushin Shyam", "Rajpriyan, Sushin Shyam e Gana Bala", 151), vec![t("e", "Aeroplane (From \"Scene\")", "Sushin Shyam, Gana Bala e Rajpriyan", "2:28")]),
            Some("e".into())
        );
        // Lettere con il segno staccato (C + U+0327).
        assert_eq!(id(omv("C\u{327}OK GU\u{308}ZEL GU\u{308}LU\u{308}YORSUN", "Blok3 e Poizi", 241), vec![t("t", "Çok Güzel Gülüyorsun", "BLOK3 e Poizi", "4:01")]), Some("t".into()));
        assert_eq!(normalize("C\u{327}OK"), "cok");
    }

    #[test]
    fn keeps_videos_of_other_versions() {
        let id = |v: VideoInfo, c: Vec<Track>| pick_song(&v, &c, "x").map(|t| t.id.clone());
        // Live, session e remix non diventano il brano dell'album.
        let ts = vec![t("l", "Training Season (Live from the Royal Albert Hall)", "Dua Lipa", "3:41"), t("s", "Training Season", "Dua Lipa", "3:30")];
        assert_eq!(id(omv("Training Season (Live)", "Dua Lipa", 214), ts), None);
        assert_eq!(id(omv("GAVIN:D x Violette Wautier - อย่ามากกว่าฉันก็พอ [IN MY ROOM SESSION]", "GAVIN:D", 227), vec![t("j", "อย่ามากกว่าฉันก็พอ (Jealous)", "GAVIN:D", "4:03")]), None);
        assert_eq!(id(omv("KALYANI (Remix)", "Vedan", 200), vec![t("k", "KALYANI", "Vedan", "3:20")]), None);
        assert_eq!(id(omv("Postinho De Gasolina | Ao Vivo Em Goiânia", "João Gustavo e Murilo", 149), vec![t("p", "Postinho de Gasolina", "João Gustavo e Murilo", "2:24")]), None);
        // Un medley non è uno dei due brani.
        assert_eq!(id(omv("La Diabla/Mi Santa (Official Video)", "Romeo Santos", 351), vec![t("d", "La Diabla", "Romeo Santos", "4:00")]), None);
        // Il nome dell'artista uguale al titolo non basta ("the weekend" di Hong kong).
        assert_eq!(id(omv("Hong Kong", "The Weeknd", 223), vec![t("h", "the weekend", "Hong kong", "3:00")]), None);
        // Canale di raccolte senza l'artista nel titolo: niente scambio.
        assert_eq!(id(omv("Dhodhi Pe Nimbu", "New Releases - Bhojpuri Songs Hitlist", 171), vec![t("b", "Dhodhi Pe Nimbu", "Chintu Raja", "2:53")]), None);
        // Molto più lungo del video (Tu Mil Jaaye: 3:43 il video, 5:16 il brano con Ed Sheeran).
        assert_eq!(
            id(omv("Tu Mil Jaaye", "Arijit Singh, Madhubanti Bagchi, Sachin-Jigar e Kumaar", 223), vec![t("u", "Tu Mil Jaaye (From \"KING\")", "Sachin-Jigar, Ed Sheeran, Arijit Singh", "5:16")]),
            None
        );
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
