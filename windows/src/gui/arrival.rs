//! Uscite in arrivo nella finestra: controllo degli artisti, pagina dell'album, conto alla rovescia.
//! Niente timer propri: tutto passa dalla lettura periodica del player (`tick`), e della pagina ci
//! si occupa solo mentre si vede.

use std::collections::{HashSet, VecDeque};

use slint::ComponentHandle;

use super::{App, ArtistView, ListNow, Load, Net, Page, Spot, friendly, spawn};
use crate::diag;
use crate::queue::Track;
use crate::releases::{self, Kind, Release};
use crate::timeutil::{local_date, local_midnight_ms, now_ms};
use crate::upcoming::{Upcoming, reread};
use crate::ytmusic::{AlbumItem, AlbumPage, ArtistPage};

/// Ogni quanto si guarda se qualche artista seguito ha dati di più di sei ore.
const SWEEP_MS: i64 = 3_600_000;
/// Vita di una pagina di album in arrivo.
const PAGE_TTL_MS: i64 = 3_600_000;
/// Artisti seguiti controllati insieme.
const SWEEP_WIDTH: usize = 2;
/// Attesa dopo lo zero, poi i tre tentativi se YouTube mostra ancora brani grigi.
const ZERO_DELAY_MS: i64 = 5_000;
const RETRY_MS: [i64; 3] = [30_000, 120_000, 600_000];

#[derive(Default)]
pub(super) struct Arrival {
    /// Quando la pagina mostrata va rifatta: mezzanotte, o l'istante di un'uscita.
    pub cards_at: Option<i64>,
    swept: i64,
    /// Artisti in controllo: mai due richieste insieme per lo stesso.
    checking: HashSet<String>,
    /// Seguiti che aspettano il loro turno.
    queue: VecDeque<String>,
    wait: Option<Wait>,
}

/// Riletture di una pagina dopo il conto alla rovescia.
struct Wait {
    id: String,
    release: i64,
    next: i64,
    tries: usize,
}

/// La pagina dell'album in vista va riletta adesso?
fn reload_due(wait: &mut Option<Wait>, page: &AlbumPage, now: i64) -> bool {
    // Letta prima dell'uscita: dopo lo zero (o a mezzanotte) è vecchia. Letta dopo l'istante certo
    // con i brani ancora grigi: stesse attese, senza la prima rilettura.
    if let Some(u) = page.upcoming.filter(|u| u.exact || u.at > page.loaded_at) {
        if !wait.as_ref().is_some_and(|w| w.id == page.id && w.release == u.at) {
            let (next, tries) = if u.at > page.loaded_at { (u.at + ZERO_DELAY_MS, 0) } else { (page.loaded_at + RETRY_MS[0], 1) };
            *wait = Some(Wait { id: page.id.clone(), release: u.at, next, tries });
        }
    }
    if let Some(w) = wait.as_mut().filter(|w| w.id == page.id && now >= w.next) {
        if w.tries > 0 && page.grey.is_empty() {
            // YouTube ha sbloccato i brani.
            *wait = None;
        } else {
            w.next = RETRY_MS.get(w.tries).map_or(i64::MAX, |ms| now + ms);
            w.tries += 1;
            return true;
        }
    }
    page.upcoming.is_some() && now - page.loaded_at >= PAGE_TTL_MS
}

impl App {
    /// Pagina artista: con un disco in arrivo i dati valgono al massimo un'ora.
    pub(super) fn check_artist_page(&mut self, id: String) {
        let waiting = !releases::coming(&self.rel.stored(&id), now_ms()).is_empty();
        self.check_older_than(id, if waiting { PAGE_TTL_MS } else { releases::STALE_MS });
    }

    /// Uscite di un artista (seguito, o appena seguito), se vecchie di 6 ore.
    pub(super) fn check_artist_releases(&mut self, id: String) {
        self.check_older_than(id, releases::STALE_MS);
    }

    fn check_older_than(&mut self, id: String, age: i64) {
        let checked = self.rel.checked_at(&id);
        if now_ms() - checked < age || !self.arrival.checking.insert(id.clone()) {
            return;
        }
        let stored = self.rel.stored(&id);
        let first = checked == 0;
        spawn(
            &self.net,
            move |n| {
                let r = releases::refresh_artist(&n.yt(), &id, None, &stored, first);
                (id, r)
            },
            |app, (id, r)| {
                app.arrival.checking.remove(&id);
                match r {
                    Ok((_, list)) => app.rel.put(&id, list, now_ms()),
                    Err(e) => diag::log(format!("Uscite di {id} non aggiornate: {e}")),
                }
                app.next_followed();
            },
        );
    }

    pub(super) fn update_home_releases(&mut self) {
        if !self.home_needs_releases() {
            self.arrival.queue.clear();
            self.arrival.swept = 0;
        } else if self.arrival.swept == 0 && !diag::shots() {
            self.check_followed(now_ms());
        }
    }

    fn check_followed(&mut self, now: i64) {
        self.arrival.swept = now;
        self.arrival.queue = self.lib.followed().iter().map(|f| f.id.clone()).collect();
        self.next_followed();
    }

    fn next_followed(&mut self) {
        while self.arrival.checking.len() < SWEEP_WIDTH {
            let Some(id) = self.arrival.queue.pop_front() else { break };
            if self.lib.is_following(&id) {
                self.check_artist_releases(id);
            }
        }
    }

    /// Legge la pagina di un album. `again`: rilettura di una già mostrata, che resta se fallisce.
    /// La pagina compare subito; il giorno chiesto ad Apple arriva dopo.
    pub(super) fn load_album(&mut self, id: String, again: bool) {
        let ask = id.clone();
        // La data salvata, o quella della pagina già aperta.
        let known = self.rel.known(&id).or_else(|| {
            self.stack.iter().find_map(|(p, _)| match p {
                Page::Album { id: other, load: Load::Ready(pg), .. } if *other == id => pg.upcoming,
                _ => None,
            })
        });
        spawn(&self.net, move |n| n.yt().album(&ask).map_err(|e| e.to_string()), move |app, r| {
            let mut page = match r {
                Ok(page) => page,
                Err(e) if again => return diag::log(format!("Album {id} non riletto: {e}")),
                Err(e) => {
                    let shown = app.put_album(&id, Err(e));
                    return app.page_loaded(shown);
                }
            };
            let pending = page.pending_date;
            if pending {
                page.prefill(known, now_ms());
            } else {
                app.rel.observed(&page);
            }
            let shown = app.put_album(&id, Ok(page.clone()));
            if !again {
                app.page_loaded(shown);
            }
            if pending {
                spawn(
                    &app.net,
                    move |n: &Net| {
                        // Senza una data nota si rilegge una volta prima di chiedere ad Apple.
                        if known.is_none() {
                            page = reread(page, &n.yt());
                        }
                        let answered = page.resolve_date(&n.http).is_ok();
                        (page, answered)
                    },
                    move |app, (page, answered)| {
                        if answered {
                            app.rel.observed(&page);
                        }
                        app.put_album(&id, Ok(page));
                    },
                );
            }
        });
    }

    /// Mette la pagina in tutte quelle aperte su quell'album; vero se è quella in vista.
    fn put_album(&mut self, id: &str, page: Result<AlbumPage, String>) -> bool {
        for (p, _) in self.stack.iter_mut() {
            if let Page::Album { id: other, title, load } = p {
                if other == id {
                    *load = match &page {
                        Ok(pg) => {
                            *title = pg.title.clone();
                            Load::Ready(pg.clone())
                        }
                        Err(e) => Load::Failed(friendly(e)),
                    };
                }
            }
        }
        matches!(self.stack.last(), Some((Page::Album { id: other, .. }, _)) if other == id)
    }

    pub(super) fn arrival_tick(&mut self, now: i64) {
        if self.home_needs_releases() && now - self.arrival.swept >= SWEEP_MS {
            self.check_followed(now);
        }
        // Ridotta a icona o coperta da player e coda: niente timer né richieste.
        if self.ui.window().is_minimized() || self.ui.get_show_full() || self.ui.get_show_queue() {
            return;
        }
        // Vale anche al risveglio del PC: il confronto è con l'ora vera.
        if self.arrival.cards_at.is_some_and(|at| now >= at) {
            self.render();
        }
        if let Some((Page::Album { load: Load::Ready(p), .. }, _)) = self.stack.last_mut() {
            if reload_due(&mut self.arrival.wait, p, now) {
                p.loaded_at = now;
                let id = p.id.clone();
                self.load_album(id, true);
            }
        }
        self.arrival_clock(now);
    }

    /// Solo il testo del conto alla rovescia: la pagina non si rifà ogni secondo.
    pub(super) fn arrival_clock(&self, now: i64) {
        let text = match self.stack.last() {
            Some((Page::Album { load: Load::Ready(p), .. }, _)) => {
                p.upcoming.filter(|u| u.active(now, local_date)).map(|u| u.value(now, local_date)).unwrap_or_default()
            }
            _ => String::new(),
        };
        let list = self.ui.global::<ListNow>();
        if list.get_countdown() != text.as_str() {
            list.set_countdown(text.into());
        }
    }

    /// Prova visiva (HYBRIS_SHOTS): uscite finte in memoria, niente rete.
    pub(super) fn arrival_shot(&mut self, step: &str) {
        const ARTIST: &str = "UCshot";
        const NAME: &str = "Artista di prova";
        let now = now_ms();
        let day = |n: i64| Upcoming { at: local_midnight_ms(local_date(now).plus_days(n)), exact: false };
        let exact = |ms: i64| Upcoming { at: now + ms, exact: true };
        let release = |id: &str, kind: Kind, title: &str, upcoming: Option<Upcoming>| Release {
            artist_id: ARTIST.into(),
            artist_name: NAME.into(),
            id: id.into(),
            kind,
            title: title.into(),
            subtitle: if upcoming.is_some() { "Album in uscita".into() } else { "Album • 2026".into() },
            thumb: String::new(),
            year: None,
            first_seen_at: now,
            baseline: false,
            position: 0,
            duration: String::new(),
            album_id: None,
            track_titles: Default::default(),
            released_at: upcoming.is_none().then_some(now),
            upcoming,
            inspected: true,
            exact_at: None,
        };
        let releases = vec![
            release("s1", Kind::Album, "Un titolo lunghissimo che non entra in una copertina", Some(day(9))),
            release("s2", Kind::Single, "Domani mattina", Some(day(1))),
            release("s3", Kind::Single, "Oggi", Some(day(0))),
            release("s4", Kind::Album, "Già uscito", None),
        ];
        self.stack.clear();
        match step {
            "arrivo-home" | "arrivo-artista" => {
                self.lib.set_following(ARTIST, NAME, "", true);
                self.rel.put(ARTIST, releases, now);
                if step == "arrivo-home" {
                    self.tab = 0;
                    self.ui.set_tab(0);
                } else {
                    let albums = vec![AlbumItem { id: "s4".into(), title: "Già uscito".into(), subtitle: "2026".into(), thumb: String::new(), is_single: false }];
                    let page = ArtistPage { id: ARTIST.into(), name: NAME.into(), albums, ..Default::default() };
                    let view = ArtistView { id: ARTIST.into(), name: NAME.into(), load: Load::Ready(page), all: None, show_all: false, singles: false };
                    self.stack.push((Page::Artist(view), Spot::default()));
                }
            }
            _ => {
                // Con meno di un giorno non è uscito niente: nessun pulsante.
                let (upcoming, released) = match step {
                    "arrivo-giorno" => (day(9), 1),
                    "arrivo-ore" => (exact(4 * 3_600_000 + 12 * 60_000 + 33_000), 0),
                    _ => (exact(9 * 86_400_000 + 4 * 3_600_000 + 12 * 60_000 + 33_000), 2),
                };
                let tracks: Vec<Track> = ["Primo singolo", "Secondo singolo", "Un brano dal titolo davvero molto lungo che non ci sta", "Quarto", "Quinto"]
                    .iter()
                    .enumerate()
                    .map(|(i, t)| Track { id: format!("shot{i}"), title: t.to_string(), artists: NAME.into(), duration: "3:24".into(), ..Default::default() })
                    .collect();
                let page = AlbumPage {
                    id: "shot".into(),
                    title: "Album di prova".into(),
                    type_and_year: "Album in uscita • 2027".into(),
                    artist: NAME.into(),
                    info: "5 brani".into(),
                    grey: tracks.iter().skip(released).map(|t| t.id.clone()).collect(),
                    tracks,
                    upcoming: Some(upcoming),
                    loaded_at: now,
                    ..Default::default()
                };
                self.stack.push((Page::Album { id: "shot".into(), title: "Album di prova".into(), load: Load::Ready(page) }, Spot::default()));
            }
        }
        self.render_scrolled_top();
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn page(loaded_at: i64, upcoming: Option<i64>, grey: bool) -> AlbumPage {
        let mut p = AlbumPage { id: "a".into(), loaded_at, upcoming: upcoming.map(|at| Upcoming { at, exact: true }), ..Default::default() };
        if grey {
            p.grey.insert("x".into());
        }
        p
    }

    #[test]
    fn after_zero_one_reload_and_three_retries() {
        let mut wait = None;
        let before = page(1_000, Some(100_000), true);
        assert!(!reload_due(&mut wait, &before, 2_000));
        assert!(!reload_due(&mut wait, &before, 104_999), "qualche secondo di attesa");
        assert!(reload_due(&mut wait, &before, 105_000));
        // La pagina riletta non ha più la data ma YouTube mostra ancora i brani grigi.
        let mut now = 105_000;
        let grey = page(now, None, true);
        assert!(!reload_due(&mut wait, &grey, now + 1_000), "niente giri a vuoto");
        for ms in RETRY_MS {
            assert!(!reload_due(&mut wait, &grey, now + ms - 1));
            now += ms;
            assert!(reload_due(&mut wait, &grey, now));
        }
        assert!(!reload_due(&mut wait, &grey, now + 10 * PAGE_TTL_MS), "finiti i tentativi");
    }

    #[test]
    fn retries_stop_when_songs_unlock_and_a_moved_date_restarts() {
        let mut wait = None;
        assert!(!reload_due(&mut wait, &page(0, Some(10_000), true), 1));
        assert!(reload_due(&mut wait, &page(0, Some(10_000), true), 15_000));
        assert!(!reload_due(&mut wait, &page(15_000, None, false), 15_000 + RETRY_MS[0]));
        assert!(wait.is_none());
        let moved = page(20_000, Some(900_000), true);
        assert!(!reload_due(&mut wait, &moved, 30_000));
        assert!(reload_due(&mut wait, &moved, 905_000));
    }

    #[test]
    fn opened_just_after_release_retries_three_times() {
        let mut wait = None;
        let mut now = 50_000;
        for (i, ms) in RETRY_MS.iter().enumerate() {
            // Ogni rilettura dà ancora brani grigi, con l'istante certo passato.
            let page = page(now, Some(10_000), true);
            assert!(!reload_due(&mut wait, &page, now + ms - 1), "{i}");
            now += ms;
            assert!(reload_due(&mut wait, &page, now), "{i}");
        }
        assert!(!reload_due(&mut wait, &page(now, Some(10_000), true), now + PAGE_TTL_MS - 1), "finiti i tentativi");
    }

    #[test]
    fn upcoming_pages_expire_after_an_hour() {
        let mut wait = None;
        let far = page(0, Some(10 * PAGE_TTL_MS), true);
        assert!(!reload_due(&mut wait, &far, PAGE_TTL_MS - 1));
        assert!(reload_due(&mut wait, &far, PAGE_TTL_MS));
        assert!(!reload_due(&mut wait, &page(0, None, true), 5 * PAGE_TTL_MS), "un album normale non si rilegge");
    }
}
