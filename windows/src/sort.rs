//! Ordinamento e ricerca dentro una playlist (porting di PlaylistSort.kt).

use std::cmp::Ordering;
use std::collections::{BTreeSet, HashMap};

use crate::queue::Track;
use crate::i18n::tr;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SortKey {
    Added,
    Title,
    Artist,
    Album,
    Release,
    Tag,
}

impl SortKey {
    pub const ALL: [SortKey; 6] = [SortKey::Added, SortKey::Title, SortKey::Artist, SortKey::Album, SortKey::Release, SortKey::Tag];

    pub fn label(self) -> &'static str {
        match self {
            SortKey::Added => tr("Data di aggiunta"),
            SortKey::Title => tr("Titolo"),
            SortKey::Artist => tr("Artista"),
            SortKey::Album => tr("Album"),
            SortKey::Release => tr("Data di uscita"),
            SortKey::Tag => tr("Tag"),
        }
    }

    pub fn descending_first(self) -> bool {
        self == SortKey::Release
    }

    pub fn needs_meta(self) -> bool {
        matches!(self, SortKey::Album | SortKey::Release)
    }

    pub fn code(self) -> &'static str {
        match self {
            SortKey::Added => "added",
            SortKey::Title => "title",
            SortKey::Artist => "artist",
            SortKey::Album => "album",
            SortKey::Release => "release",
            SortKey::Tag => "tag",
        }
    }

    pub fn from_code(s: &str) -> SortKey {
        SortKey::ALL.into_iter().find(|k| k.code() == s).unwrap_or(SortKey::Added)
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct SortState {
    pub key: SortKey,
    pub descending: bool,
}

impl Default for SortState {
    fn default() -> Self {
        SortState { key: SortKey::Added, descending: false }
    }
}

impl SortState {
    /// Tocco su un criterio: se è già scelto si inverte il verso, altrimenti si parte dal suo verso.
    pub fn tap(self, k: SortKey) -> SortState {
        if k == self.key { SortState { key: k, descending: !self.descending } } else { SortState { key: k, descending: k.descending_first() } }
    }
}

/// Album e anno di un brano, quando sono già stati letti.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct TrackExtra {
    pub album: Option<String>,
    pub year: Option<i32>,
}

/// Minuscole senza accenti: "Guè" trova "gue".
pub fn fold(s: &str) -> String {
    let mut out = String::with_capacity(s.len());
    for c in s.chars() {
        let base = match c {
            'à' | 'á' | 'â' | 'ã' | 'ä' | 'å' | 'À' | 'Á' | 'Â' | 'Ã' | 'Ä' | 'Å' => 'a',
            'è' | 'é' | 'ê' | 'ë' | 'È' | 'É' | 'Ê' | 'Ë' => 'e',
            'ì' | 'í' | 'î' | 'ï' | 'Ì' | 'Í' | 'Î' | 'Ï' => 'i',
            'ò' | 'ó' | 'ô' | 'õ' | 'ö' | 'Ò' | 'Ó' | 'Ô' | 'Õ' | 'Ö' => 'o',
            'ù' | 'ú' | 'û' | 'ü' | 'Ù' | 'Ú' | 'Û' | 'Ü' => 'u',
            'ç' | 'Ç' => 'c',
            'ñ' | 'Ñ' => 'n',
            'ý' | 'ÿ' | 'Ý' => 'y',
            _ => c,
        };
        out.extend(base.to_lowercase());
    }
    out
}

fn text(a: &str, b: &str) -> Ordering {
    fold(a).cmp(&fold(b))
}

pub fn artist_of(t: &Track) -> &str {
    if t.main_artist.trim().is_empty() { t.artists.trim() } else { t.main_artist.trim() }
}

fn first_tag<'a>(tags: &'a HashMap<String, BTreeSet<String>>, id: &str) -> Option<&'a String> {
    tags.get(id).and_then(|s| s.iter().min_by(|a, b| text(a, b)))
}

/// I brani senza il dato richiesto vanno sempre in fondo; a parità resta l'ordine di aggiunta.
pub fn sort(tracks: &[Track], state: SortState, extras: &HashMap<String, TrackExtra>, tags: &HashMap<String, BTreeSet<String>>) -> Vec<Track> {
    let dir = |o: Ordering| if state.descending { o.reverse() } else { o };
    let album = |t: &Track| extras.get(&t.id).and_then(|e| e.album.as_deref()).filter(|a| !a.trim().is_empty()).map(str::to_string);
    let year = |t: &Track| extras.get(&t.id).and_then(|e| e.year);
    fn missing_last<T>(a: Option<T>, b: Option<T>, cmp: impl Fn(&T, &T) -> Ordering) -> Ordering {
        match (a, b) {
            (None, None) => Ordering::Equal,
            (None, _) => Ordering::Greater,
            (_, None) => Ordering::Less,
            (Some(x), Some(y)) => cmp(&x, &y),
        }
    }
    let by_album = |a: &Track, b: &Track| missing_last(album(a), album(b), |x, y| dir(text(x, y)));
    let mut idx: Vec<(usize, &Track)> = tracks.iter().enumerate().collect();
    idx.sort_by(|(ia, a), (ib, b)| {
        let o = match state.key {
            SortKey::Added => dir(ia.cmp(ib)),
            SortKey::Title => dir(text(&a.title, &b.title)),
            SortKey::Artist => dir(text(artist_of(a), artist_of(b))).then_with(|| by_album(a, b)),
            SortKey::Album => by_album(a, b).then_with(|| dir(text(artist_of(a), artist_of(b)))),
            SortKey::Release => missing_last(year(a), year(b), |x, y| dir(x.cmp(y)))
                .then_with(|| text(&album(a).unwrap_or_default(), &album(b).unwrap_or_default())),
            SortKey::Tag => missing_last(first_tag(tags, &a.id), first_tag(tags, &b.id), |x, y| dir(text(x, y))),
        };
        o.then_with(|| ia.cmp(ib))
    });
    idx.into_iter().map(|(_, t)| t.clone()).collect()
}

fn initial(s: &str) -> String {
    match fold(s).chars().find(|c| c.is_alphanumeric()) {
        Some(c) if !c.is_numeric() => c.to_uppercase().collect(),
        _ => "#".into(),
    }
}

/// Etichetta del gruppo di un brano (barra di scorrimento rapido).
pub fn group_label(t: &Track, key: SortKey, extras: &HashMap<String, TrackExtra>, tags: &HashMap<String, BTreeSet<String>>) -> Option<String> {
    match key {
        SortKey::Added => None,
        SortKey::Title => Some(initial(&t.title)),
        SortKey::Artist => Some(initial(artist_of(t))),
        SortKey::Album => Some(extras.get(&t.id).and_then(|e| e.album.clone()).filter(|a| !a.trim().is_empty()).unwrap_or_else(|| tr("Senza album").into())),
        SortKey::Release => Some(extras.get(&t.id).and_then(|e| e.year).map(|y| y.to_string()).unwrap_or_else(|| tr("Senza data").into())),
        SortKey::Tag => Some(first_tag(tags, &t.id).map(|t| format!("#{t}")).unwrap_or_else(|| tr("Senza tag").into())),
    }
}

/// Ricerca nella playlist: ogni parola deve comparire in titolo, artista o album.
pub fn filter(tracks: Vec<Track>, query: &str, extras: &HashMap<String, TrackExtra>) -> Vec<Track> {
    let words: Vec<String> = fold(query).split_whitespace().map(str::to_string).collect();
    if words.is_empty() {
        return tracks;
    }
    tracks
        .into_iter()
        .filter(|t| {
            let album = extras.get(&t.id).and_then(|e| e.album.clone()).unwrap_or_default();
            let hay = fold(&format!("{} {} {}", t.title, t.artists, album));
            words.iter().all(|w| hay.contains(w.as_str()))
        })
        .collect()
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tr(id: &str, title: &str, artist: &str) -> Track {
        Track { id: id.into(), title: title.into(), artists: artist.into(), ..Default::default() }
    }

    #[test]
    fn sorts_with_missing_last_and_stable_ties() {
        let ts = vec![tr("1", "Zeta", "Guè"), tr("2", "alfa", "Anna"), tr("3", "Èbano", "Guè")];
        let mut ex = HashMap::new();
        ex.insert("1".to_string(), TrackExtra { album: Some("B".into()), year: Some(2020) });
        ex.insert("3".to_string(), TrackExtra { album: Some("A".into()), year: Some(2018) });
        let tags = HashMap::new();
        let ids = |v: Vec<Track>| v.into_iter().map(|t| t.id).collect::<Vec<_>>();
        let s = SortState::default().tap(SortKey::Title);
        assert_eq!(ids(sort(&ts, s, &ex, &tags)), ["2", "3", "1"], "Èbano dopo alfa, senza badare all'accento");
        assert_eq!(ids(sort(&ts, s.tap(SortKey::Title), &ex, &tags)), ["1", "3", "2"]);
        let r = SortState::default().tap(SortKey::Release);
        assert!(r.descending);
        assert_eq!(ids(sort(&ts, r, &ex, &tags)), ["1", "3", "2"], "senza anno in fondo");
        assert_eq!(ids(sort(&ts, r.tap(SortKey::Release), &ex, &tags)), ["3", "1", "2"], "anche nell'altro verso");
        assert_eq!(ids(sort(&ts, SortState::default().tap(SortKey::Artist), &ex, &tags)), ["2", "3", "1"]);
        assert_eq!(group_label(&ts[2], SortKey::Title, &ex, &tags).as_deref(), Some("E"));
        assert_eq!(group_label(&ts[1], SortKey::Album, &ex, &tags).as_deref(), Some("Senza album"));
        assert_eq!(ids(filter(ts.clone(), "gue eba", &ex)), ["3"]);
        assert_eq!(ids(filter(ts, "  ", &ex)).len(), 3);
    }
}
