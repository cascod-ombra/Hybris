//! Ricerche recenti e suggerimenti personali mentre si scrive (porting di SearchSuggest.kt).

use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

use crate::songswap::normalize;

pub const MAX_RECENT: usize = 20;

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash, Serialize, Deserialize)]
#[serde(rename_all = "SCREAMING_SNAKE_CASE")]
pub enum RecentKind {
    Query,
    Song,
    Artist,
    Album,
    Playlist,
}

/// Una ricerca recente: il testo cercato (con l'immagine del risultato principale) o la voce
/// aperta dai risultati (artista, brano, album, playlist) con la sua immagine.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct RecentSearch {
    pub kind: RecentKind,
    /// ID YouTube Music della voce; per Query il testo cercato.
    pub id: String,
    pub title: String,
    #[serde(default)]
    pub subtitle: String,
    #[serde(default)]
    pub thumb: String,
    /// Solo per i brani: artista e durata, per rimetterli in coda.
    #[serde(default)]
    pub artist: String,
    #[serde(default)]
    pub duration_sec: u64,
    #[serde(default)]
    pub at: i64,
}

impl RecentSearch {
    pub fn new(kind: RecentKind, id: &str, title: &str, subtitle: &str, thumb: &str) -> RecentSearch {
        RecentSearch { kind, id: id.into(), title: title.into(), subtitle: subtitle.into(), thumb: thumb.into(), artist: String::new(), duration_sec: 0, at: 0 }
    }
}

/// Voce suggerita dalle statistiche personali mentre si scrive.
#[derive(Clone, Debug, PartialEq)]
pub struct LocalSuggestion {
    pub kind: RecentKind,
    pub id: String,
    pub title: String,
    pub subtitle: String,
    pub thumb: String,
    pub artist: String,
    pub plays: i64,
}

/// Nuova ricerca in cima; la stessa voce o lo stesso testo non compaiono due volte.
pub fn add_recent(list: &[RecentSearch], entry: RecentSearch, max: usize) -> Vec<RecentSearch> {
    let title = normalize(&entry.title);
    let mut out = vec![entry.clone()];
    out.extend(
        list.iter()
            // il testo "taylor swift" lascia il posto all'artista Taylor Swift aperto dopo
            .filter(|old| !((old.kind == entry.kind && old.id == entry.id) || (old.kind == RecentKind::Query && normalize(&old.title) == title)))
            .cloned(),
    );
    out.truncate(max);
    out
}

/// Ogni parola scritta è l'inizio di una parola del testo ("tay sw" trova "Taylor Swift").
pub fn matches(query: &str, text: &str) -> bool {
    let q = normalize(query);
    if q.is_empty() {
        return false;
    }
    let text = normalize(text);
    let words: Vec<&str> = text.split(' ').collect();
    q.split(' ').all(|part| words.iter().any(|w| w.starts_with(part)))
}

/// Le voci delle statistiche che corrispondono a quanto scritto: prima chi inizia proprio con il
/// testo scritto, poi le più ascoltate, a parità gli artisti.
pub fn local(query: &str, candidates: &[LocalSuggestion], max: usize) -> Vec<LocalSuggestion> {
    let q = normalize(query);
    if q.is_empty() {
        return Vec::new();
    }
    let mut found: Vec<&LocalSuggestion> = candidates
        .iter()
        .filter(|c| matches(query, &if c.kind == RecentKind::Song { format!("{} {}", c.title, c.artist) } else { c.title.clone() }))
        .collect();
    found.sort_by_key(|c| (!normalize(&c.title).starts_with(&q), -c.plays, c.kind != RecentKind::Artist));
    let mut seen = std::collections::HashSet::new();
    found
        .into_iter()
        .filter(|c| seen.insert((c.kind, normalize(&format!("{} {}", c.title, c.artist)))))
        .take(max)
        .cloned()
        .collect()
}

/// Le frasi di YouTube Music, con prima quelle che nominano gli artisti che ascolti di più (nell'ordine
/// della classifica personale); le altre restano nell'ordine di YouTube Music.
pub fn personalize(texts: &[String], top_artists: &[String]) -> Vec<String> {
    let names: Vec<String> = top_artists.iter().map(|a| normalize(a)).filter(|n| n.chars().count() >= 2).collect();
    let rank = |t: &str| {
        let n = format!(" {} ", normalize(t));
        names.iter().position(|name| n.contains(&format!(" {name} "))).unwrap_or(usize::MAX)
    };
    let mut v: Vec<(usize, usize, &String)> = texts.iter().enumerate().map(|(i, t)| (rank(t), i, t)).collect();
    v.sort();
    v.into_iter().map(|(_, _, t)| t.clone()).collect()
}

pub fn path() -> PathBuf {
    crate::diag::data_dir().join("recent_searches.json")
}

pub fn load(p: &Path) -> Vec<RecentSearch> {
    std::fs::read_to_string(p).ok().and_then(|t| serde_json::from_str(&t).ok()).unwrap_or_default()
}

/// Scrittura atomica: prima un file temporaneo, poi la sostituzione.
pub fn save(p: &Path, list: &[RecentSearch]) -> std::io::Result<()> {
    if crate::diag::shots() {
        return Ok(());
    }
    let tmp = p.with_extension("json.tmp");
    std::fs::write(&tmp, serde_json::to_string(list).expect("json"))?;
    std::fs::rename(tmp, p)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn r(kind: RecentKind, id: &str, title: &str) -> RecentSearch {
        RecentSearch::new(kind, id, title, "", "")
    }

    fn l(kind: RecentKind, title: &str, artist: &str, plays: i64) -> LocalSuggestion {
        LocalSuggestion { kind, id: title.into(), title: title.into(), subtitle: String::new(), thumb: String::new(), artist: artist.into(), plays }
    }

    #[test]
    fn recents_are_newest_first_without_duplicates() {
        let mut list = Vec::new();
        list = add_recent(&list, r(RecentKind::Query, "taylor swift", "taylor swift"), MAX_RECENT);
        list = add_recent(&list, r(RecentKind::Album, "MPREb_1", "Guts"), MAX_RECENT);
        // L'artista aperto dopo aver cercato il suo nome prende il posto del testo.
        list = add_recent(&list, r(RecentKind::Artist, "UC1", "Taylor Swift"), MAX_RECENT);
        assert_eq!(list.iter().map(|x| x.id.as_str()).collect::<Vec<_>>(), ["UC1", "MPREb_1"]);
        // Riaprire una voce la riporta in cima, una volta sola.
        list = add_recent(&list, r(RecentKind::Album, "MPREb_1", "Guts"), MAX_RECENT);
        assert_eq!(list.iter().map(|x| x.id.as_str()).collect::<Vec<_>>(), ["MPREb_1", "UC1"]);
        let many = (1..=30).fold(Vec::new(), |acc, i| add_recent(&acc, r(RecentKind::Query, &format!("q{i}"), &format!("q{i}")), MAX_RECENT));
        assert_eq!(many.len(), MAX_RECENT);
        assert_eq!(many[0].id, "q30");
    }

    #[test]
    fn matches_word_starts() {
        assert!(matches("tay sw", "Taylor Swift"));
        assert!(matches("pingu", "Pinguini Tattici Nucleari"));
        assert!(matches("gue", "Guè"));
        assert!(!matches("aylor", "Taylor Swift"));
        assert!(!matches("", "Taylor Swift"));
    }

    #[test]
    fn local_suggestions_follow_my_plays() {
        let c = vec![
            l(RecentKind::Song, "Ringo Starr", "Pinguini Tattici Nucleari", 4),
            l(RecentKind::Artist, "Pinguini Tattici Nucleari", "", 30),
            l(RecentKind::Song, "Pastello Bianco", "Pinguini Tattici Nucleari", 9),
            l(RecentKind::Artist, "Taylor Swift", "", 50),
        ];
        let titles = |q: &str| local(q, &c, 3).into_iter().map(|x| x.title).collect::<Vec<_>>();
        assert_eq!(titles("pi"), ["Pinguini Tattici Nucleari", "Pastello Bianco", "Ringo Starr"]);
        assert_eq!(titles("ringo"), ["Ringo Starr"]);
        assert!(titles("  ").is_empty());
    }

    #[test]
    fn remote_texts_put_my_artists_first() {
        let texts: Vec<String> = ["tayc", "taylor swift", "tayna", "taylor swift patient zero"].iter().map(|s| s.to_string()).collect();
        let s = |v: &[&str]| v.iter().map(|x| x.to_string()).collect::<Vec<_>>();
        assert_eq!(personalize(&texts, &s(&["Taylor Swift", "Tayna"])), s(&["taylor swift", "taylor swift patient zero", "tayna", "tayc"]));
        // Con nessun artista in comune resta l'ordine di YouTube Music.
        assert_eq!(personalize(&texts, &s(&["Kid Yugi"])), texts);
        assert_eq!(personalize(&texts, &s(&["Tayna", "Taylor Swift"]))[0], "tayna");
    }

    #[test]
    fn store_round_trips_and_survives_garbage() {
        let dir = std::env::temp_dir().join(format!("hybris-recent-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let p = dir.join("recent_searches.json");
        assert!(load(&p).is_empty());
        let list = vec![r(RecentKind::Artist, "UC1", "Taylor Swift"), r(RecentKind::Query, "drop dead", "drop dead")];
        save(&p, &list).unwrap();
        assert_eq!(load(&p), list);
        std::fs::write(&p, "{not json").unwrap();
        assert!(load(&p).is_empty());
        let _ = std::fs::remove_dir_all(dir);
    }
}
