//! "Mix per te" delle 18 categorie di Sfoglia tutto. Ogni Mix resta nel suo genere: dentro ci
//! sono i brani che ascolti di quel genere (al massimo 20) e, per riempire, brani suggeriti dello
//! stesso genere: la radio dei tuoi brani, tenendo solo gli artisti del genere, e i brani delle
//! quattro playlist della categoria. Chi ascolta poco un genere ha un Mix quasi tutto di suggeriti.
//!
//! Il genere di un artista si legge dalle playlist delle categorie, una volta a settimana
//! (mix_profiles.json). Un tuo brano entra nel Mix se è in quelle playlist, oppure se il suo
//! artista ci compare almeno due volte e non è molto più presente in un altro genere: chi fa rap
//! e pop conta per il genere dove compare di più. Per le epoche e le atmosfere (anni '80, Relax,
//! Festa…) l'artista non basta, perché un suo brano di oggi non è degli anni '80: contano solo i
//! brani delle playlist, e la radio non si usa.

use std::collections::{HashMap, HashSet};
use std::path::PathBuf;
use std::rc::Rc;
use std::time::{Duration, Instant};

use serde::{Deserialize, Serialize};

use super::browse::{CATEGORIES, Category, category, duo_url, rgb_of};
use super::model::{B, C};
use super::pages::{Act, Built};
use super::BlockKind as K;
use super::{App, spawn};
use crate::backup::BPlay;
use crate::queue::Track;
use crate::songswap::normalize;
use crate::stats::primary_artist;
use crate::timeutil::now_ms;
use crate::ytmusic::PlaylistPage;
use crate::i18n::tr;

/// I profili delle categorie si rileggono dopo una settimana.
const PROFILE_TTL_MS: i64 = 7 * 24 * 3600 * 1000;
/// Un Mix già preparato si riusa per un'ora.
const MIX_TTL: Duration = Duration::from_secs(3600);
/// Brani di un Mix.
const MIX_LEN: usize = 50;
/// Al massimo tanti brani tuoi: il resto sono suggeriti, così il Mix fa anche scoprire.
const MINE_MAX: usize = 20;
/// Al massimo tanti brani dello stesso artista in un Mix.
const PER_ARTIST: usize = 4;
/// Semi della radio: i brani più ascoltati di artisti diversi.
const SEEDS: usize = 3;
/// Brani letti da ogni playlist della categoria.
const POOL_PER_LIST: usize = 100;
/// Brani tuoi del genere perché il suo Mix compaia nella Home.
const HOME_MIN_MINE: usize = 3;

/// Epoche e atmosfere: contano i brani delle playlist, non gli artisti.
const BY_TRACK: [&str; 7] = ["80s", "90s", "2000s", "relax", "focus", "workout", "party"];

pub fn by_track(key: &str) -> bool {
    BY_TRACK.contains(&key)
}

/// Artista principale senza maiuscole, accenti e segni.
pub fn artist_key(artists: &str) -> String {
    normalize(&primary_artist(artists))
}

/// Lo stesso brano dà la stessa chiave anche col titolo del video: "Ultimo - Bella Davvero
/// (Official Video)", "Bella davvero (feat. X)" e "Bella Davvero" di Ultimo sono uguali.
pub fn track_key(title: &str, artists: &str) -> String {
    let artist = artist_key(artists);
    let lower = title.to_lowercase();
    let mut t: &str = &lower;
    if let Some(i) = t.find(['(', '[']).filter(|i| *i > 0) {
        t = &t[..i];
    }
    for sep in [" feat. ", " feat ", " ft. ", " ft "] {
        if let Some(i) = t.find(sep).filter(|i| *i > 0) {
            t = &t[..i];
        }
    }
    if let Some((before, after)) = t.split_once(" - ") {
        if !artist.is_empty() && !after.trim().is_empty() && normalize(before).contains(&artist) {
            t = after;
        }
    }
    format!("{}|{artist}", normalize(t))
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct SeedTrack {
    pub id: String,
    pub title: String,
    pub artist: String,
    pub thumb: String,
}

impl SeedTrack {
    fn track(&self) -> Track {
        Track { id: self.id.clone(), title: self.title.clone(), artists: self.artist.clone(), thumbnail: self.thumb.clone(), ..Default::default() }
    }

    fn of(t: &Track) -> SeedTrack {
        SeedTrack { id: t.id.clone(), title: t.title.clone(), artist: t.artists.clone(), thumb: t.thumbnail.clone() }
    }
}

/// Cosa c'è nelle playlist di una categoria.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(default)]
pub struct Profile {
    /// Quante volte compare ogni artista (artist_key).
    pub counts: HashMap<String, u32>,
    /// I brani (track_key), ognuno una volta.
    pub keys: Vec<String>,
    /// Brani diversi letti.
    pub size: u32,
    /// Primi brani della prima playlist: semi della radio per chi non ascolta il genere.
    pub seeds: Vec<SeedTrack>,
    pub at: i64,
}

impl Profile {
    fn count(&self, artist: &str) -> u32 {
        self.counts.get(artist).copied().unwrap_or(0)
    }

    fn share(&self, artist: &str) -> f64 {
        if self.size == 0 { 0.0 } else { self.count(artist) as f64 / self.size as f64 }
    }
}

/// Profilo da playlist già lette (lo stesso brano in due playlist conta una volta).
pub fn profile_of(pages: &[&PlaylistPage], now: i64) -> Profile {
    let mut p = Profile { at: now, ..Default::default() };
    let mut seen = HashSet::new();
    for page in pages {
        for t in &page.tracks {
            let k = track_key(&t.title, &t.artists);
            if !seen.insert(k.clone()) {
                continue;
            }
            p.size += 1;
            *p.counts.entry(artist_key(&t.artists)).or_insert(0) += 1;
            p.keys.push(k);
        }
    }
    p.seeds = pages.first().map(|page| page.tracks.iter().take(SEEDS).map(SeedTrack::of).collect()).unwrap_or_default();
    p
}

/// Per ogni artista, quanto è presente nel genere dove compare di più (epoche e atmosfere
/// escluse: ci sono artisti di ogni genere).
pub struct Genres {
    best: HashMap<String, f64>,
}

impl Genres {
    pub fn of<'a>(profiles: impl IntoIterator<Item = (&'a str, &'a Profile)>) -> Genres {
        let mut best: HashMap<String, f64> = HashMap::new();
        for (key, p) in profiles {
            if by_track(key) || p.size == 0 {
                continue;
            }
            for a in p.counts.keys() {
                let s = p.share(a);
                let e = best.entry(a.clone()).or_insert(0.0);
                if s > *e {
                    *e = s;
                }
            }
        }
        Genres { best }
    }

    /// L'artista è di casa nella categoria: ci compare almeno `min` volte e almeno la metà di
    /// quanto compare nel genere dove è più presente.
    pub fn home(&self, p: &Profile, artist: &str, min: u32) -> bool {
        let n = p.count(artist);
        if n == 0 || n < min {
            return false;
        }
        let s = p.share(artist);
        s >= 0.5 * self.best.get(artist).copied().unwrap_or(s)
    }
}

/// I tuoi brani di una categoria, con i semi e gli artisti da citare.
#[derive(Clone, Debug, PartialEq)]
pub struct Pick {
    pub seeds: Vec<SeedTrack>,
    /// Artisti ascoltati da cui parte il Mix (vuoto: semi dalle playlist della categoria).
    pub artists: Vec<String>,
    /// Minuti ascoltati di brani del genere (ordine della Home).
    pub score: i64,
    /// I tuoi brani del genere, dal più ascoltato.
    pub mine: Vec<SeedTrack>,
}

struct Heard {
    ms: i64,
    seed: SeedTrack,
    key: String,
}

struct ArtistTaste {
    name: String,
    tracks: Vec<Heard>,
}

/// Ascolti per artista principale (artist_key), brano per brano.
pub struct Taste {
    by_artist: HashMap<String, ArtistTaste>,
}

impl Taste {
    pub fn of(plays: &[BPlay]) -> Taste {
        let mut by_artist: HashMap<String, ArtistTaste> = HashMap::new();
        for p in plays.iter().filter(|p| !p.skipped && p.listened_ms > 0 && !p.track_id.is_empty()) {
            let name = if p.primary_artist.is_empty() { primary_artist(&p.artist) } else { p.primary_artist.clone() };
            let ak = normalize(&name);
            if ak.is_empty() {
                continue;
            }
            let a = by_artist.entry(ak).or_insert_with(|| ArtistTaste { name: name.clone(), tracks: Vec::new() });
            match a.tracks.iter_mut().find(|h| h.seed.id == p.track_id) {
                Some(h) => h.ms += p.listened_ms,
                None => a.tracks.push(Heard {
                    ms: p.listened_ms,
                    seed: SeedTrack { id: p.track_id.clone(), title: p.title.clone(), artist: p.artist.clone(), thumb: p.thumb_url.clone() },
                    key: track_key(&p.title, &p.artist),
                }),
            }
        }
        Taste { by_artist }
    }

    /// I tuoi brani del genere `key`: quelli delle sue playlist e, per i generi veri, tutti quelli
    /// degli artisti di casa. I semi sono il brano più ascoltato dei tre artisti principali.
    pub fn pick(&self, key: &str, p: &Profile, g: &Genres) -> Pick {
        let pool: HashSet<&str> = p.keys.iter().map(String::as_str).collect();
        let tracks_only = by_track(key);
        let mut artists: Vec<(i64, &str, Vec<&Heard>)> = Vec::new();
        for (ak, a) in &self.by_artist {
            // Generi veri: l'artista dev'essere di casa; se ci compare una volta sola, vale solo
            // quel suo brano. Epoche e atmosfere: solo i brani delle playlist.
            let home = !tracks_only && g.home(p, ak, 1);
            let whole = home && p.count(ak) >= 2;
            let hits: Vec<&Heard> =
                a.tracks.iter().filter(|h| whole || ((home || tracks_only) && pool.contains(h.key.as_str()))).collect();
            if !hits.is_empty() {
                artists.push((hits.iter().map(|h| h.ms).sum(), &a.name, hits));
            }
        }
        artists.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| a.1.cmp(b.1)));
        let score = artists.iter().map(|a| a.0).sum::<i64>() / 60_000;
        let seeds: Vec<SeedTrack> = artists
            .iter()
            .take(SEEDS)
            .filter_map(|a| a.2.iter().max_by(|x, y| x.ms.cmp(&y.ms).then_with(|| y.seed.id.cmp(&x.seed.id))).map(|h| h.seed.clone()))
            .collect();
        if seeds.is_empty() {
            return Pick { seeds: p.seeds.clone(), artists: Vec::new(), score: 0, mine: Vec::new() };
        }
        let mut mine: Vec<&Heard> = artists.iter().flat_map(|a| a.2.iter().copied()).collect();
        mine.sort_by(|a, b| b.ms.cmp(&a.ms).then_with(|| a.seed.id.cmp(&b.seed.id)));
        Pick {
            seeds,
            artists: artists.iter().take(SEEDS).map(|a| a.1.to_string()).collect(),
            score,
            mine: mine.into_iter().take(MINE_MAX * 2).map(|h| h.seed.clone()).collect(),
        }
    }
}

pub fn subtitle(pick: &Pick, c: &Category) -> String {
    match pick.artists.as_slice() {
        [] => tf!("Dalle playlist {}", tr(c.title)),
        [a] => tf!("Con {a} e altri"; a = a),
        [a, b, ..] => tf!("Con {a}, {b} e altri"; a = a, b = b),
    }
}

/// Un Mix pronto: i brani e quali sono tuoi (gli altri sono suggeriti).
#[derive(Clone, Debug, Default)]
pub struct Mix {
    pub tracks: Vec<Track>,
    pub mine: Vec<bool>,
}

/// Brani già messi nel Mix: niente doppioni (anche video e brano dello stesso pezzo) e al
/// massimo PER_ARTIST brani per artista.
#[derive(Default)]
struct Acc {
    out: Vec<(Track, bool)>,
    ids: HashSet<String>,
    keys: HashSet<String>,
    per: HashMap<String, usize>,
}

impl Acc {
    fn add(&mut self, t: &Track, mine: bool) -> bool {
        if self.out.len() >= MIX_LEN || t.id.is_empty() || self.ids.contains(&t.id) {
            return false;
        }
        let k = track_key(&t.title, &t.artists);
        let a = artist_key(&t.artists);
        if self.keys.contains(&k) || self.per.get(&a).copied().unwrap_or(0) >= PER_ARTIST {
            return false;
        }
        self.ids.insert(t.id.clone());
        self.keys.insert(k);
        *self.per.entry(a).or_insert(0) += 1;
        self.out.push((t.clone(), mine));
        true
    }
}

fn hash(s: &str) -> u64 {
    s.bytes().fold(0xcbf2_9ce4_8422_2325u64, |h, b| (h ^ b as u64).wrapping_mul(0x100_0000_01b3))
}

/// Il Mix: uno dei tuoi brani e due suggeriti, poi solo suggeriti quando i tuoi finiscono. I
/// suggeriti alternano la radio (solo brani del genere) e le playlist della categoria, prima i
/// brani degli artisti che ascolti. `salt` cambia l'ordine delle playlist (un giorno, un altro).
pub fn build_mix(key: &str, p: &Profile, g: &Genres, pick: &Pick, pool: &[Track], radio: &[Track], salt: u64) -> Mix {
    let pool_keys: HashSet<&str> = p.keys.iter().map(String::as_str).collect();
    let tracks_only = by_track(key);
    // Generi veri: solo artisti di casa, anche tra i brani delle playlist (un brano pop finito in
    // una playlist rock resta fuori). Epoche e atmosfere: solo brani delle loro playlist.
    let fits = |t: &Track| {
        if tracks_only { pool_keys.contains(track_key(&t.title, &t.artists).as_str()) } else { g.home(p, &artist_key(&t.artists), 1) }
    };
    let radio: Vec<&Track> = radio.iter().filter(|t| fits(t)).collect();
    let liked: HashSet<String> = pick.mine.iter().map(|s| artist_key(&s.artist)).collect();
    let mut rng = fastrand::Rng::with_seed(salt ^ hash(key));
    let (mut fav, mut rest): (Vec<&Track>, Vec<&Track>) =
        pool.iter().filter(|t| tracks_only || fits(t)).partition(|t| liked.contains(&artist_key(&t.artists)));
    rng.shuffle(&mut fav);
    rng.shuffle(&mut rest);
    let mut pooled = fav.into_iter().chain(rest);
    let mut radio_it = radio.into_iter();
    let mut sugg: Vec<&Track> = Vec::new();
    loop {
        let (r, l) = (radio_it.next(), pooled.next());
        if r.is_none() && l.is_none() {
            break;
        }
        sugg.extend(r.into_iter().chain(l));
    }
    let mine: Vec<Track> = pick.mine.iter().take(MINE_MAX).map(SeedTrack::track).collect();
    let mut acc = Acc::default();
    let (mut mi, mut si) = (mine.iter(), sugg.into_iter());
    while acc.out.len() < MIX_LEN {
        let mut added = mi.by_ref().any(|t| acc.add(t, true));
        for _ in 0..2 {
            added |= si.by_ref().any(|t| acc.add(t, false));
        }
        if !added {
            break;
        }
    }
    let spread = crate::smart::spread_artists(acc.out, |(t, _)| primary_artist(&t.artists));
    let (tracks, mine) = spread.into_iter().unzip();
    Mix { tracks, mine }
}

#[derive(Default)]
pub struct Mixes {
    profiles: HashMap<String, Profile>,
    ready: HashMap<String, (Rc<Vec<Track>>, Instant)>,
    /// Lettura dei profili vecchi già partita in questa sessione.
    checked: bool,
    /// Mix in preparazione (non si avvia due volte).
    building: HashSet<String>,
}

fn path() -> PathBuf {
    crate::diag::data_dir().join("mix_profiles.json")
}

impl Mixes {
    pub fn load() -> Mixes {
        let profiles = std::fs::read_to_string(path()).ok().and_then(|t| serde_json::from_str(&t).ok()).unwrap_or_default();
        Mixes { profiles, ..Default::default() }
    }

    fn save(&self) {
        if crate::diag::shots() { return; }
        let p = path();
        let tmp = p.with_extension("json.tmp");
        let ok = std::fs::write(&tmp, serde_json::to_string(&self.profiles).expect("json")).and_then(|_| std::fs::rename(&tmp, &p));
        if let Err(e) = ok {
            crate::diag::log(format!("UI: profili dei Mix non salvati: {e}"));
        }
    }

    pub fn profile(&self, key: &str) -> Option<&Profile> {
        self.profiles.get(key)
    }

    fn genres(&self) -> Genres {
        Genres::of(self.profiles.iter().map(|(k, p)| (k.as_str(), p)))
    }

    /// Mancante, vecchio, o del formato di prima (solo la lista degli artisti).
    fn stale(&self, key: &str, now: i64) -> bool {
        self.profiles.get(key).is_none_or(|p| !(0..PROFILE_TTL_MS).contains(&(now - p.at)) || p.counts.is_empty())
    }
}

/// Card di un Mix: copertina del primo seme in bicromia con il colore della categoria.
fn card(c: &Category, pick: &Pick) -> C {
    let cover = pick.seeds.first().map(|s| if s.thumb.is_empty() { format!("https://i.ytimg.com/vi/{}/hqdefault.jpg", s.id) } else { s.thumb.clone() });
    C {
        title: tf!("Mix {}", tr(c.title)),
        subtitle: subtitle(pick, c),
        cover: cover.map(|u| duo_url(c.color, &u)).unwrap_or_default(),
        color: Some(rgb_of(c.color)),
        ..Default::default()
    }
}

impl App {
    /// "Mix per te" della Home: i generi di cui ascolti almeno tre brani (al massimo 8, dal più
    /// ascoltato).
    pub(crate) fn home_mixes(&self, out: &mut Built) {
        if self.mixes.profiles.is_empty() || self.lib.plays().is_empty() {
            return;
        }
        let taste = Taste::of(self.lib.plays());
        let genres = self.mixes.genres();
        let mut picks: Vec<(&Category, Pick)> = CATEGORIES
            .iter()
            .filter_map(|c| self.mixes.profile(c.key).map(|p| (c, taste.pick(c.key, p, &genres))))
            .filter(|(_, p)| p.mine.len() >= HOME_MIN_MINE)
            .collect();
        if picks.is_empty() {
            return;
        }
        picks.sort_by(|a, b| b.1.score.cmp(&a.1.score));
        picks.truncate(8);
        out.section(tr("Mix per te"));
        out.push(
            B { kind: K::Cards, value: super::pages::CARD, cards: picks.iter().map(|(c, p)| card(c, p)).collect(), ..Default::default() },
            Act::Cards(Rc::new(picks.iter().map(|(c, _)| Act::Mix(c.key)).collect())),
        );
    }

    /// Quanti Mix mostra la Home e quanti profili di categoria ci sono (giro di prova).
    pub(crate) fn mix_counts(&self) -> (usize, usize) {
        let mut b = Built::new();
        self.home_mixes(&mut b);
        (b.blocks.iter().filter(|b| b.kind == K::Cards).map(|b| b.cards.len()).sum(), self.mixes.profiles.len())
    }

    /// Il Mix in cima alla pagina della categoria (anche senza ascolti: tutto suggerito).
    pub(crate) fn category_mix(&self, c: &'static Category, out: &mut Built) {
        let profile = self.mixes.profile(c.key).cloned().unwrap_or_else(|| {
            let pages: Vec<&PlaylistPage> = c.playlists.iter().filter_map(|(id, _)| self.yt_lists.get(*id)).collect();
            profile_of(&pages, 0)
        });
        let pick = Taste::of(self.lib.plays()).pick(c.key, &profile, &self.mixes.genres());
        if pick.seeds.is_empty() {
            return;
        }
        out.section(tr("Mix per te"));
        out.push(B { kind: K::Cards, value: 156.0, cards: vec![card(c, &pick)], ..Default::default() }, Act::Cards(Rc::new(vec![Act::Mix(c.key)])));
    }

    /// Tutte e quattro le playlist della categoria lette: il profilo si aggiorna da quelle.
    pub(crate) fn mix_category_loaded(&mut self, key: &str) {
        let Some(c) = category(key) else { return };
        let pages: Vec<&PlaylistPage> = c.playlists.iter().filter_map(|(id, _)| self.yt_lists.get(*id)).collect();
        if pages.len() < c.playlists.len() {
            return;
        }
        let p = profile_of(&pages, now_ms());
        if p.size > 0 && self.mixes.profiles.get(key).map(|o| (&o.counts, &o.keys)) != Some((&p.counts, &p.keys)) {
            self.mixes.profiles.insert(key.to_string(), p);
            self.mixes.save();
        }
    }

    /// Una volta per sessione: i profili delle categorie mancanti o vecchi, dalle loro quattro
    /// playlist (sei categorie alla volta; i brani non restano in memoria).
    pub(crate) fn refresh_mix_profiles(&mut self, enabled: std::sync::Arc<std::sync::atomic::AtomicBool>) {
        if self.mixes.checked {
            return;
        }
        self.mixes.checked = true;
        let now = now_ms();
        let todo: Vec<&'static Category> = CATEGORIES.iter().filter(|c| self.mixes.stale(c.key, now)).collect();
        if todo.is_empty() {
            return;
        }
        spawn(
            &self.net,
            move |n| {
                // Dopo l'avvio: prima Home, Tendenze e copertine.
                std::thread::sleep(Duration::from_secs(15));
                let mut found = Vec::new();
                for group in todo.chunks(6) {
                    if !enabled.load(std::sync::atomic::Ordering::Relaxed) {
                        return (found, false);
                    }
                    std::thread::scope(|s| {
                        let hs: Vec<_> = group.iter().map(|c| (c.key, s.spawn(move || load_pages(n, c, vec![None; 4])))).collect();
                        for (key, h) in hs {
                            let pages = h.join().unwrap_or_default();
                            let refs: Vec<&PlaylistPage> = pages.iter().collect();
                            let p = profile_of(&refs, now_ms());
                            if p.size > 0 {
                                found.push((key, p));
                            }
                        }
                    });
                }
                (found, true)
            },
            |app, (found, complete)| {
                app.mixes.checked = complete;
                crate::diag::log(format!("UI: profili dei Mix letti: {}", found.len()));
                for (key, p) in found {
                    app.mixes.profiles.insert(key.to_string(), p);
                }
                app.mixes.save();
                if !complete && app.home_shows(super::home::MIXES) {
                    app.home_loads();
                }
                app.page_loaded(app.stack.is_empty() && app.tab == 0);
            },
        );
    }

    /// Prepara il Mix di una categoria in un thread: le sue quattro playlist (quelle già aperte
    /// non si rileggono), il profilo aggiornato, la radio dei tuoi brani del genere e il Mix.
    fn prepare_mix(&mut self, key: &'static str, done: impl FnOnce(&mut App, Mix) + Send + 'static) {
        let Some(c) = category(key) else { return };
        let have: Vec<Option<PlaylistPage>> = c.playlists.iter().map(|(id, _)| self.yt_lists.get(*id).filter(|p| !p.tracks.is_empty()).cloned()).collect();
        let taste = Taste::of(self.lib.plays());
        let genres = self.mixes.genres();
        let old = self.mixes.profile(key).cloned();
        spawn(
            &self.net,
            move |n| {
                let pages = load_pages(n, c, have);
                let refs: Vec<&PlaylistPage> = pages.iter().collect();
                let fresh = (pages.len() == c.playlists.len()).then(|| profile_of(&refs, now_ms()));
                let profile = fresh.clone().or(old).unwrap_or_else(|| profile_of(&refs, 0));
                let pick = taste.pick(key, &profile, &genres);
                // Epoche e atmosfere: la radio porterebbe brani di altri anni o di un altro umore.
                let radio = if by_track(key) || pick.seeds.is_empty() {
                    Vec::new()
                } else {
                    let ids: Vec<String> = pick.seeds.iter().map(|s| s.id.clone()).collect();
                    super::nowplaying::recommendations(n, &ids, &HashSet::new(), 150)
                };
                let pool: Vec<Track> = pages.into_iter().flat_map(|p| p.tracks).collect();
                let day = (now_ms() / 86_400_000) as u64;
                (build_mix(key, &profile, &genres, &pick, &pool, &radio, day), fresh)
            },
            move |app, (mix, fresh): (Mix, Option<Profile>)| {
                if let Some(p) = fresh.filter(|p| p.size > 0) {
                    app.mixes.profiles.insert(key.to_string(), p);
                    app.mixes.save();
                }
                done(app, mix);
            },
        );
    }

    /// Suona il Mix: pronto da meno di un'ora, subito; se no si prepara.
    pub(crate) fn play_mix(&mut self, key: &'static str) {
        let Some(c) = category(key) else { return };
        let source = tf!("Mix {}", tr(c.title));
        if let Some((list, at)) = self.mixes.ready.get(key) {
            if at.elapsed() < MIX_TTL && !list.is_empty() {
                let list = list.clone();
                self.play_tracks(&list, 0, &source, false, false);
                return;
            }
        }
        if !self.mixes.building.insert(key.to_string()) {
            return;
        }
        self.toast(tf!("Preparo il {source}…"; source = source));
        self.prepare_mix(key, move |app, mix| {
            app.mixes.building.remove(key);
            if mix.tracks.len() <= 1 {
                crate::diag::log(format!("UI: {source} non pronto ({} brani)", mix.tracks.len()));
                app.toast(tr("Mix non disponibile ora, riprova tra poco"));
                return;
            }
            let mine = mix.mine.iter().filter(|m| **m).count();
            crate::diag::log(format!("UI: {source} pronto, {} brani ({mine} tuoi)", mix.tracks.len()));
            let list = Rc::new(mix.tracks);
            app.mixes.ready.insert(key.to_string(), (list.clone(), Instant::now()));
            app.play_tracks(&list, 0, &source, false, false);
        });
    }

    /// Giro di prova: prepara i Mix di tutte le categorie, uno alla volta, e li scrive nel log
    /// ("*" = brano tuo).
    pub(crate) fn mix_report(&mut self, i: usize) {
        let Some(c) = CATEGORIES.get(i) else {
            crate::diag::log("TOUR mix controllati: tutti");
            return;
        };
        self.prepare_mix(c.key, move |app, mix| {
            let mine = mix.mine.iter().filter(|m| **m).count();
            let list: Vec<String> = mix.tracks.iter().zip(&mix.mine).map(|(t, m)| format!("{}{} - {}", if *m { "*" } else { "" }, t.artists, t.title)).collect();
            crate::diag::log(format!("TOUR mixlista {}: {} brani, {mine} tuoi: {}", c.key, mix.tracks.len(), list.join(" ; ")));
            if mix.tracks.len() < 30 {
                crate::diag::log(format!("TOUR PROBLEMA Mix {}: solo {} brani", c.title, mix.tracks.len()));
            }
            app.mix_report(i + 1);
        });
    }
}

/// Le quattro playlist di una categoria: quelle già lette si usano, le altre si leggono insieme.
fn load_pages(n: &super::Net, c: &Category, have: Vec<Option<PlaylistPage>>) -> Vec<PlaylistPage> {
    let yt = n.yt();
    std::thread::scope(|s| {
        let hs: Vec<_> = have
            .into_iter()
            .zip(c.playlists.iter())
            .map(|(got, (id, _))| {
                let yt = &yt;
                s.spawn(move || got.or_else(|| yt.playlist(id, None, POOL_PER_LIST, |_, _| {}).ok()))
            })
            .collect();
        hs.into_iter().filter_map(|h| h.join().ok().flatten()).filter(|p| !p.tracks.is_empty()).collect()
    })
}

#[cfg(test)]
mod tests {
    use super::*;

    fn play(id: &str, title: &str, artist: &str, ms: i64) -> BPlay {
        BPlay {
            track_id: id.into(),
            title: title.into(),
            artist: artist.into(),
            primary_artist: primary_artist(artist),
            thumb_url: String::new(),
            started_at: 0,
            listened_ms: ms,
            duration_ms: ms,
            completed: true,
            skipped: false,
            source: String::new(),
            recommended: false,
            podcast: false,
        }
    }

    fn tr(id: &str, title: &str, artist: &str) -> Track {
        Track { id: id.into(), title: title.into(), artists: artist.into(), ..Default::default() }
    }

    /// Playlist con `n` brani per artista ("Artista 1", "Artista 2", …).
    fn page(prefix: &str, artists: &[(&str, usize)]) -> PlaylistPage {
        let mut tracks = Vec::new();
        for (a, n) in artists {
            for i in 0..*n {
                tracks.push(tr(&format!("{prefix}-{a}-{i}"), &format!("{a} {i}"), a));
            }
        }
        PlaylistPage { tracks, ..Default::default() }
    }

    #[test]
    fn same_song_same_key_whatever_the_title() {
        let k = track_key("Bella Davvero", "Ultimo");
        assert_eq!(track_key("Ultimo - Bella Davvero (Official Video)", "Ultimo"), k);
        assert_eq!(track_key("BELLA DAVVERO [4K]", "Ultimo, Elodie"), k);
        assert_eq!(track_key("Bella davvero feat. Tizio", "Ultimo"), k);
        assert_ne!(track_key("Bella Davvero", "Elodie"), k, "altro artista, altro brano");
        assert_eq!(track_key("Måneskin - Zitti e buoni", "Måneskin"), track_key("ZITTI E BUONI", "Maneskin"));
    }

    #[test]
    fn profile_counts_each_song_once() {
        let a = page("a", &[("Mahmood", 2), ("Elodie", 1)]);
        let mut b = page("b", &[("Annalisa", 1)]);
        b.tracks.push(tr("v", "Mahmood - Mahmood 0 (Official Video)", "Mahmood"));
        let p = profile_of(&[&a, &b], 5);
        assert_eq!((p.size, p.count("mahmood"), p.count("annalisa"), p.at), (4, 2, 1, 5), "il video dello stesso brano non conta due volte");
        assert_eq!(p.seeds.iter().map(|s| s.id.as_str()).collect::<Vec<_>>(), vec!["a-Mahmood-0", "a-Mahmood-1", "a-Elodie-0"]);
        assert_eq!(profile_of(&[], 5).size, 0);
    }

    /// Rock: tre artisti rock e uno pop che compare una volta; Pop: l'artista pop molte volte.
    fn world() -> (HashMap<String, Profile>, PlaylistPage) {
        let rock = page("r", &[("Foo Fighters", 10), ("Muse", 10), ("Vasco Rossi", 6), ("Dua Lipa", 1), ("Queen", 3)]);
        let pop = page("p", &[("Dua Lipa", 12), ("Elodie", 10), ("Muse", 1)]);
        let eighties = page("e", &[("Vasco Rossi", 1), ("Madonna", 5)]);
        let mut m = HashMap::new();
        m.insert("rock".to_string(), profile_of(&[&rock], 1));
        m.insert("pop".to_string(), profile_of(&[&pop], 1));
        m.insert("80s".to_string(), profile_of(&[&eighties], 1));
        (m, rock)
    }

    fn genres(m: &HashMap<String, Profile>) -> Genres {
        Genres::of(m.iter().map(|(k, p)| (k.as_str(), p)))
    }

    #[test]
    fn an_artist_belongs_where_it_is_most_present() {
        let (m, _) = world();
        let g = genres(&m);
        assert!(g.home(&m["rock"], "muse", 2) && !g.home(&m["pop"], "muse", 1), "Muse è rock, non pop");
        assert!(g.home(&m["pop"], "dua lipa", 2) && !g.home(&m["rock"], "dua lipa", 1), "Dua Lipa è pop anche se compare nel rock");
        assert!(!g.home(&m["rock"], "metallica", 1), "chi non compare non è di casa");
    }

    #[test]
    fn my_songs_of_a_genre_never_include_other_genres() {
        let (m, _) = world();
        let g = genres(&m);
        let plays = vec![
            play("dl1", "Levitating", "Dua Lipa", 900_000),
            play("mu1", "Uprising", "Muse", 300_000),
            play("ff1", "Everlong", "Foo Fighters", 200_000),
            play("ff2", "The Pretender", "Foo Fighters", 100_000),
            play("va1", "Albachiara", "Vasco Rossi", 50_000),
            play("va2", "Vasco Rossi 0", "Vasco Rossi", 40_000),
            BPlay { skipped: true, ..play("q", "Queen 0", "Queen", 999_999) },
        ];
        let t = Taste::of(&plays);
        let rock = t.pick("rock", &m["rock"], &g);
        let ids: Vec<&str> = rock.mine.iter().map(|s| s.id.as_str()).collect();
        assert_eq!(ids, vec!["mu1", "ff1", "ff2", "va1", "va2"], "niente Dua Lipa nel Rock, niente salti");
        assert_eq!(rock.artists, vec!["Foo Fighters", "Muse", "Vasco Rossi"]);
        assert_eq!(rock.score, 11);
        let pop = t.pick("pop", &m["pop"], &g);
        assert_eq!(pop.mine.iter().map(|s| s.id.as_str()).collect::<Vec<_>>(), vec!["dl1"]);
        // Anni '80: Vasco conta solo col brano che è nella playlist, non con Albachiara.
        let e = t.pick("80s", &m["80s"], &g);
        assert_eq!(e.mine.iter().map(|s| s.id.as_str()).collect::<Vec<_>>(), vec!["va2"]);
        // Nessun brano del genere: semi dalla playlist, punteggio zero, nessun brano tuo.
        let none = Taste::of(&plays[..1]).pick("rock", &m["rock"], &g);
        assert_eq!((none.seeds.len(), none.score, none.mine.len()), (3, 0, 0));
        assert_eq!(subtitle(&none, category("rock").unwrap()), "Dalle playlist Rock");
    }

    #[test]
    fn mix_fills_with_suggestions_of_the_same_genre() {
        let (m, rock_page) = world();
        let g = genres(&m);
        let plays = vec![play("mu1", "Uprising", "Muse", 300_000), play("dl1", "Levitating", "Dua Lipa", 900_000)];
        let pick = Taste::of(&plays).pick("rock", &m["rock"], &g);
        let radio = vec![tr("x1", "Hotline", "Drake"), tr("x2", "Don't Start Now", "Dua Lipa"), tr("x3", "Hysteria", "Muse"), tr("x4", "Best of You", "Foo Fighters")];
        let mix = build_mix("rock", &m["rock"], &g, &pick, &rock_page.tracks, &radio, 7);
        let ids: Vec<&str> = mix.tracks.iter().map(|t| t.id.as_str()).collect();
        assert_eq!(ids[0], "mu1", "si parte dal tuo brano");
        assert_eq!(mix.mine.iter().filter(|m| **m).count(), 1, "un solo brano tuo del genere");
        assert!(ids.contains(&"x3") && ids.contains(&"x4"), "la radio del genere resta");
        assert!(!ids.iter().any(|i| *i == "x1" || *i == "x2" || *i == "dl1"), "niente rap né pop: {ids:?}");
        // Pochi brani tuoi: il resto sono suggeriti, senza doppioni e con al massimo 4 per artista.
        let mut per: HashMap<String, usize> = HashMap::new();
        for t in &mix.tracks {
            *per.entry(artist_key(&t.artists)).or_insert(0) += 1;
        }
        assert!(per.values().all(|n| *n <= PER_ARTIST), "{per:?}");
        assert_eq!(mix.tracks.len(), 4 + 4 + 4 + 3, "Foo Fighters, Muse e Vasco fino a 4, Queen 3; Dua Lipa mai");
        assert_eq!(ids.iter().collect::<HashSet<_>>().len(), ids.len());
    }

    #[test]
    fn eras_use_only_their_playlists() {
        let (m, _) = world();
        let g = genres(&m);
        let eighties = page("e", &[("Vasco Rossi", 1), ("Madonna", 5)]);
        let pick = Taste::of(&[play("va1", "Albachiara", "Vasco Rossi", 50_000)]).pick("80s", &m["80s"], &g);
        assert!(pick.mine.is_empty());
        let radio = vec![tr("x", "Vasco Rossi 9", "Vasco Rossi")];
        let mix = build_mix("80s", &m["80s"], &g, &pick, &eighties.tracks, &radio, 1);
        assert!(mix.tracks.iter().all(|t| t.id.starts_with("e-")), "solo brani della playlist degli anni '80");
        assert_eq!(mix.tracks.len(), 5, "Madonna fino a 4 e Vasco 1");
    }
}
