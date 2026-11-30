//! Tempo realmente ascoltato di ogni brano (pause escluse), registrato alla fine dell'ascolto:
//! base di statistiche, Wrapped e shuffle intelligente. Porta di PlayTracker.kt: qui lo stato del
//! player si legge ogni 200 ms invece di ricevere eventi.

use crate::backup::BPlay;
use crate::queue::Track;
use crate::stats;
use crate::i18n::tr;

/// Sotto i 5 secondi non è un ascolto (tocco sbagliato, salto immediato).
const MIN_RECORD_MS: u64 = 5_000;
/// Un "Avanti" che non ha cambiato brano entro questo tempo non vale per il cambio successivo.
const REASON_TTL_MS: u64 = 3_000;

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Reason {
    /// Avanti, Indietro o un altro brano della coda scelto da chi ascolta.
    Skip,
    /// Nuova coda (setMediaItems su Android): né finito né saltato.
    Replace,
}

/// Ciò che il player suona adesso.
pub struct Now<'a> {
    /// Numero dell'ascolto (`Status::play`).
    pub play: u64,
    pub track: Option<&'a Track>,
    pub source: &'a str,
    pub playing: bool,
    pub ended: bool,
    pub duration_ms: u64,
}

#[derive(Default)]
pub struct Tracker {
    item: Option<(Track, String)>,
    play: u64,
    started_wall: i64,
    listened: u64,
    playing_since: Option<u64>,
    duration: u64,
    pending: Option<(Reason, u64)>,
    finished: bool,
}

impl Tracker {
    /// Da chiamare subito prima di un comando che cambia brano.
    pub fn mark(&mut self, r: Reason, now_mono: u64) {
        self.pending = Some((r, now_mono));
    }

    /// Aggiorna con lo stato attuale; restituisce l'ascolto da registrare quando uno si chiude.
    pub fn observe(&mut self, now_mono: u64, now_wall: i64, n: Now) -> Option<BPlay> {
        if self.pending.is_some_and(|(_, at)| now_mono.saturating_sub(at) > REASON_TTL_MS) {
            self.pending = None;
        }
        let mut out = None;
        if n.play != self.play {
            self.accumulate(now_mono);
            let reason = self.pending.take().map(|p| p.0);
            out = self.finish(reason.is_none(), reason == Some(Reason::Skip));
            self.play = n.play;
            self.finished = false;
            if let Some(t) = n.track {
                self.item = Some((t.clone(), n.source.to_string()));
                self.started_wall = now_wall;
                self.listened = 0;
                self.duration = t.duration_sec() * 1000;
            }
            self.playing_since = n.playing.then_some(now_mono);
        }
        if n.duration_ms > 0 {
            self.duration = n.duration_ms;
        }
        if n.playing {
            self.playing_since.get_or_insert(now_mono);
        } else {
            self.accumulate(now_mono);
            self.playing_since = None;
        }
        // Fine della coda: l'ascolto è finito da solo anche se non parte altro.
        if n.ended && !self.finished && self.item.is_some() {
            self.finished = true;
            return self.finish(true, false).or(out);
        }
        out
    }

    /// Chiusura dell'app: registra quanto ascoltato finora.
    pub fn flush(&mut self, now_mono: u64) -> Option<BPlay> {
        self.accumulate(now_mono);
        self.playing_since = None;
        self.finish(false, false)
    }

    fn accumulate(&mut self, now: u64) {
        if let Some(s) = self.playing_since {
            self.listened += now.saturating_sub(s);
            self.playing_since = Some(now);
        }
    }

    fn finish(&mut self, ended_naturally: bool, user_skipped: bool) -> Option<BPlay> {
        let (t, source) = self.item.take()?;
        let listened = std::mem::take(&mut self.listened);
        // Un salto immediato è comunque un segnale utile per lo shuffle intelligente.
        if listened < MIN_RECORD_MS && !(user_skipped && listened >= 1_000) {
            return None;
        }
        let d = self.duration;
        // Finito da solo conta solo se l'hai sentito almeno per un terzo.
        let completed = (ended_naturally && (d == 0 || listened >= d / 3)) || (d > 0 && listened >= d * 9 / 10);
        let skipped = !completed && user_skipped && (d == 0 || listened < d / 2);
        let artist = if t.artists.trim().is_empty() { "Artista sconosciuto".to_string() } else { t.artists.clone() };
        let primary = if t.main_artist.trim().is_empty() { stats::primary_artist(&artist) } else { t.main_artist.clone() };
        Some(BPlay {
            track_id: t.id.clone(),
            title: if t.title.trim().is_empty() { tr("Brano").into() } else { t.title.clone() },
            artist,
            primary_artist: primary,
            thumb_url: t.low_thumb(),
            started_at: self.started_wall,
            listened_ms: listened as i64,
            duration_ms: d as i64,
            completed,
            skipped,
            source,
            recommended: t.recommended,
            // Lo decide chi registra l'ascolto (la libreria sa quali ID sono puntate).
            podcast: false,
        })
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn track(id: &str) -> Track {
        Track { id: id.into(), title: "T".into(), artists: "A feat. B".into(), duration: "3:00".into(), ..Default::default() }
    }

    fn now<'a>(play: u64, t: Option<&'a Track>, playing: bool) -> Now<'a> {
        Now { play, track: t, source: "Preferiti", playing, ended: false, duration_ms: 180_000 }
    }

    #[test]
    fn natural_end_skip_and_short_listen() {
        let (a, b, c) = (track("a"), track("b"), track("c"));
        let mut tr = Tracker::default();
        assert!(tr.observe(0, 1000, now(1, Some(&a), true)).is_none());
        // 170 s di ascolto con una pausa di 100 s in mezzo, poi parte da solo il successivo.
        tr.observe(60_000, 0, now(1, Some(&a), false));
        tr.observe(160_000, 0, now(1, Some(&a), true));
        let p = tr.observe(270_000, 0, now(2, Some(&b), true)).unwrap();
        assert_eq!((p.track_id.as_str(), p.listened_ms, p.completed, p.skipped), ("a", 170_000, true, false));
        assert_eq!(p.primary_artist, "A");
        assert_eq!(p.source, "Preferiti");
        // b: 20 s poi "Avanti" → saltato.
        tr.mark(Reason::Skip, 289_000);
        let p = tr.observe(290_000, 0, now(3, Some(&c), true)).unwrap();
        assert_eq!((p.track_id.as_str(), p.completed, p.skipped), ("b", false, true));
        // c: 3 s poi nuova coda → niente.
        tr.mark(Reason::Replace, 292_000);
        assert!(tr.observe(293_000, 0, now(4, Some(&a), true)).is_none());
    }

    #[test]
    fn stale_skip_mark_and_end_of_queue() {
        let a = track("a");
        let mut tr = Tracker::default();
        tr.observe(0, 0, now(1, Some(&a), true));
        // "Avanti" sull'ultimo brano non cambia nulla: dopo 3 s non vale più.
        tr.mark(Reason::Skip, 10_000);
        tr.observe(20_000, 0, now(1, Some(&a), true));
        let mut n = now(1, Some(&a), false);
        n.ended = true;
        let p = tr.observe(70_000, 0, n).unwrap();
        assert!(p.completed && !p.skipped, "finita la coda da sola");
        let mut n = now(1, Some(&a), false);
        n.ended = true;
        assert!(tr.observe(71_000, 0, n).is_none(), "una volta sola");
        assert!(tr.flush(72_000).is_none());
    }
}
