//! Album non ancora usciti: l'istante certo dal conto alla rovescia di YouTube Music, altrimenti
//! solo il giorno dal catalogo Apple. Senza una data l'album resta quello di sempre.
//! YouTube a volte omette il conto alla rovescia: l'istante già visto vale finché non passa.

use std::collections::{HashMap, HashSet};
use std::sync::{Condvar, LazyLock, Mutex};
use std::time::Duration;

use serde::{Deserialize, Serialize};
use serde_json::Value;

use crate::i18n::{current, tr};
use crate::queue::Track;
use crate::timeutil::{Date, local_date, local_midnight_ms, now_ms};
use crate::ytmusic::{AlbumPage, YtMusic};
use crate::{diag, releases};

/// Per quanto, dopo l'istante di uscita, i brani ancora grigi restano bloccati.
const JUST_OUT_MS: i64 = 86_400_000;

/// Istanti certi già visti o salvati, per album.
static SEEN: LazyLock<Mutex<HashMap<String, i64>>> = LazyLock::new(Default::default);

pub fn remember(id: &str, at: i64) {
    SEEN.lock().unwrap().insert(id.into(), at);
}

/// Su ogni pagina letta: ricorda il conto alla rovescia, o rimette quello omesso.
pub fn recall(page: &mut AlbumPage) {
    match page.upcoming {
        Some(u) => remember(&page.id, u.at),
        None => {
            let known = SEEN.lock().unwrap().get(&page.id).copied();
            page.keep_instant(known);
        }
    }
}

/// Prima di chiedere ad Apple la pagina si rilegge una volta: spesso il conto alla rovescia torna.
pub fn reread(page: AlbumPage, yt: &YtMusic) -> AlbumPage {
    if page.pending_date { yt.album(&page.id).unwrap_or(page) } else { page }
}

/// Giorno di calendario di un istante: `local_date` nell'app, un fuso finto nei test.
pub type Zone = fn(i64) -> Date;

/// `exact`: `at` è l'istante di uscita; altrimenti è la mezzanotte locale del giorno.
#[derive(Clone, Copy, Debug, PartialEq, Eq, Serialize, Deserialize)]
pub struct Upcoming {
    pub at: i64,
    pub exact: bool,
}

impl Upcoming {
    pub fn days(self, now: i64, zone: Zone) -> i64 {
        zone(self.at).days() - zone(now).days()
    }

    /// Non ancora uscito. Con il solo giorno vale anche il giorno stesso.
    pub fn active(self, now: i64, zone: Zone) -> bool {
        self.at > now || (!self.exact && self.days(now, zone) == 0)
    }

    /// La riga dice "Esce tra <valore>"; domani e oggi (solo giorno) sono frasi intere.
    pub fn with_prefix(self, now: i64, zone: Zone) -> bool {
        self.exact || self.days(now, zone) > 1
    }

    /// Il valore in evidenza nella riga dell'album: tempo che manca, o i giorni.
    pub fn value(self, now: i64, zone: Zone) -> String {
        if !self.exact {
            return match self.days(now, zone) {
                n if n > 1 => tf!("{0} giorni", n),
                _ => self.sentence(now, zone),
            };
        }
        // Per eccesso: lo zero compare solo quando è davvero uscito.
        let s = ((self.at - now).max(0) + 999) / 1000;
        let clock = format!("{:02}:{:02}:{:02}", s / 3600 % 24, s / 60 % 60, s % 60);
        if s < 86_400 { clock } else { tf!("{0} g {1}", s / 86_400, clock) }
    }

    /// Frase intera a giorni di calendario (anche per chi usa uno screen reader).
    pub fn sentence(self, now: i64, zone: Zone) -> String {
        match self.days(now, zone) {
            n if n <= 0 => tr("Esce oggi").into(),
            1 => tr("Esce domani").into(),
            n => tf!("Esce tra {0}", tf!("{0} giorni", n)),
        }
    }

    /// Etichetta sulla copertina.
    pub fn pill(self, now: i64, zone: Zone) -> String {
        match self.days(now, zone) {
            n if n <= 0 => tr("Oggi").into(),
            1 => tr("Domani").into(),
            n => tf!("Tra {0} giorni", n),
        }
    }

    /// Data breve nella lingua dell'app: "8 gen".
    pub fn date(self, zone: Zone) -> String {
        let d = zone(self.at);
        let months = match current() {
            "en" => "Jan Feb Mar Apr May Jun Jul Aug Sep Oct Nov Dec",
            "es" => "ene feb mar abr may jun jul ago sept oct nov dic",
            "fr" => "janv. févr. mars avr. mai juin juil. août sept. oct. nov. déc.",
            _ => return crate::timeutil::day_month(d),
        };
        let m = months.split_whitespace().nth(d.m as usize - 1).unwrap_or("");
        if current() == "en" { format!("{m} {}", d.d) } else { format!("{} {m}", d.d) }
    }
}

pub fn countdown(header: &Value, now: i64) -> Option<Upcoming> {
    let raw = header.pointer("/countdownTimer/countdownTimerViewModel/countdownEndTimestampMs")?.as_str()?;
    let at = raw.parse::<i64>().ok()?;
    // Il limite in alto è l'anno 9999: oltre è un valore guasto.
    (at > now && at < 253_402_300_800_000).then_some(Upcoming { at, exact: true })
}

impl AlbumPage {
    /// Senza conto alla rovescia ma con brani grigi: vale l'istante certo noto, in arrivo o appena
    /// passato (i brani restano bloccati finché YouTube non li apre).
    fn keep_instant(&mut self, known: Option<i64>) {
        if let Some(at) = known.filter(|&at| self.upcoming.is_none() && !self.grey.is_empty() && self.loaded_at < at + JUST_OUT_MS) {
            self.upcoming = Some(Upcoming { at, exact: true });
            self.pending_date = false;
        }
    }

    /// Brani grigi in un album di quest'anno (o senza anno): forse non è ancora uscito. In un album
    /// vecchio sono blocchi geografici.
    pub fn maybe_unreleased(&self) -> bool {
        !self.grey.is_empty() && releases::year_of(&self.type_and_year).is_none_or(|y| y >= local_date(self.loaded_at).y)
    }

    /// In uscita, o in attesa di saperlo: i brani grigi non si suonano e l'album non si salva.
    pub fn restricted(&self) -> bool {
        self.upcoming.is_some() || self.pending_date
    }

    /// I brani che si possono suonare, mettere in coda e scaricare.
    pub fn playable(&self) -> Vec<Track> {
        self.tracks.iter().filter(|t| !self.restricted() || !self.grey.contains(&t.id)).cloned().collect()
    }

    /// In attesa di Apple vale la data salvata: senza rete resta quella, e i brani grigi fermi.
    pub fn prefill(&mut self, known: Option<Upcoming>, now: i64) {
        if self.pending_date {
            self.upcoming = known.filter(|u| u.active(now, local_date));
        }
    }

    /// Chiede il giorno al catalogo Apple, se serve. Solo dai thread di rete. Con un errore la
    /// data che la pagina aveva (quella salvata) resta.
    pub fn resolve_date(&mut self, http: &ureq::Agent) -> Result<(), ()> {
        if !self.pending_date {
            return Ok(());
        }
        let answer = lookup(self, http);
        self.dated(answer, local_date(now_ms()))
    }

    /// Risposta di Apple: da oggi in poi l'album è in arrivo, un giorno passato è quello in cui è
    /// uscito (i brani grigi sono blocchi), "nessuna data" lo lascia com'è sempre stato.
    fn dated(&mut self, answer: Result<Option<Date>, ()>, today: Date) -> Result<(), ()> {
        self.pending_date = false;
        let day = answer?;
        self.upcoming = day.filter(|&d| d >= today).map(|d| Upcoming { at: local_midnight_ms(d), exact: false });
        self.released = day.filter(|&d| d < today).map(local_midnight_ms);
        Ok(())
    }
}

/// Minuscolo, senza accenti (scomposizione di Windows) né punteggiatura. Le parentesi restano:
/// "Deluxe" non è l'album normale.
fn normalized(s: &str) -> String {
    use windows_sys::Win32::Globalization::{NormalizationD, NormalizeString};
    let src: Vec<_> = s.encode_utf16().collect();
    let mut dst = vec![0u16; src.len() * 4];
    // SAFETY: lunghezze in unità UTF-16, buffer distinti e validi per tutta la chiamata.
    let len = unsafe { NormalizeString(NormalizationD, src.as_ptr(), src.len() as i32, dst.as_mut_ptr(), dst.len() as i32) };
    let folded = if len > 0 { String::from_utf16_lossy(&dst[..len as usize]) } else { crate::sort::fold(s) };
    crate::ytmusic::normalize_name(&folded)
}

/// Il giorno dell'album nella risposta di Apple: stesso artista e stesso titolo. Vale il primo da
/// oggi in poi, altrimenti uno passato dell'anno dell'album (un omonimo vecchio non conta).
/// Conta solo la data: l'ora di Apple non significa niente.
fn apple_day(json: &Value, album: &AlbumPage, today: Date) -> Option<Date> {
    let title = normalized(&album.title);
    if title.is_empty() {
        return None;
    }
    let artists: Vec<_> = album.artists.iter().map(|a| normalized(&a.name)).chain([normalized(&album.artist)]).collect();
    let year = releases::year_of(&album.type_and_year).unwrap_or(today.y);
    // Tipo della pagina ("Album", "Singolo", "EP"): un disco non prende la data del suo singolo.
    let kind = normalized(album.type_and_year.split('•').next().unwrap_or_default());
    let album_page = kind.starts_with("album");
    let short_page = kind.starts_with("sing") || kind == "ep";
    let days: Vec<Date> = json["results"].as_array()?.iter().filter_map(|r| {
        if r["collectionType"] != "Album" {
            return None;
        }
        let artist = normalized(r["artistName"].as_str()?);
        let name = r["collectionName"].as_str()?.trim().to_lowercase();
        let short = name.strip_suffix(" - single").or_else(|| name.strip_suffix(" - ep"));
        // Apple segna sempre singoli ed EP nel nome: i tipi devono coincidere.
        if (album_page && short.is_some()) || (short_page && short.is_none()) {
            return None;
        }
        if artist.is_empty() || !artists.contains(&artist) || normalized(short.unwrap_or(&name)) != title {
            return None;
        }
        let iso = r["releaseDate"].as_str()?.get(..10)?;
        let date = Date::from_days(releases::parse_date(iso)? / 86_400_000);
        (date.iso() == iso).then_some(date)
    }).collect();
    let coming = days.iter().copied().filter(|&d| d >= today).min();
    coming.or_else(|| days.iter().copied().filter(|d| d.y == year && *d < today).max())
}

/// Una richiesta ad Apple: solo artista e titolo, 8 secondi al massimo.
fn search(http: &ureq::Agent, album: &AlbumPage) -> Result<Option<Date>, ()> {
    let artist = album.artists.first().map_or(album.artist.as_str(), |a| &a.name);
    if artist.trim().is_empty() || album.title.trim().is_empty() {
        return Ok(None);
    }
    let mut url = url::Url::parse("https://itunes.apple.com/search").map_err(|_| ())?;
    url.query_pairs_mut()
        .append_pair("term", &format!("{artist} {}", album.title))
        .append_pair("entity", "album")
        .append_pair("country", crate::gui::pages::trends_code())
        .append_pair("limit", "10");
    let mut response = http.get(url.as_str()).header("User-Agent", "Mozilla/5.0")
        .config().timeout_global(Some(Duration::from_secs(8))).max_redirects(0).build().call().map_err(|_| ())?;
    if !response.status().is_success() {
        return Err(());
    }
    let bytes = response.body_mut().with_config().limit(512 * 1024).read_to_vec().map_err(|_| ())?;
    let data: Value = serde_json::from_slice(&bytes).map_err(|_| ())?;
    if !data["results"].is_array() {
        return Err(());
    }
    Ok(apple_day(&data, album, local_date(now_ms())))
}

// Anche gli errori e le ricerche vuote valgono sei ore, riavvii compresi.
#[derive(Clone, Copy, Serialize, Deserialize)]
struct Answer {
    checked: i64,
    day: Result<Option<i64>, ()>,
}

impl Answer {
    fn fresh(self, now: i64) -> bool {
        (0..releases::STALE_MS).contains(&now.saturating_sub(self.checked))
    }

    fn result(self) -> Result<Option<Date>, ()> {
        Ok(self.day?.map(Date::from_days))
    }

    /// La risposta nuova. Un errore non cancella un giorno già trovato: si riprova fra sei ore.
    fn next(previous: Option<Answer>, day: Result<Option<i64>, ()>, checked: i64) -> Answer {
        let day = match (day, previous.map(|a| a.day)) {
            (Err(()), Some(Ok(Some(found)))) => Ok(Some(found)),
            (day, _) => day,
        };
        Answer { checked, day }
    }

    /// Da tenere in memoria: ancora fresca, o con un giorno che un errore non deve perdere.
    fn keep(self, now: i64) -> bool {
        self.fresh(now) || matches!(self.day, Ok(Some(d)) if d >= now / 86_400_000 - 400)
    }
}

#[derive(Default)]
struct Cache {
    answers: HashMap<String, Answer>,
    busy: HashSet<String>,
}

/// Risposta in memoria o richiesta nuova; al massimo due richieste insieme.
fn lookup(album: &AlbumPage, http: &ureq::Agent) -> Result<Option<Date>, ()> {
    static CACHE: LazyLock<Mutex<Cache>> = LazyLock::new(|| {
        let answers = std::fs::read(diag::data_dir().join("album_dates.json")).ok().and_then(|b| serde_json::from_slice(&b).ok()).unwrap_or_default();
        Mutex::new(Cache { answers, ..Default::default() })
    });
    static FREE: Condvar = Condvar::new();
    if diag::offline_shots() {
        return Err(());
    }
    let mut cache = CACHE.lock().unwrap();
    loop {
        let now = now_ms();
        if !cache.busy.contains(&album.id) {
            if let Some(a) = cache.answers.get(&album.id).filter(|a| a.fresh(now)) {
                return a.result();
            }
            if cache.busy.len() < 2 {
                break;
            }
        }
        cache = FREE.wait(cache).unwrap();
    }
    cache.busy.insert(album.id.clone());
    drop(cache);
    let day = search(http, album).map(|d| d.map(Date::days));
    let mut cache = CACHE.lock().unwrap();
    cache.busy.remove(&album.id);
    let answer = Answer::next(cache.answers.get(&album.id).copied(), day, now_ms());
    cache.answers.retain(|_, a| a.keep(now_ms()));
    cache.answers.insert(album.id.clone(), answer);
    FREE.notify_all();
    if !diag::shots() {
        let path = diag::data_dir().join("album_dates.json");
        let tmp = path.with_extension("tmp");
        if let Ok(bytes) = serde_json::to_vec(&cache.answers) {
            let _ = std::fs::write(&tmp, bytes).and_then(|_| std::fs::rename(tmp, path));
        }
    }
    answer.result()
}

#[cfg(test)]
mod tests {
    use serde_json::json;

    use super::*;
    use crate::ytmusic::ArtistItem;

    const HOUR: i64 = 3_600_000;
    const DAY: i64 = 24 * HOUR;

    fn utc(y: i32, m: u32, d: u32, h: i64, min: i64) -> i64 {
        Date::new(y, m, d).days() * DAY + h * HOUR + min * 60_000
    }

    /// Europa/Roma nel 2027 (e inverni vicini): ora legale dal 28 marzo al 31 ottobre, all'una UTC.
    fn rome(ms: i64) -> Date {
        let summer = (utc(2027, 3, 28, 1, 0)..utc(2027, 10, 31, 1, 0)).contains(&ms);
        Date::from_days((ms + if summer { 2 } else { 1 } * HOUR).div_euclid(DAY))
    }

    fn day(at: i64) -> Upcoming {
        Upcoming { at, exact: false }
    }

    fn exact(at: i64) -> Upcoming {
        Upcoming { at, exact: true }
    }

    #[test]
    fn labels_for_zero_one_and_many_days() {
        // Mezzanotte del 10 gennaio a Roma.
        let u = day(utc(2027, 1, 9, 23, 0));
        let noon = |d| utc(2027, 1, d, 11, 0);
        assert_eq!((u.value(noon(1), rome), u.pill(noon(1), rome)), ("9 giorni".into(), "Tra 9 giorni".into()));
        assert!(u.with_prefix(noon(1), rome));
        assert_eq!(u.sentence(noon(1), rome), "Esce tra 9 giorni");
        assert_eq!((u.value(noon(9), rome), u.pill(noon(9), rome)), ("Esce domani".into(), "Domani".into()));
        assert!(!u.with_prefix(noon(9), rome));
        assert_eq!((u.value(noon(10), rome), u.pill(noon(10), rome)), ("Esce oggi".into(), "Oggi".into()));
        assert!(u.active(noon(10), rome), "il giorno stesso conta ancora");
        assert!(!u.active(noon(11), rome));
    }

    #[test]
    fn exact_countdown_ticks_and_ends_at_the_instant() {
        let at = utc(2027, 1, 8, 5, 0);
        let u = exact(at);
        assert_eq!(u.value(at - (9 * DAY + 4 * HOUR + 12 * 60_000 + 33_000), rome), "9 g 04:12:33");
        assert_eq!(u.value(at - DAY, rome), "1 g 00:00:00");
        assert_eq!(u.value(at - DAY + 1000, rome), "23:59:59");
        assert_eq!(u.value(at - 1, rome), "00:00:01");
        assert!(u.active(at - 1, rome));
        assert!(!u.active(at, rome), "istante passato");
        assert_eq!(u.value(at + 5000, rome), "00:00:00");
    }

    #[test]
    fn calendar_days_survive_dst_midnight_and_new_year() {
        // 27 marzo alle 23:30 → 29 marzo alle 00:00: in mezzo si perde un'ora, i giorni sono due.
        let march = day(utc(2027, 3, 28, 22, 0));
        assert_eq!(march.days(utc(2027, 3, 27, 22, 30), rome), 2);
        // Il secondo prima di mezzanotte è ancora "domani".
        assert_eq!(march.days(march.at - 1000, rome), 1);
        assert_eq!(march.days(march.at, rome), 0);
        // Ritorno all'ora solare: giornata di 25 ore.
        let november = day(utc(2027, 10, 31, 23, 0));
        assert_eq!(november.days(utc(2027, 10, 30, 22, 0), rome), 1);
        let new_year = day(utc(2026, 12, 31, 23, 0));
        assert_eq!(new_year.pill(utc(2026, 12, 31, 22, 59), rome), "Domani");
        assert_eq!(new_year.pill(utc(2026, 12, 31, 23, 0), rome), "Oggi");
        assert_eq!(new_year.date(rome), "1 gen");
    }

    #[test]
    fn countdown_only_when_well_formed_and_future() {
        let header = |v: Value| json!({"countdownTimer": {"countdownTimerViewModel": {"countdownEndTimestampMs": v}}});
        assert_eq!(countdown(&header(json!("2000")), 1000), Some(exact(2000)));
        for bad in [json!("domani"), json!(""), json!("99999999999999999999"), json!(2000), json!(null)] {
            assert_eq!(countdown(&header(bad.clone()), 1000), None, "{bad}");
        }
        assert_eq!(countdown(&header(json!("1000")), 1000), None, "già scaduto");
        assert_eq!(countdown(&json!({}), 1000), None, "senza conto alla rovescia");
    }

    fn album(title: &str, artists: &[&str]) -> AlbumPage {
        AlbumPage {
            title: title.into(),
            artist: artists.join(" & "),
            artists: artists.iter().map(|n| ArtistItem { id: String::new(), name: n.to_string(), thumb: String::new(), subtitle: String::new() }).collect(),
            ..Default::default()
        }
    }

    fn apple(artist: &str, name: &str, date: &str) -> Value {
        json!({"results": [{"collectionType": "Album", "artistName": artist, "collectionName": name, "releaseDate": date}]})
    }

    #[test]
    fn apple_match_needs_same_artist_and_title() {
        let today = Date::new(2026, 12, 30);
        let jan = Some(Date::new(2027, 1, 8));
        // La pagina senza anno vale come quest'anno.
        let date = "2027-01-08T08:00:00Z";
        let find = |a: &str, n: &str, page: &AlbumPage| apple_day(&apple(a, n, date), page, today);
        let plain = album("Città Nuova", &["Sigur Rós"]);
        assert_eq!(find("Sigur Ros", "CITTA’ NUOVA", &plain), jan, "maiuscole, accenti e punteggiatura");
        assert_eq!(find("Sigur Rós", "Città Nuova - Single", &plain), jan);
        assert_eq!(find("Sigur Rós", "Città Nuova - EP", &plain), jan);
        assert_eq!(find("Altri", "Città Nuova", &plain), None, "stesso titolo, altro artista");
        assert_eq!(find("Sigur Rós", "Città Nuova (Deluxe)", &plain), None, "Deluxe non è l'album normale");
        assert_eq!(find("Sigur Rós", "Città Nuova", &album("Città Nuova (Deluxe)", &["Sigur Rós"])), None);
        assert_eq!(find("Seconda", "Insieme", &album("Insieme", &["Prima", "Seconda"])), jan, "uno dei due artisti");
        assert_eq!(apple_day(&apple("A", "B", "2026-12-30T08:00:00Z"), &album("B", &["A"]), today), Some(today));
        for bad in ["2027-13-01", "2027-02-30", "presto", "", "2019-05-03T07:00:00Z"] {
            assert_eq!(apple_day(&apple("A", "B", bad), &album("B", &["A"]), today), None, "{bad}");
        }
        assert_eq!(apple_day(&json!({"results": "no"}), &plain, today), None);
    }

    #[test]
    fn apple_past_date_means_released_and_a_future_one_wins() {
        let today = Date::new(2026, 12, 30);
        let mut page = album("B", &["A"]);
        page.type_and_year = "Album • 2026".into();
        let entry = |date: &str| json!({"collectionType": "Album", "artistName": "A", "collectionName": "B", "releaseDate": date});
        let find = |dates: &[&str]| apple_day(&json!({"results": dates.iter().map(|d| entry(d)).collect::<Vec<_>>()}), &page, today);
        assert_eq!(find(&["2025-03-01T08:00:00Z", "2026-05-08T07:00:00Z"]), Some(Date::new(2026, 5, 8)));
        assert_eq!(find(&["2026-05-08T07:00:00Z", "2027-01-08T08:00:00Z"]), Some(Date::new(2027, 1, 8)));
        page.pending_date = true;
        page.grey.insert("x".into());
        assert_eq!(page.dated(Ok(Some(Date::new(2026, 5, 8))), today), Ok(()));
        assert_eq!((page.upcoming, page.released), (None, Some(local_midnight_ms(Date::new(2026, 5, 8)))));
        assert!(!page.restricted(), "uscito: i brani grigi sono blocchi, come prima");
        assert_eq!(page.dated(Ok(Some(today)), today), Ok(()));
        assert_eq!((page.upcoming.map(|u| u.exact), page.released), (Some(false), None));
    }

    #[test]
    fn omitted_countdown_keeps_the_known_instant() {
        let at = utc(2027, 1, 15, 0, 0);
        let read = |loaded_at: i64| {
            let mut p = AlbumPage { loaded_at, pending_date: true, ..Default::default() };
            p.grey.insert("x".into());
            p.tracks = vec![Track { id: "a".into(), ..Default::default() }, Track { id: "x".into(), ..Default::default() }];
            p.keep_instant(Some(at));
            p
        };
        // Data futura: resta certa, niente Apple.
        let before = read(at - 9 * DAY);
        assert_eq!((before.upcoming, before.pending_date), (Some(exact(at)), false));
        // Appena dopo l'istante, brani ancora grigi: bloccati, in riproduzione e in coda.
        let just = read(at + 60_000);
        assert!(just.restricted() && just.playable().len() == 1);
        assert!(!just.upcoming.unwrap().active(just.loaded_at, rome), "niente riga del conto alla rovescia");
        // Il giorno dopo vale di nuovo la pagina.
        assert_eq!(read(at + JUST_OUT_MS).upcoming, None);
        // Senza brani grigi è uscito.
        let mut open = AlbumPage { loaded_at: at - 1, ..Default::default() };
        open.keep_instant(Some(at));
        assert_eq!(open.upcoming, None);
    }

    #[test]
    fn apple_single_never_dates_an_album_and_old_years_do_not_count() {
        let today = Date::new(2026, 12, 30);
        let find = |kind: &str, name: &str, date: &str| {
            let mut page = album("B", &["A"]);
            page.type_and_year = kind.into();
            apple_day(&apple("A", name, date), &page, today)
        };
        for date in ["2026-11-06T08:00:00Z", "2027-01-08T08:00:00Z"] {
            let year = if date.starts_with("2027") { "2027" } else { "2026" };
            for suffix in ["B - Single", "B - EP"] {
                assert_eq!(find(&format!("Album • {year}"), suffix, date), None, "{suffix} {date}");
                assert_eq!(find("Album in uscita • 2027", suffix, date), None);
                assert!(find(&format!("Singolo • {year}"), suffix, date).is_some());
                assert!(find(&format!("EP • {year}"), suffix, date).is_some());
            }
            assert!(find(&format!("Album • {year}"), "B", date).is_some());
            assert_eq!(find(&format!("Singolo • {year}"), "B", date), None, "il disco non data il singolo");
        }
        assert_eq!(find("Album • 2027", "B", "2026-05-08T07:00:00Z"), None, "passata, prima dell'anno della pagina");
    }

    #[test]
    fn stored_date_blocks_grey_songs_when_apple_fails() {
        let now = now_ms();
        let known = Some(day(now + 3 * DAY));
        let mut page = AlbumPage { pending_date: true, loaded_at: now, ..Default::default() };
        page.grey.insert("x".into());
        page.tracks = vec![Track { id: "a".into(), ..Default::default() }, Track { id: "x".into(), ..Default::default() }];
        page.prefill(known, now);
        assert_eq!(page.dated(Err(()), local_date(now)), Err(()));
        assert!(page.restricted());
        assert_eq!(page.playable().len(), 1);
        // Con il conto alla rovescia la data salvata non lo sostituisce.
        let mut certain = AlbumPage { upcoming: Some(exact(now + DAY)), ..Default::default() };
        certain.prefill(known, now);
        assert_eq!(certain.upcoming, Some(exact(now + DAY)));
    }

    #[test]
    fn apple_error_keeps_the_day_already_found() {
        let found = Answer { checked: 0, day: Ok(Some(20_826)) };
        let after = Answer::next(Some(found), Err(()), releases::STALE_MS);
        assert_eq!((after.checked, after.day), (releases::STALE_MS, Ok(Some(20_826))));
        assert!(found.keep(20_826 * DAY), "non si butta prima della nuova richiesta");
        // Una risposta buona, anche vuota, la sostituisce; un errore dopo un vuoto resta errore.
        assert_eq!(Answer::next(Some(found), Ok(None), 1).day, Ok(None));
        assert_eq!(Answer::next(Some(Answer { checked: 0, day: Ok(None) }), Err(()), 1).day, Err(()));
        assert_eq!(Answer::next(None, Err(()), 1).day, Err(()));
    }

    #[test]
    fn apple_answers_last_six_hours_and_failures_keep_the_known_date() {
        let today = Date::new(2026, 12, 30);
        let failed = Answer { checked: 1000, day: Err(()) };
        assert!(failed.fresh(1000 + releases::STALE_MS - 1) && !failed.fresh(1000 + releases::STALE_MS));
        assert_eq!(failed.result(), Err(()));
        let miss = Answer { checked: 0, day: Ok(None) };
        assert_eq!(miss.result(), Ok(None));
        let known = Some(day(5));
        let mut page = AlbumPage { pending_date: true, upcoming: known, ..Default::default() };
        assert_eq!(page.dated(Err(()), today), Err(()));
        assert_eq!((page.upcoming, page.pending_date), (known, false));
        page.pending_date = true;
        assert_eq!(page.dated(Ok(None), today), Ok(()));
        assert!(page.upcoming.is_none() && !page.restricted());
    }

    #[test]
    fn grey_songs_are_left_out_only_while_upcoming() {
        let track = |id: &str| Track { id: id.into(), ..Default::default() };
        let mut page = AlbumPage { tracks: vec![track("a"), track("b")], ..Default::default() };
        page.grey.insert("b".into());
        page.loaded_at = utc(2026, 12, 30, 12, 0);
        page.type_and_year = "Album • 2019".into();
        assert!(!page.maybe_unreleased(), "album vecchio: blocco geografico");
        assert_eq!(page.playable().len(), 2);
        page.type_and_year = "Album • 2027".into();
        assert!(page.maybe_unreleased());
        page.upcoming = Some(exact(page.loaded_at + DAY));
        assert_eq!(page.playable(), vec![track("a")]);
    }
}
