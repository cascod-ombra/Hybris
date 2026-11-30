//! Statistiche d'ascolto (porting di StatsRepository.kt): stesse regole delle query SQL di Android,
//! calcolate in memoria sugli eventi d'ascolto.

use std::collections::{BTreeMap, HashMap, HashSet};

use crate::backup::BPlay;
use crate::smart::Affinity;
use crate::timeutil::{Date, day_month, local_date, local_hour, local_midnight_ms, month_name};
use crate::i18n::tr;

pub const MIN_PLAY_MS: i64 = 30_000;

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Period {
    Week,
    Month,
    Year,
    All,
}

impl Period {
    pub const ALL: [Period; 4] = [Period::Week, Period::Month, Period::Year, Period::All];
    pub fn label(self) -> &'static str {
        match self {
            Period::Week => tr("Settimana"),
            Period::Month => tr("Mese"),
            Period::Year => tr("Anno"),
            Period::All => tr("Sempre"),
        }
    }
}

#[derive(Clone, Debug)]
pub struct Range {
    pub period: Period,
    pub offset: i32,
    pub from: i64,
    pub to: i64,
    pub start: Date,
    pub end: Date,
    pub label: String,
}

impl Range {
    /// Etichetta che resta vera nel tempo (playlist salvate): date, non "questa settimana".
    pub fn fixed_label(&self) -> String {
        match self.period {
            Period::Week => {
                let last = self.end.plus_days(-1);
                format!("{} – {} {}", day_month(self.start), day_month(last), last.y)
            }
            _ => self.label.clone(),
        }
    }
}

pub fn range(period: Period, offset: i32, today: Date) -> Range {
    let (start, end) = match period {
        Period::Week => {
            let monday = today.plus_days(-(today.weekday() as i64)).plus_days(7 * offset as i64);
            (monday, monday.plus_days(7))
        }
        Period::Month => {
            let first = Date::new(today.y, today.m, 1).plus_months(offset);
            (first, first.plus_months(1))
        }
        Period::Year => {
            let first = Date::new(today.y + offset, 1, 1);
            (first, Date::new(first.y + 1, 1, 1))
        }
        Period::All => (Date::new(2000, 1, 1), today.plus_days(1)),
    };
    let label = match period {
        Period::Week => match offset {
            0 => tr("Questa settimana").to_string(),
            -1 => tr("Settimana scorsa").to_string(),
            _ => format!("{} – {}", day_month(start), day_month(end.plus_days(-1))),
        },
        Period::Month => {
            let m = month_name(start.m);
            let mut c = m.chars();
            let first: String = c.next().map(|f| f.to_uppercase().collect()).unwrap_or_default();
            format!("{first}{} {}", c.as_str(), start.y)
        }
        Period::Year => start.y.to_string(),
        Period::All => tr("Da sempre").to_string(),
    };
    Range { period, offset, from: local_midnight_ms(start), to: local_midnight_ms(end), start, end, label }
}

#[derive(Clone, Debug, PartialEq)]
pub struct TopTrack {
    pub track_id: String,
    pub title: String,
    pub artist: String,
    pub thumb_url: String,
    pub plays: i64,
    pub listened_ms: i64,
}

#[derive(Clone, Debug, PartialEq)]
pub struct TopArtist {
    pub name: String,
    pub thumb_url: String,
    pub plays: i64,
    pub tracks: i64,
    pub listened_ms: i64,
}

#[derive(Clone, Debug)]
pub struct Summary {
    pub range: Range,
    pub minutes: i64,
    pub plays: i64,
    pub distinct_tracks: i64,
    pub distinct_artists: i64,
    pub new_artists: i64,
    pub top_tracks: Vec<TopTrack>,
    pub top_artists: Vec<TopArtist>,
    /// Minuti per ora del giorno 0–23.
    pub by_hour: Vec<i64>,
    pub by_day: Vec<(Date, i64)>,
    pub best_streak_days: i64,
    pub previous_minutes: Option<i64>,
}

impl Summary {
    pub fn is_empty(&self) -> bool {
        self.plays == 0
    }
    pub fn peak_hour(&self) -> Option<u32> {
        let mut best: Option<(u32, i64)> = None;
        for (h, m) in self.by_hour.iter().enumerate() {
            if *m > 0 && best.is_none_or(|b| *m > b.1) {
                best = Some((h as u32, *m));
            }
        }
        best.map(|b| b.0)
    }
    pub fn busiest_day(&self) -> Option<(Date, i64)> {
        let mut best: Option<(Date, i64)> = None;
        for (d, m) in &self.by_day {
            if *m > 0 && best.is_none_or(|b| *m > b.1) {
                best = Some((*d, *m));
            }
        }
        best
    }
}

/// Ascolti del periodo che contano: le puntate dei podcast restano fuori (vedi BPlay::is_music).
fn in_range(p: &BPlay, from: i64, to: i64) -> bool {
    p.started_at >= from && p.started_at < to && p.is_music()
}

fn totals(plays: &[BPlay], from: i64, to: i64) -> (i64, i64, i64, i64) {
    let mut ms = 0;
    let mut n = 0;
    let mut tracks = HashSet::new();
    let mut artists = HashSet::new();
    for p in plays.iter().filter(|p| in_range(p, from, to)) {
        ms += p.listened_ms;
        if p.listened_ms >= MIN_PLAY_MS {
            n += 1;
            tracks.insert(p.track_id.as_str());
            artists.insert(p.primary_artist.as_str());
        }
    }
    (ms, n, tracks.len() as i64, artists.len() as i64)
}

pub fn summary(plays: &[BPlay], r: &Range, top_limit: usize) -> Summary {
    let (ms, n, tracks, artists) = totals(plays, r.from, r.to);
    let counted: Vec<&BPlay> = plays.iter().filter(|p| in_range(p, r.from, r.to) && p.listened_ms >= MIN_PLAY_MS).collect();

    let mut tt: HashMap<&str, TopTrack> = HashMap::new();
    for p in &counted {
        let e = tt.entry(p.track_id.as_str()).or_insert_with(|| TopTrack {
            track_id: p.track_id.clone(),
            title: String::new(),
            artist: String::new(),
            thumb_url: String::new(),
            plays: 0,
            listened_ms: 0,
        });
        e.plays += 1;
        e.listened_ms += p.listened_ms;
        // MAX() di SQL: il valore "più grande", stabile qualunque sia l'ordine degli eventi.
        if p.title > e.title {
            e.title = p.title.clone();
        }
        if p.artist > e.artist {
            e.artist = p.artist.clone();
        }
        if p.thumb_url > e.thumb_url {
            e.thumb_url = p.thumb_url.clone();
        }
    }
    let mut top_tracks: Vec<TopTrack> = tt.into_values().collect();
    top_tracks.sort_by(|a, b| b.plays.cmp(&a.plays).then(b.listened_ms.cmp(&a.listened_ms)).then(a.track_id.cmp(&b.track_id)));
    top_tracks.truncate(top_limit);

    let mut ta: HashMap<&str, (TopArtist, HashSet<&str>)> = HashMap::new();
    for p in &counted {
        let e = ta.entry(p.primary_artist.as_str()).or_insert_with(|| {
            (TopArtist { name: p.primary_artist.clone(), thumb_url: String::new(), plays: 0, tracks: 0, listened_ms: 0 }, HashSet::new())
        });
        e.0.plays += 1;
        e.0.listened_ms += p.listened_ms;
        e.1.insert(p.track_id.as_str());
        if p.thumb_url > e.0.thumb_url {
            e.0.thumb_url = p.thumb_url.clone();
        }
    }
    let mut top_artists: Vec<TopArtist> = ta
        .into_values()
        .map(|(mut a, ids)| {
            a.tracks = ids.len() as i64;
            a
        })
        .collect();
    top_artists.sort_by(|a, b| b.listened_ms.cmp(&a.listened_ms).then(b.plays.cmp(&a.plays)).then(a.name.cmp(&b.name)));
    top_artists.truncate(top_limit);

    let mut hours = [0i64; 24];
    let mut days: BTreeMap<Date, i64> = BTreeMap::new();
    for p in plays.iter().filter(|p| in_range(p, r.from, r.to)) {
        hours[local_hour(p.started_at).min(23) as usize] += p.listened_ms;
        *days.entry(local_date(p.started_at)).or_default() += p.listened_ms;
    }
    let previous_minutes = (r.period != Period::All).then(|| totals(plays, prev_from(r), r.from).0 / 60_000);
    let new_artists = if r.period == Period::All || totals(plays, 0, r.from).1 == 0 { 0 } else { new_artists(plays, r.from, r.to) };
    let by_day = if matches!(r.period, Period::All | Period::Year) {
        days.iter().map(|(d, ms)| (*d, ms / 60_000)).collect()
    } else {
        let mut out = Vec::new();
        let mut d = r.start;
        while d < r.end {
            out.push((d, days.get(&d).copied().unwrap_or(0) / 60_000));
            d = d.plus_days(1);
        }
        out
    };
    let streak_days: HashSet<Date> = days.iter().filter(|(_, ms)| **ms >= 60_000).map(|(d, _)| *d).collect();
    Summary {
        range: r.clone(),
        minutes: ms / 60_000,
        plays: n,
        distinct_tracks: tracks,
        distinct_artists: artists,
        new_artists,
        top_tracks,
        top_artists,
        by_hour: hours.iter().map(|ms| ms / 60_000).collect(),
        by_day,
        best_streak_days: best_streak(&streak_days),
        previous_minutes,
    }
}

/// Inizio del periodo precedente equivalente.
fn prev_from(r: &Range) -> i64 {
    let start = match r.period {
        Period::Week => r.start.plus_days(-7),
        Period::Month => r.start.plus_months(-1),
        Period::Year => Date::new(r.start.y - 1, 1, 1),
        Period::All => r.start,
    };
    local_midnight_ms(start)
}

fn new_artists(plays: &[BPlay], from: i64, to: i64) -> i64 {
    let mut first: HashMap<&str, i64> = HashMap::new();
    for p in plays.iter().filter(|p| p.listened_ms >= MIN_PLAY_MS && p.is_music()) {
        let e = first.entry(p.primary_artist.as_str()).or_insert(i64::MAX);
        *e = (*e).min(p.started_at);
    }
    first.values().filter(|t| **t >= from && **t < to).count() as i64
}

pub fn best_streak(days: &HashSet<Date>) -> i64 {
    let mut best = 0;
    for d in days {
        if days.contains(&d.plus_days(-1)) {
            continue;
        }
        let mut len = 1;
        while days.contains(&d.plus_days(len)) {
            len += 1;
        }
        best = best.max(len);
    }
    best
}

/// Storico per brano (shuffle intelligente).
pub fn affinity(plays: &[BPlay]) -> HashMap<String, Affinity> {
    let mut m: HashMap<String, Affinity> = HashMap::new();
    for p in plays {
        let a = m.entry(p.track_id.clone()).or_default();
        a.plays += 1;
        a.completes += i64::from(p.completed);
        a.skips += i64::from(p.skipped);
        a.last_at = a.last_at.max(p.started_at);
    }
    m
}

/// "A, B" / "A feat. B" → "A". Non si divide su " e " o " & " (romperebbe "Ricchi e Poveri").
pub fn primary_artist(artist: &str) -> String {
    let cleaned = artist.trim();
    let lower = cleaned.to_lowercase();
    let cut = [", ", " feat. ", " ft. ", " featuring ", " (feat"].iter().filter_map(|sep| lower.find(sep).filter(|i| *i > 0)).min();
    // `lower` ha gli stessi confini di byte per i caratteri usati nei separatori; per sicurezza si controlla.
    let out = match cut {
        Some(i) if cleaned.is_char_boundary(i) => cleaned[..i].trim(),
        _ => cleaned,
    };
    if out.is_empty() { "Artista sconosciuto".into() } else { out.into() }
}

/// Etichetta "personalità" in base all'ora preferita.
pub fn listener_type(peak_hour: Option<u32>) -> (&'static str, &'static str) {
    match peak_hour {
        None => (tr("Ascoltatore misterioso"), tr("Ancora pochi dati per capirlo.")),
        Some(5..=10) => (tr("Mattiniero"), tr("La tua musica parte con il caffè.")),
        Some(11..=14) => (tr("Pausa pranzo"), tr("Il tuo picco è a metà giornata.")),
        Some(15..=18) => (tr("Pomeridiano"), tr("Il pomeriggio è il tuo momento.")),
        Some(19..=22) => (tr("Serale"), tr("La sera alzi il volume.")),
        Some(_) => (tr("Nottambulo"), tr("Ascolti quando gli altri dormono.")),
    }
}

/// "1 h 05 min" / "42 min".
pub fn format_minutes(m: i64) -> String {
    if m >= 60 { tf!("{} h {:02} min", m / 60, m % 60) } else { format!("{m} min") }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn play(id: &str, artist: &str, at: i64, ms: i64) -> BPlay {
        BPlay {
            track_id: id.into(),
            title: id.into(),
            artist: artist.into(),
            primary_artist: primary_artist(artist),
            thumb_url: String::new(),
            started_at: at,
            listened_ms: ms,
            duration_ms: 200_000,
            completed: ms > 150_000,
            skipped: ms < 30_000,
            source: String::new(),
            recommended: false,
            podcast: false,
        }
    }

    #[test]
    fn podcasts_and_very_long_plays_stay_out_of_stats_and_wrapped() {
        let mut plays = vec![play("a", "Artista", 10, 180_000), play("a", "Artista", 20, 180_000)];
        plays.push(BPlay { podcast: true, ..play("ep", "Muschio Selvaggio", 30, 3_000_000) });
        plays.push(BPlay { podcast: true, duration_ms: 1_200_000, ..play("ep2", "Podcast corto", 40, 600_000) });
        // Puntata ascoltata prima che il tipo si salvasse: la durata la tradisce.
        plays.push(BPlay { duration_ms: 4_430_000, ..play("vecchia", "Altro podcast", 50, 2_000_000) });
        let s = summary(&plays, &Range { from: 0, to: 100, ..range(Period::All, 0, crate::timeutil::today()) }, 10);
        assert_eq!(s.top_tracks.iter().map(|t| t.track_id.as_str()).collect::<Vec<_>>(), ["a"]);
        assert_eq!(s.top_artists.iter().map(|a| a.name.as_str()).collect::<Vec<_>>(), ["Artista"]);
        assert_eq!(s.plays, 2);
        assert_eq!(s.minutes, 6);
        assert_eq!(new_artists(&plays, 0, 100), 1, "chi conduce un podcast non è un artista nuovo");
        // Un brano lungo ma sotto la mezz'ora resta.
        let long = BPlay { duration_ms: 29 * 60_000, ..play("suite", "Band", 60, 600_000) };
        assert!(long.is_music());
    }

    #[test]
    fn ranges_and_labels() {
        let today = Date::new(2026, 11, 27);
        let w = range(Period::Week, 0, today);
        assert_eq!((w.start, w.end), (Date::new(2026, 11, 23), Date::new(2026, 11, 30)));
        assert_eq!(w.label, "Questa settimana");
        assert_eq!(range(Period::Week, -2, today).label, "9 nov – 15 nov");
        assert_eq!(w.fixed_label(), "23 nov – 29 nov 2026");
        let m = range(Period::Month, -11, today);
        assert_eq!(m.label, "Dicembre 2025");
        assert_eq!(range(Period::Year, 0, today).label, "2026");
        assert!(w.to > w.from);
    }

    #[test]
    fn summary_follows_sql_rules() {
        let today = Date::new(2026, 11, 27);
        let w = range(Period::Week, 0, today);
        let day = 86_400_000;
        let base = w.from + 10 * 3_600_000;
        let plays = vec![
            play("old", "Vecchio", w.from - 30 * day, 200_000),
            play("a", "Anna, Guè", base, 200_000),
            play("a", "Anna", base + day, 190_000),
            play("b", "Guè feat. X", base + day, 100_000),
            play("c", "Corto", base + 2 * day, 10_000), // sotto i 30 s: tempo sì, ascolto no
            play("x", "Fuori", w.to + 1, 999_999),
        ];
        let s = summary(&plays, &w, 10);
        assert_eq!(s.plays, 3);
        assert_eq!(s.minutes, (200_000 + 190_000 + 100_000 + 10_000) / 60_000);
        assert_eq!((s.distinct_tracks, s.distinct_artists), (2, 2));
        assert_eq!(s.top_tracks[0].track_id, "a");
        assert_eq!(s.top_tracks[0].plays, 2);
        assert_eq!(s.top_artists[0].name, "Anna");
        assert_eq!(s.new_artists, 2, "c'era storico prima: Anna e Guè sono nuovi");
        assert_eq!(s.by_day.len(), 7);
        assert_eq!(s.best_streak_days, 2, "il terzo giorno ha meno di un minuto");
        assert_eq!(s.peak_hour(), Some(crate::timeutil::local_hour(base)));
        assert_eq!(s.previous_minutes, Some(0));
        let all = summary(&plays, &range(Period::All, 0, today), 10);
        assert_eq!(all.new_artists, 0);
        assert!(all.previous_minutes.is_none());
        assert_eq!(primary_artist("Guè feat. Anna"), "Guè");
        assert_eq!(primary_artist("Ricchi e Poveri"), "Ricchi e Poveri");
        assert_eq!(primary_artist("  "), "Artista sconosciuto");
        assert_eq!(listener_type(Some(23)).0, "Nottambulo");
        let aff = affinity(&plays);
        assert_eq!(aff["a"].completes, 2);
        assert_eq!(aff["c"].skips, 1);
    }
}
