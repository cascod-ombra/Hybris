//! "Aggiungi a questa playlist" e "Brani consigliati" della pagina playlist (PlaylistDetail.kt di
//! Android): ricerca di brani con un "+" ciascuno, e consigliati presi dalla radio di tre brani a
//! caso della playlist (playlistSuggestions di MainViewModel.kt).

use std::collections::HashSet;
use std::rc::Rc;
use std::time::Duration;

use super::actions::Dialog;
use super::model::{Ic, B};
use super::BlockKind as K;
use super::pages::Act;
use super::{spawn, with_app, App, Net, Page};
use crate::queue::Track;
use crate::i18n::tr;

const SEEDS: usize = 3;
const MAX: usize = 20;
/// Consigliati mostrati in fondo alla playlist.
pub const SHOWN: usize = 10;
/// Si cerca quando si smette di scrivere.
const DEBOUNCE: Duration = Duration::from_millis(400);
const SEARCH_MAX: usize = 50;

/// Indici dei brani da cui partono le radio: sempre gli stessi per la stessa playlist e lo stesso
/// giro, così "Aggiorna" (giro dopo) ne propone altri.
pub fn seeds(len: usize, round: u32) -> Vec<usize> {
    let mut idx: Vec<usize> = (0..len).collect();
    fastrand::Rng::with_seed(len as u64 * 31 + round as u64).shuffle(&mut idx);
    idx.truncate(SEEDS);
    idx
}

/// Un po' da ciascuna radio, alternando (così non sono tutti dello stesso artista), senza doppioni
/// né brani già nella playlist.
pub fn interleave(lists: &[Vec<Track>], present: &HashSet<String>) -> Vec<Track> {
    let mut out: Vec<Track> = Vec::new();
    let longest = lists.iter().map(Vec::len).max().unwrap_or(0);
    for i in 0..longest {
        for t in lists.iter().filter_map(|l| l.get(i)) {
            if !present.contains(&t.id) && !out.iter().any(|o| o.id == t.id) {
                out.push(t.clone());
            }
        }
    }
    out.truncate(MAX);
    out
}

/// Lavoro di rete: le radio dei semi in parallelo. Se non rispondono la lista resta vuota e la
/// sezione non si mostra (come Android).
pub fn fetch(n: &Net, tracks: &[Track], round: u32) -> Vec<Track> {
    if tracks.is_empty() {
        return Vec::new();
    }
    let present: HashSet<String> = tracks.iter().map(|t| t.id.clone()).collect();
    let ids: Vec<&str> = seeds(tracks.len(), round).into_iter().map(|i| tracks[i].id.as_str()).collect();
    let lists: Vec<Vec<Track>> = std::thread::scope(|s| {
        let hs: Vec<_> = ids.iter().map(|id| s.spawn(move || n.yt().radio(id).unwrap_or_default())).collect();
        hs.into_iter().map(|h| h.join().unwrap_or_default()).collect()
    });
    interleave(&lists, &present)
}

/// Riga di un brano con il "+" (spunta in colore se è già nella playlist).
pub fn add_row(t: &Track, added: bool) -> B {
    B {
        kind: K::Browse,
        title: t.title.clone(),
        subtitle: if t.duration.is_empty() { t.artists.clone() } else { format!("{} • {}", t.artists, t.duration) },
        cover: t.thumbnail.clone(),
        icon: if added { Ic::CheckCircle } else { Ic::AddCircle },
        favorite: added,
        extra: if added { tf!("Togli {}", t.title) } else { tf!("Aggiungi {}", t.title) },
        // Copertina 48 come le righe di Android.
        value: 48.0,
        ..Default::default()
    }
}

/// Quello che mostra la finestra "Aggiungi a …".
pub struct AddTracks {
    pub uid: String,
    pub name: String,
    pub seq: u64,
    pub results: Vec<Track>,
    pub error: Option<String>,
    pub loading: bool,
    /// Consigliati prima di scrivere (None finché arrivano).
    pub suggest: Option<Vec<Track>>,
}

fn short(q: &str) -> bool {
    q.trim().chars().count() < 2
}

impl App {
    fn has_track(&self, uid: &str, id: &str) -> bool {
        self.lib.playlist(uid).is_some_and(|p| p.track_ids.iter().any(|x| x == id))
    }

    /// Consigliati della playlist aperta: all'apertura, con "Aggiorna" e quando si riempie.
    pub(crate) fn load_suggested(&mut self) {
        let Some((Page::Local(v), _)) = self.stack.last() else { return };
        let (uid, round) = (v.uid.clone(), v.round);
        let tracks = self.lib.playlist_tracks(&uid);
        let empty = tracks.is_empty();
        if let Some((Page::Local(v), _)) = self.stack.last_mut() {
            v.suggest = if empty { Some(Vec::new()) } else { None };
        }
        if empty {
            return;
        }
        spawn(&self.net, move |n| fetch(n, &tracks, round), move |app, list| {
            for (p, _) in app.stack.iter_mut() {
                if let Page::Local(v) = p {
                    if v.uid == uid && v.round == round {
                        v.suggest = Some(list.clone());
                    }
                }
            }
        });
    }

    pub(crate) fn refresh_suggested(&mut self) {
        if let Some(v) = self.top_local() {
            v.round += 1;
        }
        self.load_suggested();
        self.render();
    }

    pub(crate) fn open_add_tracks(&mut self) {
        let Some((Page::Local(v), _)) = self.stack.last() else { return };
        let uid = v.uid.clone();
        // I consigliati del primo giro sono gli stessi della pagina: si riusano se ci sono già.
        let suggest = if v.round == 0 { v.suggest.clone().filter(|s| !s.is_empty()) } else { None };
        let name = self.lib.playlist(&uid).map(|p| p.name.clone()).unwrap_or_default();
        self.open_dialog(Dialog::AddTracks(AddTracks { uid, name, seq: 0, results: Vec::new(), error: None, loading: false, suggest }));
    }

    /// Rete che parte con la finestra: i consigliati, se la pagina non li aveva.
    pub(crate) fn load_add_tracks(&mut self) {
        let Some(Dialog::AddTracks(a)) = &self.dialog else { return };
        if a.suggest.is_some() {
            return;
        }
        let uid = a.uid.clone();
        let tracks = self.lib.playlist_tracks(&uid);
        spawn(&self.net, move |n| fetch(n, &tracks, 0), move |app, list| {
            if let Some(Dialog::AddTracks(a)) = &mut app.dialog {
                if a.uid == uid {
                    a.suggest = Some(list);
                    app.show_dialog();
                }
            }
        });
    }

    /// Blocchi della finestra; restituisce il titolo.
    pub(crate) fn add_tracks_blocks(&self, a: &AddTracks, query: &str, blocks: &mut Vec<B>, acts: &mut Vec<Act>) -> String {
        let note = |s: &str| B { kind: K::Text, subtitle: s.into(), ..Default::default() };
        let rows: &[Track] = if short(query) {
            let s = a.suggest.as_deref().unwrap_or(&[]);
            if s.is_empty() {
                blocks.push(note(tr("Cerca un brano e tocca + per aggiungerlo.")));
            } else {
                blocks.push(B { kind: K::Text, title: tr("Consigliati").into(), value: 17.0, ..Default::default() });
            }
            acts.push(Act::None);
            s
        } else {
            if a.loading && a.results.is_empty() {
                blocks.push(B::titled(K::Loading, ""));
                acts.push(Act::None);
            } else if let Some(e) = &a.error {
                blocks.push(note(e));
                acts.push(Act::None);
            } else if a.results.is_empty() {
                blocks.push(note(tr("Nessun brano trovato.")));
                acts.push(Act::None);
            }
            &a.results
        };
        for t in rows {
            blocks.push(add_row(t, self.has_track(&a.uid, &t.id)));
            acts.push(Act::Add(Rc::new(t.clone())));
        }
        tf!("Aggiungi a \"{}\"", a.name)
    }

    /// Testo cambiato nella finestra: si cerca dopo una pausa.
    pub(crate) fn add_tracks_edited(&mut self, text: &str) {
        let Some(Dialog::AddTracks(a)) = &mut self.dialog else { return };
        a.seq += 1;
        a.error = None;
        let (seq, q) = (a.seq, text.trim().to_string());
        if short(&q) {
            a.results.clear();
            a.loading = false;
        } else {
            a.loading = true;
            slint::Timer::single_shot(DEBOUNCE, move || with_app(move |app| app.add_tracks_search(seq, q)));
        }
        self.show_dialog();
    }

    fn add_tracks_search(&mut self, seq: u64, q: String) {
        if !matches!(&self.dialog, Some(Dialog::AddTracks(a)) if a.seq == seq) {
            return;
        }
        spawn(&self.net, move |n| n.yt().search_songs(&q, SEARCH_MAX).map_err(|e| e.to_string()), move |app, r| {
            let Some(Dialog::AddTracks(a)) = &mut app.dialog else { return };
            if a.seq != seq {
                return;
            }
            a.loading = false;
            match r {
                Ok(list) => a.results = list,
                Err(e) => {
                    crate::diag::log(format!("UI: ricerca per la playlist non riuscita: {e}"));
                    a.error = Some(tr("Ricerca non riuscita: controlla la connessione").into());
                }
            }
            app.show_dialog();
        });
    }

    /// "+" di un brano: nella finestra aggiunge o toglie, in fondo alla pagina aggiunge (e il brano
    /// sparisce dai consigliati).
    pub(crate) fn add_act(&mut self, t: &Track, in_dialog: bool) {
        let uid = match (&self.dialog, self.stack.last()) {
            (Some(Dialog::AddTracks(a)), _) if in_dialog => a.uid.clone(),
            (_, Some((Page::Local(v), _))) if !in_dialog => v.uid.clone(),
            _ => return,
        };
        let was_empty = self.lib.playlist(&uid).is_some_and(|p| p.track_ids.is_empty());
        if self.has_track(&uid, &t.id) {
            if in_dialog {
                self.lib.remove_from_playlist(&uid, std::slice::from_ref(&t.id));
            }
        } else {
            self.lib.add_to_playlist(&uid, std::slice::from_ref(t));
        }
        if was_empty && self.top_local().is_some_and(|v| v.uid == uid) {
            self.load_suggested();
        }
        if in_dialog {
            self.show_dialog();
        }
        self.render();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn t(id: &str) -> Track {
        Track { id: id.into(), title: id.into(), ..Default::default() }
    }

    #[test]
    fn seeds_are_stable_and_change_with_round() {
        assert_eq!(seeds(10, 0), seeds(10, 0));
        assert_eq!(seeds(10, 0).len(), 3);
        assert_eq!(seeds(2, 0).len(), 2, "playlist corta: tutti i brani");
        assert!(seeds(0, 0).is_empty());
        assert!((0..5).any(|r| seeds(10, r) != seeds(10, 0)), "Aggiorna cambia i semi");
        let mut s = seeds(10, 3);
        s.sort();
        s.dedup();
        assert_eq!(s.len(), 3, "niente semi ripetuti");
    }

    #[test]
    fn interleave_alternates_and_skips_present() {
        let lists = vec![vec![t("a1"), t("a2"), t("dup")], vec![t("b1"), t("dup"), t("b3")], vec![]];
        let present: HashSet<String> = ["a2".to_string()].into();
        let ids: Vec<String> = interleave(&lists, &present).into_iter().map(|t| t.id).collect();
        assert_eq!(ids, ["a1", "b1", "dup", "b3"]);
        let many = vec![(0..30).map(|i| t(&format!("x{i}"))).collect::<Vec<_>>()];
        assert_eq!(interleave(&many, &HashSet::new()).len(), MAX);
    }

    #[test]
    fn row_shows_added_state() {
        let mut tr = t("a");
        tr.artists = "Artista".into();
        tr.duration = "3:05".into();
        let b = add_row(&tr, false);
        assert_eq!(b.subtitle, "Artista • 3:05");
        assert!(matches!(b.icon, Ic::AddCircle) && !b.favorite);
        let b = add_row(&tr, true);
        assert!(matches!(b.icon, Ic::CheckCircle) && b.favorite);
        assert!(short(" a ") && !short("ab"));
    }
}
