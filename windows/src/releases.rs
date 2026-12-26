//! Nuove uscite degli artisti seguiti (porting di Releases.kt e ReleasesRepository.kt).
//! YouTube Music dà solo l'anno: per sapere che un'uscita è nuova si guarda anche quando Hybris
//! l'ha vista la prima volta. Le uscite del primo controllo dopo "Segui" sono `baseline`.

use std::collections::{HashMap, HashSet};
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

use crate::queue::Track;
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
}

impl Release {
    fn key(&self) -> String {
        format!("{:?}:{}", self.kind, self.id)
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

pub fn home_candidates(all: &[Release], now: i64, year: i32) -> Vec<Release> {
    dedupe(all.iter().filter(|r| is_newly_seen(r, now, year) || (r.baseline && r.year == Some(year))).cloned().collect())
}

pub fn artist_candidates(all: &[Release], now: i64, year: i32) -> Vec<Release> {
    dedupe(all.iter().filter(|r| is_newly_seen(r, now, year) || r.year.is_some_and(|y| y >= year - 1)).cloned().collect())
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
    let mut rest: Vec<Release> = all.iter().filter(|r| r.kind != Kind::Feature && r.year.is_some()).cloned().collect();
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
    artists: HashMap<String, ArtistState>,
}

pub struct ReleaseStore {
    path: PathBuf,
    data: Data,
}

impl ReleaseStore {
    pub fn open(dir: &Path) -> ReleaseStore {
        let path = dir.join("releases.json");
        let data = std::fs::read_to_string(&path).ok().and_then(|s| serde_json::from_str(&s).ok()).unwrap_or_default();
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
        self.data.artists.get(artist_id).map(|a| a.releases.clone()).unwrap_or_default()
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

    pub fn put(&mut self, artist_id: &str, releases: Vec<Release>, checked_at: i64) {
        self.data.artists.insert(artist_id.into(), ArtistState { checked_at, releases });
        self.save();
    }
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
    let mut album_ids: Vec<String> = need_year;
    for a in need_tracks {
        if !album_ids.contains(&a) {
            album_ids.push(a);
        }
    }
    let albums: HashMap<String, AlbumPage> = fetch_parallel(&album_ids, 3, |aid| yt.album(aid).ok());
    let mut fetched: Vec<Release> = own
        .into_iter()
        .map(|mut r| {
            if let Some(a) = albums.get(&r.id) {
                r.track_titles = a.tracks.iter().map(|t| normalize_title(&t.title)).collect();
            }
            r
        })
        .collect();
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
    let dates: HashMap<String, i64> = fetch_parallel(&missing, 3, |(rid, kind)| {
        let vid = if *kind == Kind::Feature { Some(rid.clone()) } else { albums.get(rid).cloned().or_else(|| yt.album(rid).ok()).and_then(|a| a.tracks.first().map(|t| t.id.clone())) };
        vid.and_then(|v| yt.publish_date(&v).ok().flatten())
    })
    .into_iter()
    .map(|((rid, _), d)| (rid, d))
    .collect();
    for r in merged.iter_mut() {
        if r.released_at.is_none() {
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
