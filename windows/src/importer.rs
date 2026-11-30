//! Importazione di playlist pubbliche senza account (porting di PlaylistImporter.kt).
//! - YouTube: la playlist letta da YouTube Music (tutte le pagine).
//! - Spotify: pagina embed pubblica (nome e primi 100 brani), poi l'elenco completo con il token
//!   anonimo dell'embed; ogni brano si cerca su YouTube Music e si sceglie l'abbinamento migliore.

use std::collections::{HashMap, HashSet};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

use serde_json::Value;

use crate::innertube::{InnerTube, ItError};
use crate::library::SkippedRow;
use crate::queue::Track;
use crate::ytmusic::{YtError, YtMusic};
use crate::i18n::tr;

const BROWSER_UA: &str = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0";
const SPOTIFY_PAGE: usize = 100;
const BASE62: &str = "0123456789abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ";
pub(crate) const UNWANTED: [&str; 10] = ["karaoke", "cover", "live", "remix", "sped up", "slowed", "nightcore", "8d", "instrumental", "reverb"];

#[derive(Clone, Debug, Default)]
pub struct Progress {
    pub source: &'static str,
    pub title: String,
    pub processed: usize,
    pub total: usize,
    pub matched: usize,
    pub label: String,
}

#[derive(Debug)]
pub struct ImportResult {
    pub name: String,
    pub source: &'static str,
    pub url: String,
    pub tracks: Vec<Track>,
    pub skipped: Vec<SkippedRow>,
}

#[derive(Clone, Debug)]
struct Seed {
    title: String,
    /// Primi due artisti separati da spazio: per la ricerca.
    artist: String,
    duration_sec: u64,
    display_artist: String,
    uri: String,
}

struct Parsed {
    name: String,
    tracks: Vec<Seed>,
    dropped: Vec<SkippedRow>,
    token: Option<String>,
}

fn skip(label: impl Into<String>, reason: impl Into<String>) -> SkippedRow {
    SkippedRow { label: label.into(), reason: reason.into(), count: 1 }
}

pub fn spotify_playlist_id(url: &str) -> Option<String> {
    let re = regex_lite::Regex::new(r"open\.spotify\.com/(?:intl-[a-z]{2}(?:-[a-zA-Z]{2})?/)?(?:embed/)?playlist/([A-Za-z0-9]{10,})").ok()?;
    let re2 = regex_lite::Regex::new(r"spotify:playlist:([A-Za-z0-9]{10,})").ok()?;
    re.captures(url).or_else(|| re2.captures(url)).and_then(|c| c.get(1)).map(|m| m.as_str().to_string())
}

pub fn is_youtube_playlist(url: &str) -> bool {
    let l = url.to_lowercase();
    (l.contains("youtube.com") || l.contains("youtu.be")) && l.contains("list=")
}

pub(crate) fn youtube_list_id(url: &str) -> Option<String> {
    let fixed = if url.contains("://") { url.to_string() } else { format!("https://{url}") };
    let u = url::Url::parse(&fixed).ok()?;
    u.query_pairs().find(|(k, _)| k == "list").map(|(_, v)| v.to_string()).filter(|v| !v.is_empty())
}

/// Id base62 di Spotify → gid esadecimale di 32 cifre usato dai metadati.
pub fn spotify_gid(base62: &str) -> Option<String> {
    let mut n: u128 = 0;
    for c in base62.chars() {
        let d = BASE62.find(c)? as u128;
        n = n.checked_mul(62)?.checked_add(d)?;
    }
    Some(format!("{n:032x}"))
}

pub(crate) fn strip_feat(title: &str) -> String {
    let a = regex_lite::Regex::new(r"(?i)\s*[\(\[](feat\.?|ft\.?|featuring|with|con|from)\b[^\)\]]*[\)\]]").map(|r| r.replace_all(title, "").to_string()).unwrap_or_else(|_| title.into());
    regex_lite::Regex::new(r"(?i)\s+-\s+.*(remaster|version|edit).*$").map(|r| r.replace_all(&a, "").to_string()).unwrap_or(a).trim().to_string()
}

pub(crate) fn normalize(text: &str) -> String {
    let folded = crate::sort::fold(text);
    let cleaned: String = folded.chars().map(|c| if c.is_ascii_lowercase() || c.is_ascii_digit() || c == ' ' { c } else { ' ' }).collect();
    cleaned.split_whitespace().collect::<Vec<_>>().join(" ")
}

pub(crate) fn tokens(text: &str) -> HashSet<String> {
    normalize(text).split(' ').filter(|t| t.len() > 1 || (!t.is_empty() && t.chars().all(|c| c.is_ascii_digit()))).map(str::to_string).collect()
}

fn score(cand: &Track, seed: &Seed, seed_title: &HashSet<String>, seed_artist: &HashSet<String>, seed_norm: &str) -> f64 {
    let cand_text = normalize(&format!("{} {}", cand.title, cand.artists));
    let cand_tokens = tokens(&cand_text);
    if seed_title.is_empty() {
        return 0.0;
    }
    let title_overlap = seed_title.iter().filter(|t| cand_tokens.contains(*t)).count() as f64 / seed_title.len() as f64;
    let artist_overlap = if seed_artist.is_empty() { 0.5 } else { seed_artist.iter().filter(|t| cand_tokens.contains(*t)).count() as f64 / seed_artist.len() as f64 };
    let cd = cand.duration_sec();
    let duration_score = if seed.duration_sec == 0 || cd == 0 {
        0.5
    } else {
        let diff = cd.abs_diff(seed.duration_sec);
        let tol = 15u64.max(seed.duration_sec / 10);
        if diff <= 3 {
            1.0
        } else if diff <= tol {
            1.0 - diff as f64 / (tol * 2) as f64
        } else if diff <= tol * 3 {
            0.1
        } else {
            -1.0
        }
    };
    let pc = format!(" {cand_text} ");
    let ps = format!(" {seed_norm} ");
    let penalty = UNWANTED.iter().filter(|u| pc.contains(&format!(" {u} ")) && !ps.contains(&format!(" {u} "))).count() as f64 * 0.6;
    if title_overlap < 0.5 {
        return 0.0;
    }
    title_overlap * 2.0 + artist_overlap * 1.2 + duration_score * 1.5 - penalty
}

fn best_match(candidates: Vec<Track>, seed: &Seed) -> Option<Track> {
    let st = tokens(&strip_feat(&seed.title));
    let sa = tokens(&seed.artist);
    let sn = normalize(&seed.title);
    candidates
        .into_iter()
        .map(|c| {
            let s = score(&c, seed, &st, &sa, &sn);
            (c, s)
        })
        .filter(|(_, s)| *s > 0.0)
        .max_by(|a, b| a.1.partial_cmp(&b.1).unwrap_or(std::cmp::Ordering::Equal))
        .map(|(c, _)| c)
}

fn sleep_cancellable(ms: u64, cancel: &AtomicBool) -> bool {
    let mut left = ms;
    while left > 0 {
        if cancel.load(Ordering::Relaxed) {
            return false;
        }
        let step = left.min(100);
        std::thread::sleep(Duration::from_millis(step));
        left -= step;
    }
    !cancel.load(Ordering::Relaxed)
}

pub fn import(it: &InnerTube, url: &str, cancel: &AtomicBool, mut progress: impl FnMut(Progress)) -> Result<ImportResult, String> {
    let url = url.trim();
    if let Some(id) = spotify_playlist_id(url) {
        import_spotify(it, url, &id, cancel, &mut progress)
    } else if is_youtube_playlist(url) {
        import_youtube(it, url, &mut progress)
    } else {
        Err(tr("Link non riconosciuto. Inserisci un URL playlist di YouTube o Spotify.").into())
    }
}

fn yt_err(e: YtError) -> String {
    match e {
        YtError::Net(ItError::BotCheck) => tr("YouTube chiede una verifica anti-bot: riprova tra qualche minuto.").into(),
        YtError::Net(ItError::Network(_)) => tr("Connessione assente o instabile.").into(),
        YtError::Net(e) => tf!("YouTube non ha risposto ({e})."; e = e),
        YtError::Missing(m) => m.into(),
    }
}

fn import_youtube(it: &InnerTube, url: &str, progress: &mut impl FnMut(Progress)) -> Result<ImportResult, String> {
    let list = youtube_list_id(url).ok_or(tr("Link non riconosciuto. Inserisci un URL playlist di YouTube o Spotify."))?;
    if list.starts_with("RD") && !list.starts_with("RDCLAK") {
        return Err(tr("I Mix automatici di YouTube non si possono importare: usa una playlist normale.").into());
    }
    progress(Progress { source: "YouTube", title: tr("Lettura playlist…").into(), ..Default::default() });
    let page = YtMusic { it }
        .playlist(&list, None, usize::MAX, |name, n| {
            progress(Progress { source: "YouTube", title: name.into(), processed: n, total: 0, matched: n, label: tf!("Pagine lette: {n} brani"; n = n) })
        })
        .map_err(yt_err)?;
    if page.tracks.is_empty() {
        return Err(tr("La playlist è vuota o non è pubblica.").into());
    }
    let skipped = page.skipped.into_iter().map(|s| SkippedRow { label: s.label, reason: s.reason, count: s.count }).collect();
    Ok(ImportResult { name: page.title, source: "youtube", url: url.into(), tracks: page.tracks, skipped })
}

fn http_text(http: &ureq::Agent, url: &str, token: Option<&str>) -> Result<(u16, String), String> {
    let mut req = http.get(url).header("User-Agent", BROWSER_UA).header("Accept-Language", "it-IT,it;q=0.9,en;q=0.8");
    if let Some(t) = token {
        req = req.header("Authorization", &format!("Bearer {t}", t = t)).header("Accept", "application/json");
    }
    let mut r = req.call().map_err(|_| tr("Connessione assente o instabile.").to_string())?;
    let code = r.status().as_u16();
    let body = r.body_mut().with_config().limit(32 * 1024 * 1024).read_to_string().map_err(|_| tr("Risposta Spotify non leggibile").to_string())?;
    Ok((code, body))
}

fn spotify_json(http: &ureq::Agent, url: &str, token: &str) -> Result<Value, String> {
    let (code, body) = http_text(http, url, Some(token))?;
    if !(200..300).contains(&code) {
        return Err(tf!("Spotify ha risposto HTTP {code}"; code = code));
    }
    serde_json::from_str(&body).map_err(|_| tr("Risposta Spotify non leggibile").into())
}

fn find_with_key<'a>(v: &'a Value, key: &str) -> Option<&'a Value> {
    match v {
        Value::Object(m) => {
            if m.contains_key(key) {
                Some(v)
            } else {
                m.values().find_map(|x| find_with_key(x, key))
            }
        }
        Value::Array(a) => a.iter().find_map(|x| find_with_key(x, key)),
        _ => None,
    }
}

pub const SPOTIFY_NOT_PUBLIC: &str = "Spotify non mostra questa playlist senza il tuo account: è privata o creata solo per te. In Spotify aprila, tocca ⋯ e scegli \"Rendi pubblica\" (o copiala in una tua playlist pubblica), poi riprova.";

fn parse_next_data(json: &str) -> Result<Parsed, String> {
    let root: Value = serde_json::from_str(json).map_err(|_| tr("Formato della pagina Spotify cambiato: dati non trovati"))?;
    // Playlist privata o creata solo per l'account (Daily Mix, Discover Weekly): la pagina
    // risponde 200 ma con status 404 dentro, e non ha l'elenco dei brani.
    if root.pointer("/props/pageProps/status").and_then(Value::as_i64) == Some(404) {
        return Err(tr(SPOTIFY_NOT_PUBLIC).into());
    }
    let entity = root
        .pointer("/props/pageProps/state/data/entity")
        .or_else(|| find_with_key(&root, "trackList"))
        .ok_or(tr("Formato della pagina Spotify cambiato: elenco brani assente"))?;
    let s = |v: &Value, k: &str| v.get(k).and_then(Value::as_str).unwrap_or("").to_string();
    let mut name = s(entity, "name");
    if name.trim().is_empty() {
        name = s(entity, "title");
    }
    if name.trim().is_empty() {
        name = tr("Playlist Spotify").into();
    }
    let token = root.pointer("/props/pageProps/state/settings/session/accessToken").and_then(Value::as_str).filter(|t| !t.trim().is_empty()).map(str::to_string);
    let tracks = entity
        .get("trackList")
        .and_then(Value::as_array)
        .map(|a| a.as_slice())
        .unwrap_or(&[])
        .iter()
        .filter_map(|item| {
            let title = s(item, "title").trim().to_string();
            if title.is_empty() {
                return None;
            }
            let artists: Vec<String> = s(item, "subtitle").replace('\u{a0}', " ").split(',').map(|a| a.trim().to_string()).filter(|a| !a.is_empty()).collect();
            Some(Seed {
                title,
                artist: artists.iter().take(2).cloned().collect::<Vec<_>>().join(" "),
                duration_sec: item.get("duration").and_then(Value::as_u64).unwrap_or(0) / 1000,
                display_artist: artists.join(", "),
                uri: s(item, "uri"),
            })
        })
        .collect();
    Ok(Parsed { name, tracks, dropped: Vec::new(), token })
}

fn fetch_embed(http: &ureq::Agent, id: &str) -> Result<Parsed, String> {
    let (code, html) = http_text(http, &format!("https://open.spotify.com/embed/playlist/{id}"), None)?;
    if code == 404 {
        return Err(tr("Playlist Spotify inesistente o privata").into());
    }
    if !(200..300).contains(&code) {
        return Err(tf!("Spotify ha risposto HTTP {code}"; code = code));
    }
    let re = regex_lite::Regex::new(r#"(?s)<script id="__NEXT_DATA__" type="application/json">(.*?)</script>"#).map_err(|e| e.to_string())?;
    let json = re.captures(&html).and_then(|c| c.get(1)).ok_or(tr("Formato della pagina Spotify cambiato: dati non trovati"))?;
    parse_next_data(json.as_str())
}

fn non_track_skip(uri: &str) -> SkippedRow {
    if let Some(rest) = uri.strip_prefix("spotify:local:") {
        let parts: Vec<String> = rest.split(':').map(|p| url::form_urlencoded::parse(format!("x={p}").as_bytes()).next().map(|(_, v)| v.trim().to_string()).unwrap_or_default()).collect();
        let artist = parts.first().cloned().unwrap_or_default();
        let title = parts.get(2).cloned().unwrap_or_default();
        let label = [artist, title].into_iter().filter(|s| !s.is_empty()).collect::<Vec<_>>().join(" – ");
        return skip(if label.is_empty() { tr("File locale").into() } else { label }, tr("file locale di Spotify"));
    }
    if uri.starts_with("spotify:episode:") {
        return skip(tf!("Episodio {}", uri.rsplit(':').next().unwrap_or("")), tr("episodio di podcast"));
    }
    skip(uri, tr("voce non supportata"))
}

fn fetch_track(http: &ureq::Agent, uri: &str, token: &str) -> Option<Seed> {
    let gid = spotify_gid(uri.rsplit(':').next()?)?;
    let j = spotify_json(http, &format!("https://spclient.wg.spotify.com/metadata/4/track/{gid}?market=from_token"), token).ok()?;
    let title = j.get("name").and_then(Value::as_str).unwrap_or("").trim().to_string();
    if title.is_empty() {
        return None;
    }
    let artists: Vec<String> = j
        .get("artist")
        .and_then(Value::as_array)
        .map(|a| a.iter().filter_map(|x| x.get("name").and_then(Value::as_str)).map(|s| s.trim().to_string()).filter(|s| !s.is_empty()).collect())
        .unwrap_or_default();
    Some(Seed {
        title,
        artist: artists.iter().take(2).cloned().collect::<Vec<_>>().join(" "),
        duration_sec: j.get("duration").and_then(Value::as_u64).unwrap_or(0) / 1000,
        display_artist: artists.join(", "),
        uri: uri.into(),
    })
}

fn fetch_all(http: &ureq::Agent, id: &str, embed: &Parsed, progress: &mut impl FnMut(usize, usize)) -> Result<(Vec<Seed>, Vec<SkippedRow>), String> {
    let token = embed.token.as_deref().ok_or(tr("Token Spotify assente"))?;
    let mut uris: Vec<String> = Vec::new();
    let mut total = usize::MAX;
    while uris.len() < total {
        let page = spotify_json(http, &format!("https://spclient.wg.spotify.com/playlist/v2/playlist/{id}?from={}&length={SPOTIFY_PAGE}", uris.len()), token)?;
        total = page.get("length").and_then(Value::as_u64).unwrap_or(0) as usize;
        let items = page.pointer("/contents/items").and_then(Value::as_array).cloned().unwrap_or_default();
        if items.is_empty() {
            break;
        }
        uris.extend(items.iter().map(|i| i.get("uri").and_then(Value::as_str).unwrap_or("").to_string()));
    }
    let known: HashMap<&str, &Seed> = embed.tracks.iter().filter(|s| !s.uri.is_empty()).map(|s| (s.uri.as_str(), s)).collect();
    let track_uris: Vec<&String> = uris.iter().filter(|u| u.starts_with("spotify:track:")).collect();
    let not_tracks: Vec<SkippedRow> = uris.iter().filter(|u| !u.is_empty() && !u.starts_with("spotify:track:")).map(|u| non_track_skip(u)).collect();
    if track_uris.len() <= known.len() {
        return Ok((embed.tracks.clone(), not_tracks));
    }
    let missing: Vec<&String> = track_uris.iter().copied().filter(|u| !known.contains_key(u.as_str())).collect();
    let mut fetched: HashMap<String, Seed> = HashMap::new();
    let mut done = known.len();
    // Sei richieste alla volta, come il semaforo di Android.
    for chunk in missing.chunks(6) {
        let got: Vec<(String, Option<Seed>)> = std::thread::scope(|s| {
            let hs: Vec<_> = chunk.iter().map(|u| s.spawn(move || ((*u).clone(), fetch_track(http, u, token)))).collect();
            hs.into_iter().filter_map(|h| h.join().ok()).collect()
        });
        for (u, seed) in got {
            done += 1;
            if let Some(sd) = seed {
                fetched.insert(u, sd);
            }
        }
        progress(done, track_uris.len());
    }
    let mut unread = Vec::new();
    let mut seeds = Vec::new();
    for u in &track_uris {
        match known.get(u.as_str()).map(|s| (*s).clone()).or_else(|| fetched.get(u.as_str()).cloned()) {
            Some(s) => seeds.push(s),
            None => unread.push(skip(tf!("Brano Spotify {}", u.rsplit(':').next().unwrap_or("")), tr("dati del brano non letti da Spotify"))),
        }
    }
    Ok((seeds, not_tracks.into_iter().chain(unread).collect()))
}

fn search_with_backoff(yt: &YtMusic, query: &str, cancel: &AtomicBool) -> Option<Vec<Track>> {
    for attempt in 0..3u64 {
        match yt.search_songs(query, 8) {
            Ok(v) => return Some(v),
            Err(YtError::Net(ItError::BotCheck)) => {
                if !sleep_cancellable(4000 * (attempt + 1), cancel) {
                    return None;
                }
            }
            Err(_) => {
                if !sleep_cancellable(800, cancel) {
                    return None;
                }
            }
        }
    }
    None
}

fn import_spotify(it: &InnerTube, url: &str, id: &str, cancel: &AtomicBool, progress: &mut impl FnMut(Progress)) -> Result<ImportResult, String> {
    progress(Progress { source: "Spotify", title: tr("Lettura playlist…").into(), ..Default::default() });
    let embed = fetch_embed(&it.http, id)?;
    if embed.tracks.is_empty() {
        return Err(tr("La playlist Spotify è vuota o non pubblica").into());
    }
    let name = embed.name.clone();
    let (seeds, dropped) = match fetch_all(&it.http, id, &embed, &mut |done, total| {
        progress(Progress { source: "Spotify", title: name.clone(), processed: 0, total, matched: 0, label: tf!("Lettura brani: {done} di {total}"; done = done, total = total) })
    }) {
        Ok(x) => x,
        Err(e) => {
            crate::diag::log(format!("Elenco completo Spotify non letto: {e}"));
            let dropped = if embed.tracks.len() >= SPOTIFY_PAGE {
                vec![SkippedRow { label: tf!("Brani dopo il {SPOTIFY_PAGE}°"; SPOTIFY_PAGE = SPOTIFY_PAGE), reason: tr("elenco completo Spotify non letto: riprova più tardi").into(), count: 0 }]
            } else {
                Vec::new()
            };
            (embed.tracks.clone(), dropped)
        }
    };
    let yt = YtMusic { it };
    let mut matched: Vec<Track> = Vec::new();
    let mut skipped = dropped;
    let mut label_by_id: HashMap<String, String> = HashMap::new();
    for (i, seed) in seeds.iter().enumerate() {
        if cancel.load(Ordering::Relaxed) {
            return Err(tr("Importazione annullata").into());
        }
        let label = format!("{} – {}", seed.display_artist, seed.title);
        progress(Progress { source: "Spotify", title: name.clone(), processed: i, total: seeds.len(), matched: matched.len(), label: label.clone() });
        let query = format!("{} {}", seed.artist, strip_feat(&seed.title)).trim().to_string();
        let m = search_with_backoff(&yt, &query, cancel).and_then(|c| best_match(c, seed));
        match m {
            None => skipped.push(skip(&label, tr("non trovato su YouTube"))),
            Some(t) => match label_by_id.get(&t.id) {
                Some(same) => skipped.push(skip(&label, if *same == label { tr("doppione nella playlist").to_string() } else { tf!("abbinato allo stesso video di «{same}»"; same = same) })),
                None => {
                    label_by_id.insert(t.id.clone(), label);
                    // Titolo e artista puliti di Spotify, non quelli del video.
                    let mut t = t;
                    if !seed.title.trim().is_empty() {
                        t.title = seed.title.clone();
                    }
                    if !seed.display_artist.trim().is_empty() {
                        t.artists = seed.display_artist.clone();
                    }
                    matched.push(t);
                }
            },
        }
        if !sleep_cancellable(350 + fastrand::u64(0..300), cancel) {
            return Err(tr("Importazione annullata").into());
        }
    }
    if matched.is_empty() {
        return Err(tr("Nessun brano trovato su YouTube").into());
    }
    progress(Progress { source: "Spotify", title: name.clone(), processed: seeds.len(), total: seeds.len(), matched: matched.len(), label: tr("Completato").into() });
    Ok(ImportResult { name, source: "spotify", url: url.into(), tracks: matched, skipped })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn links_and_ids() {
        assert_eq!(spotify_playlist_id("https://open.spotify.com/intl-it/playlist/37i9dQZF1DXcBWIGoYBM5M?si=x").as_deref(), Some("37i9dQZF1DXcBWIGoYBM5M"));
        assert_eq!(spotify_playlist_id("spotify:playlist:37i9dQZF1DXcBWIGoYBM5M").as_deref(), Some("37i9dQZF1DXcBWIGoYBM5M"));
        assert!(spotify_playlist_id("https://open.spotify.com/album/abc").is_none());
        assert!(is_youtube_playlist("https://music.youtube.com/playlist?list=PLx"));
        assert!(!is_youtube_playlist("https://youtube.com/watch?v=x"));
        assert_eq!(youtube_list_id("youtube.com/watch?v=a&list=PL123&index=2").as_deref(), Some("PL123"));
        // Si verifica il giro inverso gid → base62.
        let gid = spotify_gid("6rqhFgbbKwnb9MLmUQDhG6").unwrap();
        assert_eq!(gid.len(), 32);
        let n = u128::from_str_radix(&gid, 16).unwrap();
        let mut back = String::new();
        let mut x = n;
        while x > 0 {
            back.insert(0, BASE62.as_bytes()[(x % 62) as usize] as char);
            x /= 62;
        }
        assert_eq!(back, "6rqhFgbbKwnb9MLmUQDhG6");
        assert!(spotify_gid("a!b").is_none());
    }

    #[test]
    fn matching_prefers_original_and_right_length() {
        let seed = Seed { title: "Blinding Lights".into(), artist: "The Weeknd".into(), duration_sec: 200, display_artist: "The Weeknd".into(), uri: String::new() };
        let mk = |id: &str, title: &str, dur: &str| Track { id: id.into(), title: title.into(), artists: "The Weeknd".into(), duration: dur.into(), ..Default::default() };
        let c = vec![mk("live", "Blinding Lights (Live)", "3:21"), mk("ok", "Blinding Lights", "3:20"), mk("long", "Blinding Lights", "9:00"), mk("other", "Save Your Tears", "3:35")];
        assert_eq!(best_match(c, &seed).unwrap().id, "ok");
        assert!(best_match(vec![mk("other", "Save Your Tears", "3:20")], &seed).is_none());
        assert_eq!(strip_feat("Mi Gente (feat. Beyoncé) - 2019 Remaster"), "Mi Gente");
        assert_eq!(normalize("Guè, Pequeño!"), "gue pequeno");
    }

    #[test]
    fn private_spotify_playlist_explains_how_to_fix() {
        let j = r#"{"props":{"pageProps":{"status":404,"messages":{}}}}"#;
        assert_eq!(parse_next_data(j).err().as_deref(), Some(SPOTIFY_NOT_PUBLIC));
    }

    #[test]
    fn next_data_and_local_files() {
        let j = r#"{"props":{"pageProps":{"state":{"data":{"entity":{"name":"Mia","trackList":[{"title":"A","subtitle":"X, Y, Z","duration":200000,"uri":"spotify:track:1"},{"title":" "}]}},"settings":{"session":{"accessToken":"tok"}}}}}}"#;
        let p = parse_next_data(j).unwrap();
        assert_eq!(p.name, "Mia");
        assert_eq!(p.tracks.len(), 1);
        assert_eq!(p.tracks[0].artist, "X Y");
        assert_eq!(p.tracks[0].display_artist, "X, Y, Z");
        assert_eq!(p.token.as_deref(), Some("tok"));
        assert_eq!(non_track_skip("spotify:local:Mina:Album:Grande+grande:200").label, "Mina – Grande grande");
        assert_eq!(non_track_skip("spotify:episode:abc").reason, "episodio di podcast");
    }
}
