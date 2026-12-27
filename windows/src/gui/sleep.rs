//! Timer di spegnimento (SleepTimer.kt di Android): pausa dopo N minuti o alla fine del brano.
//! I tempi si misurano con l'orologio monotono (Instant), che non salta se cambia l'ora.

use std::time::{Duration, Instant};
use crate::i18n::tr;

/// Durate offerte nel player, in minuti.
pub const PRESETS: [u64; 6] = [5, 15, 30, 45, 60, 90];

/// Alla fine del brano si mette in pausa quando ne mancano meno di così (il controllo gira ogni 0,2 s).
const END_MARGIN_MS: u64 = 300;

#[derive(Clone, Debug, PartialEq, Default)]
pub enum Sleep {
    #[default]
    Off,
    /// Pausa a quest'ora (monotona).
    At { end: Instant, minutes: u64 },
    /// Pausa alla fine del brano con questo id.
    EndOfTrack(String),
}

impl Sleep {
    pub fn minutes(m: u64, now: Instant) -> Sleep {
        Sleep::At { end: now + Duration::from_secs(m * 60), minutes: m }
    }

    /// Il preset selezionato non cambia al diminuire del tempo residuo.
    pub fn selected(&self) -> Option<u64> {
        match self {
            Sleep::Off => None,
            Sleep::EndOfTrack(_) => Some(0),
            Sleep::At { minutes, .. } => Some(*minutes),
        }
    }

    pub fn description(&self, now: Instant) -> String {
        match self {
            Sleep::Off => tr("Timer disattivato").into(),
            Sleep::EndOfTrack(_) => tr("La musica va in pausa alla fine del brano").into(),
            Sleep::At { .. } => tf!("La musica va in pausa tra {}", self.label(now)),
        }
    }

    pub fn active(&self) -> bool {
        *self != Sleep::Off
    }

    /// È ora di mettere in pausa?
    pub fn due(&self, now: Instant, current_id: &str, position_ms: u64, duration_ms: u64) -> bool {
        match self {
            Sleep::Off => false,
            Sleep::At { end, .. } => now >= *end,
            // Brano finito: o mancano pochi istanti, o è già partito il successivo.
            Sleep::EndOfTrack(id) => id != current_id || (duration_ms > 0 && position_ms + END_MARGIN_MS >= duration_ms),
        }
    }

    /// Etichetta accanto alla luna: "12:05", "Fine brano" o niente.
    pub fn label(&self, now: Instant) -> String {
        match self {
            Sleep::Off => String::new(),
            Sleep::At { end, .. } => countdown(end.saturating_duration_since(now).as_millis() as u64),
            Sleep::EndOfTrack(_) => tr("Fine brano").into(),
        }
    }
}

/// "5 minuti", "1 ora", "1 ora e 30 minuti", "2 ore".
pub fn preset_label(minutes: u64) -> String {
    let (h, m) = (minutes / 60, minutes % 60);
    let hours = if h == 1 { tr("1 ora").to_string() } else { tf!("{h} ore"; h = h) };
    match (h, m) {
        (0, _) => tf!("{m} minuti"; m = m),
        (_, 0) => hours,
        _ => tf!("{hours} e {m} minuti"; hours = hours, m = m),
    }
}

/// "12:05" (per eccesso, così non mostra 0:00 prima della pausa); con le ore "1:02:03".
pub fn countdown(remaining_ms: u64) -> String {
    let total = remaining_ms.div_ceil(1000);
    let (h, m, s) = (total / 3600, (total % 3600) / 60, total % 60);
    if h > 0 { format!("{h}:{m:02}:{s:02}") } else { format!("{m}:{s:02}") }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn labels_like_android() {
        assert_eq!(preset_label(5), "5 minuti");
        assert_eq!(preset_label(60), "1 ora");
        assert_eq!(preset_label(90), "1 ora e 30 minuti");
        assert_eq!(preset_label(120), "2 ore");
        assert_eq!(countdown(0), "0:00");
        assert_eq!(countdown(1), "0:01");
        assert_eq!(countdown(725_000), "12:05");
        assert_eq!(countdown(3_723_000), "1:02:03");
    }

    #[test]
    fn due_at_time_and_at_end_of_track() {
        let t0 = Instant::now();
        let s = Sleep::minutes(5, t0);
        assert!(!s.due(t0 + Duration::from_secs(299), "a", 0, 0));
        assert!(s.due(t0 + Duration::from_secs(300), "a", 0, 0));
        assert_eq!(s.label(t0 + Duration::from_secs(1)), "4:59");
        let e = Sleep::EndOfTrack("a".into());
        assert!(!e.due(t0, "a", 10_000, 200_000));
        assert!(!e.due(t0, "a", 0, 0), "durata sconosciuta: si aspetta");
        assert!(e.due(t0, "a", 199_800, 200_000));
        assert!(e.due(t0, "b", 0, 0), "partito il brano dopo");
        assert!(!Sleep::Off.due(t0, "a", 0, 0));
        assert_eq!(e.label(t0), "Fine brano");
    }
}
