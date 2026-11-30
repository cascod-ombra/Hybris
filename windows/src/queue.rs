//! Coda di riproduzione (come la coda di ExoPlayer usata da MainViewModel.kt): logica pura,
//! senza rete né audio, così si prova con i test.
//!
//! - Toccare un risultato mette in coda tutta la lista e parte da quel brano.
//! - "Aggiungi alla coda" va dopo il brano corrente e dopo quelli già aggiunti a mano, ma prima
//!   del resto della lista (come su Spotify); a coda vuota parte subito.
//! - Indietro: oltre i 3 s ricomincia il brano, altrimenti va al precedente (seekToPrevious).
//! - Il brano in riproduzione non si toglie dalla coda (come su Android).

use crate::innertube::SearchItem;

#[derive(Clone, Debug, Default, PartialEq)]
pub struct Track {
    pub id: String,
    pub title: String,
    pub artists: String,
    pub duration: String,
    /// Copertina piccola da YouTube Music (vuota se manca).
    pub thumbnail: String,
    /// Primo artista collegato secondo YouTube Music (statistiche, shuffle intelligente).
    pub main_artist: String,
    /// Aggiunto dallo shuffle intelligente, non scelto da chi ascolta.
    pub recommended: bool,
    /// Ascolti come li mostra YouTube Music ("2,4 Mld riproduzioni"), solo per la UI.
    pub plays: String,
}

impl Track {
    /// Durata in secondi da "m:ss" o "h:mm:ss" (0 se manca).
    pub fn duration_sec(&self) -> u64 {
        parse_duration(&self.duration).unwrap_or(0)
    }

    /// Copertina grande: le miniature di YouTube Music si chiedono alla misura voluta,
    /// per i video si passa a hqdefault (come highResThumbUrl su Android).
    pub fn high_thumb(&self) -> String {
        if crate::personal::is_personal(&self.id) {
            return self.thumbnail.clone();
        }
        if self.thumbnail.is_empty() {
            return format!("https://i.ytimg.com/vi/{}/hqdefault.jpg", self.id);
        }
        crate::covers::sized_url(&self.thumbnail, 544)
    }

    pub fn low_thumb(&self) -> String {
        if crate::personal::is_personal(&self.id) {
            return self.thumbnail.clone();
        }
        if self.thumbnail.is_empty() { format!("https://i.ytimg.com/vi/{}/mqdefault.jpg", self.id) } else { self.thumbnail.clone() }
    }
}

/// "3:25" → 205, "1:02:03" → 3723; None se non è una durata.
pub fn parse_duration(t: &str) -> Option<u64> {
    let t = t.trim();
    let parts: Vec<&str> = t.split(':').collect();
    if !(2..=3).contains(&parts.len()) || parts.iter().any(|p| p.is_empty() || p.len() > 2 || !p.bytes().all(|b| b.is_ascii_digit())) {
        return None;
    }
    if parts.last().is_some_and(|p| p.len() != 2) {
        return None;
    }
    Some(parts.iter().fold(0u64, |acc, p| acc * 60 + p.parse::<u64>().unwrap_or(0)))
}

/// 205 → "3:25", 3723 → "1:02:03"; vuota per 0.
pub fn format_duration(sec: u64) -> String {
    if sec == 0 {
        return String::new();
    }
    if sec >= 3600 { format!("{}:{:02}:{:02}", sec / 3600, sec % 3600 / 60, sec % 60) } else { format!("{}:{:02}", sec / 60, sec % 60) }
}

impl From<&SearchItem> for Track {
    fn from(i: &SearchItem) -> Self {
        Track {
            id: i.video_id.clone(),
            title: i.title.clone(),
            artists: i.artists.clone(),
            duration: i.duration.clone(),
            thumbnail: i.thumbnail.clone().unwrap_or_default(),
            ..Default::default()
        }
    }
}

#[derive(Clone, Debug, PartialEq)]
pub struct QueueItem {
    pub track: Track,
    /// Aggiunto con "Aggiungi alla coda" (non fa parte della lista da cui si è partiti).
    pub user_queued: bool,
    /// Posizione nella lista di partenza mentre il casuale è attivo (None = aggiunto dopo).
    pub order: Option<usize>,
}

/// Oltre questa posizione "Indietro" ricomincia il brano invece di tornare al precedente.
pub const PREVIOUS_RESTART_MS: u64 = 3_000;

#[derive(Debug, PartialEq)]
pub enum Added {
    /// La coda era vuota: il brano parte subito.
    Started,
    /// In coda; `ahead` = brani aggiunti a mano che lo precedono.
    Queued { ahead: usize },
}

#[derive(Debug, PartialEq)]
pub enum Previous {
    /// Ricomincia il brano corrente da 0.
    Restart,
    /// Passato al brano precedente.
    Moved,
    /// Coda vuota.
    Nothing,
}

#[derive(Clone, Debug, Default)]
pub struct Queue {
    items: Vec<QueueItem>,
    current: Option<usize>,
}

impl Queue {
    pub fn items(&self) -> &[QueueItem] {
        &self.items
    }

    pub fn current_index(&self) -> Option<usize> {
        self.current
    }

    pub fn current(&self) -> Option<&Track> {
        self.current.and_then(|i| self.items.get(i)).map(|q| &q.track)
    }

    /// Nuova coda che parte da `start` (limitato alla lista). None se la lista è vuota.
    pub fn set(&mut self, tracks: Vec<Track>, start: usize) -> Option<&Track> {
        if tracks.is_empty() {
            return None;
        }
        let start = start.min(tracks.len() - 1);
        self.items = tracks.into_iter().map(|track| QueueItem { track, user_queued: false, order: None }).collect();
        self.current = Some(start);
        self.current()
    }

    pub fn add(&mut self, track: Track) -> Added {
        let Some(cur) = self.current else {
            self.items = vec![QueueItem { track, user_queued: false, order: None }];
            self.current = Some(0);
            return Added::Started;
        };
        let first = cur + 1;
        let mut at = first;
        while at < self.items.len() && self.items[at].user_queued {
            at += 1;
        }
        self.items.insert(at, QueueItem { track, user_queued: true, order: None });
        Added::Queued { ahead: at - first }
    }

    /// Copertina e durata del brano al posto di quelle del videoclip `id` (stesso ID in coda).
    pub fn set_look(&mut self, id: &str, thumbnail: &str, duration: &str) -> bool {
        let mut changed = false;
        for it in self.items.iter_mut().filter(|it| it.track.id == id) {
            if !thumbnail.is_empty() && it.track.thumbnail != thumbnail {
                it.track.thumbnail = thumbnail.to_string();
                changed = true;
            }
            if !duration.is_empty() && it.track.duration != duration {
                it.track.duration = duration.to_string();
                changed = true;
            }
        }
        changed
    }

    pub fn peek_next(&self) -> Option<&Track> {
        self.current.and_then(|i| self.items.get(i + 1)).map(|q| &q.track)
    }

    /// Passa al successivo; None (e niente cambia) se il corrente è l'ultimo o la coda è vuota.
    pub fn advance(&mut self) -> Option<&Track> {
        let next = self.current? + 1;
        if next >= self.items.len() {
            return None;
        }
        self.current = Some(next);
        self.current()
    }

    pub fn previous(&mut self, position_ms: u64) -> Previous {
        let Some(cur) = self.current else { return Previous::Nothing };
        if position_ms > PREVIOUS_RESTART_MS || cur == 0 {
            return Previous::Restart;
        }
        self.current = Some(cur - 1);
        Previous::Moved
    }

    /// Va al brano `i` della coda; None se l'indice non esiste.
    pub fn jump(&mut self, i: usize) -> Option<&Track> {
        if i >= self.items.len() {
            return None;
        }
        self.current = Some(i);
        self.current()
    }

    /// Toglie il brano `i` se c'è e non è quello in riproduzione; `id` evita di togliere il brano
    /// sbagliato se la coda è cambiata nel frattempo.
    pub fn remove(&mut self, i: usize, id: &str) -> bool {
        if i >= self.items.len() || Some(i) == self.current || self.items[i].track.id != id {
            return false;
        }
        self.items.remove(i);
        if let Some(c) = self.current {
            if i < c {
                self.current = Some(c - 1);
            }
        }
        true
    }

    /// "Riproduci dopo": subito dopo il brano corrente, prima di tutto il resto (playNext su Android).
    pub fn play_next(&mut self, track: Track) -> Added {
        let Some(cur) = self.current else {
            self.items = vec![QueueItem { track, user_queued: false, order: None }];
            self.current = Some(0);
            return Added::Started;
        };
        self.items.insert(cur + 1, QueueItem { track, user_queued: true, order: None });
        Added::Queued { ahead: 0 }
    }

    /// Sposta il brano `from` in posizione `to` (trascinamento nella coda); il corrente resta il corrente.
    pub fn move_item(&mut self, from: usize, to: usize) -> bool {
        if from >= self.items.len() || to >= self.items.len() || from == to {
            return false;
        }
        let cur_id = self.current;
        let item = self.items.remove(from);
        self.items.insert(to, item);
        if let Some(c) = cur_id {
            self.current = Some(if c == from {
                to
            } else if from < c && to >= c {
                c - 1
            } else if from > c && to <= c {
                c + 1
            } else {
                c
            });
        }
        true
    }

    /// Mescola i brani dopo il corrente (il corrente non si muove). Restituisce l'ordine di
    /// prima dei successivi, per tornare indietro togliendo il casuale.
    pub fn shuffle_upcoming(&mut self, rng: &mut fastrand::Rng) -> Vec<Track> {
        let Some(cur) = self.current else { return Vec::new() };
        let before: Vec<Track> = self.items[cur + 1..].iter().map(|q| q.track.clone()).collect();
        rng.shuffle(&mut self.items[cur + 1..]);
        before
    }

    /// Rimette i successivi nell'ordine `order` (quelli tolti nel frattempo restano fuori,
    /// quelli aggiunti dopo restano in fondo).
    pub fn restore_upcoming(&mut self, order: &[Track]) {
        let Some(cur) = self.current else { return };
        let mut rest: Vec<QueueItem> = self.items.drain(cur + 1..).collect();
        let mut out = Vec::with_capacity(rest.len());
        for t in order {
            if let Some(p) = rest.iter().position(|q| q.track.id == t.id) {
                out.push(rest.remove(p));
            }
        }
        out.extend(rest);
        self.items.extend(out);
    }

    /// true se la coda è in ordine casuale (normale o intelligente).
    pub fn is_shuffled(&self) -> bool {
        self.items.iter().any(|q| q.order.is_some())
    }

    /// Segna la posizione di partenza dei brani che non l'hanno ancora.
    fn mark_order(&mut self) {
        if self.is_shuffled() {
            return;
        }
        for (i, q) in self.items.iter_mut().enumerate() {
            q.order = Some(i);
        }
    }

    /// Casuale normale: il brano corrente in testa, tutti gli altri mescolati dopo.
    pub fn shuffle_all(&mut self, rng: &mut fastrand::Rng) {
        let Some(cur) = self.current else { return };
        self.mark_order();
        let current = self.items.remove(cur);
        rng.shuffle(&mut self.items);
        self.items.insert(0, current);
        self.current = Some(0);
    }

    /// Fotografia per lo shuffle intelligente: (posizione di partenza, brano) di ogni brano della
    /// coda tranne il corrente, che resta in testa.
    pub fn smart_input(&self) -> Option<(Track, Vec<(usize, Track)>)> {
        smart_input(&self.items, self.current)
    }

    /// Applica lo shuffle intelligente calcolato fuori: solo se la coda è ancora quella fotografata
    /// (stesso brano corrente, stessa lunghezza). Il corrente va in testa, poi `upcoming`.
    pub fn apply_smart(&mut self, current_id: &str, len: usize, upcoming: Vec<(Option<usize>, Track)>) -> bool {
        let Some(cur) = self.current else { return false };
        if self.items.len() != len || self.items[cur].track.id != current_id {
            return false;
        }
        let shuffled = self.is_shuffled();
        let mut current = self.items.remove(cur);
        if !shuffled {
            current.order = Some(cur);
        }
        self.items.clear();
        self.items.push(current);
        for (order, track) in upcoming {
            let user_queued = false;
            self.items.push(QueueItem { track, user_queued, order: Some(order.unwrap_or(usize::MAX)) });
        }
        self.current = Some(0);
        true
    }

    /// Toglie il casuale (e i consigli) senza fermare il brano: i brani della lista tornano
    /// nell'ordine di partenza, quelli prima del corrente prima, gli altri dopo (come su Android).
    pub fn unshuffle(&mut self) {
        let Some(cur) = self.current else { return };
        if !self.is_shuffled() {
            return;
        }
        let items = std::mem::take(&mut self.items);
        let key = |q: &QueueItem| q.order.unwrap_or(usize::MAX);
        let current = items[cur].clone();
        let pivot = if !current.track.recommended {
            key(&current)
        } else {
            items[cur + 1..].iter().find(|q| !q.track.recommended).map(key).unwrap_or(usize::MAX)
        };
        let mut own: Vec<QueueItem> =
            items.into_iter().enumerate().filter(|(i, q)| *i != cur && !q.track.recommended).map(|(_, q)| q).collect();
        own.sort_by_key(key);
        let (before, after): (Vec<_>, Vec<_>) = own.into_iter().partition(|q| key(q) < pivot);
        self.current = Some(before.len());
        self.items = before;
        self.items.push(current);
        self.items.extend(after);
        for q in &mut self.items {
            q.order = None;
        }
    }

    /// Coda finita senza ripeti: si ricomincia dal primo brano. Se era mescolata si rimescola,
    /// così il secondo giro ha un ordine diverso.
    pub fn restart(&mut self, rng: &mut fastrand::Rng) -> Option<&Track> {
        if self.items.is_empty() {
            return None;
        }
        if self.is_shuffled() && self.items.len() > 1 {
            rng.shuffle(&mut self.items);
        }
        self.current = Some(0);
        self.current()
    }

    /// Ripeti tutto: dall'ultimo si torna al primo.
    pub fn wrap_to_start(&mut self) -> Option<&Track> {
        if self.items.is_empty() {
            return None;
        }
        self.current = Some(0);
        self.current()
    }
}

/// Fotografia della coda per lo shuffle intelligente: il corrente e gli altri con la loro posizione
/// di partenza (quella di prima del casuale, se è attivo).
pub fn smart_input(items: &[QueueItem], current: Option<usize>) -> Option<(Track, Vec<(usize, Track)>)> {
    let cur = current?;
    let shuffled = items.iter().any(|q| q.order.is_some());
    let others = items
        .iter()
        .enumerate()
        .filter(|(i, _)| *i != cur)
        .map(|(i, q)| (if shuffled { q.order.unwrap_or(usize::MAX) } else { i }, q.track.clone()))
        .collect();
    Some((items.get(cur)?.track.clone(), others))
}

#[cfg(test)]
mod tests {
    use super::*;

    fn t(id: &str) -> Track {
        Track { id: id.into(), title: id.to_uppercase(), ..Default::default() }
    }
    fn ids(q: &Queue) -> Vec<String> {
        q.items().iter().map(|i| i.track.id.clone()).collect()
    }

    #[test]
    fn restart_goes_back_to_first_and_reshuffles() {
        let mut q = Queue::default();
        let mut rng = fastrand::Rng::with_seed(7);
        assert!(q.restart(&mut rng).is_none());
        let tracks: Vec<Track> = (0..12).map(|i| t(&format!("t{i}"))).collect();
        q.set(tracks.clone(), 0);
        while q.advance().is_some() {}
        assert_eq!(q.restart(&mut rng).unwrap().id, "t0", "senza casuale stesso ordine");
        assert_eq!(ids(&q), tracks.iter().map(|t| t.id.clone()).collect::<Vec<_>>());
        q.shuffle_all(&mut rng);
        let first_round = ids(&q);
        while q.advance().is_some() {}
        q.restart(&mut rng);
        assert_eq!(q.current_index(), Some(0));
        assert_ne!(ids(&q), first_round, "in casuale il secondo giro è rimescolato");
        assert!(q.is_shuffled(), "resta in casuale: si può ancora tornare all'ordine originale");
        q.unshuffle();
        let mut sorted = ids(&q);
        sorted.sort_by_key(|s| s[1..].parse::<u32>().unwrap());
        assert_eq!(ids(&q), sorted);
    }

    #[test]
    fn empty_queue_does_nothing() {
        let mut q = Queue::default();
        assert!(q.current().is_none());
        assert!(q.peek_next().is_none());
        assert!(q.advance().is_none());
        assert_eq!(q.previous(0), Previous::Nothing);
        assert!(q.jump(0).is_none());
        assert!(!q.remove(0, "a"));
        assert!(q.set(vec![], 3).is_none());
        assert!(q.current_index().is_none());
    }

    #[test]
    fn set_starts_from_clicked_result() {
        let mut q = Queue::default();
        assert_eq!(q.set(vec![t("a"), t("b"), t("c")], 1).unwrap().id, "b");
        assert_eq!(q.peek_next().unwrap().id, "c");
        // Indice oltre la fine: si ferma all'ultimo.
        assert_eq!(q.set(vec![t("a"), t("b")], 9).unwrap().id, "b");
    }

    #[test]
    fn last_track_has_no_next() {
        let mut q = Queue::default();
        q.set(vec![t("a"), t("b")], 0);
        assert_eq!(q.advance().unwrap().id, "b");
        assert!(q.peek_next().is_none());
        assert!(q.advance().is_none());
        assert_eq!(q.current().unwrap().id, "b");
    }

    #[test]
    fn previous_restarts_after_3s_or_on_first() {
        let mut q = Queue::default();
        q.set(vec![t("a"), t("b")], 1);
        assert_eq!(q.previous(3_001), Previous::Restart);
        assert_eq!(q.current().unwrap().id, "b");
        assert_eq!(q.previous(3_000), Previous::Moved);
        assert_eq!(q.current().unwrap().id, "a");
        assert_eq!(q.previous(0), Previous::Restart);
        assert_eq!(q.current().unwrap().id, "a");
    }

    #[test]
    fn add_goes_after_other_user_queued_tracks() {
        let mut q = Queue::default();
        assert_eq!(q.add(t("x")), Added::Started);
        assert_eq!(q.current().unwrap().id, "x");
        q.set(vec![t("a"), t("b"), t("c")], 0);
        assert_eq!(q.add(t("u1")), Added::Queued { ahead: 0 });
        assert_eq!(q.add(t("u2")), Added::Queued { ahead: 1 });
        assert_eq!(ids(&q), ["a", "u1", "u2", "b", "c"]);
        // Arrivato a u1, il successivo aggiunto va dopo u2 ma prima di b.
        q.advance();
        assert_eq!(q.add(t("u3")), Added::Queued { ahead: 1 });
        assert_eq!(ids(&q), ["a", "u1", "u2", "u3", "b", "c"]);
        // Sull'ultimo brano: va in fondo.
        q.jump(5);
        assert_eq!(q.add(t("z")), Added::Queued { ahead: 0 });
        assert_eq!(q.peek_next().unwrap().id, "z");
    }

    #[test]
    fn remove_never_takes_the_current_track() {
        let mut q = Queue::default();
        q.set(vec![t("a"), t("b"), t("c"), t("d")], 2);
        assert!(!q.remove(2, "c"));
        assert_eq!(ids(&q), ["a", "b", "c", "d"]);
        // Prima del corrente: l'indice del corrente scala.
        assert!(q.remove(0, "a"));
        assert_eq!(q.current().unwrap().id, "c");
        assert_eq!(q.current_index(), Some(1));
        // ID diverso (coda cambiata nel frattempo) o indice fuori: niente.
        assert!(!q.remove(2, "x"));
        assert!(!q.remove(9, "d"));
        assert!(q.remove(2, "d"));
        assert!(q.peek_next().is_none());
    }

    #[test]
    fn play_next_move_shuffle_and_restore() {
        let mut q = Queue::default();
        assert_eq!(q.play_next(t("x")), Added::Started);
        q.set(vec![t("a"), t("b"), t("c"), t("d")], 1);
        q.play_next(t("n"));
        assert_eq!(ids(&q), ["a", "b", "n", "c", "d"]);
        // Il corrente segue lo spostamento, sia trascinato sia scavalcato.
        assert!(q.move_item(1, 4));
        assert_eq!(ids(&q), ["a", "n", "c", "d", "b"]);
        assert_eq!(q.current().unwrap().id, "b");
        assert!(q.move_item(0, 4));
        assert_eq!(q.current().unwrap().id, "b");
        assert_eq!(q.current_index(), Some(3));
        assert!(!q.move_item(0, 9));
        q.set(vec![t("a"), t("b"), t("c"), t("d"), t("e"), t("f")], 0);
        let mut rng = fastrand::Rng::with_seed(7);
        let before = q.shuffle_upcoming(&mut rng);
        assert_eq!(q.current().unwrap().id, "a");
        let mut sorted = ids(&q);
        sorted.sort();
        assert_eq!(sorted, ["a", "b", "c", "d", "e", "f"]);
        q.add(t("z"));
        q.restore_upcoming(&before);
        assert_eq!(ids(&q), ["a", "b", "c", "d", "e", "f", "z"]);
        q.jump(6);
        assert_eq!(q.wrap_to_start().unwrap().id, "a");
    }

    #[test]
    fn durations_parse_and_format() {
        assert_eq!(parse_duration("3:25"), Some(205));
        assert_eq!(parse_duration("1:02:03"), Some(3723));
        assert_eq!(parse_duration("3:5"), None);
        assert_eq!(parse_duration("Brano"), None);
        assert_eq!(parse_duration(""), None);
        assert_eq!(format_duration(205), "3:25");
        assert_eq!(format_duration(3723), "1:02:03");
        assert_eq!(format_duration(0), "");
    }

    #[test]
    fn many_quick_nexts_stop_at_the_end() {
        let mut q = Queue::default();
        q.set((0..5).map(|i| t(&i.to_string())).collect(), 0);
        let mut last = String::new();
        for _ in 0..20 {
            if let Some(tr) = q.advance() {
                last = tr.id.clone();
            }
        }
        assert_eq!(last, "4");
        assert_eq!(q.current_index(), Some(4));
    }

    #[test]
    fn shuffle_and_back_keeps_current_and_order() {
        let mut q = Queue::default();
        q.set(["a", "b", "c", "d", "e"].iter().map(|s| t(s)).collect(), 2);
        let mut rng = fastrand::Rng::with_seed(7);
        q.shuffle_all(&mut rng);
        assert_eq!(q.current().unwrap().id, "c");
        assert_eq!(q.current_index(), Some(0));
        assert!(q.is_shuffled());
        let mut sorted = ids(&q);
        sorted.sort();
        assert_eq!(sorted, ["a", "b", "c", "d", "e"]);
        // Un brano aggiunto mentre è in casuale finisce in fondo quando si torna all'ordine.
        q.add(t("x"));
        q.unshuffle();
        assert_eq!(ids(&q), ["a", "b", "c", "d", "e", "x"]);
        assert_eq!(q.current().unwrap().id, "c");
        assert!(!q.is_shuffled());
    }

    #[test]
    fn smart_apply_checks_snapshot_and_removes_recommendations() {
        let mut q = Queue::default();
        q.set(["a", "b", "c", "d"].iter().map(|s| t(s)).collect(), 1);
        let (cur, others) = q.smart_input().unwrap();
        assert_eq!(cur.id, "b");
        assert_eq!(others.iter().map(|(i, _)| *i).collect::<Vec<_>>(), [0, 2, 3]);
        let mut rec = t("r");
        rec.recommended = true;
        let up = vec![(Some(3), t("d")), (None, rec), (Some(0), t("a")), (Some(2), t("c"))];
        // Coda cambiata nel frattempo: non si applica.
        assert!(!q.apply_smart("b", 5, up.clone()));
        assert!(q.apply_smart("b", 4, up));
        assert_eq!(ids(&q), ["b", "d", "r", "a", "c"]);
        // Si passa al consiglio, poi si spegne: torna la lista, il corrente è il consiglio.
        q.jump(2);
        q.unshuffle();
        assert_eq!(ids(&q), ["r", "a", "b", "c", "d"]);
        assert_eq!(q.current().unwrap().id, "r");
    }
}
