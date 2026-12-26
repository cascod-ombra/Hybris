//! Le schermate come liste di blocchi, copiate dai file Compose di Android (MainScreen.kt,
//! BrowseScreens.kt, PlaylistDetail.kt, StatsScreens.kt, SettingsScreen.kt). Ogni blocco ha
//! la sua azione (`Act`), che `actions.rs` esegue.

use std::collections::BTreeSet;
use std::rc::Rc;

use super::model::{B, C, Ic};
use super::{App, ArtistView, Load, LocalView, Page, SearchState, SettingsPage};
use super::BlockKind as K;
use crate::extractor::AudioQuality;
use crate::library::{count_label, skipped_title, source_name, PlaylistSummary};
use crate::queue::{format_duration, Track};
use crate::releases::{self, Release};
use crate::searchhist::{RecentKind, RecentSearch};
use crate::sort::{self, SortKey};
use crate::stats::{self, Period, Summary};
use crate::tags::{self, TagFilter};
use crate::theme::{self, Rgb};
use crate::timeutil;
use crate::ytmusic::{AlbumItem, ArtistItem, BrowseRef, Filtered, PlaylistItem, SearchFilter, TopResult};
use crate::i18n::tr;

/// Una playlist delle Tendenze: ID, titolo (quello di YouTube Music, non si traduce) e sottotitolo.
pub type Trend = (&'static str, &'static str, &'static str);

// Solo playlist dello staff di YouTube Music (RDCLAK…) e classifiche ufficiali di YouTube (PL4fGSI1pDJn…),
// controllate il 30/11/2026. YouTube ne aggiorna il contenuto; gli ID restano.
pub const TRENDS_IT: &[Trend] = &[
    ("PL4fGSI1pDJn5JiDypHxveEplQrd7XQMlX", "Top 100 Italia", "Classifica settimanale"),
    ("PL4fGSI1pDJn5BPviUFX4a3IMnAgyknC68", "Top 100 video Italia", "Video più visti"),
    ("RDCLAK5uy_ln-TybP1LA9wDmD21Xd2wOPuVYd3kZJYA", "Pop Italiano", "YouTube Music"),
    ("RDCLAK5uy_nM3xMi4xm4GLY9G62gDHjx7vI_CDD9DVc", "Rap Italiano", "YouTube Music"),
    ("RDCLAK5uy_n3z_KOk95XGtBGDkAz6sGPEDbQ93bkjJw", "IT POP 10", "Indie e it-pop"),
    ("RDCLAK5uy_mKmV5gD_kmjl2lFJYp9Pnw-dKjtidPDHs", "Rock Italiano", "YouTube Music"),
    ("RDCLAK5uy_lnBaeHdokPIqCNCCwjLVAXqY4d33LCO0s", "Regine del pop italiano", "YouTube Music"),
    ("RDCLAK5uy_mazzQPp7KJMrcpdEow1RT4XCNinORA3h4", "Cantautori", "YouTube Music"),
];
pub const TRENDS_US: &[Trend] = &[
    ("PL4fGSI1pDJn6O1LS0XSdF3RyO0Rq_LDeI", "Top 100 Songs United States", "Classifica settimanale"),
    ("PL4fGSI1pDJn69On1f-8NAvX_CYlx7QyZc", "Top 100 Music Videos United States", "Video più visti"),
    ("RDCLAK5uy_mvPJO7smbmUuPjfFs5gEW0e0sIAJ1ngDo", "Today's Pop", "YouTube Music"),
    ("RDCLAK5uy_lf4wLV2b5cb2gsfuBM42Ng8eCoXv6no5w", "Today's Country", "YouTube Music"),
    ("RDCLAK5uy_lJ8xZWiZj2GCw7MArjakb6b0zfvqwldps", "Country Hotlist", "YouTube Music"),
    ("RDCLAK5uy_k1VVBVsS6pu1pVkYZK2B0EWic3i4j_TY4", "Beast Mode Hip-Hop", "YouTube Music"),
    ("RDCLAK5uy_kEtrQFmd2q44rtlNH5ukTHmda2jzWkwO0", "Biggest R&B Hits", "YouTube Music"),
    ("RDCLAK5uy_lY6JFrs7W9yIhFjUN_yxQ_ubkjcrqQaVs", "Indie Pop", "YouTube Music"),
];
pub const TRENDS_FR: &[Trend] = &[
    ("PL4fGSI1pDJn7bK3y1Hx-qpHBqfr6cesNs", "Top 100 des titres France", "Classifica settimanale"),
    ("PL4fGSI1pDJn50iCQRUVmgUjOrCggCQ9nR", "Top 100 des clips musicaux France", "Video più visti"),
    ("RDCLAK5uy_nnpdrLioWFNr-hpVdAbc4FFvtBtgapDss", "Hits Pop Française 2025", "YouTube Music"),
    ("RDCLAK5uy_krnaVrWMh56RcQ0Vq3LNUcC6BVZqyceLc", "Hits Rap Français 2025", "YouTube Music"),
    ("RDCLAK5uy_ncNOYjq7OOSZeazddJXSe-s9wXgjTG5uw", "Les hits du Rap Français", "YouTube Music"),
    ("RDCLAK5uy_nZ0kbzYPxk-DA9OMpfs_txVEImPAVRcIY", "Pop française en boucle", "YouTube Music"),
    ("RDCLAK5uy_mCvOm3kQy1RTBwDOGYkNhtHwMO89ffquk", "Crème French Pop", "YouTube Music"),
    ("RDCLAK5uy_mn6mX0GYERCgJxFbmlSXE8Vxqhafy1VoY", "Culture tubes", "YouTube Music"),
];
pub const TRENDS_ES: &[Trend] = &[
    ("PL4fGSI1pDJn6sMPCoD7PdSlEgyUylgxuT", "Las 100 canciones más populares en España", "Classifica settimanale"),
    ("PL4fGSI1pDJn4jhQB4kb9M36dvVmJQPt4T", "Los 100 vídeos más populares en España", "Video più visti"),
    ("RDCLAK5uy_mODoXSJeiOpgt_UVHmVsURrDfXEx3Ruok", "Éxitos españoles", "YouTube Music"),
    ("RDCLAK5uy_la_vISXt1T4mKZhhaYKuLiig6JC21JvqY", "Pop Alegre de Hoy", "YouTube Music"),
    ("RDCLAK5uy_mD4McgsPlepYzK4JTRP9x0WL_kfJdCylc", "Reggaeton Hits 2025", "YouTube Music"),
    ("RDCLAK5uy_klkdmXJrzrkbQarGTsInTgw5gsKsvyXnM", "Rumba y flamenquito", "YouTube Music"),
    ("RDCLAK5uy_l6anMdHsoKwWB8tkoniMzsL7OKZ1ZqnFU", "Éxitos Indie", "YouTube Music"),
    ("RDCLAK5uy_mlZxK41b9W2tgD4_TnQ9yVjHp6JcQcYaQ", "Revolución Rap", "YouTube Music"),
];
pub const TRENDS_GLOBAL: &[Trend] = &[
    ("RDCLAK5uy_kmPRjHDECIcuVwnKsx2Ng7fyNgFKWNJFs", "The Hit List", "Le hit del momento"),
    ("RDCLAK5uy_k5n4srrEB1wgvIjPNTXS9G1ufE9WQxhnA", "RELEASED", "Nuove uscite del venerdì"),
    ("RDCLAK5uy_nmS3YoxSwVVQk9lEQJ0UX4ZCjXsW_psU8", "Pop's Biggest Hits", "Pop nel mondo"),
    ("RDCLAK5uy_nkMHU4Km1JJhxB-Pn3e3ydLgW_8-djO1s", "Global Flow", "Hip-hop nel mondo"),
    ("RDCLAK5uy_nv-tvtQSHjI9sEnN3M6QgK3m5JeaE-6zE", "K-Pop Hits 2025", "YouTube Music"),
    ("RDCLAK5uy_n4zzKHbXQU-ankKNLRVD-ctQmP9YsjtxA", "Latin Hits 2025", "YouTube Music"),
    ("RDCLAK5uy_kmq8ZD0NbHbKkZZ6frtlEjd8khfeZrAd0", "Afrobeats Now", "YouTube Music"),
    ("RDCLAK5uy_mkXiaMATud8GJQ3aX7f0nCeCqvehA9wTQ", "Dance Party Hits", "YouTube Music"),
    // Le Top 100 mondiali in fondo: piene di brani indiani, poco utili qui.
    ("PL4fGSI1pDJn6puJdseH2Rt9sMvt9E2M4i", "Top 100 Songs Global", "Classifica settimanale"),
    ("PL4fGSI1pDJn5kI81J1fYWK5eZRl1zJ5kM", "Top 100 Music Videos Global", "Video più visti"),
];

/// Tendenze del paese della lingua in uso: titolo della sezione (testo italiano, da tradurre) e playlist.
pub fn trends_country() -> (&'static str, &'static [Trend]) {
    let code = match COUNTRY.load(std::sync::atomic::Ordering::Relaxed) {
        i if i < COUNTRIES.len() => COUNTRIES[i].0,
        _ => country_of_language(crate::i18n::current()),
    };
    match code {
        "US" => ("Tendenze negli Stati Uniti", TRENDS_US),
        "FR" => ("Tendenze in Francia", TRENDS_FR),
        "ES" => ("Tendenze in Spagna", TRENDS_ES),
        _ => ("Tendenze in Italia", TRENDS_IT),
    }
}

/// Paesi delle Tendenze che si possono scegliere: codice e nome (testo italiano, da tradurre).
pub const COUNTRIES: [(&str, &str); 4] = [("IT", "Italia"), ("US", "Stati Uniti"), ("FR", "Francia"), ("ES", "Spagna")];

/// Paese scelto (indice in COUNTRIES); fuori dall'elenco = dalla lingua dell'app.
static COUNTRY: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(usize::MAX);

/// Mette il paese delle impostazioni ("" o sconosciuto = dalla lingua).
pub fn set_country(code: &str) {
    let i = COUNTRIES.iter().position(|(c, _)| *c == code).unwrap_or(usize::MAX);
    COUNTRY.store(i, std::sync::atomic::Ordering::Relaxed);
}

/// Paese che si usa quando non ne scegli uno: quello della lingua dell'app.
pub fn country_of_language(lang: &str) -> &'static str {
    match lang {
        "en" => "US",
        "fr" => "FR",
        "es" => "ES",
        _ => "IT",
    }
}

/// Lato delle copertine nelle file di Home e Cerca (CoverCard di Android).
pub const CARD: f32 = 136.0;

/// Sezioni della Libreria, nell'ordine di Android (LibrarySection). La cronologia è una pagina a
/// parte (Home › "Vedi tutto" e Libreria › ⋮).
pub const LIB_PLAYLISTS: usize = 0;
pub const LIB_FAVORITES: usize = 1;
pub const LIB_OFFLINE: usize = 2;
pub const LIB_PODCAST: usize = 3;
pub const LIB_FILES: usize = 4;

/// Colonne della Libreria a griglia in una pagina larga `width`, con 16 ai lati e 12 tra le
/// tessere. Da stretta tre colonne come Android (tessere di almeno 100 px); da larga tessere di
/// almeno 140 px, altrimenti su PC diventavano minuscole.
pub fn grid_columns(width: f32) -> usize {
    let fit = |tile: f32| (((width - 32.0 + 12.0) / (tile + 12.0)).floor() as isize).max(1) as usize;
    fit(100.0).min(3).max(fit(140.0))
}

/// Riga fissa in cima alle playlist: Brani preferiti (sezione 1) o Download (sezione 2).
fn pinned(favs: usize, offline: usize) -> [(C, usize); 2] {
    let tile = |title: &str, n: usize, icon: Ic, from: Rgb, to: Rgb| C {
        title: title.into(),
        subtitle: count_label(n),
        icon,
        color: Some(from),
        color2: Some(to),
        state: 1,
        ..Default::default()
    };
    [
        (tile(tr("Brani preferiti"), favs, Ic::HeartSolid, Rgb(0x4F, 0x2B, 0xD9), Rgb(0x7F, 0x8F, 0xF0)), LIB_FAVORITES),
        (tile(tr("Download"), offline, Ic::DownloadDone, Rgb(0x0B, 0x6B, 0x45), Rgb(0x16, 0x8A, 0x4C)), LIB_OFFLINE),
    ]
}

/// Le playlist della Libreria: riga "N playlist" con l'interruttore, poi Brani preferiti,
/// Download e le playlist, a griglia (un blocco per riga di `cols` tessere, così la lista crea
/// solo le righe in vista) o a elenco.
pub(super) fn playlists_section(out: &mut Built, pls: &[PlaylistSummary], favs: usize, offline: usize, grid: bool, cols: usize) {
    if pls.is_empty() && favs == 0 && offline == 0 {
        out.add(B { kind: K::Empty, title: tr("Nessuna playlist").into(), subtitle: tr("Crea una playlist con + oppure importala da un link YouTube o Spotify.").into(), ..Default::default() });
        return;
    }
    let count = if pls.len() == 1 { tr("1 playlist").to_string() } else { tf!("{0} playlist", pls.len()) };
    // Il pulsante mostra l'altra vista.
    let (icon, label) = if grid { (Ic::ListLines, tr("Mostra a elenco")) } else { (Ic::Grid, tr("Mostra a griglia")) };
    out.push(B { kind: K::LibHead, title: count, icon, extra: label.into(), ..Default::default() }, Act::Key("library-view"));
    if grid {
        let tiles: Vec<(C, Act)> = pinned(favs, offline)
            .into_iter()
            .map(|(c, section)| (c, Act::KeyN("library-pinned", section)))
            .chain(pls.iter().map(|p| {
                (C { title: p.name.clone(), subtitle: count_label(p.count), cover: p.thumb.clone(), ..Default::default() }, Act::Open(Target::Local(p.uid.clone())))
            }))
            .collect();
        let cols = cols.max(1);
        for (i, row) in tiles.chunks(cols).enumerate() {
            let (cards, acts): (Vec<C>, Vec<Act>) = row.iter().cloned().unzip();
            out.push(B { kind: K::LibGrid, number: cols as i32, flag: i == 0, cards, ..Default::default() }, Act::Cards(Rc::new(acts)));
        }
        return;
    }
    for (c, section) in pinned(favs, offline) {
        out.push(
            B { kind: K::Pinned, title: c.title, subtitle: c.subtitle, icon: c.icon, color: c.color, color2: c.color2, number: section as i32, ..Default::default() },
            Act::KeyN("library-pinned", section),
        );
    }
    for p in pls {
        out.push(
            B { kind: K::Browse, title: p.name.clone(), subtitle: format!("{} • {}", source_name(&p.source), count_label(p.count)), cover: p.thumb.clone(), value: 52.0, flag: true, mode: 2, ..Default::default() },
            Act::Open(Target::Local(p.uid.clone())),
        );
    }
}

/// Filtri della Home, come su Spotify: Tutto, solo playlist o solo brani.
pub const HOME_FILTERS: [&str; 3] = ["Tutto", "Playlist", "Brani"];

/// Da dove viene una riga di brano (decide le voci del menu ⋮).
#[derive(Clone, PartialEq)]
pub enum Origin {
    Plain,
    /// Playlist locale: si può togliere il brano.
    Local(String),
    /// Coda: posizione assoluta nella coda.
    Queue(usize),
}

#[derive(Clone)]
pub struct TrackAct {
    pub list: Rc<Vec<Track>>,
    pub index: usize,
    pub source: Rc<str>,
    pub origin: Origin,
    pub filtered: bool,
}

impl TrackAct {
    pub fn track(&self) -> &Track {
        &self.list[self.index]
    }
}

/// Riproduci / Casuale / Shuffle intelligente su una lista.
#[derive(Clone)]
pub struct PlayAct {
    pub list: Rc<Vec<Track>>,
    pub source: Rc<str>,
    pub filtered: bool,
}

#[derive(Clone)]
pub enum Target {
    Artist { id: String, name: String },
    Album { id: String, title: String },
    YtList { id: String, title: String },
    Local(String),
    Disco { title: String, rf: BrowseRef },
    Stats,
    Settings(SettingsPage),
    /// Categoria di "Sfoglia tutto" (browse.rs).
    Category { key: String, title: String },
    Podcast(crate::ytmusic::PodcastItem),
    History,
}

#[derive(Clone)]
pub enum Act {
    None,
    Track(TrackAct),
    Open(Target),
    Play(PlayAct),
    Release(Rc<Release>, Rc<str>),
    /// Una azione per card (righe di copertine, scorciatoie, chip…).
    Cards(Rc<Vec<Act>>),
    /// Azione con nome: la gestisce `actions::key` sapendo quale pagina è aperta.
    Key(&'static str),
    /// Come `Key`, con il numero della riga al posto dell'elemento interno (righe di scelta
    /// costruite da un elenco, es. le copie del backup).
    KeyN(&'static str, usize),
    Story(Period, i32),
    /// Voce della ricerca: aperta va tra le ricerche recenti, la X ("icon") la toglie.
    Remember(Rc<RecentSearch>, Rc<Act>),
    /// Cerca subito questo testo (suggerimento o ricerca recente).
    Search(Rc<str>),
    /// "+" di un brano consigliato o trovato: va nella playlist aperta (suggest.rs).
    Add(Rc<Track>),
    /// "Mix per te" di una categoria: si prepara e si suona (mixes.rs).
    Mix(&'static str),
}

impl Act {
    /// L'azione vera, senza l'involucro delle ricerche recenti (per i menu).
    pub fn inner(self) -> Act {
        match self {
            Act::Remember(_, a) => (*a).clone(),
            a => a,
        }
    }
}

/// Brano ricostruito da una ricerca recente o da un suggerimento personale.
fn track_of(id: &str, title: &str, artist: &str, thumb: &str, duration_sec: u64) -> Track {
    Track { id: id.into(), title: title.into(), artists: artist.into(), duration: if duration_sec > 0 { format_duration(duration_sec) } else { String::new() }, thumbnail: thumb.into(), ..Default::default() }
}

fn song_recent(t: &Track) -> RecentSearch {
    let mut r = RecentSearch::new(RecentKind::Song, &t.id, &t.title, &tf!("Brano • {}", t.artists), &t.thumbnail);
    r.artist = t.artists.clone();
    r.duration_sec = t.duration_sec();
    r
}

/// La voce da ricordare per un'azione dei risultati (titolo, sottotitolo e immagine dal blocco).
fn recent_for(title: &str, subtitle: &str, cover: &str, a: &Act) -> Option<RecentSearch> {
    let sub = |d: &str| if subtitle.is_empty() { d.to_string() } else { subtitle.to_string() };
    Some(match a {
        Act::Track(t) => song_recent(t.track()),
        Act::Open(Target::Artist { id, name }) => RecentSearch::new(RecentKind::Artist, id, name, tr("Artista"), cover),
        Act::Open(Target::Album { id, .. }) => RecentSearch::new(RecentKind::Album, id, title, &sub(tr("Album")), cover),
        Act::Open(Target::YtList { id, .. }) => RecentSearch::new(RecentKind::Playlist, id, title, &sub(tr("Playlist")), cover),
        _ => return None,
    })
}

/// Le azioni dei risultati e dei suggerimenti, avvolte perché aprirle le ricordi.
fn remembered(b: &B, a: Act) -> Act {
    match a {
        Act::Cards(v) => Act::Cards(Rc::new(
            v.iter()
                .enumerate()
                .map(|(i, x)| match b.cards.get(i).and_then(|c| recent_for(&c.title, &c.subtitle, &c.cover, x)) {
                    Some(r) => Act::Remember(Rc::new(r), Rc::new(x.clone())),
                    None => x.clone(),
                })
                .collect(),
        )),
        a => match recent_for(&b.title, &b.subtitle, &b.cover, &a) {
            Some(r) => Act::Remember(Rc::new(r), Rc::new(a)),
            None => a,
        },
    }
}

/// Pagina pronta da mostrare.
#[derive(Default)]
pub struct Built {
    pub back_title: String,
    pub back_actions: Vec<C>,
    pub field_at: i32,
    pub placeholder: String,
    /// Campo bianco a pillola con testo nero (Cerca, come Android).
    pub field_search: bool,
    /// In cima c'è una foto a tutta larghezza (artista).
    pub flat_top: bool,
    /// Colore dell'alone in cima alla pagina al posto di quello del tema (pagina di una categoria).
    pub halo: Option<crate::theme::Rgb>,
    pub fixed: Vec<B>,
    pub fixed_acts: Vec<Act>,
    pub blocks: Vec<B>,
    pub acts: Vec<Act>,
    /// Barra in basso sopra il mini player (selezione multipla).
    pub dock: Vec<B>,
    pub dock_acts: Vec<Act>,
    /// Copertina dietro l'intestazione: indirizzo e se va nitida (foto dell'artista).
    pub backdrop: Option<(String, bool)>,
    /// Barra in cima: 0 come prima, 1 pagina di dettaglio (tasti tondi), 2 titolo di pagina grande.
    pub bar: i32,
}

/// `bar` delle pagine di dettaglio (playlist, album, artista, podcast).
pub const BAR_DETAIL: i32 = 1;
/// `bar` di Cronologia e Statistiche (PageHeader di Android).
pub const BAR_PAGE: i32 = 2;
/// `mode` di un blocco di pulsanti: la striscia Riproduci / casuale / altro (ListActions).
pub const STRIP: i32 = 1;

impl Built {
    /// Spazio in fondo alla pagina sotto mini player e schede galleggianti (barInset di Android).
    pub(super) fn bottom_inset(&mut self, with_mini: bool) {
        self.push(B { kind: K::Space, value: if with_mini { 157.0 } else { 80.0 }, ..Default::default() }, Act::None);
    }

    pub(super) fn new() -> Built {
        Built { field_at: -1, ..Default::default() }
    }
    pub(super) fn push(&mut self, b: B, a: Act) {
        self.blocks.push(b);
        self.acts.push(a);
    }
    fn add(&mut self, b: B) {
        self.push(b, Act::None);
    }
    fn fix(&mut self, b: B, a: Act) {
        self.fixed.push(b);
        self.fixed_acts.push(a);
    }
    pub(super) fn section(&mut self, title: &str) {
        self.add(B::titled(K::Section, title));
    }
    /// Riga di pulsanti di una lista: il primo largo, gli altri quadrati.
    fn strip(&mut self, cards: Vec<C>, a: Act) {
        self.push(B { kind: K::Buttons, mode: STRIP, cards, ..Default::default() }, a);
    }
    fn text(&mut self, title: &str, body: &str) {
        self.add(B { kind: K::Text, title: title.into(), subtitle: body.into(), ..Default::default() });
    }
}

/// Risultati della ricerca, già ordinati (come SearchUiState su Android).
#[derive(Clone, Default)]
pub struct SearchResult {
    pub query: String,
    pub results: Vec<Track>,
    pub is_fallback: bool,
    pub top: Option<TopResult>,
    pub artists: Vec<ArtistItem>,
    pub albums: Vec<AlbumItem>,
    pub playlists: Vec<PlaylistItem>,
    /// Modalità Podcast: programmi e puntate.
    pub shows: Vec<crate::ytmusic::PodcastItem>,
    pub episodes: Vec<Track>,
}

impl SearchResult {
    pub fn is_empty(&self) -> bool {
        self.top.is_none() && self.results.is_empty() && self.artists.is_empty() && self.albums.is_empty() && self.playlists.is_empty() && self.shows.is_empty() && self.episodes.is_empty()
    }
}

// ------------------------------------------------------------------ testi

/// "1.204" (separatore delle migliaia all'italiana).
pub fn num(n: i64) -> String {
    let s = n.unsigned_abs().to_string();
    let mut out = String::new();
    for (i, ch) in s.chars().enumerate() {
        if i > 0 && (s.len() - i) % 3 == 0 {
            out.push('.');
        }
        out.push(ch);
    }
    if n < 0 { format!("-{out}") } else { out }
}

/// "95 min", "3 h 10 min", "1.204 h" (minutesLabel di Android).
pub fn minutes_label(m: i64) -> String {
    if m < 120 {
        format!("{} min", num(m))
    } else if m < 6000 {
        tf!("{} h {} min", m / 60, m % 60)
    } else {
        format!("{} h", num(m / 60))
    }
}

fn dark(c: Rgb) -> bool {
    (c.0 as u32 + c.1 as u32 + c.2 as u32) < 384
}

/// Confronto breve della scheda "Tempo di ascolto": testo e segno.
pub fn comparison_short(s: &Summary) -> Option<(String, i32)> {
    let prev = s.previous_minutes?;
    let what = match s.range.period {
        Period::Week => tr("sett. prima"),
        Period::Month => tr("mese prima"),
        Period::Year => tr("anno prima"),
        Period::All => return None,
    };
    if prev == 0 {
        return (s.minutes > 0).then(|| (tr("prima: nessun ascolto").to_string(), 0));
    }
    let pct = ((s.minutes - prev) as f64 * 100.0 / prev as f64) as i64;
    Some(if pct > 0 {
        (tf!("+{pct}% vs {what}"; pct = pct, what = what), 1)
    } else if pct < 0 {
        (tf!("{pct}% vs {what}"; pct = pct, what = what), -1)
    } else {
        (format!("come {what}"), 0)
    })
}

pub fn wrapped_title(s: &Summary) -> String {
    match s.range.period {
        Period::Week => tr("Wrapped della settimana").into(),
        Period::Month => tr("Wrapped del mese").into(),
        Period::Year => format!("Wrapped {}", s.range.label),
        Period::All => tr("Il tuo Wrapped di sempre").into(),
    }
}

const MONTH_INITIALS: [&str; 12] = ["G", "F", "M", "A", "M", "G", "L", "A", "S", "O", "N", "D"];
const WEEKDAY_INITIALS: [&str; 7] = ["L", "M", "M", "G", "V", "S", "D"];

/// Barre dei minuti per giorno, mese o anno secondo il periodo.
pub fn minute_bars(s: &Summary) -> Vec<(String, i64)> {
    match s.range.period {
        Period::Week => s.by_day.iter().map(|(d, m)| (WEEKDAY_INITIALS[d.weekday() as usize % 7].to_string(), *m)).collect(),
        Period::Month => s.by_day.iter().map(|(d, m)| (if d.d % 5 == 1 { d.d.to_string() } else { String::new() }, *m)).collect(),
        Period::Year => (1..=12u32).map(|mo| (MONTH_INITIALS[mo as usize - 1].to_string(), s.by_day.iter().filter(|(d, _)| d.m == mo).map(|(_, m)| m).sum())).collect(),
        Period::All => {
            let mut years: Vec<(i32, i64)> = Vec::new();
            for (d, m) in &s.by_day {
                match years.iter_mut().find(|(y, _)| *y == d.y) {
                    Some(e) => e.1 += m,
                    None => years.push((d.y, *m)),
                }
            }
            years.sort();
            years.into_iter().map(|(y, m)| (format!("{:02}", y.rem_euclid(100)), m)).collect()
        }
    }
}

fn bars_block(bars: &[(String, i64)], highlight: Option<usize>) -> B {
    let max = bars.iter().map(|b| b.1).max().unwrap_or(0).max(1) as f32;
    B {
        kind: K::Bars,
        cards: bars
            .iter()
            .enumerate()
            .map(|(i, (label, v))| C {
                title: label.clone(),
                value: if *v > 0 { (*v as f32 / max).max(0.03) } else { 0.01 },
                selected: Some(i) == highlight,
                ..Default::default()
            })
            .collect(),
        ..Default::default()
    }
}

/// Riga di un brano.
pub fn track_block(t: &Track, current: bool, favorite: bool, tags: &BTreeSet<String>) -> B {
    let subtitle = if t.duration.is_empty() { t.artists.clone() } else if t.artists.is_empty() { t.duration.clone() } else { format!("{} • {}", t.artists, t.duration) };
    let elsewhere = !crate::personal::is_here(&t.id);
    let subtitle = if elsewhere { tf!("Solo sull'altro dispositivo • {subtitle}"; subtitle = subtitle) } else { subtitle };
    B {
        dim: elsewhere,
        kind: K::Track,
        title: t.title.clone(),
        subtitle,
        // Con la riserva del fotogramma del video se il brano non ha copertina (lowResThumbUrl di
        // Android): prima nella coda restava solo la nota.
        cover: t.low_thumb(),
        current,
        favorite,
        tags: tags::line(tags),
        flag2: t.recommended,
        ..Default::default()
    }
}

/// Riga sotto il titolo di un'intestazione, con la sua icona (HeaderLine di Android); vuota non c'è.
fn header_line(lines: &mut Vec<C>, icon: Ic, text: impl Into<String>, clickable: bool) {
    let text = text.into();
    if !text.trim().is_empty() {
        lines.push(C { title: text, icon, state: i32::from(clickable), ..Default::default() });
    }
}

/// Durata di una lista: "45 s", "5 h 53 min", "circa …" se di qualche brano non si sa.
pub fn duration_line(tracks: &[Track]) -> String {
    let secs: u64 = tracks.iter().map(Track::duration_sec).sum();
    if secs == 0 {
        return String::new();
    }
    let time = if secs < 60 { tf!("{0} s", secs) } else { tf!("{0} h {1} min", secs / 3600, secs / 60 % 60) };
    if tracks.iter().any(|t| t.duration_sec() == 0) { tf!("circa {0}", time) } else { time }
}

/// Le righe dell'intestazione di una playlist locale: brani, durata, scaricati, provenienza.
pub fn playlist_lines(tracks: &[Track], downloaded: usize, source: &str) -> Vec<C> {
    let mut lines = Vec::new();
    header_line(&mut lines, Ic::Note, count_label(tracks.len()), false);
    header_line(&mut lines, Ic::Clock, duration_line(tracks), false);
    let offline = match downloaded {
        0 => String::new(),
        1 => tr("1 scaricato").into(),
        n => tf!("{0} scaricati", n),
    };
    header_line(&mut lines, Ic::DownloadDone, offline, false);
    if matches!(source, "spotify" | "youtube") {
        header_line(&mut lines, Ic::Link, source_name(source), false);
    }
    lines
}

/// Casuale e Riproduci di una lista nello stato del player.
fn play_card(playing: bool) -> C {
    if playing { button(tr("Pausa"), Ic::Pause, 0) } else { button(tr("Riproduci"), Ic::Play, 0) }
}

/// Il quadrato di Casuale mostra solo l'icona: l'etichetta dice anche se è acceso.
fn shuffle_card(on: bool) -> C {
    let mut c = button(if on { tr("Casuale attivo") } else { tr("Riproduzione casuale") }, Ic::Shuffle, 1);
    c.selected = on;
    c
}

fn release_card(r: &Release, with_artist: bool) -> C {
    let detail = match r.kind {
        releases::Kind::Feature => r.subtitle.clone(),
        _ if with_artist => r.artist_name.clone(),
        _ => r.year.map(|y| y.to_string()).unwrap_or_default(),
    };
    let subtitle = [r.kind_label(), detail].into_iter().filter(|s| !s.trim().is_empty()).collect::<Vec<_>>().join(" • ");
    C { title: r.title.clone(), subtitle, cover: r.thumb.clone(), ..Default::default() }
}

fn button(title: &str, icon: Ic, state: i32) -> C {
    C { title: title.into(), icon, state, ..Default::default() }
}

/// Riga dei suggerimenti (SearchRow di Android): immagine da 48, o lente in un riquadro.
fn search_row(thumb: &str) -> B {
    B { value: 48.0, mode: if thumb.is_empty() { 3 } else { 0 }, ..Default::default() }
}

fn chip(title: &str, selected: bool) -> C {
    C { title: title.into(), selected, ..Default::default() }
}

fn icon_card(title: &str, icon: Ic, selected: bool) -> C {
    C { title: title.into(), icon, selected, ..Default::default() }
}

/// Filtro per tag con i suoi chip.
pub fn tagfilter_block(available: &[String], filter: &TagFilter, open: bool, shown: usize, total: usize, show_count: bool) -> B {
    let count = if show_count { tf!("{shown} di {}", count_label(total); shown = shown) } else { String::new() };
    let summary = if !filter.is_active() {
        String::new()
    } else if open {
        count
    } else if count.is_empty() {
        filter.describe()
    } else {
        format!("{} · {count}", filter.describe())
    };
    B {
        kind: K::Tagfilter,
        title: summary,
        meta: tr("Nessun tag in questa lista. Aggiungili dal menu di un brano (es. #corsa) per filtrare.").into(),
        flag: open,
        flag2: filter.is_active(),
        number: filter.include.len() as i32,
        current: filter.match_all,
        cards: available
            .iter()
            .map(|t| C {
                title: tags::label(t),
                state: if filter.include.contains(t) { 1 } else if filter.exclude.contains(t) { 2 } else { 0 },
                ..Default::default()
            })
            .collect(),
        ..Default::default()
    }
}

/// Segno "scaricato" nella riga.
fn mark_offline(b: &mut B, offline: &std::collections::HashSet<String>, id: &str) {
    if offline.contains(id) {
        b.icon = Ic::DownloadDone;
    }
}

/// Il titolo noto del programma ha precedenza sul segnaposto della playlist di YouTube.
pub(super) fn podcast_name(show: &str, page: &str) -> String {
    if page.trim().is_empty() || (!show.trim().is_empty() && show != tr("Playlist") && show != "Playlist") {
        show.to_owned()
    } else {
        page.to_owned()
    }
}

fn empty_collection(out: &mut Built, saved: Option<String>) {
    if let Some(uid) = saved {
        out.strip(vec![button(tr("Salvata nella libreria"), Ic::CheckCircle, 0)], Act::Open(Target::Local(uid)));
    }
    out.add(B { kind: K::Empty, title: tr("Nessun brano").into(), subtitle: tr("Questa raccolta non contiene brani riproducibili.").into(), ..Default::default() });
}

/// Riga di una puntata (EpisodeRow di Android): autore e data, dove eri arrivato, segnalibro.
pub fn episode_block(t: &Track, current: bool, position_ms: u64, saved: bool) -> B {
    let date = if t.plays.is_empty() { t.artists.clone() } else { format!("{} • {}", t.artists, t.plays) };
    let duration = t.duration_sec() * 1000;
    let mut b = track_block(t, current, saved, &BTreeSet::new());
    b.mode = EPISODE;
    b.subtitle = date;
    if position_ms > 0 {
        if duration > 0 {
            b.value = (position_ms as f32 / duration as f32).clamp(0.01, 1.0);
        }
        b.extra = tf!("Riprende da {0}", crate::queue::format_duration(position_ms / 1000));
    }
    b
}

/// `mode` della riga di una puntata.
pub const EPISODE: i32 = 4;

/// Barra di selezione: le azioni nello stesso ordine di `selection_act` (BulkBar di Android).
pub fn selection_bar(sel: &BTreeSet<String>, visible: &[Track], is_favorite: impl Fn(&str) -> bool) -> B {
    let mut chosen = visible.iter().filter(|t| sel.contains(&t.id));
    let count = chosen.clone().count();
    let all = count > 0 && count == visible.len();
    let all_fav = count > 0 && chosen.all(|t| is_favorite(&t.id));
    let cards = [
        (if all { tr("Nessuno") } else { tr("Seleziona tutti") }, Ic::None),
        (tr("Riproduci"), Ic::Play),
        (tr("Riproduci dopo"), Ic::PlayNext),
        (tr("In coda"), Ic::Queue),
        (tr("Aggiungi a playlist"), Ic::PlaylistAdd),
        (tr("Sposta"), Ic::MoveTo),
        (tr("Scarica"), Ic::Download),
        (if all_fav { tr("Togli dai preferiti") } else { tr("Preferiti") }, if all_fav { Ic::HeartSolid } else { Ic::Heart }),
        (tr("Tag"), Ic::Tag),
        (tr("Rimuovi"), Ic::RemoveCircle),
        (tr("Fine selezione"), Ic::Close),
    ];
    B {
        kind: K::Bar,
        title: tf!("{0} di {1}", count, count_label(visible.len())),
        cards: cards
            .iter()
            .enumerate()
            .map(|(i, (t, ic))| C { title: (*t).into(), icon: *ic, state: i32::from(!(i == 0 || i == 10 || count > 0)), ..Default::default() })
            .collect(),
        ..Default::default()
    }
}

impl App {
    pub fn current_id(&self) -> &str {
        &self.now.current_id
    }

    fn tracks_into(&self, out: &mut Built, list: &Rc<Vec<Track>>, source: &str, origin: Origin, filtered: bool, numbered: bool) {
        let tagmap = self.lib.tag_map();
        let empty = BTreeSet::new();
        let src: Rc<str> = source.into();
        let offline = crate::store::offline_index();
        for (i, t) in list.iter().enumerate() {
            let mut b = track_block(t, t.id == self.current_id(), self.lib.is_favorite(&t.id), tagmap.get(&t.id).unwrap_or(&empty));
            if numbered {
                b.number = i as i32 + 1;
            }
            mark_offline(&mut b, &offline.set, &t.id);
            out.push(b, Act::Track(TrackAct { list: list.clone(), index: i, source: src.clone(), origin: origin.clone(), filtered }));
        }
    }

    /// Puntate: una alla volta (niente coda di tutto il programma), con dove eri arrivato.
    fn episodes_into(&self, out: &mut Built, eps: &[Track], source: &str) {
        let src: Rc<str> = source.into();
        for t in eps {
            let b = episode_block(t, t.id == self.current_id(), self.lib.podcast_position(&t.id), self.lib.is_saved_episode(&t.id));
            out.push(b, Act::Track(TrackAct { list: Rc::new(vec![t.clone()]), index: 0, source: src.clone(), origin: Origin::Plain, filtered: false }));
        }
    }

    fn build_podcast(&self, show: &crate::ytmusic::PodcastItem, load: &Load<crate::ytmusic::PlaylistPage>) -> Built {
        let mut out = Built::new();
        out.back_title = show.title.clone();
        out.bar = BAR_DETAIL;
        let page = match load {
            Load::Loading => {
                out.add(B::titled(K::Loading, ""));
                return out;
            }
            Load::Failed(e) => {
                out.push(B { kind: K::Error, title: tr("Impossibile caricare la pagina").into(), subtitle: e.clone(), ..Default::default() }, Act::Key("retry"));
                return out;
            }
            Load::Ready(p) => p,
        };
        // Letta come playlist, la pagina di un programma può non avere titolo ("Playlist" è il
        // segnaposto): vale quello già noto, come su Android.
        let name = podcast_name(&show.title, &page.title);
        out.back_title = name.clone();
        let followed = self.lib.is_followed_show(&show.id);
        let cover = if page.thumb.is_empty() { show.thumb.clone() } else { page.thumb.clone() };
        let mut lines = Vec::new();
        header_line(&mut lines, Ic::Person, if show.author.is_empty() { page.subtitle.clone() } else { show.author.clone() }, false);
        if !page.tracks.is_empty() {
            let n = page.tracks.len();
            header_line(&mut lines, Ic::ListLines, if n == 1 { tr("1 puntata").into() } else { tf!("{0} puntate", n) }, false);
        }
        out.backdrop = Some((cover.clone(), false));
        out.add(B { kind: K::Collection, title: name.clone(), cover, cards: lines, ..Default::default() });
        let mut follow = button(if followed { tr("Seguito") } else { tr("Segui") }, if followed { Ic::Done } else { Ic::Add }, 0);
        follow.selected = followed;
        let source = format!("Podcast: {name}");
        let mut cards = vec![follow];
        if !page.tracks.is_empty() {
            cards.extend(self.page_cards(&source));
        }
        out.strip(cards, Act::Key("show-strip"));
        if page.tracks.is_empty() {
            out.add(B { kind: K::Empty, title: tr("Nessuna puntata").into(), subtitle: tr("Questo programma non ha puntate da ascoltare.").into(), ..Default::default() });
            return out;
        }
        out.section(tr("Puntate"));
        self.episodes_into(&mut out, &page.tracks, &source);
        out
    }

    fn play_buttons(&self, out: &mut Built, list: &Rc<Vec<Track>>, source: &str, filtered: bool, smart: bool, export: bool) {
        // La lista in ascolto: Riproduci diventa Pausa e Casuale si accende, come nel player.
        let mine = self.list_is_current(source);
        let play = play_card(mine && self.now.list_playing);
        let shuffle = shuffle_card(mine && self.now.queue.shuffle == crate::audio::ShuffleMode::On);
        let mut cards = vec![play, shuffle];
        if smart {
            let active = self.now.smart && self.now.source == source;
            cards.push(icon_card(if active { tr("Shuffle intelligente attivo") } else { tr("Shuffle intelligente") }, Ic::Smart, active));
            cards[2].state = 2;
        }
        if export {
            // Libreria › Offline: i file scaricati in una cartella, con nomi leggibili.
            let mut c = icon_card(tr("Esporta i brani scaricati"), Ic::Upload, false);
            c.state = 2;
            cards.push(c);
        }
        out.strip(cards, Act::Play(PlayAct { list: list.clone(), source: source.into(), filtered }));
    }

    /// Riproduci e Casuale di artista, album e playlist YouTube (comandano la pagina, non una coda).
    fn page_cards(&self, source: &str) -> Vec<C> {
        let mine = self.list_is_current(source);
        let shuffle = shuffle_card(mine && self.now.queue.shuffle == crate::audio::ShuffleMode::On);
        vec![play_card(mine && self.now.list_playing), shuffle]
    }

    /// Salva nella libreria (già salvata: segno pieno, il tocco apre la playlist).
    fn save_card(&self, url: &str) -> C {
        let saved = self.saved_uid(url).is_some();
        let mut c = button(if saved { tr("Salvata nella libreria") } else { tr("Salva nella libreria") }, if saved { Ic::CheckCircle } else { Ic::AddCircle }, 2);
        c.selected = saved;
        c
    }

    /// La pagina da mostrare adesso.
    pub fn build(&self) -> Built {
        match self.stack.last() {
            Some((p, _)) => self.build_page(p),
            None => match self.tab {
                0 => self.build_home(),
                1 => self.build_search(),
                2 => self.build_library(),
                _ => self.build_settings(),
            },
        }
    }

    fn build_page(&self, p: &Page) -> Built {
        match p {
            Page::Artist(a) => self.build_artist(a),
            Page::Album { id, title, load } => self.build_album(id, title, load),
            Page::YtList { id, title, load } => self.build_ytlist(id, title, load),
            Page::Podcast { show, load } => self.build_podcast(show, load),
            Page::Local(v) => self.build_local(v),
            Page::Disco { title, load, .. } => {
                let mut out = Built::new();
                out.back_title = title.clone();
                match load {
                    Load::Loading => out.add(B::titled(K::Loading, "")),
                    Load::Failed(e) => out.push(B { kind: K::Error, title: tr("Impossibile caricare la pagina").into(), subtitle: e.clone(), ..Default::default() }, Act::Key("retry")),
                    Load::Ready(list) => {
                        let acts = list.iter().map(|a| Act::Open(Target::Album { id: a.id.clone(), title: a.title.clone() })).collect();
                        out.push(
                            B { kind: K::Grid, cards: list.iter().map(|a| C { title: a.title.clone(), subtitle: a.subtitle.clone(), cover: a.thumb.clone(), ..Default::default() }).collect(), ..Default::default() },
                            Act::Cards(Rc::new(acts)),
                        );
                    }
                }
                out
            }
            Page::Stats { period, offset } => self.build_stats(*period, *offset),
            Page::Category { key, title } => self.build_category(key, title),
            Page::History { filter, tags_open } => self.build_history(filter, *tags_open),
            Page::Settings(s) => self.build_settings_page(*s),
        }
    }

    // ------------------------------------------------------------------ Home

    fn build_home(&self) -> Built {
        // Come HomeScreen di Android: intestazione con logo e filtri, scorciatoie (le prime 8
        // playlist), Wrapped, Ascoltati di recente, Nuove uscite per te, Tendenze, le altre playlist.
        let mut out = Built::new();
        let filter = self.home_filter;
        let (show_playlists, show_tracks) = (filter != 2, filter != 1);
        out.push(
            B {
                kind: K::Logo,
                cards: HOME_FILTERS.iter().enumerate().map(|(i, t)| C { title: tr(t).into(), selected: i == filter as usize, ..Default::default() }).collect(),
                ..Default::default()
            },
            Act::Key("home-filter"),
        );
        let playlists = self.lib.playlists();
        if !playlists.is_empty() && show_playlists {
            let first: Vec<_> = playlists.iter().take(8).collect();
            out.push(
                B { kind: K::Shortcuts, cards: first.iter().map(|p| C { title: p.name.clone(), cover: p.thumb.clone(), ..Default::default() }).collect(), ..Default::default() },
                Act::Cards(Rc::new(first.iter().map(|p| Act::Open(Target::Local(p.uid.clone()))).collect())),
            );
        }
        if filter == 0 {
            self.wrapped_banners(&mut out);
        }
        let recent = Rc::new(self.lib.recent(20));
        if !recent.is_empty() && show_tracks {
            // "Vedi tutto" apre la cronologia (SectionTitle con onMore di Android).
            out.push(B { kind: K::Section, title: tr("Ascoltati di recente").into(), meta: tr("Vedi tutto").into(), mode: 2, ..Default::default() }, Act::Key("history"));
            let src: Rc<str> = tr("Ascoltati di recente").into();
            out.push(
                B {
                    kind: K::Cards,
                    value: CARD,
                    cards: recent.iter().map(|t| C { title: t.title.clone(), subtitle: t.artists.clone(), cover: t.low_thumb(), selected: t.id == self.current_id(), ..Default::default() }).collect(),
                    ..Default::default()
                },
                Act::Cards(Rc::new((0..recent.len()).map(|i| Act::Track(TrackAct { list: recent.clone(), index: i, source: src.clone(), origin: Origin::Plain, filtered: false })).collect())),
            );
        }
        if show_playlists {
            self.home_mixes(&mut out);
        }
        let followed: Vec<String> = self.lib.followed().iter().map(|f| f.id.clone()).collect();
        if !followed.is_empty() && show_tracks {
            out.section(tr("Nuove uscite per te"));
            let today = timeutil::today();
            let list = releases::for_home(&self.rel.followed_releases(&followed), timeutil::now_ms(), today.y);
            if list.is_empty() {
                out.text("", tr("Nessuna uscita recente dagli artisti che segui."));
            } else {
                let src: Rc<str> = tr("Nuove uscite").into();
                out.push(
                    B { kind: K::Cards, value: CARD, flag: true, cards: list.iter().map(|r| release_card(r, true)).collect(), ..Default::default() },
                    Act::Cards(Rc::new(list.into_iter().map(|r| Act::Release(Rc::new(r), src.clone())).collect())),
                );
            }
        }
        if show_playlists {
            let (country, local) = trends_country();
            for (title, list) in [(tr(country), local), (tr("Tendenze nel mondo"), TRENDS_GLOBAL)] {
                out.section(title);
                out.push(
                    B {
                        kind: K::Cards,
                        value: CARD,
                        cards: list
                            .iter()
                            .map(|(id, t, s)| C { title: (*t).into(), subtitle: tr(s).into(), cover: self.yt_lists.get(*id).map(|p| p.thumb.clone()).unwrap_or_default(), ..Default::default() })
                            .collect(),
                        ..Default::default()
                    },
                    Act::Cards(Rc::new(list.iter().map(|(id, t, _)| Act::Open(Target::YtList { id: (*id).into(), title: (*t).into() })).collect())),
                );
            }
        }
        if playlists.len() > 8 && show_playlists {
            out.section(tr("Le tue playlist"));
            let others: Vec<_> = playlists.iter().skip(8).collect();
            out.push(
                B { kind: K::Cards, value: CARD, cards: others.iter().map(|p| C { title: p.name.clone(), subtitle: count_label(p.count), cover: p.thumb.clone(), ..Default::default() }).collect(), ..Default::default() },
                Act::Cards(Rc::new(others.iter().map(|p| Act::Open(Target::Local(p.uid.clone()))).collect())),
            );
        }
        if recent.is_empty() && playlists.is_empty() {
            out.add(B {
                kind: K::Empty,
                title: tr("Benvenuto in Hybris").into(),
                subtitle: tr("Cerca un brano o importa una playlist pubblica da YouTube o Spotify: niente account, niente pubblicità.").into(),
                icon: Ic::None,
                ..Default::default()
            });
            out.push(B { kind: K::Buttons, flag: true, cards: vec![button(tr("Cerca un brano"), Ic::None, 0), button(tr("Importa playlist"), Ic::None, 1)], ..Default::default() }, Act::Key("welcome"));
        }
        out
    }

    fn wrapped_banners(&self, out: &mut Built) {
        let plays = self.lib.plays();
        if plays.is_empty() {
            return;
        }
        // In Home solo il Wrapped settimanale: quello annuale resta nelle Statistiche.
        let today = timeutil::today();
        let last = stats::summary(plays, &stats::range(Period::Week, -1, today), 5);
        let (s, off) = if !last.is_empty() {
            (last, -1)
        } else {
            let cur = stats::summary(plays, &stats::range(Period::Week, 0, today), 5);
            if cur.minutes < 30 {
                return;
            }
            (cur, 0)
        };
        let p = self.palette();
        out.push(
            B {
                kind: K::Banner,
                title: if off == 0 { tr("La tua settimana finora").into() } else { tr("Il tuo Wrapped settimanale").into() },
                subtitle: format!("{} · {}", s.range.label, minutes_label(s.minutes)),
                color: Some(p.cta[0]),
                color2: Some(p.cta[1]),
                flag: dark(p.cta_ink),
                ..Default::default()
            },
            Act::Story(Period::Week, off),
        );
    }

    // ------------------------------------------------------------------ Cerca

    fn build_search(&self) -> Built {
        let mut out = Built::new();
        out.fix(B::titled(K::Title, tr("Cerca")), Act::None);
        let typed = self.search.query.trim();
        // Come Android: sotto il campo, con del testo scritto, Musica o Podcast e poi i filtri
        // della musica. Sono sempre due blocchi (vuoti senza testo): il campo sta sopra il blocco 1
        // e una lista di lunghezza diversa lo ricreerebbe, togliendogli il cursore.
        let nothing = || B { kind: K::Space, ..Default::default() };
        if typed.is_empty() {
            out.fix(nothing(), Act::None);
        } else {
            out.fix(B { kind: K::Segmented, cards: vec![chip(tr("Musica"), !self.search.podcast), chip(tr("Podcast"), self.search.podcast)], ..Default::default() }, Act::Key("search-mode"));
        }
        if typed.is_empty() || self.search.podcast {
            out.fix(nothing(), Act::None);
        } else {
            let cards = SearchFilter::ALL.iter().map(|f| chip(f.label(), *f == self.search.filter)).collect();
            out.fix(B { kind: K::Chips, value: 36.0, cards, ..Default::default() }, Act::Key("search-filter"));
        }
        out.field_at = 1;
        out.field_search = true;
        out.placeholder = tr("Cosa vuoi ascoltare?").into();
        match &self.search.state {
            SearchState::Loading => out.add(B::titled(K::Loading, "")),
            SearchState::Failed(e) => out.add(B { kind: K::Empty, title: tr("Ricerca non riuscita").into(), subtitle: e.clone(), ..Default::default() }),
            // Campo vuoto: le ricerche recenti, con l'immagine di quanto cercato, se il campo è
            // attivo; altrimenti "Sfoglia tutto", i riquadri di generi e momenti.
            _ if typed.is_empty() => {
                if self.search.recents.is_empty() || !self.search.focused {
                    self.browse_all(&mut out);
                } else {
                    self.recent_searches(&mut out);
                }
            }
            SearchState::Ready(r) if r.query.trim() == typed => {
                if r.is_empty() {
                    out.add(B { kind: K::Empty, title: tr("Nessun risultato").into(), subtitle: tr("Prova con altre parole.").into(), ..Default::default() });
                } else {
                    let mut tmp = Built::new();
                    self.search_results(&mut tmp, r);
                    for (b, a) in tmp.blocks.into_iter().zip(tmp.acts) {
                        let a = remembered(&b, a);
                        out.push(b, a);
                    }
                }
            }
            // Mentre si scrive: i suggerimenti.
            _ => self.suggestions(&mut out),
        }
        out
    }

    /// Fondo del risultato principale: la tinta della copertina sulla superficie delle schede
    /// (TopResultCard di Android). Finché la copertina non c'è, superficie piena.
    fn tinted(&self, mut b: B) -> B {
        if let Some(tone) = super::model::tone(&b.cover, crate::covers::MEDIUM) {
            let p = self.palette();
            b.color = Some(p.card_tint(tone));
            b.color2 = Some(p.card_surface);
            b.flag2 = true;
        }
        b
    }

    fn recent_searches(&self, out: &mut Built) {
        let list = &self.search.recents;
        out.push(B { kind: K::Section, title: tr("Ricerche recenti").into(), meta: tr("Cancella").into(), mode: 3, ..Default::default() }, Act::Key("recent-clear"));
        for r in list {
            let inner = match r.kind {
                RecentKind::Query => Act::Search(r.id.as_str().into()),
                RecentKind::Song => {
                    let t = track_of(&r.id, &r.title, &r.artist, &r.thumb, r.duration_sec);
                    Act::Track(TrackAct { list: Rc::new(vec![t]), index: 0, source: format!("Ricerca: {}", r.title).into(), origin: Origin::Plain, filtered: false })
                }
                RecentKind::Artist => Act::Open(Target::Artist { id: r.id.clone(), name: r.title.clone() }),
                RecentKind::Album => Act::Open(Target::Album { id: r.id.clone(), title: r.title.clone() }),
                RecentKind::Playlist => Act::Open(Target::YtList { id: r.id.clone(), title: r.title.clone() }),
            };
            out.push(
                B {
                    kind: K::Browse,
                    title: r.title.clone(),
                    subtitle: r.subtitle.clone(),
                    cover: r.thumb.clone(),
                    round: r.kind == RecentKind::Artist,
                    value: 48.0,
                    mode: if !r.thumb.is_empty() { 0 } else if r.kind == RecentKind::Query { 4 } else { 3 },
                    icon: Ic::Close,
                    extra: tf!("Togli {}", r.title),
                    ..Default::default()
                },
                Act::Remember(Rc::new(r.clone()), Rc::new(inner)),
            );
        }
    }

    /// Prima le voci delle statistiche (in evidenza), poi artisti e brani di YouTube Music con
    /// immagine, poi le frasi da cercare.
    fn suggestions(&self, out: &mut Built) {
        let s = &self.search.suggest;
        for l in &s.local {
            let b = B { kind: K::Browse, title: l.title.clone(), subtitle: l.subtitle.clone(), cover: l.thumb.clone(), round: l.kind == RecentKind::Artist, current: true, ..search_row(&l.thumb) };
            let a = match l.kind {
                RecentKind::Song => {
                    let t = track_of(&l.id, &l.title, &l.artist, &l.thumb, 0);
                    let r = song_recent(&t);
                    Act::Remember(Rc::new(r), Rc::new(Act::Track(TrackAct { list: Rc::new(vec![t]), index: 0, source: format!("Ricerca: {}", l.title).into(), origin: Origin::Plain, filtered: false })))
                }
                _ => Act::Search(l.title.as_str().into()),
            };
            out.push(b, a);
        }
        for i in &s.items {
            let (b, a) = match i {
                Filtered::Song(t) => (
                    B { kind: K::Browse, title: t.title.clone(), subtitle: tf!("Brano • {}", t.artists), cover: t.low_thumb(), ..search_row(&t.low_thumb()) },
                    Act::Track(TrackAct { list: Rc::new(vec![t.clone()]), index: 0, source: format!("Ricerca: {}", t.title).into(), origin: Origin::Plain, filtered: false }),
                ),
                Filtered::Artist(x) => (
                    B { kind: K::Browse, title: x.name.clone(), subtitle: if x.subtitle.is_empty() { tr("Artista").into() } else { tf!("Artista • {}", x.subtitle) }, cover: x.thumb.clone(), round: true, ..search_row(&x.thumb) },
                    Act::Open(Target::Artist { id: x.id.clone(), name: x.name.clone() }),
                ),
                Filtered::Album(x) => (
                    B { kind: K::Browse, title: x.title.clone(), subtitle: x.subtitle.clone(), cover: x.thumb.clone(), ..search_row(&x.thumb) },
                    Act::Open(Target::Album { id: x.id.clone(), title: x.title.clone() }),
                ),
                Filtered::Playlist(x) => (
                    B { kind: K::Browse, title: x.title.clone(), subtitle: x.subtitle.clone(), cover: x.thumb.clone(), ..search_row(&x.thumb) },
                    Act::Open(Target::YtList { id: x.id.clone(), title: x.title.clone() }),
                ),
            };
            let a = remembered(&b, a);
            out.push(b, a);
        }
        for t in &s.texts {
            out.push(B { kind: K::Browse, title: t.clone(), value: 48.0, mode: 5, ..Default::default() }, Act::Search(t.as_str().into()));
        }
    }

    fn search_results(&self, out: &mut Built, r: &SearchResult) {
        let source = format!("Ricerca: {}", r.query.trim());
        let results = Rc::new(r.results.clone());
        if self.search.podcast {
            if !r.shows.is_empty() {
                out.section(tr("Programmi"));
                out.push(
                    B { kind: K::Cards, value: CARD, cards: r.shows.iter().map(|s| C { title: s.title.clone(), subtitle: s.author.clone(), cover: s.thumb.clone(), ..Default::default() }).collect(), ..Default::default() },
                    Act::Cards(Rc::new(r.shows.iter().map(|s| Act::Open(Target::Podcast(s.clone()))).collect())),
                );
            }
            if !r.episodes.is_empty() {
                out.section(tr("Puntate"));
                self.episodes_into(out, &r.episodes, &source);
            }
        } else if self.search.filter == SearchFilter::All {
            if let Some(top) = &r.top {
                out.section(tr("Risultato principale"));
                let (b, a) = match top {
                    TopResult::Artist(x) => (
                        B { kind: K::Top, title: x.name.clone(), subtitle: if x.subtitle.is_empty() { tr("Artista").into() } else { x.subtitle.clone() }, cover: x.thumb.clone(), round: true, flag: true, ..Default::default() },
                        Act::Open(Target::Artist { id: x.id.clone(), name: x.name.clone() }),
                    ),
                    TopResult::Album(x) => (
                        B { kind: K::Top, title: x.title.clone(), subtitle: x.subtitle.clone(), cover: x.thumb.clone(), flag: true, ..Default::default() },
                        Act::Open(Target::Album { id: x.id.clone(), title: x.title.clone() }),
                    ),
                    TopResult::Playlist(x) => (
                        B { kind: K::Top, title: x.title.clone(), subtitle: x.subtitle.clone(), cover: x.thumb.clone(), flag: true, ..Default::default() },
                        Act::Open(Target::YtList { id: x.id.clone(), title: x.title.clone() }),
                    ),
                    TopResult::Song(t) => {
                        let mut list = vec![t.clone()];
                        list.extend(r.results.iter().filter(|x| x.id != t.id).cloned());
                        (
                            B { kind: K::Top, title: t.title.clone(), subtitle: tf!("Brano • {}", t.artists), cover: t.low_thumb(), flag: true, current: t.id == self.current_id(), ..Default::default() },
                            Act::Track(TrackAct { list: Rc::new(list), index: 0, source: source.as_str().into(), origin: Origin::Plain, filtered: false }),
                        )
                    }
                };
                out.push(self.tinted(b), a);
            }
            if !results.is_empty() {
                out.section(if r.is_fallback { tr("Video") } else { tr("Brani") });
                let shown = if r.is_fallback { results.len() } else { results.len().min(4) };
                let mut tmp = Built::new();
                self.tracks_into(&mut tmp, &results, &source, Origin::Plain, false, false);
                for (b, a) in tmp.blocks.into_iter().zip(tmp.acts).take(shown) {
                    out.push(b, a);
                }
            }
            if !r.artists.is_empty() {
                out.section(tr("Artisti"));
                out.push(
                    B { kind: K::Cards, value: 130.0, cards: r.artists.iter().map(|a| C { title: a.name.clone(), subtitle: tr("Artista").into(), cover: a.thumb.clone(), round: true, ..Default::default() }).collect(), ..Default::default() },
                    Act::Cards(Rc::new(r.artists.iter().map(|a| Act::Open(Target::Artist { id: a.id.clone(), name: a.name.clone() })).collect())),
                );
            }
            if !r.albums.is_empty() {
                out.section(tr("Album"));
                out.push(
                    B { kind: K::Cards, value: CARD, cards: r.albums.iter().map(|a| C { title: a.title.clone(), subtitle: a.subtitle.clone(), cover: a.thumb.clone(), ..Default::default() }).collect(), ..Default::default() },
                    Act::Cards(Rc::new(r.albums.iter().map(|a| Act::Open(Target::Album { id: a.id.clone(), title: a.title.clone() })).collect())),
                );
            }
            if !r.playlists.is_empty() {
                out.section(tr("Playlist"));
                out.push(
                    B { kind: K::Cards, value: CARD, cards: r.playlists.iter().map(|p| C { title: p.title.clone(), subtitle: p.subtitle.clone(), cover: p.thumb.clone(), ..Default::default() }).collect(), ..Default::default() },
                    Act::Cards(Rc::new(r.playlists.iter().map(|p| Act::Open(Target::YtList { id: p.id.clone(), title: p.title.clone() })).collect())),
                );
            }
        } else {
            self.tracks_into(out, &results, &source, Origin::Plain, false, false);
            for a in &r.artists {
                out.push(
                    B { kind: K::Browse, title: a.name.clone(), subtitle: if a.subtitle.is_empty() { tr("Artista").into() } else { a.subtitle.clone() }, cover: a.thumb.clone(), round: true, ..Default::default() },
                    Act::Open(Target::Artist { id: a.id.clone(), name: a.name.clone() }),
                );
            }
            for a in &r.albums {
                out.push(B { kind: K::Browse, title: a.title.clone(), subtitle: a.subtitle.clone(), cover: a.thumb.clone(), ..Default::default() }, Act::Open(Target::Album { id: a.id.clone(), title: a.title.clone() }));
            }
            for p in &r.playlists {
                out.push(B { kind: K::Browse, title: p.title.clone(), subtitle: p.subtitle.clone(), cover: p.thumb.clone(), ..Default::default() }, Act::Open(Target::YtList { id: p.id.clone(), title: p.title.clone() }));
            }
        }
    }

    // ------------------------------------------------------------------ Libreria

    fn build_library(&self) -> Built {
        let mut out = Built::new();
        // Titolo corto e due azioni (LibraryScreen di Android): + e ⋮ aprono un menu (state 1).
        let menu = |title: &str, icon| C { state: 1, ..icon_card(title, icon, false) };
        out.fix(
            B { kind: K::Title, title: tr("Libreria").into(), cards: vec![menu(tr("Aggiungi"), Ic::Add), menu(tr("Altre azioni"), Ic::More)], ..Default::default() },
            Act::Key("library-title"),
        );
        let labels = [tr("Playlist"), tr("Preferiti"), tr("Offline"), tr("Podcast"), tr("I tuoi file")];
        out.fix(B { kind: K::Chips, value: 36.0, cards: labels.iter().enumerate().map(|(i, l)| chip(l, i == self.libv.section)).collect(), ..Default::default() }, Act::Key("library-section"));
        match self.libv.section {
            LIB_PLAYLISTS => {
                let (favs, offline) = (self.lib.favorites().len(), self.offline_tracks().len());
                let cols = grid_columns(self.ui.get_page_width());
                playlists_section(&mut out, &self.lib.playlists(), favs, offline, self.settings.library_grid, cols);
            }
            LIB_PODCAST => self.podcast_section(&mut out),
            LIB_FILES => self.personal_section(&mut out),
            s => {
                let (tracks, source, empty_t, empty_b) = if s == LIB_FAVORITES {
                    (self.lib.favorites(), tr("Preferiti"), tr("Nessun preferito"), tr("Tocca il cuore su un brano per salvarlo qui."))
                } else {
                    (self.offline_tracks(), tr("Brani offline"), tr("Nessun brano offline"), tr("Scarica un brano dal suo menu per ascoltarlo senza rete."))
                };
                if tracks.is_empty() {
                    out.add(B { kind: K::Empty, title: empty_t.into(), subtitle: empty_b.into(), ..Default::default() });
                    return out;
                }
                self.filtered_list(&mut out, tracks, source, &self.libv.filter, self.libv.tags_open, None, s == LIB_OFFLINE);
            }
        }
        out
    }

    /// Cronologia (HistoryScreen di Android): i brani ascoltati, dal più recente.
    fn build_history(&self, filter: &TagFilter, tags_open: bool) -> Built {
        let mut out = Built::new();
        out.back_title = tr("Cronologia").into();
        out.bar = BAR_PAGE;
        let tracks = self.lib.recent(200);
        if tracks.is_empty() {
            out.add(B { kind: K::Empty, title: tr("Cronologia vuota").into(), subtitle: tr("I brani che ascolti compariranno qui.").into(), ..Default::default() });
        } else {
            self.filtered_list(&mut out, tracks, tr("Cronologia"), filter, tags_open, None, false);
        }
        out
    }

    /// Libreria › Podcast: programmi seguiti e puntate salvate, separati dalla musica.
    fn podcast_section(&self, out: &mut Built) {
        let shows = self.lib.podcast_shows();
        let saved = self.lib.saved_episodes();
        if shows.is_empty() && saved.is_empty() {
            out.add(B {
                kind: K::Empty,
                title: tr("Nessun podcast").into(),
                subtitle: tr("Cerca un podcast (Cerca › Podcast) e tocca il cuore per seguirlo, o salva una puntata dal suo menu.").into(),
                ..Default::default()
            });
            return;
        }
        if !shows.is_empty() {
            out.section(tr("Programmi seguiti"));
            out.push(
                B { kind: K::Cards, cards: shows.iter().map(|s| C { title: s.title.clone(), subtitle: s.author.clone(), cover: s.thumb.clone(), ..Default::default() }).collect(), ..Default::default() },
                Act::Cards(Rc::new(shows.iter().map(|s| Act::Open(Target::Podcast(s.clone()))).collect())),
            );
        }
        if !saved.is_empty() {
            out.section(tr("Puntate salvate"));
            self.episodes_into(out, &saved, tr("Puntate salvate"));
        }
    }

    /// "I tuoi file": cartelle e file scelti, poi i brani (PersonalFilesSection su Android).
    fn personal_section(&self, out: &mut Built) {
        let ix = crate::personal::snapshot();
        let scanning = crate::personal::scanning();
        out.push(
            B {
                kind: K::Buttons,
                cards: vec![
                    button(tr("Cartella"), Ic::Folder, 0),
                    button(tr("File"), Ic::AudioFile, 1),
                    button(if scanning { tr("Aggiorno…") } else { tr("Aggiorna") }, Ic::Refresh, if ix.sources.is_empty() || scanning { 1 } else { 0 }),
                ],
                ..Default::default()
            },
            Act::Key("personal-add"),
        );
        if ix.sources.is_empty() {
            out.add(B {
                kind: K::Empty,
                title: tr("Nessun file tuo").into(),
                subtitle: tr("Aggiungi una cartella di musica o dei file audio (FLAC, MP3, M4A, OGG, Opus, WAV): suonano dal PC, senza rete.").into(),
                ..Default::default()
            });
            return;
        }
        out.section(tr("Cartelle e file"));
        for (i, s) in ix.sources.iter().enumerate() {
            let n = ix.entries.iter().filter(|e| e.source == s.path).count();
            let what = if s.folder { tr("Cartella") } else { tr("File") };
            out.push(
                B { kind: K::Bar, title: s.name.clone(), subtitle: format!("{what} • {} • {}", count_label(n), s.path), cards: vec![C { title: tr("Togli").into(), ..Default::default() }], ..Default::default() },
                Act::KeyN("personal-source", i),
            );
        }
        let mut tracks: Vec<Track> = ix.entries.iter().map(crate::personal::to_track).collect();
        tracks.sort_by(|a, b| a.artists.to_lowercase().cmp(&b.artists.to_lowercase()).then_with(|| a.title.to_lowercase().cmp(&b.title.to_lowercase())));
        if tracks.is_empty() {
            out.add(B {
                kind: K::Empty,
                title: if scanning { tr("Cerco i file…").into() } else { tr("Nessun file audio trovato").into() },
                subtitle: if scanning { String::new() } else { tr("Nelle cartelle scelte non ci sono file audio che il PC sa leggere.").into() },
                ..Default::default()
            });
            return;
        }
        out.section(tr("Brani"));
        self.filtered_list(out, tracks, tr("I tuoi file"), &self.libv.filter, self.libv.tags_open, None, false);
    }

    /// Filtro per tag, pulsanti e righe di una lista (filteredTracks su Android).
    fn filtered_list(&self, out: &mut Built, tracks: Vec<Track>, source: &str, filter: &TagFilter, open: bool, origin: Option<Origin>, export: bool) {
        let tagmap = self.lib.tag_map();
        let empty = BTreeSet::new();
        let total = tracks.len();
        let available = TagFilter::available(tracks.iter().map(|t| tagmap.get(&t.id).unwrap_or(&empty)), filter);
        let visible: Vec<Track> = tracks.into_iter().filter(|t| filter.matches(tagmap.get(&t.id).unwrap_or(&empty))).collect();
        out.push(tagfilter_block(&available, filter, open, visible.len(), total, true), Act::Key("tags"));
        if visible.is_empty() {
            out.add(B { kind: K::Empty, title: tr("Nessun brano con questi tag").into(), subtitle: tr("Cambia i filtri o tocca Azzera.").into(), ..Default::default() });
            return;
        }
        let filtered = filter.is_active();
        let label = if filtered { format!("{source} · {}", filter.describe()) } else { source.to_string() };
        let list = Rc::new(visible);
        self.play_buttons(out, &list, &label, filtered, true, export);
        self.tracks_into(out, &list, &label, origin.unwrap_or(Origin::Plain), filtered, false);
    }

    // ------------------------------------------------------------------ Artista

    fn build_artist(&self, a: &ArtistView) -> Built {
        let mut out = Built::new();
        out.back_title = a.name.clone();
        out.bar = BAR_DETAIL;
        let page = match &a.load {
            Load::Loading => {
                out.add(B::titled(K::Loading, ""));
                return out;
            }
            Load::Failed(e) => {
                out.push(B { kind: K::Error, title: tr("Impossibile caricare la pagina").into(), subtitle: e.clone(), ..Default::default() }, Act::Key("retry"));
                return out;
            }
            Load::Ready(p) => p,
        };
        // Con l'alone (Adattivo sfumato) dietro la foto resta il fondo sfumato della pagina.
        out.flat_top = self.palette().halo.is_none();
        out.backdrop = Some((page.image.clone(), true));
        // La foto con il nome; sotto, ascoltatori e Segui, poi Riproduci e Casuale.
        out.add(B { kind: K::Artist, title: page.name.clone(), ..Default::default() });
        out.push(
            B { kind: K::Artist, mode: 1, subtitle: page.monthly_listeners.clone(), flag: self.lib.is_following(&page.id), ..Default::default() },
            Act::Key("artist-head"),
        );
        if !page.top_songs.is_empty() {
            out.strip(self.page_cards(&page.name), Act::Key("artist-strip"));
        }
        let popular: Vec<Track> = match &a.all {
            Some(Load::Ready(all)) if a.show_all => all.iter().take(50).cloned().collect(),
            _ if a.show_all => page.top_songs.clone(),
            _ => page.top_songs.iter().take(5).cloned().collect(),
        };
        if !popular.is_empty() {
            out.section(tr("Popolari"));
            let list = Rc::new(popular);
            let tagmap = self.lib.tag_map();
            let empty = BTreeSet::new();
            let src: Rc<str> = page.name.as_str().into();
            for (i, t) in list.iter().enumerate() {
                let mut b = track_block(t, t.id == self.current_id(), self.lib.is_favorite(&t.id), tagmap.get(&t.id).unwrap_or(&empty));
                b.number = i as i32 + 1;
                if !t.plays.is_empty() {
                    b.subtitle = t.plays.clone();
                }
                out.push(b, Act::Track(TrackAct { list: list.clone(), index: i, source: src.clone(), origin: Origin::Plain, filtered: false }));
            }
            let can_expand = page.top_songs.len() > 5 || (page.all_songs.is_some() && !a.show_all);
            if can_expand || a.show_all {
                let label = if matches!(a.all, Some(Load::Loading)) {
                    tr("Caricamento…")
                } else if a.show_all {
                    tr("Mostra meno")
                } else {
                    tr("Mostra tutto")
                };
                out.push(B { kind: K::Bar, mode: 3, cards: vec![C { title: label.into(), ..Default::default() }], ..Default::default() }, Act::Key("artist-more"));
            }
        }
        let today = timeutil::today();
        let latest = releases::for_artist(&self.rel.stored(&page.id), timeutil::now_ms(), today.y);
        if !latest.is_empty() {
            out.section(tr("Ultime uscite"));
            let src: Rc<str> = page.name.as_str().into();
            out.push(
                B { kind: K::Cards, flag: true, cards: latest.iter().map(|r| release_card(r, false)).collect(), ..Default::default() },
                Act::Cards(Rc::new(latest.into_iter().map(|r| Act::Release(Rc::new(r), src.clone())).collect())),
            );
        }
        if !page.albums.is_empty() || !page.singles.is_empty() {
            out.section(tr("Discografia"));
            let singles = a.singles && !page.singles.is_empty() || page.albums.is_empty();
            let mut chips = Vec::new();
            if !page.albums.is_empty() {
                chips.push(chip(tr("Album"), !singles));
            }
            if !page.singles.is_empty() {
                chips.push(chip(tr("Singoli ed EP"), singles));
            }
            out.push(B { kind: K::Chips, cards: chips, ..Default::default() }, Act::Key("artist-disco-tab"));
            let list = if singles { &page.singles } else { &page.albums };
            out.push(
                B { kind: K::Cards, cards: list.iter().map(|x| C { title: x.title.clone(), subtitle: x.subtitle.clone(), cover: x.thumb.clone(), ..Default::default() }).collect(), ..Default::default() },
                Act::Cards(Rc::new(list.iter().map(|x| Act::Open(Target::Album { id: x.id.clone(), title: x.title.clone() })).collect())),
            );
            let more = if singles { &page.singles_more } else { &page.albums_more };
            if let Some(rf) = more {
                let label = if singles { tr("Singoli ed EP") } else { tr("Album") };
                out.push(
                    B { kind: K::Bar, mode: 3, cards: vec![C { title: tr("Mostra tutta la discografia").into(), ..Default::default() }], ..Default::default() },
                    Act::Cards(Rc::new(vec![Act::Open(Target::Disco { title: format!("{} • {label}", page.name), rf: rf.clone() })])),
                );
            }
        }
        if !page.playlists.is_empty() {
            out.section(&tf!("Con {}", page.name));
            out.push(
                B { kind: K::Cards, cards: page.playlists.iter().map(|p| C { title: p.title.clone(), subtitle: p.subtitle.clone(), cover: p.thumb.clone(), ..Default::default() }).collect(), ..Default::default() },
                Act::Cards(Rc::new(page.playlists.iter().map(|p| Act::Open(Target::YtList { id: p.id.clone(), title: p.title.clone() })).collect())),
            );
        }
        if !page.related.is_empty() {
            out.section(tr("Ai fan potrebbe piacere anche"));
            out.push(
                B { kind: K::Cards, cards: page.related.iter().map(|x| C { title: x.name.clone(), subtitle: tr("Artista").into(), cover: x.thumb.clone(), round: true, ..Default::default() }).collect(), ..Default::default() },
                Act::Cards(Rc::new(page.related.iter().map(|x| Act::Open(Target::Artist { id: x.id.clone(), name: x.name.clone() })).collect())),
            );
        }
        if !page.description.is_empty() {
            out.section(tr("Informazioni"));
            out.add(B { kind: K::About, title: page.name.clone(), meta: page.monthly_listeners.clone(), subtitle: page.description.clone(), ..Default::default() });
        }
        out
    }

    // ------------------------------------------------------------------ Album e playlist YouTube

    /// Già salvata in libreria (una playlist locale con lo stesso link).
    pub fn saved_uid(&self, url: &str) -> Option<String> {
        self.lib.playlists().into_iter().find(|p| self.lib.playlist(&p.uid).is_some_and(|b| b.source_url.as_deref() == Some(url))).map(|p| p.uid)
    }

    fn build_album(&self, id: &str, title: &str, load: &Load<crate::ytmusic::AlbumPage>) -> Built {
        let mut out = Built::new();
        out.back_title = title.to_string();
        out.bar = BAR_DETAIL;
        let page = match load {
            Load::Loading => {
                out.add(B::titled(K::Loading, ""));
                return out;
            }
            Load::Failed(e) => {
                out.push(B { kind: K::Error, title: tr("Impossibile caricare la pagina").into(), subtitle: e.clone(), ..Default::default() }, Act::Key("retry"));
                return out;
            }
            Load::Ready(p) => p,
        };
        let mut lines = Vec::new();
        header_line(&mut lines, Ic::Person, page.artist.clone(), page.artist_id.is_some() || !page.artists.is_empty());
        header_line(&mut lines, Ic::Disc, page.type_and_year.clone(), false);
        header_line(&mut lines, Ic::Note, page.info.clone(), false);
        out.backdrop = Some((page.thumb.clone(), false));
        out.push(B { kind: K::Collection, title: page.title.clone(), cover: page.thumb.clone(), cards: lines, ..Default::default() }, Act::Key("collection"));
        if page.tracks.is_empty() {
            empty_collection(&mut out, self.saved_uid(&album_url(id)));
            return out;
        }
        let mut cards = self.page_cards(&page.title);
        cards.push(self.save_card(&album_url(id)));
        out.strip(cards, Act::Key("coll-strip"));
        let list = Rc::new(page.tracks.clone());
        let first = out.blocks.len();
        self.tracks_into(&mut out, &list, &page.title, Origin::Plain, false, true);
        // Le righe di un album non hanno copertina: è quella in cima.
        for b in &mut out.blocks[first..] {
            b.flag2 = true;
        }
        out
    }

    fn build_ytlist(&self, id: &str, title: &str, load: &Load<crate::ytmusic::PlaylistPage>) -> Built {
        let mut out = Built::new();
        out.back_title = title.to_string();
        out.bar = BAR_DETAIL;
        let page = match load {
            Load::Loading => {
                out.add(B::titled(K::Loading, ""));
                return out;
            }
            Load::Failed(e) => {
                out.push(B { kind: K::Error, title: tr("Impossibile caricare la pagina").into(), subtitle: e.clone(), ..Default::default() }, Act::Key("retry"));
                return out;
            }
            Load::Ready(p) => p,
        };
        let name = if page.title.is_empty() { title.to_string() } else { page.title.clone() };
        let mut lines = Vec::new();
        header_line(&mut lines, Ic::Person, page.subtitle.clone(), false);
        header_line(&mut lines, Ic::Note, count_label(page.tracks.len()), false);
        out.backdrop = Some((page.thumb.clone(), false));
        out.push(B { kind: K::Collection, title: name.clone(), cover: page.thumb.clone(), cards: lines, ..Default::default() }, Act::Key("collection"));
        if page.tracks.is_empty() {
            empty_collection(&mut out, self.saved_uid(&playlist_url(id)));
            return out;
        }
        let mut cards = self.page_cards(&name);
        cards.push(self.save_card(&playlist_url(id)));
        out.strip(cards, Act::Key("coll-strip"));
        let list = Rc::new(page.tracks.clone());
        self.tracks_into(&mut out, &list, &name, Origin::Plain, false, false);
        out
    }

    // ------------------------------------------------------------------ Playlist locale

    /// Brani della playlist come li mostra la pagina (ordinati, cercati, filtrati per tag).
    pub fn local_visible(&self, v: &LocalView) -> (Vec<Track>, usize) {
        let all = self.lib.playlist_tracks(&v.uid);
        let total = all.len();
        if v.edit {
            return (all, total);
        }
        let state = self.lib.sort_state(&v.uid);
        let extras = self.lib.extras();
        let tagmap = self.lib.tag_map();
        let mut list = sort::sort(&all, state, &extras, &tagmap);
        if v.searching && !v.query.trim().is_empty() {
            list = sort::filter(list, &v.query, &extras);
        }
        let empty = BTreeSet::new();
        list.retain(|t| v.filter.matches(tagmap.get(&t.id).unwrap_or(&empty)));
        (list, total)
    }

    fn build_local(&self, v: &LocalView) -> Built {
        let mut out = Built::new();
        let Some(pl) = self.lib.playlist(&v.uid) else {
            out.add(B { kind: K::Empty, title: tr("Playlist non trovata").into(), subtitle: tr("Forse è stata eliminata.").into(), ..Default::default() });
            return out;
        };
        out.back_title = pl.name.clone();
        out.bar = BAR_DETAIL;
        let all = self.lib.playlist_tracks(&v.uid);
        // In cima cerca e menu (le altre azioni sono nel menu: playlist_menu in actions.rs).
        out.back_actions = Vec::new();
        if !all.is_empty() && !v.edit {
            out.back_actions.push(icon_card(tr("Cerca nella playlist"), Ic::Search, v.searching));
        }
        out.back_actions.push(icon_card(tr("Altre azioni"), Ic::More, false));
        // Barre fisse: ricerca, modifica, annulla. La selezione sta in basso.
        if v.searching && !v.edit {
            out.fix(B::new(K::Space), Act::None);
            out.field_at = 0;
            out.field_search = true;
            out.placeholder = tr("Cerca titolo, artista o album").into();
        }
        if v.edit && v.selection.is_none() {
            out.fix(
                B {
                    kind: K::Bar,
                    mode: 1,
                    title: tr("Tocca − per togliere, trascina per spostare").into(),
                    cards: vec![C { title: tr("Aggiungi brani").into(), ..Default::default() }, C { title: tr("Fine").into(), ..Default::default() }],
                    ..Default::default()
                },
                Act::Key("edit-bar"),
            );
        }
        if let Some((_, removed)) = &v.undo {
            let n = removed.len();
            out.fix(
                B { kind: K::Bar, mode: 2, title: if n == 1 { tr("1 brano rimosso").into() } else { tf!("{n} brani rimossi"; n = n) }, cards: vec![C { title: tr("Annulla").into(), ..Default::default() }, C { title: tr("Chiudi").into(), ..Default::default() }], ..Default::default() },
                Act::Key("undo-bar"),
            );
        }
        let (visible, total) = self.local_visible(v);
        let skipped = self.lib.skipped(&v.uid);
        let cover = self.lib.playlists().into_iter().find(|p| p.uid == v.uid).map(|p| p.thumb).unwrap_or_default();
        let offline = crate::store::offline_index();
        let downloaded = all.iter().filter(|t| offline.set.contains(&t.id)).count();
        if let Some(sel) = &v.selection {
            out.dock.push(selection_bar(sel, &visible, |id| self.lib.is_favorite(id)));
            out.dock_acts.push(Act::Key("selection-bar"));
        }
        out.backdrop = Some((cover.clone(), false));
        out.push(
            B {
                kind: K::Collection,
                title: pl.name.clone(),
                extra: if skipped.is_empty() { String::new() } else { skipped_title(&skipped) },
                cover,
                mode: 1,
                cards: playlist_lines(&all, downloaded, &pl.source),
                // "Aggiungi a questa playlist" solo se è vuota (le altre volte è nel menu).
                flag: total == 0,
                ..Default::default()
            },
            Act::Key("collection"),
        );
        if total == 0 {
            out.add(B { kind: K::Empty, title: tr("Playlist vuota").into(), subtitle: tr("Tocca \"Aggiungi a questa playlist\" qui sopra.").into(), ..Default::default() });
            return out;
        }
        let tagmap = self.lib.tag_map();
        let empty = BTreeSet::new();
        let available = TagFilter::available(all.iter().map(|t| tagmap.get(&t.id).unwrap_or(&empty)), &v.filter);
        let searched = v.searching && !v.query.trim().is_empty();
        let filtered = v.filter.is_active() || searched;
        let label = if v.filter.is_active() { format!("{} · {}", pl.name, v.filter.describe()) } else { pl.name.clone() };
        let list = Rc::new(visible);
        if !v.edit {
            // Ordinamento con il conteggio e il tasto dei tag (SortRow dentro TagFilterBar).
            let state = self.lib.sort_state(&v.uid);
            let count = match v.meta {
                Some((d, t)) => tf!("Album e date {d}/{t}"; d = d, t = t),
                None if filtered => tf!("{0} di {1}", list.len(), count_label(total)),
                None => count_label(total),
            };
            out.push(
                B {
                    kind: K::Sort,
                    title: state.key.label().into(),
                    icon: if state.descending { Ic::ArrowDown } else { Ic::ArrowUp },
                    meta: count,
                    flag: v.tags_open,
                    flag2: v.filter.is_active(),
                    ..Default::default()
                },
                Act::Key("sort"),
            );
            if v.tags_open || v.filter.is_active() {
                let mut tags = tagfilter_block(&available, &v.filter, v.tags_open, list.len(), total, false);
                tags.mode = 1;
                out.push(tags, Act::Key("tags"));
            }
            if v.selection.is_none() && !list.is_empty() {
                self.play_buttons(&mut out, &list, &label, filtered, true, false);
            }
        }
        if list.is_empty() {
            let body = if searched { tf!("Nessun titolo, artista o album contiene \"{0}\".", v.query.trim()) } else { tr("Cambia i filtri o tocca Azzera.").into() };
            out.add(B { kind: K::Empty, title: tr("Nessun brano trovato").into(), subtitle: body, ..Default::default() });
            return out;
        }
        let state = self.lib.sort_state(&v.uid);
        let extras = self.lib.extras();
        let grouped = !v.edit && v.selection.is_none() && !matches!(state.key, SortKey::Added | SortKey::Title);
        let mut last_group: Option<String> = None;
        let src: Rc<str> = label.as_str().into();
        for (i, t) in list.iter().enumerate() {
            if grouped {
                let g = sort::group_label(t, state.key, &extras, &tagmap);
                if g.is_some() && g != last_group {
                    out.add(B { kind: K::Text, title: g.clone().unwrap_or_default(), flag: true, value: 13.0, ..Default::default() });
                }
                last_group = g;
            }
            let mut b = track_block(t, t.id == self.current_id(), self.lib.is_favorite(&t.id), tagmap.get(&t.id).unwrap_or(&empty));
            mark_offline(&mut b, &offline.set, &t.id);
            if let Some(sel) = &v.selection {
                b.mode = 1;
                b.flag = sel.contains(&t.id);
            } else if v.edit {
                b.mode = 2;
            }
            out.push(b, Act::Track(TrackAct { list: list.clone(), index: i, source: src.clone(), origin: Origin::Local(v.uid.clone()), filtered }));
        }
        if v.selection.is_none() && !filtered {
            self.suggested_into(&mut out, v, &all);
        }
        out
    }

    /// "Brani consigliati" in fondo alla playlist: un "+" per brano, "Aggiorna" ne propone altri.
    fn suggested_into(&self, out: &mut Built, v: &LocalView, all: &[Track]) {
        if matches!(&v.suggest, Some(s) if s.is_empty()) {
            return;
        }
        out.push(
            B { kind: K::Section, title: tr("Brani consigliati").into(), subtitle: tr("In base a questa playlist").into(), meta: tr("Aggiorna").into(), mode: 1, ..Default::default() },
            Act::Key("suggested"),
        );
        let Some(list) = &v.suggest else {
            out.add(B::titled(K::Loading, ""));
            return;
        };
        let present: std::collections::HashSet<&str> = all.iter().map(|t| t.id.as_str()).collect();
        for t in list.iter().filter(|t| !present.contains(t.id.as_str())).take(super::suggest::SHOWN) {
            out.push(super::suggest::add_row(t, false), Act::Add(Rc::new(t.clone())));
        }
    }

    // ------------------------------------------------------------------ Statistiche

    fn build_stats(&self, period: Period, offset: i32) -> Built {
        let mut out = Built::new();
        out.back_title = tr("Le tue statistiche").into();
        out.bar = BAR_PAGE;
        out.fix(B { kind: K::Segmented, mode: 1, cards: Period::ALL.iter().map(|p| chip(p.label(), *p == period)).collect(), ..Default::default() }, Act::Key("stats-period"));
        let today = timeutil::today();
        let range = stats::range(period, offset, today);
        out.fix(B { kind: K::Pager, title: range.label.clone(), flag: period != Period::All, flag2: offset < 0, ..Default::default() }, Act::Key("stats-pager"));
        let s = stats::summary(self.lib.plays(), &range, 10);
        if s.is_empty() {
            out.add(B {
                kind: K::Empty,
                title: tr("Nessun ascolto in questo periodo").into(),
                subtitle: tr("Come su Spotify conta un brano ascoltato per almeno 30 secondi. I dati restano solo su questo PC.").into(),
                ..Default::default()
            });
            return out;
        }
        let cmp = comparison_short(&s);
        let mut kpis = vec![
            C { subtitle: tr("Tempo di ascolto").into(), title: minutes_label(s.minutes), note: cmp.as_ref().map(|c| c.0.clone()).unwrap_or_default(), selected: cmp.as_ref().map(|c| c.1 >= 0).unwrap_or(true), ..Default::default() },
            C { subtitle: tr("Ascolti").into(), title: num(s.plays), note: tr("brani da 30 s in su").into(), selected: true, ..Default::default() },
            C { subtitle: tr("Brani diversi").into(), title: num(s.distinct_tracks), ..Default::default() },
        ];
        let new_note = match s.new_artists {
            1 => tr("1 nuovo").to_string(),
            n if n > 1 => format!("{} nuovi", num(n)),
            _ => String::new(),
        };
        kpis.push(C { subtitle: tr("Artisti").into(), title: num(s.distinct_artists), note: new_note, selected: true, ..Default::default() });
        out.add(B { kind: K::Kpis, cards: kpis, ..Default::default() });
        if s.best_streak_days > 1 {
            out.add(B {
                kind: K::Kpis,
                flag: true,
                cards: vec![C { subtitle: tr("Serie migliore").into(), title: tf!("{} giorni di fila", s.best_streak_days), note: tr("almeno un minuto al giorno").into(), selected: true, ..Default::default() }],
                ..Default::default()
            });
        }
        let p = self.palette();
        out.push(
            B { kind: K::Banner, title: wrapped_title(&s), subtitle: tr("Guarda la storia dei tuoi ascolti").into(), color: Some(p.cta[0]), color2: Some(p.cta[1]), flag: dark(p.cta_ink), ..Default::default() },
            Act::Story(period, offset),
        );
        let bars = minute_bars(&s);
        if !bars.is_empty() {
            let hi = bars.iter().enumerate().max_by_key(|(_, b)| b.1).map(|(i, _)| i);
            out.add(B { title: tr("Minuti di ascolto").into(), ..bars_block(&bars, hi) });
        }
        let (kind, line) = stats::listener_type(s.peak_hour());
        let head = match s.peak_hour() {
            Some(h) => tf!("{kind} · picco alle {h}:00"; kind = kind, h = h),
            None => kind.to_string(),
        };
        let hours: Vec<(String, i64)> = s.by_hour.iter().enumerate().map(|(h, m)| (if h % 6 == 0 { h.to_string() } else { String::new() }, *m)).collect();
        out.add(B { title: tr("Quando ascolti").into(), meta: head, subtitle: line.into(), ..bars_block(&hours, s.peak_hour().map(|h| h as usize)) });
        if !s.top_tracks.is_empty() {
            out.section(tr("Brani più ascoltati"));
            let tracks: Vec<Track> = s.top_tracks.iter().map(|t| Track { id: t.track_id.clone(), title: t.title.clone(), artists: t.artist.clone(), thumbnail: t.thumb_url.clone(), ..Default::default() }).collect();
            let list = Rc::new(tracks);
            let src: Rc<str> = tf!("Wrapped · {}", range.fixed_label()).into();
            for (i, t) in s.top_tracks.iter().enumerate() {
                let b = B {
                    kind: K::Track,
                    title: t.title.clone(),
                    subtitle: t.artist.clone(),
                    cover: t.thumb_url.clone(),
                    number: i as i32 + 1,
                    meta: format!("{}×", t.plays),
                    current: t.track_id == self.current_id(),
                    ..Default::default()
                };
                out.push(b, Act::Track(TrackAct { list: list.clone(), index: i, source: src.clone(), origin: Origin::Plain, filtered: false }));
            }
            out.strip(vec![button(tr("Riproduci"), Ic::Play, 0), button(tr("Salva playlist"), Ic::PlaylistAdd, 2)], Act::Key("stats-top"));
        }
        if !s.top_artists.is_empty() {
            out.section(tr("Artisti più ascoltati"));
            for (i, a) in s.top_artists.iter().enumerate() {
                out.add(B {
                    kind: K::Browse,
                    title: format!("{}. {}", i + 1, a.name),
                    subtitle: tf!("{} · {} brani", minutes_label(a.listened_ms / 60_000), a.tracks),
                    cover: a.thumb_url.clone(),
                    round: true,
                    ..Default::default()
                });
            }
        }
        out
    }

    // ------------------------------------------------------------------ Impostazioni

    fn build_settings(&self) -> Built {
        let mut out = Built::new();
        out.fix(B::titled(K::Title, tr("Impostazioni")), Act::None);
        // Come SettingsScreen di Android: scheda dell'app e categorie divise in gruppi. "Riproduzione"
        // (interruzioni e risparmio energetico del telefono) su Windows non ha senso e non c'è.
        let theme_name = tr(theme::THEMES[theme::index_of(self.theme_key())].1);
        out.add(B { kind: K::Appcard, subtitle: tf!("Versione {} • Tema {theme_name}", crate::APP_VERSION; theme_name = theme_name), ..Default::default() });
        // Solo se su GitHub c'è una versione più nuova (gui/updates.rs).
        if let Some(u) = &self.upd.avail {
            out.push(
                B { kind: K::Category, title: tr("Installa nuova versione").into(), subtitle: tf!("Hybris {} è disponibile", u.version), icon: Ic::Download, ..Default::default() },
                Act::Key("update-open"),
            );
        }
        let groups: [(&str, &[(&str, &str, Ic, SettingsPage)]); 5] = [
            (
                tr("Ascolto"),
                &[
                    (tr("Audio"), tr("Qualità audio e suono"), Ic::Headphones, SettingsPage::AudioHub),
                ],
            ),
            (
                tr("Libreria e dati"),
                &[
                    (tr("Dati e spazio"), tr("Cache audio, brani offline, copertine"), Ic::Storage, SettingsPage::Storage),
                    (tr("Statistiche e privacy"), tr("Ascolti, Wrapped, stato su Discord"), Ic::Chart, SettingsPage::Privacy),
                    (tr("Backup"), tr("Manuale in un file o automatico in una cartella"), Ic::Backup, SettingsPage::BackupHub),
                ],
            ),
            (
                tr("Personalizza"),
                &[
                    (tr("Aspetto"), tr("Tema dell'app"), Ic::Theme, SettingsPage::Appearance),
                    (tr("Lingua"), tr("Lingua dell'app"), Ic::Globe, SettingsPage::Language),
                    (tr("Paese"), tr("Tendenze in Home"), Ic::Flag, SettingsPage::Country),
                    (tr("Avvio"), tr("Parte da sola quando accendi il PC"), Ic::Smart, SettingsPage::Startup),
                ],
            ),
            (tr("Dispositivi"), &[("Connect", tr("Telefono come telecomando, libreria sincronizzata in Wi-Fi"), Ic::Devices, SettingsPage::Connect)]),
            (
                "Hybris",
                &[
                    (tr("Info e diagnostica"), tr("Versione, sorgente audio, segnalazioni"), Ic::Info, SettingsPage::Info),
                ],
            ),
        ];
        for (group, cats) in groups {
            out.add(B::titled(K::Group, group));
            for (t, s, ic, page) in cats {
                out.push(B { kind: K::Category, title: (*t).into(), subtitle: (*s).into(), icon: *ic, ..Default::default() }, Act::Open(Target::Settings(*page)));
            }
        }
        // In fondo: sostieni il progetto su Ko-fi (apre il browser).
        out.add(B::titled(K::Group, tr("Supporta Hybris")));
        out.push(B { kind: K::Category, title: tr("Sostienimi su Ko-fi").into(), subtitle: tr("Hybris è gratis e senza pubblicità: un caffè aiuta a farlo crescere").into(), icon: Ic::Cup, ..Default::default() }, Act::Key("kofi"));
        out
    }

    fn build_settings_page(&self, page: SettingsPage) -> Built {
        let mut out = Built::new();
        // Categorie con più pagine: una riga per pagina, come l'elenco principale.
        let hub: &[(&str, &str, Ic, SettingsPage)] = match page {
            SettingsPage::AudioHub => &[
                (tr("Qualità audio"), tr("Streaming e download"), Ic::Headphones, SettingsPage::Quality),
                (tr("Suono"), tr("Normalizzazione, equalizzatore, crossfade"), Ic::Equalizer, SettingsPage::Sound),
            ],
            SettingsPage::BackupHub => &[
                (tr("Backup manuale"), tr("Esporta e importa la libreria in un file, gratis"), Ic::Upload, SettingsPage::Backup),
                (tr("Backup in una cartella"), tr("Automatico, nella cartella che scegli (anche sincronizzata col cloud)"), Ic::Backup, SettingsPage::Cloud),
            ],
            _ => &[],
        };
        if !hub.is_empty() {
            out.back_title = if page == SettingsPage::AudioHub { tr("Audio") } else { tr("Backup") }.into();
            for (t, s, ic, p) in hub {
                out.push(B { kind: K::Category, title: (*t).into(), subtitle: (*s).into(), icon: *ic, ..Default::default() }, Act::Open(Target::Settings(*p)));
            }
            return out;
        }
        match page {
            SettingsPage::AudioHub | SettingsPage::BackupHub => {}
            SettingsPage::Quality => {
                out.back_title = tr("Qualità audio").into();
                out.section(tr("Qualità in streaming"));
                out.text("", tr("Vale subito, anche per il brano in ascolto e per la coda. Più alta = più dati."));
                let q = self.settings.quality();
                out.push(B { kind: K::Radio, title: tr("Risparmio dati (~70 kbps)").into(), flag: q == AudioQuality::DataSaver, ..Default::default() }, Act::Key("quality-saver"));
                out.push(B { kind: K::Radio, title: tr("Alta qualità (massima disponibile)").into(), flag: q == AudioQuality::High, ..Default::default() }, Act::Key("quality-high"));
            }
            SettingsPage::Sound => {
                out.back_title = tr("Suono").into();
                let s = &self.settings;
                out.section(tr("Normalizzazione del volume"));
                out.text("", tr("Porta i brani allo stesso volume percepito, con i dati di volume di YouTube: niente salti tra un brano forte e uno piano. Abbassa i brani forti e alza poco quelli piani."));
                out.push(B { kind: K::Radio, title: tr("Accesa").into(), flag: s.normalize, ..Default::default() }, Act::Key("norm-on"));
                out.push(B { kind: K::Radio, title: tr("Spenta (volume originale)").into(), flag: !s.normalize, ..Default::default() }, Act::Key("norm-off"));
                out.section(tr("Equalizzatore"));
                out.text("", tr("10 bande, da -12 a +12 dB. Le bande alzate abbassano un po' il volume generale, così il suono non distorce."));
                out.push(B { kind: K::Radio, title: tr("Acceso").into(), flag: s.eq_on, ..Default::default() }, Act::Key("eq-on"));
                out.push(B { kind: K::Radio, title: tr("Spento").into(), flag: !s.eq_on, ..Default::default() }, Act::Key("eq-off"));
                let gains = crate::dsp::gains_from(&s.eq_gains);
                let preset = crate::dsp::preset_of(&gains);
                let mut chips: Vec<C> = crate::dsp::PRESETS
                    .iter()
                    .enumerate()
                    .map(|(i, p)| chip(tr(p.1), preset == Some(i)))
                    .collect();
                if preset.is_none() {
                    chips.push(chip(tr("Personalizzato"), true));
                }
                out.push(B { kind: K::Chips, cards: chips, ..Default::default() }, Act::Key("eq-preset"));
                let label = |f: f32| if f >= 1000.0 { format!("{}k", f / 1000.0) } else { format!("{f}") };
                let db = |g: f32| if g == 0.0 { "0".to_string() } else { format!("{g:+}") };
                out.push(
                    B {
                        kind: K::Eq,
                        flag: s.eq_on,
                        cards: crate::dsp::BANDS
                            .iter()
                            .zip(gains)
                            .map(|(f, g)| C { title: label(*f), subtitle: db(g), value: (g + crate::dsp::BAND_MAX_DB) / (2.0 * crate::dsp::BAND_MAX_DB), ..Default::default() })
                            .collect(),
                        ..Default::default()
                    },
                    Act::Key("eq-band"),
                );
                out.section(tr("AutoEQ"));
                out.text("", tr("Corregge il suono delle tue cuffie con un profilo misurato in laboratorio (progetto AutoEq, oltre 6000 modelli). Il profilo si scarica quando lo scegli e va nei cursori qui sopra."));
                if let Some(name) = self.autoeq_applied() {
                    out.push(B { kind: K::Info, title: tf!("In uso: {}", name), ..Default::default() }, Act::None);
                }
                out.push(B { kind: K::Buttons, cards: vec![button(tr("Scegli le tue cuffie"), Ic::Headphones, 1)], ..Default::default() }, Act::Key("autoeq"));
                out.section(tr("Crossfade"));
                out.text("", tr("Il brano che finisce sfuma mentre parte il successivo. Non vale per i brani molto brevi, con Ripeti brano o quando cambi brano tu."));
                let steps: Vec<C> = crate::dsp::CROSSFADE_STEPS.iter().map(|&x| chip(&if x == 0 { tr("Spento").to_string() } else { format!("{x} s") }, x == s.crossfade_s)).collect();
                out.push(B { kind: K::Chips, cards: steps, ..Default::default() }, Act::Key("crossfade"));
            }
            SettingsPage::Language => {
                out.back_title = tr("Lingua").into();
                out.text("", tr("I titoli dei brani e i nomi delle playlist restano come sono."));
                let lang = self.settings.language.as_str();
                let system = crate::i18n::LANGUAGES.iter().find(|(c, _)| *c == crate::i18n::system_language()).map(|(_, n)| *n).unwrap_or(tr("English"));
                out.push(B { kind: K::Radio, title: tf!("Lingua di Windows ({})", system), flag: lang.is_empty(), ..Default::default() }, Act::Key("lang-sys"));
                for (code, name) in crate::i18n::LANGUAGES {
                    let key = match code {
                        "it" => "lang-it",
                        "en" => "lang-en",
                        "fr" => "lang-fr",
                        _ => "lang-es",
                    };
                    out.push(B { kind: K::Radio, title: name.into(), flag: lang == code, ..Default::default() }, Act::Key(key));
                }
            }
            SettingsPage::Country => {
                out.back_title = tr("Paese").into();
                out.text("", tr("Decide quali Tendenze vedi in Home. Le Tendenze nel mondo restano sempre."));
                let cur = self.settings.country.as_str();
                let auto = COUNTRIES.iter().find(|(c, _)| *c == country_of_language(crate::i18n::current())).map(|(_, n)| tr(n)).unwrap_or_default();
                out.push(B { kind: K::Radio, title: tf!("Dalla lingua dell'app ({})", auto), flag: !COUNTRIES.iter().any(|(c, _)| *c == cur), ..Default::default() }, Act::Key("country-auto"));
                for (code, name) in COUNTRIES {
                    let key = match code {
                        "IT" => "country-IT",
                        "US" => "country-US",
                        "FR" => "country-FR",
                        _ => "country-ES",
                    };
                    out.push(B { kind: K::Radio, title: tr(name).into(), flag: cur == code, ..Default::default() }, Act::Key(key));
                }
            }
            SettingsPage::Appearance => {
                out.back_title = tr("Aspetto").into();
                // Come AppearanceSettingsSection di Android: l'interruttore, poi i temi a gruppi.
                let s = &self.settings;
                let follow = s.theme_follow_system;
                out.push(
                    B { kind: K::Toggle, title: tr("Segui il sistema").into(), subtitle: tr("Un tema di giorno e uno di notte").into(), flag: follow, ..Default::default() },
                    Act::Key("follow-system"),
                );
                // Le anteprime degli Adattivi usano il colore della copertina che suona.
                let cover = self.accent.borrow().cover();
                let groups: [(&str, &[&str]); 3] = [
                    (tr("Dalla copertina che suona"), &["adattivo_pieno", "adattivo"]),
                    (tr("Scuri"), &["scuro", "indigo", "prugna"]),
                    (tr("Chiari"), &["bianco", "rosa", "verde_chiaro"]),
                ];
                for (title, keys) in groups {
                    let mut cards = Vec::new();
                    let mut acts = Vec::new();
                    for &key in keys {
                        let i = theme::index_of(key);
                        // Seguendo il sistema sono scelti due temi: quello di giorno e quello di notte.
                        let selected = if follow { key == s.active_theme(true) || key == s.active_theme(false) } else { key == self.theme_key() };
                        cards.push(C { title: tr(theme::THEMES[i].1).into(), selected, swatch: Some(theme::palette_with(key, Some(cover))), ..Default::default() });
                        acts.push(Act::KeyN("theme", i));
                    }
                    out.push(B { kind: K::Themes, title: title.into(), cards, ..Default::default() }, Act::Cards(Rc::new(acts)));
                }
                out.section(tr("Grafica"));
                out.text("", tr("Leggera disegna con il processore; Scheda video usa la grafica del PC. Vale dal prossimo avvio."));
                let gpu = self.settings.gpu();
                out.push(B { kind: K::Radio, title: tr("Leggera (consigliata)").into(), flag: !gpu, ..Default::default() }, Act::Key("render-light"));
                out.push(B { kind: K::Radio, title: tr("Scheda video").into(), flag: gpu, ..Default::default() }, Act::Key("render-gpu"));
            }
            SettingsPage::Startup => {
                out.back_title = tr("Avvio").into();
                out.section(tr("Con il PC"));
                out.text("", tr("Se acceso, Hybris parte da solo quando accedi a Windows, già ridotto a icona: non copre quello che stai facendo. Il collegamento sul desktop si crea al primo avvio."));
                let on = crate::startup::autostart_enabled();
                out.push(B { kind: K::Radio, title: tr("Avvia Hybris con il PC").into(), flag: on, ..Default::default() }, Act::Key("autostart-on"));
                out.push(B { kind: K::Radio, title: tr("Non avviare con il PC").into(), flag: !on, ..Default::default() }, Act::Key("autostart-off"));
            }
            SettingsPage::Privacy => {
                out.back_title = tr("Statistiche e privacy").into();
                out.section(tr("Statistiche e Wrapped"));
                out.text(
                    "",
                    tr("Gli ascolti restano solo su questo PC: servono a statistiche, Wrapped e shuffle intelligente. Conta un brano ascoltato per almeno 30 secondi."),
                );
                out.add(B { kind: K::Info, title: tr("Ascolti registrati").into(), subtitle: num(self.lib.plays().len() as i64), ..Default::default() });
                out.push(B { kind: K::Buttons, cards: vec![button(tr("Azzera statistiche"), Ic::Delete, 1)], ..Default::default() }, Act::Key("stats-reset"));
                out.section(tr("Stato su Discord"));
                if crate::discord::app_id().is_some() {
                    out.text(
                        "",
                        tr("Mostra ai tuoi amici su Discord il brano che stai ascoltando, con copertina e tempo. Serve l'app Discord aperta su questo PC. In pausa lo stato sparisce dopo qualche secondo."),
                    );
                    let on = self.settings.discord;
                    out.push(B { kind: K::Radio, title: tr("Acceso").into(), flag: on, ..Default::default() }, Act::Key("discord-on"));
                    out.push(B { kind: K::Radio, title: tr("Spento").into(), flag: !on, ..Default::default() }, Act::Key("discord-off"));
                } else {
                    out.text("", tr("Non disponibile in questa versione di Hybris."));
                }
            }
            SettingsPage::Storage => {
                out.back_title = tr("Dati e spazio").into();
                let mb = |b: u64| b as f64 / (1024.0 * 1024.0);
                let limit = crate::store::limit_mb();
                let used = crate::store::cache_bytes();
                out.section(tr("Cache audio"));
                out.text("", tr("I brani ascoltati restano qui e non consumano più dati. Quando è piena si eliminano quelli ascoltati meno di recente."));
                let in_use = if limit == 0 { tr("Solo streaming: l'audio resta in RAM, sul disco non si salva niente").to_string() } else { tf!("{:.0} MB di {limit} MB", mb(used); limit = limit) };
                out.add(B { kind: K::Info, title: tr("In uso").into(), subtitle: in_use, ..Default::default() });
                let max = if limit == 0 { tr("0 MB (solo RAM)").to_string() } else { format!("{limit} MB") };
                out.add(B { kind: K::Info, title: tr("Spazio massimo").into(), subtitle: tf!("{max} · da 0 (solo RAM) a {} MB", crate::store::MAX_MB; max = max), ..Default::default() });
                out.push(
                    B {
                        kind: K::Buttons,
                        cards: vec![
                            button(tr("− Meno spazio"), Ic::None, 1),
                            button(tr("+ Più spazio"), Ic::None, 1),
                            button(tr("Svuota cache audio"), Ic::Delete, 1),
                        ],
                        ..Default::default()
                    },
                    Act::Key("cache"),
                );
                out.section(tr("Brani offline"));
                out.text("", tr("Scaricati sul PC: non contano nella cache e non vengono mai eliminati da soli. Si scaricano dal menu di un brano o selezionando i brani di una playlist."));
                let n = crate::store::offline_index().ids.len();
                out.add(B { kind: K::Info, title: tr("Occupano").into(), subtitle: tf!("{:.0} MB · {}", mb(crate::store::offline_bytes()), count_label(n)), ..Default::default() });
                out.add(B { kind: K::Info, title: tr("Cartella").into(), subtitle: crate::store::offline_dir().display().to_string(), ..Default::default() });
            }
            SettingsPage::Backup => {
                out.back_title = tr("Backup manuale").into();
                out.section(tr("File di backup"));
                out.text("", tr("Playlist, cuori, tag, ascolti e testi in un file tuo."));
                out.push(B { kind: K::Buttons, cards: vec![button(tr("Esporta"), Ic::Upload, 0), button(tr("Importa"), Ic::Download, 1)], ..Default::default() }, Act::Key("backup"));
                out.text("", tr("Importare aggiunge solo quello che manca, anche le playlist cancellate dopo il backup: non cancella niente."));
            }
            SettingsPage::Connect => {
                out.back_title = "Connect".into();
                let r = self.connect_page_rows();
                out.section(tr("Telefono e PC insieme"));
                out.text(
                    "",
                    tr("Dal telefono comandi la musica del PC (play, coda, volume, shuffle) e le playlist e i preferiti restano uguali sui due. Solo sulla rete di casa (Wi-Fi o cavo), tutto cifrato. Ogni telefono si abbina una volta con un PIN."),
                );
                if !r.available {
                    out.add(B { kind: K::Info, title: tr("Stato").into(), subtitle: tr("Non disponibile: il certificato del PC non si è potuto creare (vedi il registro in Info).").into(), ..Default::default() });
                } else {
                    out.push(B { kind: K::Radio, title: tr("Acceso").into(), flag: r.enabled, ..Default::default() }, Act::Key("connect-on"));
                    out.push(B { kind: K::Radio, title: tr("Spento (porta chiusa, il PC non si fa vedere in rete)").into(), flag: !r.enabled, ..Default::default() }, Act::Key("connect-off"));
                    let state = if !r.enabled {
                        tr("Spento").to_string()
                    } else if r.port == 0 {
                        tr("Avvio in corso…").to_string()
                    } else if r.connected > 0 {
                        tf!("In ascolto sulla porta {} · {} collegati", r.port, r.connected)
                    } else {
                        tf!("In ascolto sulla porta {} · nessun telefono collegato", r.port)
                    };
                    out.add(B { kind: K::Info, title: tr("Stato").into(), subtitle: state, ..Default::default() });
                    out.add(B { kind: K::Info, title: tr("Nome del PC").into(), subtitle: r.name.clone(), ..Default::default() });
                    if r.enabled {
                        if let Some(ip) = &r.address {
                            let addr = if r.port == crate::connect::server::PORT { ip.clone() } else { format!("{ip}:{}", r.port) };
                            out.add(B { kind: K::Info, title: tr("Indirizzo del PC").into(), subtitle: tf!("{addr} · da scrivere sul telefono solo se non trova il PC da solo"; addr = addr), ..Default::default() });
                        }
                    }
                    if r.enabled {
                        out.push(B { kind: K::Buttons, cards: vec![button(tr("Abbina un telefono"), Ic::Add, 1)], ..Default::default() }, Act::Key("connect-pair"));
                    }
                    out.section(tr("Telefoni abbinati"));
                    if r.devices.is_empty() {
                        out.text("", tr("Nessuno. Gli altri sulla stessa rete non vedono il nome di questo PC e non possono collegarsi senza il PIN."));
                    } else {
                        for (name, seen) in &r.devices {
                            out.add(B { kind: K::Info, title: name.clone(), subtitle: seen.clone(), ..Default::default() });
                        }
                        out.push(
                            B { kind: K::Buttons, cards: r.devices.iter().map(|(n, _)| button(&tf!("Rimuovi {n}"; n = n), Ic::Delete, 1)).collect(), ..Default::default() },
                            Act::Key("connect-remove"),
                        );
                    }
                    out.section(tr("Sicurezza"));
                    out.add(B { kind: K::Info, title: tr("Impronta del certificato").into(), subtitle: r.fingerprint.clone(), ..Default::default() });
                    out.text("", tr("Il telefono la fissa all'abbinamento: se un altro dispositivo si spaccia per questo PC, il collegamento viene rifiutato."));
                }
            }
            SettingsPage::Cloud => self.cloud_page(&mut out),
            SettingsPage::CloudRestore => self.cloud_restore_page(&mut out),
            SettingsPage::Info => {
                out.back_title = tr("Info e diagnostica").into();
                out.add(B { kind: K::Text, title: format!("Hybris {}", crate::APP_VERSION), subtitle: tr("Solo audio, nessun account.").into(), flag: true, value: 18.0, ..Default::default() });
                let label = if self.upd.checking { tr("Controllo…") } else { tr("Verifica aggiornamenti") };
                out.push(B { kind: K::Buttons, cards: vec![button(label, Ic::None, 1)], ..Default::default() }, Act::Key("update-check"));
                if !self.upd.manual_note.is_empty() {
                    out.add(B { kind: K::Info, title: self.upd.manual_note.clone(), ..Default::default() });
                }
                out.section(tr("Sorgente audio"));
                let src = if self.now.last_source.is_empty() { tr("Nessun brano caricato da YouTube in questa sessione.").to_string() } else { tf!("Ultimo brano da: {}", self.now.last_source) };
                out.add(B { kind: K::Info, title: tr("In ascolto").into(), subtitle: src, ..Default::default() });
                let chain: Vec<String> = self.repo.current().player_chain().iter().map(|c| c.client_name.clone()).collect();
                out.add(B { kind: K::Info, title: tr("Ordine di prova").into(), subtitle: tf!("{} › NewPipe", chain.join(" › ")), ..Default::default() });
                out.add(B { kind: K::Info, title: tr("Configurazione dei client").into(), subtitle: self.config_origin(), ..Default::default() });
                out.section(tr("Diagnostica"));
                out.add(B { kind: K::Info, title: tr("Registro").into(), subtitle: crate::diag::data_dir().join("diagnostics.log").display().to_string(), ..Default::default() });
                out.push(B { kind: K::Buttons, cards: vec![button(tr("Apri la cartella"), Ic::None, 1)], ..Default::default() }, Act::Key("open-data-dir"));
                out.section(tr("Licenze"));
                out.add(B {
                    kind: K::Info,
                    title: tr("Software libero").into(),
                    subtitle: tr("Hybris è distribuito con la licenza GNU GPL versione 3 o successiva e usa componenti di terze parti, ognuno con la sua licenza.").into(),
                    ..Default::default()
                });
                out.push(B { kind: K::Buttons, cards: vec![button(tr("Licenze open source"), Ic::None, 1)], ..Default::default() }, Act::Key("licenses"));
            }
        }
        out
    }

    pub fn config_origin(&self) -> String {
        let cfg = self.repo.state();
        if cfg.active.is_none() {
            tr("Integrata nell'app (quella remota non è ancora arrivata)").to_string()
        } else if cfg.on_trial() {
            tf!("Remota, emessa il {} (in prova)", super::date_utc(cfg.active_issued_at))
        } else {
            tf!("Remota, emessa il {}", super::date_utc(cfg.active_issued_at))
        }
    }
}

pub fn album_url(id: &str) -> String {
    format!("https://music.youtube.com/browse/{id}")
}

pub fn playlist_url(id: &str) -> String {
    format!("https://music.youtube.com/playlist?list={}", id.strip_prefix("VL").unwrap_or(id))
}

#[cfg(test)]
mod tests {
    use super::*;
    use super::super::actions::sub_act as actions_sub;
    use crate::timeutil::Date;

    fn playlists(n: usize) -> Vec<PlaylistSummary> {
        (0..n).map(|i| PlaylistSummary { uid: format!("u{i}"), name: format!("Lista {i}"), source: "local".into(), count: i, thumb: String::new() }).collect()
    }

    fn opens(a: &Act, uid: &str) -> bool {
        matches!(a, Act::Open(Target::Local(u)) if u == uid)
    }

    #[test]
    fn library_columns_follow_the_page_width() {
        // 16 ai lati e 12 tra le tessere: tre colonne da stretta, poi tessere di almeno 140 px.
        for (width, cols) in [(360.0, 3), (412.0, 3), (600.0, 3), (700.0, 4), (880.0, 5), (922.0, 5), (1280.0, 8), (1520.0, 9)] {
            assert_eq!(grid_columns(width), cols, "larghezza {width}");
        }
        // Soglia esatta: la seconda colonna entra a 244 px.
        assert_eq!((grid_columns(243.9), grid_columns(244.0)), (1, 2));
        // Larghezza non ancora nota o assurda: almeno una colonna.
        for width in [0.0, -50.0, 1.0] {
            assert_eq!(grid_columns(width), 1);
        }
        // Le tessere non scendono mai sotto i 100 px (dove ci sta almeno una colonna).
        for width in 144..2000 {
            let n = grid_columns(width as f32) as f32;
            let tile = (width as f32 - 32.0 - (n - 1.0) * 12.0) / n;
            assert!(tile >= 100.0, "{width}");
            // Pagina larga: tra 140 e 170 px circa.
            assert!(width < 780 || (140.0..=171.0).contains(&tile), "{width}: {tile}");
        }
    }

    #[test]
    fn library_grid_has_one_block_per_row_and_each_tile_keeps_its_action() {
        let pls = playlists(200);
        let mut out = Built::new();
        playlists_section(&mut out, &pls, 1, 0, true, 3);
        let rows: Vec<_> = out.blocks.iter().zip(&out.acts).skip(1).collect();
        // 202 tessere (due fisse) a tre per riga: 68 righe, l'ultima con una sola.
        assert_eq!(rows.len(), 68);
        assert!(rows.iter().all(|(b, _)| b.kind == K::LibGrid && b.number == 3 && !b.cards.is_empty() && b.cards.len() <= 3));
        assert_eq!(rows.iter().map(|(b, _)| b.cards.len()).sum::<usize>(), 202);
        assert_eq!(rows.iter().filter(|(b, _)| b.flag).count(), 1, "solo la prima riga ha il margine sopra");
        assert_eq!(out.blocks[0].kind, K::LibHead);
        assert_eq!(out.blocks[0].title, tf!("{0} playlist", 200));
        assert_eq!(out.blocks[0].icon, Ic::ListLines);
        assert!(matches!(out.acts[0], Act::Key("library-view")));
        // Prima riga: Brani preferiti, Download, la prima playlist.
        let (first, act) = rows[0];
        assert_eq!(first.cards[0].title, tr("Brani preferiti"));
        assert_eq!(first.cards[0].subtitle, count_label(1));
        assert_eq!((first.cards[0].state, first.cards[1].state, first.cards[2].state), (1, 1, 0));
        let at = |a: &Act, j| actions_sub(a.clone(), j);
        assert!(matches!(at(act, 0), Act::KeyN("library-pinned", LIB_FAVORITES)));
        assert!(matches!(at(act, 1), Act::KeyN("library-pinned", LIB_OFFLINE)));
        assert!(opens(&at(act, 2), "u0"));
        assert!(matches!(at(act, 3), Act::None), "tessera che non c'è");
        // Ogni tessera apre la sua playlist, anche l'ultima.
        let all: Vec<Act> = rows.iter().flat_map(|(b, a)| (0..b.cards.len() as i32).map(|j| at(a, j))).collect();
        assert!(all.iter().skip(2).enumerate().all(|(i, a)| opens(a, &format!("u{i}"))));
    }

    #[test]
    fn library_list_and_empty_cases() {
        let mut out = Built::new();
        playlists_section(&mut out, &playlists(2), 0, 3, false, 11);
        let kinds: Vec<_> = out.blocks.iter().map(|b| b.kind).collect();
        assert_eq!(kinds, [K::LibHead, K::Pinned, K::Pinned, K::Browse, K::Browse]);
        assert_eq!(out.blocks[0].icon, Ic::Grid);
        assert_eq!(out.blocks[2].subtitle, count_label(3));
        assert!(matches!(out.acts[1], Act::KeyN("library-pinned", LIB_FAVORITES)));
        assert!(matches!(out.acts[2], Act::KeyN("library-pinned", LIB_OFFLINE)));
        // Maniglia per riordinare e menu ⋮, come prima.
        assert!(out.blocks[3].mode == 2 && out.blocks[3].flag && opens(&out.acts[3], "u0") && opens(&out.acts[4], "u1"));
        for grid in [true, false] {
            // Niente di niente: solo il messaggio.
            let mut out = Built::new();
            playlists_section(&mut out, &[], 0, 0, grid, 3);
            assert_eq!(out.blocks.iter().map(|b| b.kind).collect::<Vec<_>>(), [K::Empty]);
            // Nessuna playlist ma un preferito: restano le tessere fisse.
            let mut out = Built::new();
            playlists_section(&mut out, &[], 1, 0, grid, 0);
            assert_eq!(out.blocks[0].title, tf!("{0} playlist", 0));
            assert_eq!(out.blocks.len(), 3, "colonne 0 vale 1: due righe da una tessera");
        }
        let mut out = Built::new();
        playlists_section(&mut out, &playlists(1), 0, 0, false, 3);
        assert_eq!(out.blocks[0].title, tr("1 playlist"));
    }

    #[test]
    fn labels_match_android() {
        assert_eq!(num(1204), "1.204");
        assert_eq!(num(999), "999");
        assert_eq!(num(-1_000_000), "-1.000.000");
        assert_eq!(minutes_label(95), "95 min");
        assert_eq!(minutes_label(190), "3 h 10 min");
        assert_eq!(minutes_label(72_240), "1.204 h");
    }

    #[test]
    fn year_bars_have_twelve_months() {
        let today = Date::new(2026, 11, 27);
        let s = stats::summary(&[], &stats::range(Period::Year, 0, today), 5);
        let bars = minute_bars(&s);
        assert_eq!(bars.len(), 12);
        assert_eq!(bars[0].0, "G");
    }

    fn song(id: &str, duration: &str) -> Track {
        Track { id: id.into(), title: id.into(), duration: duration.into(), ..Default::default() }
    }

    fn titles(cards: &[C]) -> Vec<(Ic, String)> {
        cards.iter().map(|c| (c.icon, c.title.clone())).collect()
    }

    #[test]
    fn header_lines_of_a_playlist_with_no_one_and_many_tracks() {
        // Vuota: solo il conteggio (niente durata, scaricati o provenienza locale).
        let empty = playlist_lines(&[], 0, "local");
        assert_eq!(titles(&empty), vec![(Ic::Note, count_label(0))]);
        // Un brano di 45 secondi scaricato, da YouTube.
        let one = playlist_lines(&[song("a", "0:45")], 1, "youtube");
        assert_eq!(
            titles(&one),
            vec![(Ic::Note, count_label(1)), (Ic::Clock, tf!("{0} s", 45)), (Ic::DownloadDone, tr("1 scaricato").to_string()), (Ic::Link, source_name("youtube").to_string())]
        );
        // Mille brani da 3:32, uno senza durata: la somma è "circa".
        let mut many: Vec<Track> = (0..999).map(|i| song(&i.to_string(), "3:32")).collect();
        many.push(song("x", ""));
        let lines = playlist_lines(&many, 1000, "spotify");
        let secs = 999u64 * 212;
        assert_eq!(lines[1].title, tf!("circa {0}", tf!("{0} h {1} min", secs / 3600, secs / 60 % 60)));
        assert_eq!(lines[2].title, tf!("{0} scaricati", 1000));
        assert_eq!(lines[3].icon, Ic::Link);
        // Nessuna durata nota: la riga non c'è.
        assert_eq!(duration_line(&[song("a", "")]), "");
    }

    #[test]
    fn header_line_without_text_is_left_out() {
        let mut lines = Vec::new();
        header_line(&mut lines, Ic::Person, "  ", true);
        header_line(&mut lines, Ic::Disc, "", false);
        header_line(&mut lines, Ic::Person, "Coldplay", true);
        assert_eq!(lines.len(), 1);
        assert_eq!((lines[0].title.as_str(), lines[0].state), ("Coldplay", 1));
    }

    #[test]
    fn selection_bar_keeps_every_bulk_action_in_order() {
        let list: Vec<Track> = vec![song("a", "1:00"), song("b", "1:00")];
        let none = selection_bar(&BTreeSet::new(), &list, |_| false);
        // Gli stessi indici di `selection_act`: tutti/nessuno, 9 azioni, fine.
        assert_eq!(none.cards.len(), 11);
        assert_eq!(none.title, tf!("{0} di {1}", 0, count_label(2)));
        assert_eq!(none.cards[0].title, tr("Seleziona tutti"));
        assert_eq!(none.cards[10].title, tr("Fine selezione"));
        // Senza scelta le nove azioni sono spente, ma "tutti" e "fine" no.
        assert!(none.cards[1..10].iter().all(|c| c.state == 1));
        assert_eq!((none.cards[0].state, none.cards[10].state), (0, 0));
        let icons: Vec<Ic> = none.cards[1..10].iter().map(|c| c.icon).collect();
        assert_eq!(icons, vec![Ic::Play, Ic::PlayNext, Ic::Queue, Ic::PlaylistAdd, Ic::MoveTo, Ic::Download, Ic::Heart, Ic::Tag, Ic::RemoveCircle]);
        let all: BTreeSet<String> = ["a", "b"].iter().map(|s| s.to_string()).collect();
        let full = selection_bar(&all, &list, |_| true);
        assert_eq!(full.cards[0].title, tr("Nessuno"));
        assert_eq!(full.cards[7].title, tr("Togli dai preferiti"));
        assert!(full.cards.iter().all(|c| c.state == 0));
        // Il filtro nasconde una selezione: conta solo ciò che riceveranno le azioni.
        let filtered = selection_bar(&all, &list[..1], |id| id == "a");
        assert_eq!(filtered.title, tf!("{0} di {1}", 1, count_label(1)));
        assert_eq!(filtered.cards[0].title, tr("Nessuno"));
        assert_eq!(filtered.cards[7].title, tr("Togli dai preferiti"));
        let hidden = selection_bar(&all, &[song("z", "")], |_| true);
        assert!(hidden.cards[1..10].iter().all(|c| c.state == 1));
        assert_eq!(hidden.title, tf!("{0} di {1}", 0, count_label(1)));
        // Lista vuota (filtro senza risultati): niente "Nessuno".
        assert_eq!(selection_bar(&BTreeSet::new(), &[], |_| false).cards[0].title, tr("Seleziona tutti"));
    }

    #[test]
    fn podcast_title_and_saved_empty_collection() {
        assert_eq!(podcast_name("Programma", "Playlist"), "Programma");
        assert_eq!(podcast_name("Programma", ""), "Programma");
        assert_eq!(podcast_name("Playlist", "Vero titolo"), "Vero titolo");
        assert_eq!(podcast_name("", "Vero titolo"), "Vero titolo");
        for saved in [None, Some("u1".to_owned())] {
            let mut out = Built::new();
            empty_collection(&mut out, saved.clone());
            assert_eq!(out.blocks.last().unwrap().kind, K::Empty);
            assert_eq!(opens(&out.acts[0], "u1"), saved.is_some());
            assert_eq!(out.blocks.len(), 1 + usize::from(saved.is_some()));
        }
    }

    #[test]
    fn episode_rows_show_where_you_were() {
        let mut t = song("e", "10:00");
        t.artists = "Programma".into();
        t.plays = "3 mag".into();
        let fresh = episode_block(&t, false, 0, false);
        assert_eq!((fresh.mode, fresh.value, fresh.extra.as_str()), (EPISODE, 0.0, ""));
        assert_eq!(fresh.subtitle, "Programma • 3 mag");
        let half = episode_block(&t, false, 300_000, true);
        assert!((half.value - 0.5).abs() < 0.001 && half.favorite);
        assert_eq!(half.extra, tf!("Riprende da {0}", "5:00"));
        // Posizione oltre la fine: la barra non esce; durata ignota: niente barra, resta il testo.
        assert_eq!(episode_block(&t, false, 9_000_000, false).value, 1.0);
        let unknown = episode_block(&song("u", ""), false, 61_000, false);
        assert_eq!((unknown.value, unknown.extra.is_empty()), (0.0, false));
    }
}
