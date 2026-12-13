//! Testi delle canzoni da LRCLIB (lrclib.net, archivio libero, senza chiave), come
//! LyricsRepository.kt su Android. Al servizio arrivano solo titolo, artista e durata. I risultati,
//! anche "non trovato", restano nella libreria (`BLyrics`, inclusi nel backup).

use crate::backup::BLyrics;
use crate::queue::Track;
use crate::i18n::tr;

#[derive(Clone, Debug, PartialEq)]
pub struct LrcLine {
    pub time_ms: i64,
    pub text: String,
}

#[derive(Clone, Debug, PartialEq)]
pub enum LyricsResult {
    /// `offset_ms`: spostamento scelto; `version_diff_sec`: quanto la versione del testo differisce
    /// dal brano che suona (oltre 1,5 s si avvisa che il tempo può non tornare).
    Synced { lines: Vec<LrcLine>, offset_ms: i64, version_diff_sec: f64 },
    Plain(String),
    Instrumental,
    NotFound,
}

/// Un testo non trovato si richiede di nuovo dopo 1 ora: magari nel frattempo è stato caricato,
/// così arriva senza aggiornare l'app.
pub const RETRY_NOT_FOUND_MS: i64 = 60 * 60 * 1000;
/// Un testo solo senza tempi, o strumentale, si ricontrolla dopo 6 ore, per quello sincronizzato.
pub const RECHECK_PLAIN_MS: i64 = 6 * 60 * 60 * 1000;
/// Stesso brano per titolo e durata: entro un secondo (sincronizzato, anche con altro artista).
pub const SAME_SONG_DIFF_SEC: f64 = 1.0;
/// 28/11/2026 15:00: da qui la ricerca toglie "(con X)", prova il primo artista e ignora gli
/// accenti; un "non trovato" salvato prima si riprova subito (come Android 1.22).
pub const MATCHING_REVISED_AT: i64 = 1_795_874_400_000;
/// Oltre questa differenza di durata è un'altra versione (live, remix) e il tempo non torna.
pub const MAX_DURATION_DIFF_SEC: f64 = 3.0;
pub const MAX_OFFSET_MS: i64 = 60_000;
const BASE: &str = "https://lrclib.net/";

// ------------------------------------------------------------------ LRC

/// Testo LRC → righe ordinate nel tempo.
pub fn parse_lrc(lrc: &str) -> Vec<LrcLine> {
    let time_tag = regex_lite::Regex::new(r"^\[(\d{1,3}):(\d{1,2})(?:[.:](\d{1,3}))?\]").expect("regex");
    let offset_tag = regex_lite::Regex::new(r"(?i)^\s*\[offset:\s*([+-]?\d+)\s*\]").expect("regex");
    let word_tag = regex_lite::Regex::new(r"<\d{1,3}:\d{1,2}(?:[.:]\d{1,3})?>").expect("regex");
    let spaces = regex_lite::Regex::new(r"\s+").expect("regex");
    let mut offset = 0i64;
    let mut out = Vec::new();
    for raw in lrc.lines() {
        if let Some(c) = offset_tag.captures(raw) {
            offset = c[1].parse().unwrap_or(0);
            continue;
        }
        let mut rest = raw.trim();
        let mut times = Vec::new();
        while let Some(c) = time_tag.captures(rest) {
            let min: i64 = c[1].parse().unwrap_or(0);
            let sec: i64 = c[2].parse().unwrap_or(0);
            let ms = c.get(3).map(|f| {
                let mut s = f.as_str().to_string();
                while s.len() < 3 {
                    s.push('0');
                }
                s[..3].parse::<i64>().unwrap_or(0)
            });
            times.push(min * 60_000 + sec * 1000 + ms.unwrap_or(0));
            let len = c.get(0).map(|m| m.end()).unwrap_or(0);
            rest = rest[len..].trim_start();
        }
        if times.is_empty() {
            continue;
        }
        let text = spaces.replace_all(&word_tag.replace_all(rest, ""), " ").trim().to_string();
        // [offset:+500] = il testo arriva 500 ms prima.
        for t in times {
            out.push(LrcLine { time_ms: (t - offset).max(0), text: text.clone() });
        }
    }
    out.sort_by_key(|l| l.time_ms);
    out
}

/// Indice dell'ultima riga già iniziata a `position_ms`, -1 prima della prima riga.
pub fn current_index(lines: &[LrcLine], position_ms: i64) -> i32 {
    lines.partition_point(|l| l.time_ms <= position_ms) as i32 - 1
}

// ------------------------------------------------------------------ Scelta del testo

const NOISE: [&str; 17] =
    ["official", "video", "audio", "lyric", "testo", "visualizer", "visualiser", "remaster", "hd", "4k", "mv", "m/v", "clip", "feat", "ft.", "prod.", "topic"];

/// Toglie solo le parentesi "rumore": (Official Video), [Lyrics], (feat. X)...
pub fn clean_title(title: &str) -> String {
    let bracket = regex_lite::Regex::new(r"\s*[(\[][^)\]]*[)\]]").expect("regex");
    let t = bracket.replace_all(title, |c: &regex_lite::Captures| {
        let inner = c[0].to_lowercase();
        // "(con X)" è il "feat." di YouTube Music in italiano.
        let con = inner.trim_start().trim_start_matches(['(', '[']).trim_start().starts_with("con ");
        if con || NOISE.iter().any(|n| inner.contains(n)) { String::new() } else { c[0].to_string() }
    });
    let feat = regex_lite::Regex::new(r"(?i)\s+(feat\.|ft\.|featuring)\s+.*$").expect("regex");
    let t = feat.replace(&t, "");
    let out = squash(&t);
    if out.is_empty() { title.trim().to_string() } else { out }
}

/// Senza nessuna parentesi: "Starting From Zero [From GTAVI]" → "Starting From Zero".
pub fn bare_title(title: &str) -> String {
    let bracket = regex_lite::Regex::new(r"\s*[(\[][^)\]]*[)\]]").expect("regex");
    let out = squash(&bracket.replace_all(title, ""));
    if out.is_empty() { title.trim().to_string() } else { out }
}

/// Titolo senza "|" e "/": YouTube Music scrive "BIN LADEN | KETAMA RIF", LRCLIB
/// "BIN LADEN (feat. …) / KETAMA RIF (feat. …)"; con i separatori la ricerca libera non lo trova.
pub fn plain_title(title: &str) -> String {
    let out = squash(&title.replace(['|', '/', '\\'], " "));
    if out.is_empty() { title.trim().to_string() } else { out }
}

pub fn clean_artist(artist: &str) -> String {
    let topic = regex_lite::Regex::new(r"(?i)\s*-\s*Topic$").expect("regex");
    let a = topic.replace(artist, "");
    a.strip_suffix("VEVO").unwrap_or(&a).trim().to_string()
}

fn squash(s: &str) -> String {
    s.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// Minuscole, senza accenti né simboli: "Ultra Naté" e "Ultra Nate" sono lo stesso artista.
fn normalize(s: &str) -> String {
    crate::sort::fold(&s.to_lowercase()).chars().filter(|c| c.is_alphanumeric()).collect()
}

/// Separatori tra più artisti: "A e B", "A & B", "A x B", "A con B", "A, B", "A/B".
const ARTIST_JOIN: &str = r"(?i)\s+(?:e|&|x|con|feat\.?|ft\.)\s+|,\s*|\s*/\s*";

/// Nomi interi di un artista (intero e ciascuno dei separati), normalizzati per il confronto.
fn artist_names(s: &str) -> std::collections::HashSet<String> {
    let join = regex_lite::Regex::new(ARTIST_JOIN).expect("regex");
    let mut names: std::collections::HashSet<String> = join.split(s).map(normalize).filter(|n| !n.is_empty()).collect();
    let whole = normalize(s);
    if !whole.is_empty() {
        names.insert(whole);
    }
    names
}

/// Stesso artista per nome intero: "Khodi" non è "Khodiana", mentre "Rkomi, Khodi" contiene
/// Khodi come ospite.
pub fn same_artist(candidate: &str, wanted: &str) -> bool {
    !artist_names(candidate).is_disjoint(&artist_names(wanted))
}

/// Il primo artista del risultato è quello cercato (non un ospite).
fn lead_matches(candidate: &str, wanted: &str) -> bool {
    let lead = normalize(&lead_artist(candidate));
    !lead.is_empty() && artist_names(wanted).contains(&lead)
}

/// Solo il primo artista: YouTube Music scrive "Elmatadormc7 e Nuova Scena", LRCLIB "Elmatadormc7".
pub fn lead_artist(artist: &str) -> String {
    let join = regex_lite::Regex::new(ARTIST_JOIN).expect("regex");
    let first = join.split(artist).next().unwrap_or("").trim().to_string();
    if first.is_empty() { artist.trim().to_string() } else { first }
}

/// Testo di un'altra versione dello stesso brano (durata oltre la tolleranza): meglio leggerlo
/// senza tempi che non avere niente. Stesso artista, la durata più vicina.
pub fn pick_other_version(results: &[Candidate], artist: &str, duration_sec: i64) -> Option<Candidate> {
    if artist_names(artist).is_empty() {
        return None;
    }
    let dist = |c: &Candidate| if duration_sec > 0 && c.duration_sec > 0.0 { (c.duration_sec - duration_sec as f64).abs() } else { f64::MAX };
    results
        .iter()
        .filter(|c| same_artist(&c.artist, artist) && (c.has_synced() || c.has_plain()))
        .min_by(|a, b| dist(a).total_cmp(&dist(b)))
        .cloned()
}

#[derive(Clone, Debug, PartialEq)]
pub struct Candidate {
    pub title: String,
    pub artist: String,
    pub duration_sec: f64,
    pub synced: Option<String>,
    pub plain: Option<String>,
    pub instrumental: bool,
}

impl Candidate {
    fn has_synced(&self) -> bool {
        self.synced.as_deref().is_some_and(|s| !s.trim().is_empty())
    }
    fn has_plain(&self) -> bool {
        self.plain.as_deref().is_some_and(|s| !s.trim().is_empty())
    }
}

/// Stesso artista, durata vicina (se nota). Prima il primo artista (non l'ospite), poi il testo
/// sincronizzato, poi la durata più vicina.
pub fn pick(results: &[Candidate], artist: &str, duration_sec: i64) -> Option<Candidate> {
    let any_artist = artist_names(artist).is_empty();
    results
        .iter()
        .filter(|c| {
            let artist_ok = any_artist || same_artist(&c.artist, artist);
            let duration_ok = duration_sec <= 0 || (c.duration_sec - duration_sec as f64).abs() <= MAX_DURATION_DIFF_SEC;
            artist_ok && duration_ok && (c.instrumental || c.has_synced() || c.has_plain())
        })
        .min_by(|a, b| {
            let lead = |c: &Candidate| if lead_matches(&c.artist, artist) { 0 } else { 1 };
            let rank = |c: &Candidate| if c.has_synced() { 0 } else if c.has_plain() { 1 } else { 2 };
            let dist = |c: &Candidate| if duration_sec > 0 { (c.duration_sec - duration_sec as f64).abs() } else { 0.0 };
            lead(a).cmp(&lead(b)).then(rank(a).cmp(&rank(b))).then(dist(a).total_cmp(&dist(b)))
        })
        .cloned()
}

/// Stesso brano per titolo (come titolo intero o senza parentesi) e durata entro un secondo, con
/// testo sincronizzato: serve quando l'artista salvato in Hybris è scritto in un altro modo.
pub fn pick_same_song(results: &[Candidate], titles: &[&str], duration_sec: i64) -> Option<Candidate> {
    if duration_sec <= 0 {
        return None;
    }
    let wanted: std::collections::HashSet<String> = titles.iter().map(|t| normalize(t)).filter(|t| !t.is_empty()).collect();
    results
        .iter()
        .filter(|c| wanted.contains(&normalize(&c.title)) && c.has_synced() && (c.duration_sec - duration_sec as f64).abs() <= SAME_SONG_DIFF_SEC)
        .min_by(|a, b| (a.duration_sec - duration_sec as f64).abs().total_cmp(&(b.duration_sec - duration_sec as f64).abs()))
        .cloned()
}

/// Un testo sincronizzato salvato va ricontrollato con la durata vera se la sua versione non è nota
/// o è di un'altra lunghezza.
pub fn is_stale(synced: Option<&str>, saved_duration_sec: f64, playing_sec: i64) -> bool {
    if synced.is_none_or(|s| s.trim().is_empty()) || playing_sec <= 0 {
        return false;
    }
    saved_duration_sec <= 0.0 || (saved_duration_sec - playing_sec as f64).abs() > MAX_DURATION_DIFF_SEC
}

/// Testo salvato → risultato per il pannello.
pub fn to_result(e: &BLyrics, playing_sec: i64) -> LyricsResult {
    let diff = if e.duration_sec > 0.0 && playing_sec > 0 { (e.duration_sec - playing_sec as f64).abs() } else { 0.0 };
    if let Some(s) = &e.synced {
        let lines = parse_lrc(s);
        if lines.iter().any(|l| !l.text.trim().is_empty()) {
            return LyricsResult::Synced { lines, offset_ms: e.offset_ms, version_diff_sec: diff };
        }
    }
    if let Some(p) = e.plain.as_deref().filter(|p| !p.trim().is_empty()) {
        return LyricsResult::Plain(p.trim().to_string());
    }
    if e.instrumental { LyricsResult::Instrumental } else { LyricsResult::NotFound }
}

/// Il testo salvato basta (niente rete)?
pub fn cached_is_usable(e: &BLyrics, playing_sec: i64, duration_known: bool, now: i64) -> bool {
    let stale = duration_known && is_stale(e.synced.as_deref(), e.duration_sec, playing_sec);
    let found = e.synced.is_some() || e.plain.is_some() || e.instrumental;
    let not_found_valid = now - e.fetched_at < RETRY_NOT_FOUND_MS && e.fetched_at >= MATCHING_REVISED_AT;
    !stale && !needs_plain_recheck(e, now) && (found || not_found_valid)
}

/// Testo solo senza tempi, salvato da più di un giorno: si ricontrolla, così quando qualcuno
/// carica su LRCLIB quello sincronizzato arriva senza aggiornare l'app. Senza rete resta quello.
pub fn needs_plain_recheck(e: &BLyrics, now: i64) -> bool {
    // Anche lo strumentale: può essere un errore di versione o di omonimo.
    let weak_only = e.synced.as_deref().is_none_or(|s| s.trim().is_empty()) && (e.instrumental || e.plain.as_deref().is_some_and(|p| !p.trim().is_empty()));
    weak_only && now - e.fetched_at >= RECHECK_PLAIN_MS
}

/// Se la rete non risponde, il testo salvato si può ancora mostrare (ricontrollo o altra versione).
pub fn has_fallback(e: &BLyrics) -> bool {
    e.synced.is_some() || e.plain.as_deref().is_some_and(|p| !p.trim().is_empty()) || e.instrumental
}

// ------------------------------------------------------------------ Rete

fn candidate(v: &serde_json::Value) -> Option<Candidate> {
    let s = |k: &str| v.get(k).and_then(|x| x.as_str()).map(str::trim).filter(|x| !x.is_empty()).map(String::from);
    Some(Candidate {
        title: s("trackName")?,
        artist: s("artistName").unwrap_or_default(),
        duration_sec: v.get("duration").and_then(|d| d.as_f64()).unwrap_or(0.0),
        synced: s("syncedLyrics"),
        plain: s("plainLyrics"),
        instrumental: v.get("instrumental").and_then(|b| b.as_bool()).unwrap_or(false),
    })
}

/// Corpo della risposta; None se 404 (non trovato); Err per gli altri errori.
fn fetch(http: &ureq::Agent, url: &str) -> Result<Option<String>, String> {
    let ua = format!("Hybris/{} (Windows)", env!("CARGO_PKG_VERSION"));
    // L'agente dell'app non tratta 4xx/5xx come errori: il codice si legge qui.
    let mut r = http.get(url).header("User-Agent", ua.as_str()).call().map_err(|e| format!("LRCLIB: {e}"))?;
    let code = r.status().as_u16();
    if code == 404 {
        return Ok(None);
    }
    if !(200..300).contains(&code) {
        return Err(format!("LRCLIB HTTP {code}", code = code));
    }
    r.body_mut().with_config().limit(4 * 1024 * 1024).read_to_string().map(Some).map_err(|e| format!("LRCLIB: {e}"))
}

fn api_url(path: &str, title: &str, artist: &str, duration: Option<i64>) -> String {
    let mut u = url::Url::parse(BASE).expect("url").join(path).expect("url");
    {
        let mut q = u.query_pairs_mut();
        q.append_pair("track_name", title).append_pair("artist_name", artist);
        if let Some(d) = duration {
            q.append_pair("duration", &d.to_string());
        }
    }
    u.into()
}

fn get_exact(http: &ureq::Agent, title: &str, artist: &str, duration_sec: i64) -> Result<Option<Candidate>, String> {
    let Some(body) = fetch(http, &api_url("api/get", title, artist, Some(duration_sec)))? else { return Ok(None) };
    let v: serde_json::Value = serde_json::from_str(&body).map_err(|_| tr("LRCLIB: risposta non valida").to_string())?;
    Ok(candidate(&v).filter(|c| c.instrumental || c.synced.is_some() || c.plain.is_some()))
}

/// Ricerca libera (titolo e artista insieme): trova anche artisti scritti in altro modo.
fn search_free(http: &ureq::Agent, q: &str) -> Result<Vec<Candidate>, String> {
    let mut u = url::Url::parse(BASE).expect("url").join("api/search").expect("url");
    u.query_pairs_mut().append_pair("q", q);
    let Some(body) = fetch(http, u.as_str())? else { return Ok(Vec::new()) };
    let v: serde_json::Value = serde_json::from_str(&body).map_err(|_| tr("LRCLIB: risposta non valida").to_string())?;
    Ok(v.as_array().map(|a| a.iter().filter_map(candidate).collect()).unwrap_or_default())
}

fn search(http: &ureq::Agent, title: &str, artist: &str) -> Result<Vec<Candidate>, String> {
    let Some(body) = fetch(http, &api_url("api/search", title, artist, None))? else { return Ok(Vec::new()) };
    let v: serde_json::Value = serde_json::from_str(&body).map_err(|_| tr("LRCLIB: risposta non valida").to_string())?;
    Ok(v.as_array().map(|a| a.iter().filter_map(candidate).collect()).unwrap_or_default())
}

/// Cerca il testo in rete e prepara la voce da salvare. `cached`: la voce già salvata (per
/// conservare lo spostamento sullo stesso testo e, se serve, il testo di un'altra versione).
pub fn fetch_entry(http: &ureq::Agent, track: &Track, duration_sec: i64, now: i64, cached: Option<&BLyrics>) -> Result<BLyrics, String> {
    let main = if track.main_artist.trim().is_empty() { crate::stats::primary_artist(&track.artists) } else { track.main_artist.clone() };
    let artist = clean_artist(&main);
    let lead = lead_artist(&artist);
    let title = clean_title(&track.title);
    let bare = bare_title(&title);
    // Tutto ciò che LRCLIB ha restituito: serve per il testo di un'altra versione, in fondo.
    let mut seen: Vec<Candidate> = Vec::new();
    let mut asked: std::collections::HashSet<String> = std::collections::HashSet::new();
    // 1) corrispondenza esatta con la durata (artista intero, poi il primo artista);
    // 2) ricerca, preferendo il sincronizzato; 3) col primo artista ("A e B" → "A");
    // 4) col titolo senza parentesi; 5) ricerca libera "titolo artista" (come Android 1.22).
    let mut exact = if duration_sec > 0 { get_exact(http, &title, &artist, duration_sec)? } else { None };
    if exact.is_none() && duration_sec > 0 && lead != artist {
        exact = get_exact(http, &title, &lead, duration_sec)?;
    }
    seen.extend(exact.clone());
    let mut found = exact.clone().filter(|c| c.has_synced() || c.instrumental);
    if found.is_none() {
        let mut list = search(http, &title, &artist)?;
        asked.insert(format!("{title}|{artist}"));
        seen.extend(list.iter().cloned());
        list.extend(exact);
        found = pick(&list, &artist, duration_sec);
    }
    let mut try_search = |t: &str, a: Option<&str>, seen: &mut Vec<Candidate>| -> Result<Option<Candidate>, String> {
        if !asked.insert(format!("{t}|{}", a.unwrap_or("<libera>"))) {
            return Ok(None);
        }
        let list = match a {
            Some(a) => search(http, t, a)?,
            None => search_free(http, t)?,
        };
        let r = pick(&list, &artist, duration_sec);
        seen.extend(list);
        Ok(r)
    };
    if found.is_none() {
        found = try_search(&title, Some(&lead), &mut seen)?;
    }
    if found.is_none() && bare != title {
        found = try_search(&bare, Some(&lead), &mut seen)?;
    }
    if found.is_none() {
        found = try_search(&format!("{bare} {lead}"), None, &mut seen)?;
    }
    if found.is_none() {
        // Titoli con "|" o "/": ricerca libera senza i separatori.
        let plain = plain_title(&bare);
        if plain != bare {
            found = try_search(&plain, None, &mut seen)?;
        }
    }
    if found.is_none() && duration_sec > 0 {
        // Artista salvato in altro modo: titolo e durata al secondo bastano (solo sincronizzato).
        if asked.insert(format!("{title}|<titolo>")) {
            seen.extend(search_free(http, &title)?);
        }
        found = pick_same_song(&seen, &[title.as_str(), bare.as_str()], duration_sec);
    }
    // Nessuna versione con la durata giusta: il testo di un'altra versione, senza tempi.
    let other = if found.is_none() { pick_other_version(&seen, &artist, duration_sec) } else { None };
    let synced = found.as_ref().and_then(|c| c.synced.clone()).filter(|s| !s.trim().is_empty());
    let mut entry = BLyrics {
        track_id: track.id.clone(),
        plain: found.as_ref().and_then(|c| c.plain.clone()).filter(|s| !s.trim().is_empty()).or_else(|| {
            other.as_ref().and_then(|o| {
                o.plain.clone().filter(|p| !p.trim().is_empty()).or_else(|| o.synced.as_deref().map(|l| parse_lrc(l).into_iter().map(|x| x.text).collect::<Vec<_>>().join("\n")))
            })
        }),
        instrumental: found.as_ref().is_some_and(|c| c.instrumental),
        fetched_at: now,
        duration_sec: found.as_ref().or(other.as_ref()).map(|c| c.duration_sec).unwrap_or(0.0),
        // Lo spostamento scelto vale solo per lo stesso testo.
        offset_ms: cached.filter(|c| c.synced.is_some() && c.synced == synced).map(|c| c.offset_ms).unwrap_or(0),
        synced,
    };
    if let Some(c) = cached {
        if c.synced.is_some() && entry.synced.is_none() && entry.plain.is_none() && !entry.instrumental {
            // Il testo salvato era di un'altra versione e quella giusta non c'è: resta leggibile, senza tempi.
            entry.plain = c.plain.clone().or_else(|| c.synced.as_deref().map(|s| parse_lrc(s).into_iter().map(|l| l.text).collect::<Vec<_>>().join("\n")));
        }
        if c.instrumental && entry.synced.is_none() && entry.plain.is_none() {
            // Strumentale salvato e nessun testo nuovo: resta strumentale.
            entry.instrumental = true;
        }
        if entry.synced.is_none() && entry.plain.is_none() && !entry.instrumental && c.plain.as_deref().is_some_and(|p| !p.trim().is_empty()) {
            // Ricontrollo di un testo senza tempi che non ha trovato nulla: si tiene quello di prima.
            entry.plain = c.plain.clone();
            entry.duration_sec = c.duration_sec;
        }
    }
    Ok(entry)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_lrc_with_offset_and_words() {
        let l = parse_lrc("[offset:+500]\n[00:12.34]Ciao <00:12.50>mondo\n[01:02]Riga\n[00:01.5][00:03.25]Doppia\nsenza tempo");
        assert_eq!(l.len(), 4);
        assert_eq!(l[0], LrcLine { time_ms: 1000, text: "Doppia".into() });
        assert_eq!(l[1].time_ms, 2750);
        assert_eq!(l[2], LrcLine { time_ms: 11840, text: "Ciao mondo".into() });
        assert_eq!(l[3].time_ms, 61500);
    }

    #[test]
    fn current_index_is_last_started_line() {
        let l = parse_lrc("[00:01]a\n[00:05]b\n[00:09]c");
        assert_eq!(current_index(&l, 0), -1);
        assert_eq!(current_index(&l, 1000), 0);
        assert_eq!(current_index(&l, 8999), 1);
        assert_eq!(current_index(&l, 99_000), 2);
        assert_eq!(current_index(&[], 5), -1);
    }

    #[test]
    fn cleans_titles_and_artists() {
        assert_eq!(clean_title("Tutto qua (Official Video)"), "Tutto qua");
        assert_eq!(clean_title("Song (Live) [Lyrics] feat. X"), "Song (Live)");
        assert_eq!(clean_title("(Official Video)"), "(Official Video)");
        assert_eq!(bare_title("Starting From Zero [From GTAVI: x]"), "Starting From Zero");
        assert_eq!(clean_artist("Salmo - Topic"), "Salmo");
        assert_eq!(clean_artist("SalmoVEVO"), "Salmo");
    }

    fn c(artist: &str, d: f64, synced: bool, plain: bool) -> Candidate {
        Candidate {
            title: "t".into(),
            artist: artist.into(),
            duration_sec: d,
            synced: synced.then(|| "[00:01]x".into()),
            plain: plain.then(|| "x".into()),
            instrumental: false,
        }
    }

    #[test]
    fn pick_prefers_synced_close_and_same_artist() {
        let list = vec![c("Altro", 200.0, true, true), c("Salmo", 260.0, true, true), c("Salmo", 201.0, false, true), c("Salmo feat. X", 202.5, true, false)];
        let best = pick(&list, "Salmo", 200).unwrap();
        assert_eq!(best.duration_sec, 202.5);
        assert!(pick(&[c("Salmo", 250.0, true, true)], "Salmo", 200).is_none());
        assert_eq!(pick(&[c("Salmo", 250.0, true, true)], "Salmo", 0).unwrap().duration_sec, 250.0);
        assert!(pick(&[c("Salmo", 200.0, false, false)], "Salmo", 200).is_none());
    }

    #[test]
    fn stale_and_cache_rules() {
        assert!(!is_stale(None, 0.0, 200));
        assert!(is_stale(Some("[00:01]x"), 0.0, 200));
        assert!(is_stale(Some("[00:01]x"), 210.0, 200));
        assert!(!is_stale(Some("[00:01]x"), 202.0, 200));
        assert!(!is_stale(Some("[00:01]x"), 210.0, 0));
        let t0 = MATCHING_REVISED_AT;
        let mut e = BLyrics { track_id: "a".into(), synced: None, plain: None, instrumental: false, fetched_at: t0, duration_sec: 0.0, offset_ms: 0 };
        assert!(!cached_is_usable(&e, 200, true, t0 + RETRY_NOT_FOUND_MS + 1));
        assert!(cached_is_usable(&e, 200, true, t0 + RETRY_NOT_FOUND_MS - 1));
        // Un "non trovato" di prima della ricerca rivista si riprova subito.
        e.fetched_at = t0 - 1;
        assert!(!cached_is_usable(&e, 200, true, t0));
        e.fetched_at = t0;
        e.synced = Some("[00:01]x".into());
        e.duration_sec = 250.0;
        assert!(!cached_is_usable(&e, 200, true, t0));
        assert!(cached_is_usable(&e, 200, false, t0));
    }

    #[test]
    fn plain_only_is_rechecked_after_a_day() {
        let t0 = MATCHING_REVISED_AT;
        let mut e = BLyrics { track_id: "a".into(), synced: None, plain: Some("ciao".into()), instrumental: false, fetched_at: t0, duration_sec: 0.0, offset_ms: 0 };
        assert!(cached_is_usable(&e, 200, true, t0 + RECHECK_PLAIN_MS - 1));
        assert!(!cached_is_usable(&e, 200, true, t0 + RECHECK_PLAIN_MS));
        assert!(has_fallback(&e));
        // Con il sincronizzato non serve ricontrollare.
        e.synced = Some("[00:01]ciao".into());
        e.duration_sec = 200.0;
        assert!(cached_is_usable(&e, 200, true, t0 + RECHECK_PLAIN_MS * 10));
    }

    #[test]
    fn lead_artist_and_other_version() {
        assert_eq!(lead_artist("Elmatadormc7 e Nuova Scena"), "Elmatadormc7");
        assert_eq!(lead_artist("Sfera Ebbasta, Shiva"), "Sfera Ebbasta");
        assert_eq!(lead_artist("Måneskin"), "Måneskin");
        assert_eq!(clean_title("Tuta Gold (con Mahmood)"), "Tuta Gold");
        let c = |a: &str, d: f64| Candidate { title: "x".into(), artist: a.into(), duration_sec: d, synced: Some("[00:01]x".into()), plain: None, instrumental: false };
        let list = vec![c("Altro", 200.0), c("Ultra Naté", 260.0), c("Ultra Nate", 230.0)];
        assert_eq!(pick(&list, "Ultra Nate", 200), None);
        assert_eq!(pick_other_version(&list, "Ultra Nate", 200).map(|c| c.duration_sec), Some(230.0));
    }

    #[test]
    fn same_name_is_not_a_substring_and_guests_count() {
        assert!(!same_artist("Khodiana", "Khodi"));
        assert!(same_artist("Rkomi, Khodi", "Khodi"));
        assert!(same_artist("Massimo Pericolo/Crookers", "Massimo Pericolo"));
        assert!(same_artist("Elmatadormc7", "Elmatadormc7 e Nuova Scena"));
        assert!(same_artist("Ultra Naté", "Ultra Nate"));
    }

    #[test]
    fn lead_artist_beats_guest_with_synced_text() {
        let list = vec![c("Rkomi, Khodi", 153.0, true, false), c("Khodi", 153.0, false, true)];
        assert_eq!(pick(&list, "Khodi", 153).unwrap().artist, "Khodi");
    }

    #[test]
    fn same_song_by_title_and_second_matches_any_artist() {
        let zanza = |a: &str, d: f64, synced: bool| Candidate { title: "Zanza".into(), artist: a.into(), duration_sec: d, synced: synced.then(|| "[00:01]x".into()), plain: None, instrumental: false };
        let list = vec![zanza("Carlinhos Brown", 269.0, true), zanza("Pepito Rella", 171.0, true), zanza("Pepito Rella", 171.0, false)];
        assert_eq!(pick_same_song(&list, &["Zanza"], 171).unwrap().artist, "Pepito Rella");
        assert!(pick_same_song(&list, &["Zanza"], 180).is_none());
        assert!(pick_same_song(&list, &["Zanza"], 0).is_none());
    }

    #[test]
    fn instrumental_is_rechecked_like_plain() {
        let t0 = MATCHING_REVISED_AT;
        let e = BLyrics { track_id: "a".into(), synced: None, plain: None, instrumental: true, fetched_at: t0, duration_sec: 0.0, offset_ms: 0 };
        assert!(!cached_is_usable(&e, 200, true, t0 + RECHECK_PLAIN_MS));
        assert!(cached_is_usable(&e, 200, true, t0 + RECHECK_PLAIN_MS - 1));
    }

    #[test]
    fn plain_title_drops_pipes_and_slashes() {
        assert_eq!(plain_title("BIN LADEN | KETAMA RIF"), "BIN LADEN KETAMA RIF");
        assert_eq!(plain_title("A/B"), "A B");
        assert_eq!(plain_title("Zanza"), "Zanza");
        assert_eq!(plain_title("|"), "|");
    }

    #[test]
    fn bin_laden_from_free_search_is_picked_for_night_skinny() {
        let c = Candidate { title: "BIN LADEN (feat. Khodi, Promessa, Lubi) / KETAMA RIF (feat. Noyz Narcos)".into(), artist: "Night Skinny".into(), duration_sec: 238.0, synced: Some("[00:01.00]x".into()), plain: None, instrumental: false };
        assert_eq!(pick(&[c.clone()], "Night Skinny", 239).map(|x| x.artist), Some("Night Skinny".to_string()));
        assert!(pick(&[c], "Khodi", 239).is_none());
    }

    #[test]
    fn result_kinds() {
        let mut e = BLyrics { track_id: "a".into(), synced: Some("[00:01]ciao".into()), plain: Some("ciao".into()), instrumental: false, fetched_at: 0, duration_sec: 203.0, offset_ms: 500 };
        match to_result(&e, 200) {
            LyricsResult::Synced { lines, offset_ms, version_diff_sec } => {
                assert_eq!(lines.len(), 1);
                assert_eq!(offset_ms, 500);
                assert_eq!(version_diff_sec, 3.0);
            }
            other => panic!("{other:?}"),
        }
        e.synced = Some("[00:01]".into());
        assert_eq!(to_result(&e, 200), LyricsResult::Plain("ciao".into()));
        e.plain = None;
        e.instrumental = true;
        assert_eq!(to_result(&e, 200), LyricsResult::Instrumental);
        e.instrumental = false;
        assert_eq!(to_result(&e, 200), LyricsResult::NotFound);
    }

    #[test]
    fn api_url_encodes_query() {
        let u = api_url("api/get", "Tutto & qua", "Guè", Some(201));
        assert_eq!(u, "https://lrclib.net/api/get?track_name=Tutto+%26+qua&artist_name=Gu%C3%A8&duration=201");
    }
}
