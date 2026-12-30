//! Nuove uscite degli artisti seguiti (porting di Releases.kt e ReleasesRepository.kt).
//! YouTube Music dà solo l'anno: per sapere che un'uscita è nuova si guarda anche quando Hybris
//! l'ha vista la prima volta. Le uscite del primo controllo dopo "Segui" sono `baseline`.

use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicUsize, Ordering::SeqCst};

use serde::{Deserialize, Serialize};

use crate::queue::Track;
use crate::upcoming::Upcoming;
use crate::timeutil::{Date, now_ms};
use crate::ytmusic::{AlbumItem, AlbumPage, ArtistPage, CreditedSong, YtMusic, artist_name_parts, featured_names, normalize_name};
use crate::i18n::tr;

pub const NEW_WINDOW_MS: i64 = 60 * 24 * 60 * 60 * 1000;
pub const HOME_LIMIT: usize = 20;
pub const ARTIST_LIMIT: usize = 10;
pub const STALE_MS: i64 = 6 * 60 * 60 * 1000;
const MAX_DETAIL_LOOKUPS: usize = 25;
const MAX_DATE_LOOKUPS: usize = 15;

#[derive(Clone, Copy, Debug, PartialEq, Eq, PartialOrd, Ord, Hash, Serialize, Deserialize)]
pub enum Kind {
    Album,
    Single,
    Feature,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Release {
    pub artist_id: String,
    pub artist_name: String,
    pub id: String,
    pub kind: Kind,
    pub title: String,
    pub subtitle: String,
    #[serde(default)]
    pub thumb: String,
    #[serde(default)]
    pub year: Option<i32>,
    pub first_seen_at: i64,
    pub baseline: bool,
    pub position: usize,
    /// Solo per i featuring: durata del brano.
    #[serde(default)]
    pub duration: String,
    #[serde(default)]
    pub album_id: Option<String>,
    #[serde(default)]
    pub track_titles: HashSet<String>,
    #[serde(default)]
    pub released_at: Option<i64>,
    #[serde(default)]
    pub upcoming: Option<Upcoming>,
    // Le vecchie date potevano appartenere al singolo di lancio.
    #[serde(default)]
    pub inspected: bool,
    /// Istante certo di un'uscita avvenuta: serve se YouTube tiene ancora brani grigi.
    #[serde(default)]
    pub exact_at: Option<i64>,
}

impl Release {
    fn key(&self) -> String {
        format!("{:?}:{}", self.kind, self.id)
    }

    fn announced(&self) -> bool {
        self.kind != Kind::Feature && self.subtitle.to_lowercase().contains("in uscita")
    }

    /// Può stare fra le uscite: non è in uscita, né annunciata e non ancora controllata.
    fn published(&self, year: i32) -> bool {
        self.kind == Kind::Feature || (self.upcoming.is_none() && (self.inspected || (!self.announced() && self.year.is_none_or(|y| y <= year))))
    }

    /// Uscita il giorno di `at`: è una novità da quel giorno, anche se la si conosceva da mesi.
    fn release(&mut self, date: Upcoming) {
        if date.exact {
            self.exact_at = Some(date.at);
        }
        self.upcoming = None;
        self.first_seen_at = date.at;
        self.baseline = false;
        self.released_on(date.at);
    }

    /// Giorno di uscita definitivo: la pagina non si rilegge più.
    fn released_on(&mut self, at: i64) {
        self.released_at = Some(at);
        self.year = Some(crate::timeutil::local_date(at).y);
        self.inspected = true;
    }

    /// Conto alla rovescia scaduto, o giorno passato: è uscita anche se non si è ancora riletta.
    fn settle(&mut self, now: i64) {
        if let Some(u) = self.upcoming.filter(|u| !u.active(now, crate::timeutil::local_date)) {
            self.release(u);
        }
    }

    /// Brano da suonare (solo featuring).
    pub fn track(&self) -> Option<Track> {
        (self.kind == Kind::Feature).then(|| Track {
            id: self.id.clone(),
            title: self.title.clone(),
            artists: self.subtitle.clone(),
            duration: self.duration.clone(),
            thumbnail: self.thumb.clone(),
            ..Default::default()
        })
    }

    /// Etichetta della card: "Album", "Singolo"/"EP"; vuota per un featuring (solo gli artisti).
    pub fn kind_label(&self) -> String {
        match self.kind {
            Kind::Album => tr("Album").into(),
            // "Singolo in uscita": il sottotitolo di YouTube non è il tipo.
            Kind::Single if self.upcoming.is_some() || self.announced() => {
                if self.subtitle.to_lowercase().starts_with("ep") { "EP".into() } else { tr("Singolo").into() }
            }
            Kind::Single => self.subtitle.split(" • ").next().map(str::trim).filter(|s| !s.is_empty()).unwrap_or(tr("Singolo")).to_string(),
            Kind::Feature => String::new(),
        }
    }
}

/// "Singolo • 2026" → 2026 (l'ultimo anno plausibile).
pub fn year_of(text: &str) -> Option<i32> {
    let re = regex_lite::Regex::new(r"\b(19[5-9]\d|20\d\d)\b").ok()?;
    re.find_iter(text).last().and_then(|m| m.as_str().parse().ok())
}

/// Titolo confrontabile: minuscolo, senza "(feat. …)", "[…]" e punteggiatura.
pub fn normalize_title(title: &str) -> String {
    let l = title.to_lowercase();
    let a = regex_lite::Regex::new(r"\([^)]*\)|\[[^\]]*\]").map(|r| r.replace_all(&l, " ").to_string()).unwrap_or(l);
    let b = regex_lite::Regex::new(r"\s[-–]\s.*$").map(|r| r.replace_all(&a, " ").to_string()).unwrap_or(a);
    let c: String = b.chars().map(|c| if c.is_alphanumeric() { c } else { ' ' }).collect();
    c.split_whitespace().collect::<Vec<_>>().join(" ")
}

/// "2026-02-12T16:01:19-08:00" o "2026-02-12" → epoch ms.
pub fn parse_date(text: &str) -> Option<i64> {
    let t = text.trim();
    let y: i32 = t.get(0..4)?.parse().ok()?;
    let m: u32 = t.get(5..7)?.parse().ok()?;
    let d: u32 = t.get(8..10)?.parse().ok()?;
    if !(1..=12).contains(&m) || !(1..=31).contains(&d) || t.as_bytes().get(4) != Some(&b'-') {
        return None;
    }
    let mut ms = Date::new(y, m, d).days() * 86_400_000;
    if t.len() >= 19 && t.as_bytes()[10] == b'T' {
        let h: i64 = t.get(11..13)?.parse().ok()?;
        let mi: i64 = t.get(14..16)?.parse().ok()?;
        let s: i64 = t.get(17..19)?.parse().ok()?;
        ms += (h * 3600 + mi * 60 + s) * 1000;
        let rest = &t[19..];
        let rest = rest.trim_start_matches(|c: char| c == '.' || c.is_ascii_digit());
        if let Some(sign) = rest.chars().next().filter(|c| *c == '+' || *c == '-') {
            let oh: i64 = rest.get(1..3)?.parse().ok()?;
            let om: i64 = rest.get(4..6).and_then(|x| x.parse().ok()).unwrap_or(0);
            let off = (oh * 60 + om) * 60_000;
            ms -= if sign == '+' { off } else { -off };
        }
    }
    Some(ms)
}

fn year_start(year: i32) -> i64 {
    Date::new(year, 1, 1).days() * 86_400_000
}

fn is_newly_seen(r: &Release, now: i64, year: i32) -> bool {
    !r.baseline && now - r.first_seen_at <= NEW_WINDOW_MS && r.year.is_none_or(|y| y >= year - 1)
}

pub fn release_key(r: &Release, now: i64, year: i32) -> i64 {
    r.released_at.unwrap_or_else(|| if is_newly_seen(r, now, year) { r.first_seen_at } else { r.year.map(year_start).unwrap_or(0) })
}

fn sort_by_release(v: &mut [Release], now: i64, year: i32) {
    v.sort_by(|a, b| release_key(b, now, year).cmp(&release_key(a, now, year)).then(a.kind.cmp(&b.kind)).then(a.position.cmp(&b.position)));
}

/// Se esce un album spariscono i singoli e i featuring che ne fanno parte; ognuna una volta sola.
pub fn dedupe(list: Vec<Release>) -> Vec<Release> {
    let release_ids: HashSet<String> = list.iter().filter(|r| r.kind != Kind::Feature).map(|r| r.id.clone()).collect();
    let album_tracks: HashSet<String> = list.iter().filter(|r| r.kind == Kind::Album).flat_map(|r| r.track_titles.iter().cloned()).collect();
    let mut seen = HashSet::new();
    list.into_iter()
        .filter(|r| match r.kind {
            Kind::Album => true,
            Kind::Single => !album_tracks.contains(&normalize_title(&r.title)),
            Kind::Feature => !r.album_id.as_ref().is_some_and(|a| release_ids.contains(a)) && !album_tracks.contains(&normalize_title(&r.title)),
        })
        .filter(|r| seen.insert(if r.kind == Kind::Feature { format!("F:{}", r.id) } else { format!("R:{}", r.id) }))
        .collect()
}

/// Uscite in arrivo, dalla più vicina; un disco di due artisti seguiti compare una volta.
pub fn coming(all: &[Release], now: i64) -> Vec<&Release> {
    let mut list: Vec<_> = all.iter().filter(|r| r.upcoming.is_some_and(|u| u.active(now, crate::timeutil::local_date))).collect();
    list.sort_by_key(|r| r.upcoming.map(|u| u.at));
    let mut seen = HashSet::new();
    list.retain(|r| seen.insert(&r.id));
    list.truncate(HOME_LIMIT);
    list
}

pub fn home_candidates(all: &[Release], now: i64, year: i32) -> Vec<Release> {
    dedupe(all.iter().filter(|r| r.published(year) && (is_newly_seen(r, now, year) || (r.baseline && r.year == Some(year)))).cloned().collect())
}

pub fn artist_candidates(all: &[Release], now: i64, year: i32) -> Vec<Release> {
    dedupe(all.iter().filter(|r| r.published(year) && (is_newly_seen(r, now, year) || r.year.is_some_and(|y| y >= year - 1))).cloned().collect())
}

pub fn for_home(all: &[Release], now: i64, year: i32) -> Vec<Release> {
    let mut v = home_candidates(all, now, year);
    sort_by_release(&mut v, now, year);
    v.truncate(HOME_LIMIT);
    v
}

pub fn for_artist(all: &[Release], now: i64, year: i32) -> Vec<Release> {
    let mut v = artist_candidates(all, now, year);
    sort_by_release(&mut v, now, year);
    v.truncate(ARTIST_LIMIT);
    if !v.is_empty() {
        return v;
    }
    let mut rest: Vec<Release> = all.iter().filter(|r| r.kind != Kind::Feature && r.published(year) && r.year.is_some()).cloned().collect();
    rest.sort_by(|a, b| {
        let ka = a.released_at.unwrap_or_else(|| year_start(a.year.unwrap_or(0)));
        let kb = b.released_at.unwrap_or_else(|| year_start(b.year.unwrap_or(0)));
        kb.cmp(&ka).then(a.position.cmp(&b.position))
    });
    rest.truncate(1);
    rest
}

pub fn merge(stored: &[Release], fetched: Vec<Release>, now: i64, first_check: bool) -> Vec<Release> {
    let old: HashMap<String, &Release> = stored.iter().map(|r| (r.key(), r)).collect();
    fetched
        .into_iter()
        .map(|mut f| {
            match old.get(&f.key()) {
                Some(p) => {
                    f.first_seen_at = p.first_seen_at;
                    f.baseline = p.baseline;
                    f.year = f.year.or(p.year);
                    if f.track_titles.is_empty() {
                        f.track_titles = p.track_titles.clone();
                    }
                    f.released_at = f.released_at.or(p.released_at);
                    f.upcoming = p.upcoming;
                    f.inspected = p.inspected;
                    f.exact_at = p.exact_at;
                }
                None => {
                    f.first_seen_at = now;
                    f.baseline = first_check;
                }
            }
            f
        })
        .collect()
}

fn of_items(page: &ArtistPage, items: &[AlbumItem], kind: Kind, now: i64) -> Vec<Release> {
    items
        .iter()
        .enumerate()
        .map(|(i, a)| Release {
            artist_id: page.id.clone(),
            artist_name: page.name.clone(),
            id: a.id.clone(),
            kind,
            title: a.title.clone(),
            subtitle: a.subtitle.clone(),
            thumb: a.thumb.clone(),
            year: year_of(&a.subtitle),
            first_seen_at: now,
            baseline: false,
            position: i,
            duration: String::new(),
            album_id: None,
            track_titles: HashSet::new(),
            released_at: None,
            upcoming: None,
            inspected: false,
            exact_at: None,
        })
        .collect()
}

#[derive(Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct ArtistState {
    checked_at: i64,
    releases: Vec<Release>,
}

#[derive(Debug, Default, Serialize, Deserialize)]
struct Data {
    #[serde(default)]
    version: u8,
    #[serde(default)]
    artists: HashMap<String, ArtistState>,
}

pub struct ReleaseStore {
    path: PathBuf,
    data: Data,
}

impl ReleaseStore {
    pub fn open(dir: &Path) -> ReleaseStore {
        let path = dir.join("releases.json");
        let mut data: Data = std::fs::read_to_string(&path).ok().and_then(|s| serde_json::from_str(&s).ok()).unwrap_or_default();
        if data.version == 0 {
            for state in data.artists.values_mut() {
                // Ricontrollo senza perdere la prima osservazione né trattarlo come un nuovo artista.
                state.checked_at = -1;
                for r in &mut state.releases {
                    r.inspected = r.kind == Kind::Feature || r.year.is_some_and(|y| y < crate::timeutil::today().y);
                }
            }
            data.version = 1;
        }
        // Gli istanti certi salvati valgono anche quando YouTube omette il conto alla rovescia.
        for r in data.artists.values().flat_map(|s| &s.releases) {
            if let Some(at) = r.upcoming.filter(|u| u.exact).map(|u| u.at).or(r.exact_at) {
                crate::upcoming::remember(&r.id, at);
            }
        }
        ReleaseStore { path, data }
    }

    fn save(&self) {
        if crate::diag::shots() { return; }
        let tmp = self.path.with_extension("json.tmp");
        if let Ok(b) = serde_json::to_vec(&self.data) {
            if std::fs::write(&tmp, b).and_then(|_| std::fs::rename(&tmp, &self.path)).is_err() {
                crate::diag::log("Uscite non salvate");
            }
        }
    }

    pub fn stored(&self, artist_id: &str) -> Vec<Release> {
        let mut list = self.data.artists.get(artist_id).map(|a| a.releases.clone()).unwrap_or_default();
        let now = now_ms();
        list.iter_mut().for_each(|r| r.settle(now));
        list
    }

    /// Uscite di tutti gli artisti in `followed`.
    pub fn followed_releases(&self, followed: &[String]) -> Vec<Release> {
        followed.iter().flat_map(|id| self.stored(id)).collect()
    }

    pub fn checked_at(&self, artist_id: &str) -> i64 {
        self.data.artists.get(artist_id).map(|a| a.checked_at).unwrap_or(0)
    }

    pub fn forget(&mut self, artist_id: &str) {
        self.data.artists.remove(artist_id);
        self.save();
    }

    /// Pagina di un album appena letta (con la data già chiesta): aggiorna subito la voce salvata.
    pub fn observed(&mut self, page: &AlbumPage) {
        let mut changed = false;
        for state in self.data.artists.values_mut() {
            for r in state.releases.iter_mut().filter(|r| r.id == page.id && r.kind != Kind::Feature) {
                if r.upcoming.is_some() || page.upcoming.is_some() || page.released.is_some() {
                    let before = r.clone();
                    apply_album(r, Some(page), page.loaded_at);
                    changed |= before != *r;
                }
            }
        }
        if changed {
            self.save();
        }
    }

    /// Data salvata di un album: la sua pagina la mostra subito, prima della risposta di Apple.
    pub fn known(&self, id: &str) -> Option<Upcoming> {
        self.data.artists.values().flat_map(|s| &s.releases).find_map(|r| r.upcoming.filter(|_| r.id == id))
    }

    pub fn put(&mut self, artist_id: &str, releases: Vec<Release>, checked_at: i64) {
        self.data.artists.insert(artist_id.into(), ArtistState { checked_at, releases });
        self.save();
    }
}

/// Pagine album lette per ogni artista e controllo in cerca di uscite in arrivo.
const ALBUM_LIMIT: usize = 6;

/// Candidati: annunciati, già in arrivo, o di quest'anno (o senza anno) mai controllati.
fn album_checks(own: &[Release], year: i32) -> Vec<String> {
    let mut list: Vec<_> = own
        .iter()
        .filter(|r| r.announced() || r.upcoming.is_some() || (r.year.is_none_or(|y| y >= year) && !r.inspected))
        .collect();
    // Prima gli annunciati, poi i più nuovi (le file della pagina artista partono dall'ultimo).
    list.sort_by_key(|r| (!r.announced(), std::cmp::Reverse(r.year.unwrap_or(year)), r.position));
    let mut ids = Vec::new();
    for r in list {
        if !ids.contains(&r.id) {
            ids.push(r.id.clone());
        }
        if ids.len() == ALBUM_LIMIT {
            break;
        }
    }
    ids
}

/// Aggiorna un'uscita con la sua pagina album. Una pagina mancante, vuota o con la data ancora da
/// chiedere non cambia niente: un errore di rete non ritira una data già nota.
fn apply_album(r: &mut Release, page: Option<&AlbumPage>, now: i64) {
    r.settle(now);
    let Some(page) = page.filter(|p| !p.tracks.is_empty() || p.upcoming.is_some()) else { return };
    r.track_titles = page.tracks.iter().map(|t| normalize_title(&t.title)).collect();
    // Apple non ha risposto: i titoli valgono, sulla data non si decide.
    if page.pending_date {
        return;
    }
    if let Some(date) = page.upcoming {
        // Istante passato con i brani ancora grigi: per le uscite è già fuori.
        if date.exact && date.at <= now {
            r.release(date);
        } else {
            // La data può essersi spostata. Quella salvata dal singolo di lancio si butta.
            r.upcoming = Some(date);
            r.released_at = None;
            r.inspected = false;
        }
        return;
    }
    // Apple: è uscito, e quel giorno è definitivo (i brani grigi sono blocchi).
    if let Some(at) = page.released {
        if r.upcoming.is_some() {
            r.release(Upcoming { at, exact: false });
        } else {
            r.released_on(at);
        }
        return;
    }
    match r.upcoming {
        // Niente più brani grigi: è uscito, alla data nota o in anticipo.
        Some(old) if page.grey.is_empty() => r.release(Upcoming { at: old.at.min(now), ..old }),
        // Il giorno dell'uscita con i brani ancora grigi: resta "Esce oggi".
        Some(old) if old.at <= now => {}
        // Ritirata.
        Some(_) => {
            r.upcoming = None;
            r.released_at = None;
            r.inspected = false;
        }
        // Mai data per in arrivo. Con brani grigi e senza un giorno certo non è definitiva: si
        // ricontrolla. La data già salvata resta, salvo su un disco annunciato o di un anno a venire.
        None => {
            let out = r.inspected && r.released_at.is_some();
            r.inspected = out || !page.maybe_unreleased();
            let next_year = year_of(&page.type_and_year).is_some_and(|y| y > crate::timeutil::local_date(now).y);
            if !r.inspected && (r.announced() || next_year) {
                r.released_at = None;
            }
        }
    }
}

/// La data del primo brano vale per il disco solo se è uscito: in uno forse ancora da uscire è
/// quella del singolo di lancio.
fn first_track_dates(page: &AlbumPage, inspected: bool) -> bool {
    page.upcoming.is_none() && (!page.maybe_unreleased() || inspected)
}

/// Legge le uscite di un artista (pagina + "tutti i brani" per i featuring) e le unisce a quelle
/// salvate. Fa rete: va chiamata fuori dal thread della finestra.
pub fn refresh_artist(yt: &YtMusic, id: &str, known: Option<&ArtistPage>, stored: &[Release], first_check: bool) -> Result<(ArtistPage, Vec<Release>), String> {
    let now = now_ms();
    let year = crate::timeutil::today().y;
    let page = match known {
        Some(p) => p.clone(),
        None => yt.artist(id).map_err(|e| e.to_string())?,
    };
    let mut own = of_items(&page, &page.albums, Kind::Album, now);
    own.extend(of_items(&page, &page.singles, Kind::Single, now));
    let own = merge(stored, own, now, first_check);
    let own_ids: HashSet<String> = own.iter().map(|r| r.id.clone()).collect();
    let credits = page.all_songs.as_ref().and_then(|rf| yt.artist_credits(rf).ok()).unwrap_or_default();
    let credited_ids: HashSet<String> = credits.iter().map(|c| c.track.id.clone()).collect();
    let mut features: Vec<Release> = credits
        .into_iter()
        .filter(|c| c.artist_ids.iter().any(|a| a == id) && c.artist_ids.first().map(String::as_str) != Some(id) && !c.album_id.as_ref().is_some_and(|a| own_ids.contains(a)))
        .enumerate()
        .map(|(i, c)| Release {
            artist_id: id.into(),
            artist_name: page.name.clone(),
            id: c.track.id.clone(),
            kind: Kind::Feature,
            title: c.track.title.clone(),
            subtitle: c.track.artists.clone(),
            thumb: c.track.thumbnail.clone(),
            year: None,
            first_seen_at: now,
            baseline: false,
            position: i,
            duration: c.track.duration.clone(),
            album_id: c.album_id,
            track_titles: HashSet::new(),
            released_at: None,
            upcoming: None,
            inspected: false,
            exact_at: None,
        })
        .collect();
    // Feat scritti solo nel titolo ("(con Kid Yugi e Marracash)"): YouTube Music non li accredita
    // all'artista, quindi non sono nella sua lista. Si cercano per nome e si tengono solo quelli
    // con un album, da cui si legge l'anno: senza anno un vecchio brano riemerso dalla ricerca
    // sembrerebbe una novità.
    let title_feats: Vec<Release> = title_features(yt, &page, &credited_ids, features.len(), stored, now)
        .into_iter()
        .filter(|t| !features.iter().any(|f| f.id == t.id))
        .collect();
    let title_ids: HashSet<String> = title_feats.iter().map(|t| t.id.clone()).collect();
    features.extend(title_feats);
    // Anno dei featuring da leggere: anche quelli salvati senza anno (oltre il limite del
    // controllo precedente), che si completano a poco a poco.
    let stored_with_year: HashSet<String> = stored.iter().filter(|r| r.kind == Kind::Feature && r.year.is_some()).map(|r| r.id.clone()).collect();
    let need_year: Vec<String> = features
        .iter()
        .filter(|f| !stored_with_year.contains(&f.id))
        .filter_map(|f| f.album_id.clone())
        .take(MAX_DETAIL_LOOKUPS)
        .collect();
    let need_tracks: Vec<String> = own
        .iter()
        .filter(|r| r.kind == Kind::Album && r.year.unwrap_or(0) >= year - 1 && !stored.iter().any(|s| s.kind == Kind::Album && s.id == r.id && !s.track_titles.is_empty()))
        .take(4)
        .map(|r| r.id.clone())
        .collect();
    // Prima i dischi forse in arrivo, poi i dettagli di sempre.
    let mut album_ids = album_checks(&own, year);
    // Le riletture stanno nello stesso limite delle pagine in cerca di uscite in arrivo.
    let spare = ALBUM_LIMIT.saturating_sub(album_ids.len());
    let rereads = AtomicUsize::new(0);
    let dated: HashSet<&str> = stored.iter().filter(|r| r.upcoming.is_some()).map(|r| r.id.as_str()).collect();
    for a in need_year.into_iter().chain(need_tracks) {
        if !album_ids.contains(&a) {
            album_ids.push(a);
        }
    }
    let albums: HashMap<String, AlbumPage> = fetch_parallel(&album_ids, 3, |aid| {
        let mut a = yt.album(aid).ok()?;
        if own_ids.contains(aid) {
            if a.pending_date && !dated.contains(aid.as_str()) && rereads.fetch_add(1, SeqCst) < spare {
                a = crate::upcoming::reread(a, yt);
            }
            // Senza risposta da Apple la data resta da chiedere (restano quelle salvate).
            a.pending_date = a.resolve_date(&yt.it.http).is_err();
        }
        Some(a)
    });
    let mut fetched = own;
    fetched.extend(
        features
            .into_iter()
            .map(|mut f| {
                if let Some(a) = f.album_id.as_ref().and_then(|a| albums.get(a)) {
                    f.year = year_of(&a.type_and_year);
                }
                f
            })
            // Feat del titolo ancora senza anno (pagina dell'album non letta): per ora fuori, si
            // riprova al prossimo controllo.
            .filter(|f| !title_ids.contains(&f.id) || f.year.is_some() || stored_with_year.contains(&f.id)),
    );
    // I feat già salvati e recenti restano anche se la ricerca non li restituisce più: senza,
    // riapparirebbero come novità la volta dopo.
    let fetched_keys: HashSet<String> = fetched.iter().map(Release::key).collect();
    let carried: Vec<Release> =
        stored.iter().filter(|r| r.kind == Kind::Feature && !fetched_keys.contains(&r.key()) && r.year.unwrap_or(0) >= year - 1).cloned().collect();
    fetched.extend(carried);
    let mut merged = merge(stored, fetched, now, first_check);
    for r in merged.iter_mut().filter(|r| r.kind != Kind::Feature) {
        apply_album(r, albums.get(&r.id), now);
    }
    // Giorno di uscita di quello che può comparire in Home o nella pagina artista.
    let mut shown = home_candidates(&merged, now, year);
    shown.extend(artist_candidates(&merged, now, year));
    shown.sort_by_key(|r| std::cmp::Reverse(release_key(r, now, year)));
    let mut missing: Vec<(String, Kind)> = Vec::new();
    for r in shown.iter().filter(|r| r.released_at.is_none()) {
        if !missing.iter().any(|m| m.0 == r.id) {
            missing.push((r.id.clone(), r.kind));
        }
    }
    missing.truncate(MAX_DATE_LOOKUPS);
    let out: HashSet<&str> = merged.iter().filter(|r| r.inspected).map(|r| r.id.as_str()).collect();
    let dates: HashMap<String, i64> = fetch_parallel(&missing, 3, |(rid, kind)| {
        let vid = if *kind == Kind::Feature {
            Some(rid.clone())
        } else {
            albums
                .get(rid)
                .cloned()
                .or_else(|| yt.album(rid).ok())
                .filter(|a| first_track_dates(a, out.contains(rid.as_str())))
                .and_then(|a| a.tracks.first().map(|t| t.id.clone()))
        };
        vid.and_then(|v| yt.publish_date(&v).ok().flatten())
    })
    .into_iter()
    .map(|((rid, _), d)| (rid, d))
    .collect();
    for r in merged.iter_mut() {
        if r.upcoming.is_none() && r.released_at.is_none() {
            r.released_at = dates.get(&r.id).copied();
        }
    }
    Ok((page, merged))
}

/// Tra i risultati di ricerca, i brani il cui titolo cita `name` come feat ("(con X)",
/// "(feat. X)") e che l'artista non ha già in lista né come autore. L'autore si guarda sul campo
/// artisti di YouTube Music, non su quello con i feat del titolo aggiunti.
pub fn pick_title_features<'a>(name: &str, artist_id: &str, found: &'a [CreditedSong], credited_ids: &HashSet<String>) -> Vec<&'a CreditedSong> {
    let wanted = normalize_name(name);
    if wanted.is_empty() {
        return Vec::new();
    }
    let mut seen = HashSet::new();
    found
        .iter()
        .filter(|c| {
            !credited_ids.contains(&c.track.id)
                && !c.artist_ids.iter().any(|a| a == artist_id)
                && featured_names(&c.track.title).iter().any(|n| normalize_name(n) == wanted)
                && !artist_name_parts(&c.credited_artists).iter().any(|n| normalize_name(n) == wanted)
        })
        .filter(|c| seen.insert(c.track.id.clone()))
        .collect()
}

/// Brani in cui `page` è citato solo nel titolo; `start_at` è la posizione da cui numerarli.
fn title_features(yt: &YtMusic, page: &ArtistPage, credited_ids: &HashSet<String>, start_at: usize, stored: &[Release], now: i64) -> Vec<Release> {
    // Il risultato della ricerca cambia da una richiesta all'altra (la stessa query a volte
    // include un brano e a volte no): due formulazioni e si uniscono, per perderne meno.
    let queries = [format!("feat. {}", page.name), format!("{} feat", page.name)];
    let found: Vec<CreditedSong> = std::thread::scope(|s| {
        let hs: Vec<_> = queries.iter().map(|q| s.spawn(move || yt.search_song_credits(q).unwrap_or_default())).collect();
        hs.into_iter().flat_map(|h| h.join().unwrap_or_default()).collect()
    });
    let picked: Vec<&CreditedSong> = pick_title_features(&page.name, &page.id, &found, credited_ids).into_iter().take(MAX_DETAIL_LOOKUPS).collect();
    // Già salvato: si conserva l'album noto. Nuovo: quello della riga di ricerca, altrimenti si
    // legge dal brano.
    let stored_album: HashMap<&str, &str> =
        stored.iter().filter(|r| r.kind == Kind::Feature).filter_map(|r| r.album_id.as_deref().map(|a| (r.id.as_str(), a))).collect();
    let ask: Vec<String> = picked
        .iter()
        .filter(|c| !stored_album.contains_key(c.track.id.as_str()) && c.album_id.is_none())
        .map(|c| c.track.id.clone())
        .collect();
    let asked: HashMap<String, String> = fetch_parallel(&ask, 3, |vid| yt.song_links(vid).ok().and_then(|l| l.album).map(|a| a.id));
    picked
        .into_iter()
        .enumerate()
        .filter_map(|(i, c)| {
            let id = &c.track.id;
            let album_id = stored_album.get(id.as_str()).map(|a| a.to_string()).or_else(|| c.album_id.clone()).or_else(|| asked.get(id).cloned())?;
            Some(Release {
                artist_id: page.id.clone(),
                artist_name: page.name.clone(),
                id: id.clone(),
                kind: Kind::Feature,
                title: c.track.title.clone(),
                subtitle: c.track.artists.clone(),
                thumb: c.track.thumbnail.clone(),
                year: None,
                first_seen_at: now,
                baseline: false,
                position: start_at + i,
                duration: c.track.duration.clone(),
                album_id: Some(album_id),
                track_titles: HashSet::new(),
                released_at: None,
                upcoming: None,
                inspected: false,
                exact_at: None,
            })
        })
        .collect()
}

/// Esegue `f` su ogni elemento, `width` alla volta; tiene solo i risultati riusciti.
fn fetch_parallel<K: Clone + Send + Sync + Eq + std::hash::Hash, V: Send>(keys: &[K], width: usize, f: impl Fn(&K) -> Option<V> + Sync) -> HashMap<K, V> {
    let mut out = HashMap::new();
    for chunk in keys.chunks(width.max(1)) {
        let got: Vec<(K, Option<V>)> = std::thread::scope(|s| {
            let hs: Vec<_> = chunk.iter().map(|k| s.spawn(|| (k.clone(), f(k)))).collect();
            hs.into_iter().filter_map(|h| h.join().ok()).collect()
        });
        out.extend(got.into_iter().filter_map(|(k, v)| v.map(|v| (k, v))));
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn feature_card_has_no_kind_label() {
        assert_eq!(rel("f", Kind::Feature, None, 0, false).kind_label(), "");
        assert_eq!(rel("s", Kind::Single, None, 0, false).kind_label(), "Singolo");
        assert!(!rel("a", Kind::Album, None, 0, false).kind_label().is_empty());
    }

    fn rel(id: &str, kind: Kind, year: Option<i32>, seen: i64, baseline: bool) -> Release {
        Release {
            artist_id: "UC".into(),
            artist_name: "A".into(),
            id: id.into(),
            kind,
            title: id.into(),
            subtitle: "Singolo • 2026".into(),
            thumb: String::new(),
            year,
            first_seen_at: seen,
            baseline,
            position: 0,
            duration: String::new(),
            album_id: None,
            track_titles: HashSet::new(),
            released_at: None,
            upcoming: None,
            inspected: false,
            exact_at: None,
        }
    }

    #[test]
    fn helpers() {
        assert_eq!(year_of("Album • Artista • 2025"), Some(2025));
        assert_eq!(year_of("Singolo"), None);
        assert_eq!(normalize_title("Bella (feat. X) - Remix"), "bella");
        assert_eq!(parse_date("1970-01-02"), Some(86_400_000));
        assert_eq!(parse_date("1970-01-01T01:00:00+01:00"), Some(0));
        assert_eq!(parse_date("1970-01-01T00:00:00-08:00"), Some(8 * 3_600_000));
        assert_eq!(parse_date("boh"), None);
    }

    #[test]
    fn home_rules_and_dedupe() {
        let now = 1_000 * NEW_WINDOW_MS;
        let mut album = rel("alb", Kind::Album, Some(2026), now, true);
        album.track_titles.insert("hit".into());
        let mut single = rel("hit", Kind::Single, Some(2026), now, false);
        single.title = "Hit (Radio Edit)".into();
        let old_base = rel("old", Kind::Single, Some(2024), now, true);
        let fresh = rel("new", Kind::Single, None, now - 1000, false);
        let stale = rel("stale", Kind::Single, None, now - NEW_WINDOW_MS - 1, false);
        let all = vec![album, single, old_base, fresh, stale];
        let home: Vec<String> = for_home(&all, now, 2026).into_iter().map(|r| r.id).collect();
        assert_eq!(home, ["new", "alb"], "il singolo dentro l'album sparisce, il vecchio baseline no");
        // Merge: una nuova vista dopo il primo controllo prende la data di oggi.
        let merged = merge(&all[..1], vec![rel("alb", Kind::Album, None, 0, false), rel("x", Kind::Single, None, 0, false)], 7, false);
        assert!(merged[0].baseline && merged[0].year == Some(2026));
        assert_eq!((merged[1].first_seen_at, merged[1].baseline), (7, false));
        // Pagina artista senza niente di recente: l'ultima uscita in assoluto.
        let only_old = vec![rel("a", Kind::Album, Some(2019), 0, true), rel("b", Kind::Album, Some(2021), 0, true)];
        assert_eq!(for_artist(&only_old, now, 2026)[0].id, "b");
    }

    const DAY: i64 = 86_400_000;

    /// Mezzogiorno UTC: la data locale è quella in qualunque fuso.
    fn noon(y: i32, m: u32, d: u32) -> i64 {
        Date::new(y, m, d).days() * DAY + DAY / 2
    }

    fn page(subtitle: &str, loaded_at: i64, grey: bool, upcoming: Option<Upcoming>) -> AlbumPage {
        let track = |id: &str| Track { id: id.into(), title: id.into(), ..Default::default() };
        let mut p = AlbumPage { id: "a".into(), type_and_year: subtitle.into(), tracks: vec![track("uno"), track("due")], upcoming, loaded_at, ..Default::default() };
        if grey {
            p.grey.insert("due".into());
        }
        p
    }

    fn announced(seen: i64) -> Release {
        let mut r = rel("a", Kind::Album, None, seen, false);
        r.subtitle = "Album in uscita".into();
        r
    }

    #[test]
    fn upcoming_never_counts_as_new_even_with_a_single_date() {
        let now = noon(2026, 12, 30);
        // Come salvato dalla versione prima: la data è quella del singolo di lancio.
        let mut r = rel("a", Kind::Album, Some(2026), now, false);
        r.released_at = Some(now - DAY);
        assert_eq!(for_home(&[r.clone()], now, 2026).len(), 1);
        apply_album(&mut r, Some(&page("Album • 2027", now, true, Some(Upcoming { at: now + 9 * DAY, exact: false }))), now);
        assert_eq!(r.released_at, None, "la data sbagliata si butta");
        assert!(for_home(&[r.clone()], now, 2026).is_empty() && for_artist(&[r.clone()], now, 2026).is_empty());
        // Annunciata e non ancora controllata: fuori anche senza data.
        let unchecked = announced(now);
        assert!(for_home(&[unchecked.clone()], now, 2026).is_empty() && for_artist(&[unchecked], now, 2026).is_empty());
    }

    #[test]
    fn released_after_months_is_new_from_its_release_day() {
        let seen = noon(2026, 9, 1);
        let out = noon(2027, 1, 8);
        for exact in [true, false] {
            let mut r = announced(seen);
            apply_album(&mut r, Some(&page("Album in uscita • 2027", seen, true, Some(Upcoming { at: out, exact }))), seen);
            // Il giorno dopo: uscita anche senza aver riletto la pagina.
            r.settle(out + DAY);
            assert_eq!((r.released_at, r.first_seen_at, r.year, r.baseline), (Some(out), out, Some(2027), false));
            assert!(r.upcoming.is_none());
            assert_eq!(for_home(&[r], out + DAY, 2027).len(), 1);
        }
    }

    #[test]
    fn exact_release_counts_even_if_youtube_still_shows_grey_songs() {
        let now = noon(2027, 1, 8);
        let mut r = announced(0);
        r.upcoming = Some(Upcoming { at: now - 1000, exact: true });
        for _ in 0..2 {
            apply_album(&mut r, Some(&page("Album • 2027", now, true, None)), now);
            assert_eq!((r.upcoming, r.released_at), (None, Some(now - 1000)));
        }
    }

    #[test]
    fn day_only_stays_today_until_the_songs_unlock() {
        let today = noon(2027, 1, 8);
        let midnight = crate::timeutil::local_midnight_ms(Date::new(2027, 1, 8));
        let known = Some(Upcoming { at: midnight, exact: false });
        let mut r = announced(0);
        r.upcoming = known;
        apply_album(&mut r, Some(&page("Album • 2027", today, true, None)), today);
        assert_eq!(r.upcoming, known, "ancora grigi: resta \"oggi\"");
        apply_album(&mut r, Some(&page("Album • 2027", today, false, None)), today);
        assert_eq!((r.upcoming, r.released_at), (None, Some(midnight)));
    }

    #[test]
    fn failures_keep_the_date_moves_update_it_and_withdrawals_drop_it() {
        let now = noon(2026, 12, 30);
        let date = |d| Some(Upcoming { at: now + d * DAY, exact: false });
        let mut r = announced(now);
        r.upcoming = date(9);
        apply_album(&mut r, None, now);
        let mut pending = page("Album • 2027", now, true, None);
        pending.pending_date = true;
        apply_album(&mut r, Some(&pending), now);
        let mut empty = page("Album • 2027", now, false, None);
        empty.tracks.clear();
        apply_album(&mut r, Some(&empty), now);
        assert_eq!(r.upcoming, date(9), "rete o formato rotti");
        apply_album(&mut r, Some(&page("Album • 2027", now, true, date(16))), now);
        assert_eq!(r.upcoming, date(16), "spostata");
        apply_album(&mut r, Some(&page("Album • 2027", now, true, None)), now);
        assert_eq!((r.upcoming, r.released_at, r.inspected), (None, None, false), "ritirata");
    }

    #[test]
    fn region_locked_old_album_stays_as_before() {
        let now = noon(2026, 12, 30);
        let mut r = rel("a", Kind::Album, Some(2019), now, false);
        r.released_at = Some(noon(2019, 5, 3));
        let locked = page("Album • 2019", now, true, None);
        assert!(!locked.maybe_unreleased() && !locked.restricted());
        apply_album(&mut r, Some(&locked), now);
        assert_eq!((r.released_at, r.inspected), (Some(noon(2019, 5, 3)), true));
    }

    #[test]
    fn past_apple_date_is_final_and_a_good_date_is_never_dropped() {
        let now = noon(2026, 12, 30);
        let (single, real) = (noon(2026, 4, 3), noon(2026, 5, 8));
        let mut r = rel("a", Kind::Album, Some(2026), now, false);
        r.released_at = Some(single);
        // Uscito quest'anno, con qualche brano bloccato: Apple dà il giorno vero.
        let mut locked = page("Album • 2026", now, true, None);
        locked.released = Some(real);
        apply_album(&mut r, Some(&locked), now);
        assert_eq!((r.released_at, r.inspected, r.upcoming), (Some(real), true, None));
        assert!(album_checks(std::slice::from_ref(&r), 2026).is_empty(), "non si rilegge più");
        // Senza corrispondenza su Apple la data salvata resta, ma si ricontrolla.
        let mut r = rel("a", Kind::Album, Some(2026), now, false);
        r.released_at = Some(real);
        apply_album(&mut r, Some(&page("Album • 2026", now, true, None)), now);
        assert_eq!((r.released_at, r.inspected), (Some(real), false));
        // Il singolo di lancio di un disco che Apple dà nel futuro si corregge lo stesso.
        let next = Some(Upcoming { at: now + 9 * DAY, exact: false });
        apply_album(&mut r, Some(&page("Album • 2027", now, true, next)), now);
        assert_eq!((r.released_at, r.upcoming), (None, next));
    }

    #[test]
    fn grey_album_without_apple_match_stays_open_and_takes_no_single_date() {
        let now = noon(2026, 12, 30);
        let mut r = rel("a", Kind::Album, Some(2026), now, false);
        r.subtitle = "Album • 2026".into();
        let locked = page("Album • 2026", now, true, None);
        apply_album(&mut r, Some(&locked), now);
        assert_eq!((r.released_at, r.inspected), (None, false));
        assert!(!first_track_dates(&locked, r.inspected), "niente data del singolo di lancio");
        assert_eq!(album_checks(std::slice::from_ref(&r), 2026), ["a"], "si ricontrolla");
        // Aperto senza brani grigi: è uscito.
        let open = page("Album • 2026", now, false, None);
        apply_album(&mut r, Some(&open), now);
        assert!(r.inspected && first_track_dates(&open, r.inspected));
        // Senza risposta di Apple si aggiornano solo i titoli dei brani.
        let mut r = rel("a", Kind::Album, Some(2026), now, false);
        let mut unanswered = page("Album • 2026", now, true, None);
        unanswered.pending_date = true;
        apply_album(&mut r, Some(&unanswered), now);
        assert_eq!((r.track_titles.len(), r.released_at, r.inspected), (2, None, false));
    }

    #[test]
    fn coming_is_sorted_unique_and_capped() {
        let now = noon(2026, 12, 30);
        let mut list: Vec<Release> = (0..25)
            .rev()
            .map(|i| {
                let mut r = rel(&format!("r{i}"), Kind::Album, None, now, false);
                r.upcoming = Some(Upcoming { at: now + (i + 1) * DAY, exact: true });
                r
            })
            .collect();
        list.push(list[24].clone());
        list.push(rel("out", Kind::Album, Some(2026), now, false));
        let got: Vec<&str> = coming(&list, now).iter().map(|r| r.id.as_str()).collect();
        assert_eq!(got.len(), HOME_LIMIT);
        assert_eq!(&got[..2], ["r0", "r1"]);
    }

    #[test]
    fn album_lookups_are_limited_and_skip_checked_releases() {
        let mut own: Vec<Release> = (0..9).map(|i| { let mut r = rel(&format!("r{i}"), Kind::Single, Some(2026), 0, false); r.position = i; r }).collect();
        own[0].inspected = true;
        own[0].subtitle = "Singolo • 2026".into();
        own[8].subtitle = "Singolo in uscita".into();
        own[7].year = Some(2020);
        assert_eq!(own[8].kind_label(), "Singolo");
        let got = album_checks(&own, 2026);
        assert_eq!(got, ["r8", "r1", "r2", "r3", "r4", "r5"]);
    }

    #[test]
    fn old_store_is_migrated_without_losing_releases() {
        let dir = std::env::temp_dir().join(format!("hybris-rel-{}", fastrand::u64(..)));
        std::fs::create_dir(&dir).unwrap();
        let entry = |id: &str, year: &str| {
            format!(r#"{{"artistId":"UC","artistName":"A","id":"{id}","kind":"Album","title":"T","subtitle":"Album","year":{year},"firstSeenAt":5,"baseline":true,"position":0,"releasedAt":7}}"#)
        };
        let json = format!(r#"{{"artists":{{"UC":{{"checkedAt":99,"releases":[{},{},{}]}}}}}}"#, entry("old", "2019"), entry("new", "2999"), entry("none", "null"));
        std::fs::write(dir.join("releases.json"), json).unwrap();
        let store = ReleaseStore::open(&dir);
        let list = store.stored("UC");
        assert_eq!(list.iter().map(|r| (r.inspected, r.first_seen_at, r.released_at)).collect::<Vec<_>>(), [(true, 5, Some(7)), (false, 5, Some(7)), (false, 5, Some(7))]);
        // Da ricontrollare subito, ma non come artista appena seguito.
        assert_eq!(store.checked_at("UC"), -1);
        std::fs::remove_dir_all(dir).unwrap();
    }

    fn found(id: &str, title: &str, credited: &str, ids: &[&str]) -> CreditedSong {
        CreditedSong {
            // Come arriva dalla ricerca: i feat del titolo già aggiunti al campo artisti.
            track: Track { id: id.into(), title: title.into(), artists: crate::ytmusic::with_title_feats(title, credited), ..Default::default() },
            artist_ids: ids.iter().map(|s| s.to_string()).collect(),
            album_id: Some(format!("MPRE{id}")),
            album_title: None,
            credited_artists: credited.into(),
        }
    }

    #[test]
    fn title_features_are_found_by_exact_name_only() {
        let all = vec![
            found("k", "KOPI LUWAK (con Kid Yugi e Marracash)", "TY1", &["UCty1"]),
            found("own", "Brivido (con Marracash)", "Marracash", &["UCmarra"]),
            found("cred", "Altro (con Marracash)", "TY1", &["UCty1"]),
            found("other", "Brano (con Marracasha)", "TY1", &["UCty1"]),
            found("plain", "Marracash", "Qualcuno", &["UCq"]),
            // Accreditato con il canale ma scritto diversamente nel campo artisti.
            found("chan", "Ancora (feat. Marracash)", "TY1 & MARRA", &["UCty1", "UCmarra"]),
            found("k", "KOPI LUWAK (con Kid Yugi e Marracash)", "TY1", &["UCty1"]),
        ];
        let credited: HashSet<String> = ["cred".to_string()].into();
        // "k" ha già "Marracash" nel campo mostrato (feat aggiunti): conta quello di YouTube Music.
        assert!(all[0].track.artists.contains("Marracash"));
        let got: Vec<&str> = pick_title_features("Marracash", "UCmarra", &all, &credited).into_iter().map(|c| c.track.id.as_str()).collect();
        assert_eq!(got, ["k"]);
        assert!(pick_title_features("", "UCmarra", &all, &HashSet::new()).is_empty());
        assert!(pick_title_features("Nessuno", "UCx", &all, &HashSet::new()).is_empty());
    }
}
