//! Ordine dei risultati di ricerca, come SearchRanking.kt e SearchDurations.kt su Android.
//! YouTube Music a volte "corregge" la ricerca (s.a.l.m.o → salmo) e mette in basso il brano
//! cercato proprio: qui si riportano in cima i titoli che coincidono, il resto resta nell'ordine di YouTube.

use std::collections::{HashMap, HashSet};

use crate::queue::Track;
use crate::ytmusic::{SearchAll, TopResult};

const OTHER: u8 = 2;

/// Minuscolo, senza accenti, spazi compattati, senza punteggiatura in fondo.
fn loose(s: &str) -> String {
    let f = crate::sort::fold(s).to_lowercase();
    let squashed = f.split_whitespace().collect::<Vec<_>>().join(" ");
    squashed.trim_end_matches(['.', '!', '?', ',', ';', ':']).trim().to_string()
}

/// Solo lettere e cifre.
fn alnum(s: &str) -> String {
    crate::sort::fold(s).to_lowercase().chars().filter(|c| c.is_alphanumeric()).collect()
}

struct Query {
    loose: String,
    alnum: String,
}

impl Query {
    fn of(q: &str) -> Option<Query> {
        let a = alnum(q);
        (!a.is_empty()).then(|| Query { loose: loose(q), alnum: a })
    }

    fn tier(&self, t: &Track) -> u8 {
        if loose(&t.title) == self.loose {
            0
        } else if alnum(&t.title) == self.alnum
            || alnum(&format!("{} {}", t.title, t.artists)) == self.alnum
            || alnum(&format!("{} {}", t.artists, t.title)) == self.alnum
        {
            1
        } else {
            OTHER
        }
    }
}

pub fn rank(query: &str, tracks: Vec<Track>) -> Vec<Track> {
    let Some(q) = Query::of(query) else { return tracks };
    if tracks.len() < 2 {
        return tracks;
    }
    let mut v: Vec<(u8, Track)> = tracks.into_iter().map(|t| (q.tier(&t), t)).collect();
    v.sort_by_key(|(tier, _)| *tier); // stabile: a parità resta l'ordine di YouTube
    v.into_iter().map(|(_, t)| t).collect()
}

/// Vista "Tutto": YouTube Music mostra pochi brani e spesso non quello cercato. Se nella lista
/// completa `extra` c'è il titolo esatto e qui manca, lo si aggiunge in cima (al massimo 2, mai uno
/// già mostrato come risultato principale: `exclude`).
pub fn with_exact_from(query: &str, songs: Vec<Track>, extra: &[Track], exclude: &HashSet<String>, top_artist: Option<&str>) -> Vec<Track> {
    let Some(q) = Query::of(query) else { return songs };
    if songs.iter().any(|t| q.tier(t) < OTHER) {
        return rank(query, songs);
    }
    let mut have: HashSet<String> = songs.iter().map(|t| t.id.clone()).collect();
    have.extend(exclude.iter().cloned());
    // Se si è cercato un artista (è il risultato principale), non si pescano brani di omonimi.
    let artist_key = top_artist.map(alnum).filter(|a| *a == q.alnum);
    let mut add: Vec<Track> = Vec::new();
    for t in extra {
        if add.len() == 2 {
            break;
        }
        if have.contains(&t.id) || q.tier(t) >= OTHER || add.iter().any(|a| a.id == t.id) {
            continue;
        }
        if artist_key.as_ref().is_some_and(|k| !alnum(&t.artists).contains(k.as_str())) {
            continue;
        }
        add.push(t.clone());
    }
    add.extend(songs);
    rank(query, add)
}

/// Nella ricerca "Tutto" YouTube Music mette le riproduzioni al posto della durata; la ricerca
/// filtrata "Brani" la riporta sempre: si copia da lì, per videoId.
pub fn fill_durations(mut all: SearchAll, songs: &[Track]) -> SearchAll {
    let known: HashMap<&str, &str> = songs.iter().filter(|t| t.duration_sec() > 0).map(|t| (t.id.as_str(), t.duration.as_str())).collect();
    if known.is_empty() {
        return all;
    }
    let fill = |t: &mut Track| {
        if t.duration_sec() == 0
            && let Some(d) = known.get(t.id.as_str())
        {
            t.duration = d.to_string();
        }
    };
    if let Some(TopResult::Song(t)) = all.top.as_mut() {
        fill(t);
    }
    all.songs.iter_mut().for_each(fill);
    all
}

#[cfg(test)]
mod tests {
    use super::*;

    fn t(id: &str, title: &str, artist: &str) -> Track {
        Track { id: id.into(), title: title.into(), artists: artist.into(), ..Default::default() }
    }

    fn ids(v: &[Track]) -> Vec<&str> {
        v.iter().map(|t| t.id.as_str()).collect()
    }

    #[test]
    fn exact_titles_go_first_stably() {
        let v = vec![t("a", "Salmo live", "X"), t("b", "S.A.L.M.O.", "Y"), t("c", "Altro", "Z"), t("d", "salmo!", "W")];
        assert_eq!(ids(&rank("Salmo", v)), ["d", "b", "a", "c"]);
        let v = vec![t("a", "Nulla", "X"), t("b", "Tutto qua", "Guè")];
        assert_eq!(ids(&rank("gue tutto qua", v)), ["b", "a"]);
        assert_eq!(ids(&rank("...", vec![t("a", "x", ""), t("b", "...", "")])), ["a", "b"]);
    }

    #[test]
    fn with_exact_from_adds_at_most_two() {
        let songs = vec![t("a", "Altro", "X")];
        let extra = vec![t("a", "Altro", "X"), t("e1", "Bella", "P"), t("top", "Bella", "Q"), t("e2", "bella.", "R"), t("e3", "Bella", "S")];
        let ex: HashSet<String> = ["top".to_string()].into();
        assert_eq!(ids(&with_exact_from("Bella", songs.clone(), &extra, &ex, None)), ["e1", "e2", "a"]);
        // artista come risultato principale: solo brani di quell'artista
        let extra = vec![t("x", "Salmo", "Altro"), t("y", "Salmo", "Salmo, Noyz")];
        assert_eq!(ids(&with_exact_from("salmo", songs.clone(), &extra, &HashSet::new(), Some("Salmo"))), ["y", "a"]);
        // c'è già il titolo esatto: solo riordino
        let songs = vec![t("a", "Altro", "X"), t("b", "Bella", "Y")];
        assert_eq!(ids(&with_exact_from("bella", songs, &extra, &HashSet::new(), None)), ["b", "a"]);
    }

    #[test]
    fn fills_missing_durations() {
        let mut all = SearchAll { songs: vec![t("a", "A", ""), t("b", "B", "")], ..Default::default() };
        all.songs[1].duration = "1:00".into();
        all.top = Some(TopResult::Song(t("a", "A", "")));
        let mut known = vec![t("a", "A", ""), t("b", "B", "")];
        known[0].duration = "3:05".into();
        known[1].duration = "9:99".into();
        let out = fill_durations(all, &known);
        assert_eq!(out.songs[0].duration, "3:05");
        assert_eq!(out.songs[1].duration, "1:00");
        let Some(TopResult::Song(top)) = out.top else { panic!() };
        assert_eq!(top.duration, "3:05");
    }
}
