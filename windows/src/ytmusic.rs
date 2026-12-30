//! Client di YouTube Music (porting di YouTubeMusicClient.kt): ricerca con i filtri, pagine
//! artista, album e playlist, radio di un brano, artisti e album di un brano, discografia.
//! Solo richieste pubbliche, nessun account.

use serde_json::{Value, json};

use crate::innertube::{InnerTube, ItError};
use crate::queue::{Track, format_duration, parse_duration};
use crate::i18n::tr;

const PAGE_ARTIST: &str = "MUSIC_PAGE_TYPE_ARTIST";
const PAGE_ALBUM: &str = "MUSIC_PAGE_TYPE_ALBUM";
const PAGE_PLAYLIST: &str = "MUSIC_PAGE_TYPE_PLAYLIST";
const PAGE_PODCAST_SHOW: &str = "MUSIC_PAGE_TYPE_PODCAST_SHOW_DETAIL_PAGE";
const PAGE_EPISODE: &str = "MUSIC_PAGE_TYPE_NON_MUSIC_AUDIO_TRACK_PAGE";
const VIDEO_EPISODE: &str = "MUSIC_VIDEO_TYPE_PODCAST_EPISODE";
/// Filtri "Podcast" e "Puntate" della ricerca di music.youtube.com.
const PARAMS_PODCASTS: &str = "EgWKAQJQAWoMEA4QChADEAQQCRAF";
const PARAMS_EPISODES: &str = "EgWKAQJIAWoMEA4QChADEAQQCRAF";
/// Rete di sicurezza contro token che non finiscono: 100 brani a pagina = 50.000 brani.
const MAX_PAGES: usize = 500;
const TYPE_LABELS: [&str; 4] = ["Brano", "Video", "Episodio", "Song"];

#[derive(Clone, Debug, Default, PartialEq)]
pub struct ArtistItem {
    pub id: String,
    pub name: String,
    pub subtitle: String,
    pub thumb: String,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct AlbumItem {
    pub id: String,
    pub title: String,
    pub subtitle: String,
    pub thumb: String,
    pub is_single: bool,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct PlaylistItem {
    pub id: String,
    pub title: String,
    pub subtitle: String,
    pub thumb: String,
}

/// Programma podcast. `id` è la playlist delle puntate (la pagina "MPSP<id>" del sito si legge
/// come playlist "VL<id>").
#[derive(Clone, Debug, Default, PartialEq, serde::Serialize, serde::Deserialize)]
pub struct PodcastItem {
    pub id: String,
    pub title: String,
    #[serde(default)]
    pub author: String,
    #[serde(default)]
    pub thumb: String,
}

/// Ricerca in modalità Podcast: programmi e puntate, niente musica.
#[derive(Clone, Debug, Default)]
pub struct PodcastResults {
    pub shows: Vec<PodcastItem>,
    pub episodes: Vec<Track>,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct BrowseRef {
    pub browse_id: String,
    pub params: Option<String>,
}

#[derive(Clone, Debug, PartialEq)]
pub enum TopResult {
    Artist(ArtistItem),
    Album(AlbumItem),
    Playlist(PlaylistItem),
    Song(Track),
}

#[derive(Clone, Debug, Default)]
pub struct SearchAll {
    pub top: Option<TopResult>,
    pub songs: Vec<Track>,
    /// I brani sono video (nessun brano di YouTube Music trovato).
    pub is_fallback: bool,
    pub artists: Vec<ArtistItem>,
    pub albums: Vec<AlbumItem>,
    pub playlists: Vec<PlaylistItem>,
}

impl SearchAll {
    pub fn is_empty(&self) -> bool {
        self.top.is_none() && self.songs.is_empty() && self.artists.is_empty() && self.albums.is_empty() && self.playlists.is_empty()
    }
}

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum SearchFilter {
    All,
    Songs,
    Artists,
    Albums,
    Playlists,
}

impl SearchFilter {
    pub const ALL: [SearchFilter; 5] = [SearchFilter::All, SearchFilter::Songs, SearchFilter::Artists, SearchFilter::Albums, SearchFilter::Playlists];

    pub fn label(self) -> &'static str {
        match self {
            SearchFilter::All => tr("Tutto"),
            SearchFilter::Songs => tr("Brani"),
            SearchFilter::Artists => tr("Artisti"),
            SearchFilter::Albums => tr("Album"),
            SearchFilter::Playlists => tr("Playlist"),
        }
    }

    /// Parametri dei filtri di music.youtube.com (gli stessi che invia il sito).
    fn params(self) -> &'static str {
        match self {
            SearchFilter::Songs => "EgWKAQIIAWoMEA4QChADEAQQCRAF",
            SearchFilter::Artists => "EgWKAQIgAWoMEA4QChADEAQQCRAF",
            SearchFilter::Albums => "EgWKAQIYAWoMEA4QChADEAQQCRAF",
            SearchFilter::Playlists => "EgeKAQQoAEABagwQDhAKEAMQBBAJEAU=",
            SearchFilter::All => "",
        }
    }
}

#[derive(Clone, Debug, PartialEq)]
pub enum Filtered {
    Song(Track),
    Artist(ArtistItem),
    Album(AlbumItem),
    Playlist(PlaylistItem),
}

/// Suggerimenti mentre si scrive: frasi da cercare e voci con immagine.
#[derive(Clone, Debug, Default)]
pub struct Suggestions {
    pub texts: Vec<String>,
    pub items: Vec<Filtered>,
}

#[derive(Clone, Debug, Default)]
pub struct ArtistPage {
    pub id: String,
    pub name: String,
    pub monthly_listeners: String,
    pub image: String,
    pub description: String,
    pub top_songs: Vec<Track>,
    pub all_songs: Option<BrowseRef>,
    pub albums: Vec<AlbumItem>,
    pub albums_more: Option<BrowseRef>,
    pub singles: Vec<AlbumItem>,
    pub singles_more: Option<BrowseRef>,
    pub playlists: Vec<PlaylistItem>,
    pub related: Vec<ArtistItem>,
}

#[derive(Clone, Debug, Default)]
pub struct AlbumPage {
    pub id: String,
    pub title: String,
    pub type_and_year: String,
    pub artist: String,
    pub artist_id: Option<String>,
    pub info: String,
    pub thumb: String,
    pub tracks: Vec<Track>,
    pub artists: Vec<ArtistItem>,
    pub grey: std::collections::HashSet<String>,
    pub upcoming: Option<crate::upcoming::Upcoming>,
    pub pending_date: bool,
    /// Apple: già uscito quel giorno (i brani grigi sono blocchi).
    pub released: Option<i64>,
    pub loaded_at: i64,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Skipped {
    pub label: String,
    pub reason: String,
    /// Quanti brani rappresenta la riga: 1 di solito, N per "N video" nascosti, 0 se non si sa.
    pub count: u32,
}

#[derive(Clone, Debug, Default)]
pub struct PlaylistPage {
    pub id: String,
    pub title: String,
    pub subtitle: String,
    pub thumb: String,
    pub tracks: Vec<Track>,
    pub skipped: Vec<Skipped>,
}

#[derive(Clone, Debug, Default)]
pub struct SongLinks {
    pub artists: Vec<ArtistItem>,
    pub album: Option<AlbumItem>,
    /// Una ricerca dei feat del titolo non è riuscita: mancano forse degli artisti, da non
    /// tenere come risposta definitiva.
    pub incomplete: bool,
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct TrackMeta {
    pub album: Option<String>,
    pub year: Option<i32>,
    pub duration_sec: u64,
}

/// Brano con gli artisti accreditati e il suo album (per riconoscere i featuring).
#[derive(Clone, Debug)]
pub struct CreditedSong {
    pub track: Track,
    pub artist_ids: Vec<String>,
    pub album_id: Option<String>,
    pub album_title: Option<String>,
    /// Campo artisti come lo dà YouTube Music, senza i feat aggiunti dal titolo.
    pub credited_artists: String,
}

#[derive(Debug)]
pub enum YtError {
    Net(ItError),
    Missing(&'static str),
}

impl std::fmt::Display for YtError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            YtError::Net(e) => write!(f, "{e}"),
            YtError::Missing(what) => write!(f, "{what}"),
        }
    }
}

impl From<ItError> for YtError {
    fn from(e: ItError) -> Self {
        YtError::Net(e)
    }
}

type R<T> = Result<T, YtError>;

// ------------------------------------------------------------------ JSON

fn get<'a>(v: &'a Value, path: &[&str]) -> Option<&'a Value> {
    let mut cur = v;
    for k in path {
        cur = cur.get(*k)?;
    }
    Some(cur)
}

fn arr(v: Option<&Value>) -> &[Value] {
    v.and_then(Value::as_array).map(Vec::as_slice).unwrap_or(&[])
}

fn str_of<'a>(v: &'a Value, k: &str) -> &'a str {
    v.get(k).and_then(Value::as_str).unwrap_or("")
}

fn runs(v: Option<&Value>) -> &[Value] {
    arr(v.and_then(|x| x.get("runs")))
}

fn runs_text(v: Option<&Value>) -> String {
    runs(v).iter().map(|r| str_of(r, "text")).collect()
}

fn page_type(nav: Option<&Value>) -> Option<&str> {
    let nav = nav?;
    if let Some(be) = nav.get("browseEndpoint") {
        return get(be, &["browseEndpointContextSupportedConfigs", "browseEndpointContextMusicConfig", "pageType"]).and_then(Value::as_str);
    }
    get(nav, &["watchEndpoint", "watchEndpointMusicSupportedConfigs", "watchEndpointMusicConfig", "musicVideoType"]).and_then(Value::as_str)
}

fn browse_ref(nav: Option<&Value>) -> Option<BrowseRef> {
    let be = nav?.get("browseEndpoint")?;
    let id = str_of(be, "browseId");
    if id.is_empty() {
        return None;
    }
    let params = str_of(be, "params");
    Some(BrowseRef { browse_id: id.into(), params: (!params.is_empty()).then(|| params.to_string()) })
}

/// Miniatura con larghezza più vicina a `prefer`.
/// Intestazione di una playlist (normale o modificabile).
fn playlist_header(two: &Value) -> Option<&Value> {
    let first = two.pointer("/tabs/0/tabRenderer/content/sectionListRenderer/contents/0")?;
    first.get("musicResponsiveHeaderRenderer").or_else(|| get(first, &["musicEditablePlaylistDetailHeaderRenderer", "header", "musicResponsiveHeaderRenderer"]))
}

fn best_thumb(container: Option<&Value>, prefer: i64) -> String {
    let Some(c) = container else { return String::new() };
    let inner = c.get("musicThumbnailRenderer").unwrap_or(c);
    let thumbs = get(inner, &["thumbnail", "thumbnails"])
        .or_else(|| get(c, &["croppedSquareThumbnailRenderer", "thumbnail", "thumbnails"]));
    arr(thumbs)
        .iter()
        .min_by_key(|t| (t.get("width").and_then(Value::as_i64).unwrap_or(prefer) - prefer).abs())
        .map(|t| str_of(t, "url").to_string())
        .unwrap_or_default()
}

/// Le copertine di YouTube Music si possono chiedere alla dimensione voluta.
pub fn resize_thumb(url: &str, size: u32) -> String {
    if url.contains("googleusercontent.com") || url.contains("ggpht.com") { crate::covers::sized_url(url, size) } else { url.to_string() }
}

fn is_single_label(subtitle: &str) -> bool {
    let first = subtitle.split(" • ").next().unwrap_or("").trim().to_lowercase();
    first == "singolo" || first == "ep" || first == "single"
}

fn make_track(id: &str, title: &str, artist: &str, duration_sec: u64, thumb: &str) -> Track {
    Track {
        id: id.into(),
        title: title.into(),
        artists: artist.into(),
        duration: format_duration(duration_sec),
        thumbnail: if thumb.is_empty() { String::new() } else { resize_thumb(thumb, 226) },
        ..Default::default()
    }
}

struct SubtitleParts {
    type_label: String,
    artists: String,
    duration_sec: u64,
    main_artist: Option<String>,
}

/// Il campo della riga che contiene tutti gli artisti con link, intero: "A, B e C" anche se C non ha
/// una pagina. Se nessun campo li contiene tutti si ricade sui nomi con link.
fn artist_field(fields: &[&str], linked: &[&str]) -> String {
    fields.iter().find(|f| linked.iter().all(|l| f.contains(l))).map(|f| f.to_string()).unwrap_or_else(|| linked.join(", "))
}

/// Separatori tra i nomi in un campo artisti (come ArtistNames.parts su Android).
static NAME_SEPARATOR: std::sync::LazyLock<regex_lite::Regex> = std::sync::LazyLock::new(|| {
    regex_lite::Regex::new(r"(?i)\s*(?:,|&|\+|/|\s(?:e|x|and|con|with|feat\.?|ft\.?|featuring)\s)\s*").expect("regex")
});
/// Gruppo di feat nel titolo: "(con X e Y)", "[feat. X]", "(ft X)", "(featuring X)".
static FEAT_GROUP: std::sync::LazyLock<regex_lite::Regex> = std::sync::LazyLock::new(|| {
    regex_lite::Regex::new(r"(?i)[(\[]\s*(?:con|feat\.?|ft\.?|featuring)\s+([^)\]]+)[)\]]").expect("regex")
});

/// Nome confrontabile: minuscolo, solo lettere e cifre ("Kid Yugi" → "kidyugi").
pub fn normalize_name(s: &str) -> String {
    s.chars().flat_map(char::to_lowercase).filter(|c| c.is_alphanumeric()).collect()
}

/// I nomi di un campo artisti: "TY1, Kid Yugi e Marracash" → TY1, Kid Yugi, Marracash.
pub fn artist_name_parts(text: &str) -> Vec<String> {
    NAME_SEPARATOR.split(text).map(str::trim).filter(|p| !normalize_name(p).is_empty()).map(String::from).collect()
}

/// Nomi nei feat del titolo: "KOPI LUWAK (con Kid Yugi e Marracash)" → Kid Yugi, Marracash. Al più 4.
pub fn featured_names(title: &str) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    for c in FEAT_GROUP.captures_iter(title) {
        for name in artist_name_parts(c.get(1).map_or("", |m| m.as_str())) {
            if !out.iter().any(|o| o.to_lowercase() == name.to_lowercase()) {
                out.push(name);
            }
        }
    }
    out.truncate(4);
    out
}

/// Aggiunge al campo artisti i feat scritti solo nel titolo ("KOPI LUWAK (con Kid Yugi e
/// Marracash)" di TY1 → "TY1, Kid Yugi e Marracash"), così si leggono anche sotto il titolo.
/// Quelli già presenti non si ripetono.
pub fn with_title_feats(title: &str, artist: &str) -> String {
    let have: std::collections::HashSet<String> = artist_name_parts(artist).iter().map(|p| normalize_name(p)).collect();
    let extra: Vec<String> = featured_names(title)
        .into_iter()
        .filter(|n| {
            let k = normalize_name(n);
            !k.is_empty() && !have.contains(&k)
        })
        .collect();
    if extra.is_empty() || artist.trim().is_empty() || artist == "Artista sconosciuto" {
        return artist.to_string();
    }
    let tail = match extra.split_last() {
        Some((last, [])) => last.clone(),
        Some((last, rest)) => format!("{} e {}", rest.join(", "), last),
        None => return artist.to_string(),
    };
    format!("{artist}, {tail}")
}

/// Artisti dei feat scritti solo nel titolo, cercati per nome: si aggiunge solo un artista con
/// esattamente quel nome, mai il "primo risultato" (meglio un feat in meno che quello sbagliato).
/// Restituisce false se una ricerca non è riuscita.
fn add_title_feat_artists(artists: &mut Vec<ArtistItem>, title: &str, search: impl Fn(&str) -> R<Vec<ArtistItem>>) -> bool {
    let mut complete = true;
    let known: std::collections::HashSet<String> = artists.iter().map(|a| normalize_name(&a.name)).collect();
    for name in featured_names(title) {
        let wanted = normalize_name(&name);
        if wanted.is_empty() || known.contains(&wanted) {
            continue;
        }
        match search(&name) {
            Ok(found) => {
                if let Some(a) = found.into_iter().find(|a| normalize_name(&a.name) == wanted) {
                    if !artists.iter().any(|x| x.id == a.id) {
                        artists.push(a);
                    }
                }
            }
            Err(_) => complete = false,
        }
    }
    complete
}

/// "Brano • The Chainsmokers e Coldplay • Memories • 4:03" → tipo, artisti, durata.
fn split_subtitle(rs: &[Value]) -> SubtitleParts {
    let texts: Vec<&str> = rs.iter().map(|r| str_of(r, "text")).collect();
    let joined: String = texts.concat();
    let fields: Vec<&str> = joined.split(" • ").map(str::trim).filter(|f| !f.is_empty()).collect();
    let type_label = fields.first().copied().unwrap_or("").to_string();
    let linked: Vec<&str> =
        rs.iter().filter(|r| page_type(r.get("navigationEndpoint")) == Some(PAGE_ARTIST)).map(|r| str_of(r, "text").trim()).collect();
    let duration_sec = fields.iter().find_map(|f| parse_duration(f)).unwrap_or(0);
    let artists = if !linked.is_empty() {
        // Il campo artisti per intero ("A, B e C"): gli artisti senza pagina (feat) non hanno link.
        artist_field(&fields[usize::from(TYPE_LABELS.contains(&type_label.as_str())).min(fields.len())..], &linked)
    } else {
        let skip = usize::from(TYPE_LABELS.contains(&type_label.as_str()));
        fields
            .iter()
            .skip(skip)
            .find(|f| parse_duration(f).is_none() && !f.contains("riproduzioni") && !f.contains("visualizzazioni"))
            .map(|f| f.to_string())
            .unwrap_or_default()
    };
    SubtitleParts { type_label, artists, duration_sec, main_artist: linked.first().map(|s| s.to_string()) }
}

enum Parsed {
    Song(Track, bool),
    /// Puntata di un podcast: ha la sua ricerca, mai tra i brani.
    Episode(Track),
    Podcast(PodcastItem),
    Artist(ArtistItem),
    Album(AlbumItem),
    Playlist(PlaylistItem),
}

fn flex_columns(r: &Value) -> Vec<Option<&Value>> {
    arr(r.get("flexColumns")).iter().map(|c| get(c, &["musicResponsiveListItemFlexColumnRenderer", "text"])).collect()
}

fn parse_list_item(r: &Value, default_artist: Option<&str>, default_thumb: &str) -> Option<Parsed> {
    let cols = flex_columns(r);
    let col0 = runs(cols.first().copied().flatten());
    let title = col0.first().map(|x| str_of(x, "text")).unwrap_or("");
    if title.trim().is_empty() {
        return None;
    }
    let second = runs(cols.get(1).copied().flatten());
    let subtitle: String = second.iter().map(|x| str_of(x, "text")).collect();
    let mut thumb = best_thumb(r.get("thumbnail"), 226);
    if thumb.is_empty() {
        thumb = default_thumb.to_string();
    }
    let video_id = r
        .get("playlistItemData")
        .map(|p| str_of(p, "videoId"))
        .filter(|s| !s.is_empty())
        .or_else(|| col0.first().and_then(|x| get(x, &["navigationEndpoint", "watchEndpoint", "videoId"])).and_then(Value::as_str))
        .filter(|s| !s.is_empty())
        // Suggerimenti di ricerca: il brano è nel navigationEndpoint della riga intera.
        .or_else(|| get(r, &["navigationEndpoint", "watchEndpoint", "videoId"]).and_then(Value::as_str).filter(|s| !s.is_empty()));
    if let Some(vid) = video_id {
        let parts = split_subtitle(second);
        let fixed = runs_text(get(r, &["fixedColumns"]).and_then(|f| f.get(0)).and_then(|f| get(f, &["musicResponsiveListItemFixedColumnRenderer", "text"])));
        let duration = parse_duration(&fixed).unwrap_or(parts.duration_sec);
        let artist = if parts.artists.is_empty() { default_artist.unwrap_or("Artista sconosciuto").to_string() } else { parts.artists.clone() };
        let video_type = col0.first().and_then(|x| get(x, &["navigationEndpoint", "watchEndpoint", "watchEndpointMusicSupportedConfigs", "watchEndpointMusicConfig", "musicVideoType"])).and_then(Value::as_str);
        let is_video = parts.type_label.eq_ignore_ascii_case("Video") || video_type == Some("MUSIC_VIDEO_TYPE_UGC");
        let plays = cols
            .iter()
            .skip(1)
            .flat_map(|c| runs_text(*c).split(" • ").map(|s| s.trim().to_string()).collect::<Vec<_>>())
            .find(|s| s.contains("riproduzioni") || s.contains("visualizzazioni"))
            .unwrap_or_default();
        // Puntata: lo dice il tipo del video, la pagina del titolo o il link al programma.
        let show = second.iter().find(|x| page_type(x.get("navigationEndpoint")) == Some(PAGE_PODCAST_SHOW));
        let title_page = col0.first().and_then(|x| page_type(x.get("navigationEndpoint")));
        if show.is_some() || title_page == Some(PAGE_EPISODE) || video_type == Some(VIDEO_EPISODE) || r.to_string().contains(VIDEO_EPISODE) {
            // Sotto il titolo: "Puntata • 23 nov • Programma". L'autore è il programma.
            let show_name = show.map(|x| str_of(x, "text").trim().to_string()).filter(|s| !s.is_empty()).or_else(|| default_artist.map(str::to_string)).unwrap_or_default();
            let date = subtitle
                .split(" • ")
                .map(str::trim)
                .find(|f| !f.is_empty() && *f != show_name && !TYPE_LABELS.contains(f) && *f != "Puntata" && parse_duration(f).is_none())
                .unwrap_or("")
                .to_string();
            let mut t = make_track(vid, title, if show_name.is_empty() { tr("Podcast") } else { &show_name }, duration, &thumb);
            t.plays = date;
            return Some(Parsed::Episode(t));
        }
        let main = parts.main_artist.clone().or_else(|| if parts.artists.is_empty() { default_artist.map(str::to_string) } else { None });
        let mut t = make_track(vid, title, &with_title_feats(title, &artist), duration, &thumb);
        t.plays = plays;
        t.main_artist = main.unwrap_or_default();
        return Some(Parsed::Song(t, is_video));
    }
    let nav = r.get("navigationEndpoint");
    let rf = browse_ref(nav)?;
    match page_type(nav) {
        Some(PAGE_ARTIST) => Some(Parsed::Artist(ArtistItem { id: rf.browse_id, name: title.into(), subtitle, thumb })),
        Some(PAGE_ALBUM) => Some(Parsed::Album(AlbumItem { id: rf.browse_id, title: title.into(), is_single: is_single_label(&subtitle), subtitle, thumb })),
        Some(PAGE_PLAYLIST) => Some(Parsed::Playlist(PlaylistItem { id: rf.browse_id, title: title.into(), subtitle, thumb })),
        // "Podcast • Autore" nella ricerca Tutto, solo "Autore" in quella dei podcast.
        Some(PAGE_PODCAST_SHOW) => Some(Parsed::Podcast(PodcastItem {
            id: rf.browse_id.strip_prefix("MPSP").unwrap_or(&rf.browse_id).to_string(),
            title: title.into(),
            author: subtitle.split(" • ").map(str::trim).filter(|s| !s.is_empty()).last().unwrap_or("").to_string(),
            thumb,
        })),
        _ => None,
    }
}

fn search_sections(v: &Value) -> &[Value] {
    arr(v.pointer("/contents/tabbedSearchResultsRenderer/tabs/0/tabRenderer/content/sectionListRenderer/contents"))
}

fn collect_list_items(sections: &[Value]) -> Vec<&Value> {
    sections
        .iter()
        .flat_map(|sec| {
            let c = sec.get("musicShelfRenderer").or_else(|| sec.get("itemSectionRenderer")).or_else(|| sec.get("musicCardShelfRenderer"));
            arr(c.and_then(|c| c.get("contents"))).iter().filter_map(|x| x.get("musicResponsiveListItemRenderer"))
        })
        .collect()
}

fn parse_top_card(card: &Value) -> Option<TopResult> {
    let title_run = runs(card.get("title")).first()?;
    let title = str_of(title_run, "text");
    let sub_runs = runs(card.get("subtitle"));
    let subtitle: String = sub_runs.iter().map(|r| str_of(r, "text")).collect();
    let thumb = best_thumb(card.get("thumbnail"), 544);
    let nav = title_run.get("navigationEndpoint");
    if let Some(vid) = nav.and_then(|n| get(n, &["watchEndpoint", "videoId"])).and_then(Value::as_str).filter(|s| !s.is_empty()) {
        // Una puntata di podcast non è un risultato musicale.
        if page_type(nav) == Some(VIDEO_EPISODE) || sub_runs.iter().any(|r| page_type(r.get("navigationEndpoint")) == Some(PAGE_PODCAST_SHOW)) {
            return None;
        }
        let parts = split_subtitle(sub_runs);
        let artist = if parts.artists.is_empty() { "Artista sconosciuto".to_string() } else { parts.artists };
        let mut t = make_track(vid, title, &with_title_feats(title, &artist), parts.duration_sec, &thumb);
        t.main_artist = parts.main_artist.unwrap_or_default();
        return Some(TopResult::Song(t));
    }
    let rf = browse_ref(nav)?;
    match page_type(nav) {
        Some(PAGE_ARTIST) => Some(TopResult::Artist(ArtistItem { id: rf.browse_id, name: title.into(), subtitle, thumb })),
        Some(PAGE_ALBUM) => Some(TopResult::Album(AlbumItem { id: rf.browse_id, title: title.into(), is_single: is_single_label(&subtitle), subtitle, thumb })),
        Some(PAGE_PLAYLIST) => Some(TopResult::Playlist(PlaylistItem { id: rf.browse_id, title: title.into(), subtitle, thumb })),
        _ => None,
    }
}

fn two_row_album(r: &Value) -> Option<AlbumItem> {
    let rf = browse_ref(r.get("navigationEndpoint"))?;
    let subtitle = runs_text(r.get("subtitle"));
    Some(AlbumItem {
        id: rf.browse_id,
        title: runs_text(r.get("title")),
        is_single: is_single_label(&subtitle),
        subtitle,
        thumb: best_thumb(r.get("thumbnailRenderer"), 300),
    })
}

fn two_row_playlist(r: &Value) -> Option<PlaylistItem> {
    let rf = browse_ref(r.get("navigationEndpoint"))?;
    Some(PlaylistItem { id: rf.browse_id, title: runs_text(r.get("title")), subtitle: runs_text(r.get("subtitle")), thumb: best_thumb(r.get("thumbnailRenderer"), 300) })
}

fn two_row_artist(r: &Value) -> Option<ArtistItem> {
    let rf = browse_ref(r.get("navigationEndpoint"))?;
    Some(ArtistItem { id: rf.browse_id, name: runs_text(r.get("title")), subtitle: runs_text(r.get("subtitle")), thumb: best_thumb(r.get("thumbnailRenderer"), 300) })
}

fn dedup_by<T, K: PartialEq>(v: Vec<T>, key: impl Fn(&T) -> K) -> Vec<T> {
    let mut out: Vec<T> = Vec::with_capacity(v.len());
    for x in v {
        if !out.iter().any(|o| key(o) == key(&x)) {
            out.push(x);
        }
    }
    out
}

/// "Artista – Titolo" di una riga di playlist, anche quando non è riproducibile.
fn list_item_label(r: &Value) -> String {
    let cols: Vec<String> = flex_columns(r).into_iter().map(|c| runs_text(c).trim().to_string()).filter(|s| !s.is_empty()).collect();
    match cols.len() {
        0 => tr("Video senza titolo").into(),
        1 => cols[0].clone(),
        _ => format!("{} – {}", cols[1], cols[0]),
    }
}

fn continuation_token(items: &[Value]) -> Option<String> {
    items
        .last()
        .and_then(|x| get(x, &["continuationItemRenderer", "continuationEndpoint", "continuationCommand", "token"]))
        .and_then(Value::as_str)
        .filter(|s| !s.is_empty())
        .map(str::to_string)
}

fn queue_panel(v: &Value) -> Vec<&Value> {
    arr(v
        .pointer("/contents/singleColumnMusicWatchNextResultsRenderer/tabbedRenderer/watchNextTabbedResultsRenderer/tabs/0/tabRenderer/content/musicQueueRenderer/content/playlistPanelRenderer/contents"))
    .iter()
    .filter_map(|x| x.get("playlistPanelVideoRenderer"))
    .collect()
}

/// Album (run con pagina album) e anno (run di 4 cifre) dalla riga "Artista • Album • 2016".
fn byline_meta(rs: &[Value], duration_sec: u64) -> TrackMeta {
    let album = rs.iter().find(|r| page_type(r.get("navigationEndpoint")) == Some(PAGE_ALBUM)).map(|r| str_of(r, "text").trim().to_string()).filter(|s| !s.is_empty());
    let year = rs
        .iter()
        .map(|r| str_of(r, "text").trim())
        .filter(|t| t.len() == 4 && (t.starts_with("19") || t.starts_with("20")) && t.bytes().all(|b| b.is_ascii_digit()))
        .last()
        .and_then(|t| t.parse().ok());
    TrackMeta { album, year, duration_sec }
}

// ------------------------------------------------------------------ Client

pub struct YtMusic<'a> {
    pub it: &'a InnerTube,
}

impl YtMusic<'_> {
    pub fn search_all(&self, query: &str) -> R<SearchAll> {
        let v = self.it.music("search", json!({"query": query}))?;
        Ok(parse_search_all(&v))
    }

    pub fn search_filtered(&self, query: &str, filter: SearchFilter) -> R<Vec<Filtered>> {
        let v = self.it.music("search", json!({"query": query, "params": filter.params()}))?;
        let items: Vec<Filtered> = collect_list_items(search_sections(&v))
            .into_iter()
            .filter_map(|r| match parse_list_item(r, None, "")? {
                Parsed::Song(t, _) => Some(Filtered::Song(t)),
                Parsed::Artist(a) => Some(Filtered::Artist(a)),
                Parsed::Album(a) => Some(Filtered::Album(a)),
                Parsed::Playlist(p) => Some(Filtered::Playlist(p)),
                Parsed::Episode(_) | Parsed::Podcast(_) => None,
            })
            .collect();
        Ok(dedup_by(items, |f| match f {
            Filtered::Song(t) => t.id.clone(),
            Filtered::Artist(a) => a.id.clone(),
            Filtered::Album(a) => a.id.clone(),
            Filtered::Playlist(p) => p.id.clone(),
        }))
    }

    /// Ricerca podcast: programmi e puntate (filtri "Podcast" e "Puntate" del sito), mai musica.
    pub fn search_podcasts(&self, query: &str) -> R<PodcastResults> {
        let shows = self.it.music("search", json!({"query": query, "params": PARAMS_PODCASTS}))?;
        let episodes = self.it.music("search", json!({"query": query, "params": PARAMS_EPISODES}))?;
        Ok(parse_podcasts(&shows, &episodes))
    }

    /// Solo brani (filtro "Brani"): importazione Spotify e ricerca di riserva.
    pub fn search_songs(&self, query: &str, max: usize) -> R<Vec<Track>> {
        Ok(self
            .search_filtered(query, SearchFilter::Songs)?
            .into_iter()
            .filter_map(|f| if let Filtered::Song(t) = f { Some(t) } else { None })
            .take(max)
            .collect())
    }

    /// Suggerimenti di YouTube Music per il testo scritto finora.
    pub fn suggestions(&self, input: &str) -> R<Suggestions> {
        let v = self.it.music("music/get_search_suggestions", json!({"input": input}))?;
        Ok(parse_suggestions(&v))
    }

    pub fn artist(&self, browse_id: &str) -> R<ArtistPage> {
        let v = self.it.music("browse", json!({"browseId": browse_id}))?;
        parse_artist(&v, browse_id)
    }

    pub fn album(&self, browse_id: &str) -> R<AlbumPage> {
        let v = self.it.music("browse", json!({"browseId": browse_id}))?;
        let mut page = parse_album(&v, browse_id, crate::timeutil::now_ms())?;
        crate::upcoming::recall(&mut page);
        Ok(page)
    }

    /// Solo la copertina di una playlist (riquadri di "Sfoglia tutto"): una richiesta, senza i brani.
    pub fn playlist_thumb(&self, browse_id: &str) -> R<String> {
        let id = if browse_id.starts_with("VL") { browse_id.to_string() } else { format!("VL{browse_id}") };
        let v = self.it.music("browse", json!({"browseId": id}))?;
        let two = v.pointer("/contents/twoColumnBrowseResultsRenderer").ok_or(YtError::Missing(tr("Playlist non disponibile")))?;
        Ok(best_thumb(playlist_header(two).and_then(|h| h.get("thumbnail")), 544))
    }

    /// Playlist di YouTube Music (browseId "VL…"), compresa "tutti i brani" di un artista.
    pub fn playlist(&self, browse_id: &str, params: Option<&str>, max_tracks: usize, mut progress: impl FnMut(&str, usize)) -> R<PlaylistPage> {
        let id = if browse_id.starts_with("VL") { browse_id.to_string() } else { format!("VL{browse_id}") };
        let mut body = json!({"browseId": id});
        if let Some(p) = params {
            body["params"] = json!(p);
        }
        let mut v = self.it.music("browse", body)?;
        if v.pointer("/contents/twoColumnBrowseResultsRenderer").is_none() && params.is_some() {
            v = self.it.music("browse", json!({"browseId": id}))?;
        }
        let two = v.pointer("/contents/twoColumnBrowseResultsRenderer").ok_or(YtError::Missing(tr("Playlist non disponibile")))?;
        let visitor = v.pointer("/responseContext/visitorData").and_then(Value::as_str).map(str::to_string);
        let header = playlist_header(two);
        let thumb = best_thumb(header.and_then(|h| h.get("thumbnail")), 544);
        let mut title = runs_text(header.and_then(|h| h.get("title")));
        if title.trim().is_empty() {
            title = tr("Playlist").into();
        }
        let first_items: Vec<Value> = arr(two.pointer("/secondaryContents/sectionListRenderer/contents"))
            .iter()
            .flat_map(|sec| arr(sec.get("musicPlaylistShelfRenderer").or_else(|| sec.get("musicShelfRenderer")).and_then(|s| s.get("contents"))).iter().cloned())
            .collect();
        let mut collected: Vec<Track> = Vec::new();
        let mut skipped: Vec<Skipped> = Vec::new();
        // Restituisce quante voci della pagina erano nuove (brani o video non disponibili).
        let take = |items: &[Value], collected: &mut Vec<Track>, skipped: &mut Vec<Skipped>, first_page: bool| -> usize {
            let mut fresh = 0;
            for r in items.iter().filter_map(|x| x.get("musicResponsiveListItemRenderer")) {
                if collected.len() >= max_tracks {
                    break;
                }
                match parse_list_item(r, None, &thumb) {
                    // Le puntate di un programma si leggono come una playlist.
                    Some(Parsed::Song(t, _) | Parsed::Episode(t)) => {
                        if collected.iter().any(|c| c.id == t.id) {
                            // Le pagine successive ripetono brani già letti: solo nella prima è un doppione vero.
                            if !first_page {
                                continue;
                            }
                            skipped.push(Skipped { label: format!("{} – {}", t.artists, t.title), reason: tr("doppione nella playlist").into(), count: 1 });
                        } else {
                            collected.push(t);
                            fresh += 1;
                        }
                    }
                    _ => {
                        skipped.push(Skipped { label: list_item_label(r), reason: tr("video non disponibile su YouTube").into(), count: 1 });
                        fresh += 1;
                    }
                }
            }
            fresh
        };
        take(&first_items, &mut collected, &mut skipped, true);
        progress(&title, collected.len());
        let mut token = continuation_token(&first_items);
        let mut pages = 0;
        while let Some(tk) = token.clone() {
            if collected.len() >= max_tracks || pages >= MAX_PAGES {
                break;
            }
            let next = self.it.music_as("browse", json!({"continuation": tk}), visitor.as_deref())?;
            let items: Vec<Value> = arr(next.get("onResponseReceivedActions"))
                .iter()
                .flat_map(|a| arr(get(a, &["appendContinuationItemsAction", "continuationItems"])).iter().cloned())
                .collect();
            if items.is_empty() {
                token = None;
                break;
            }
            // Alcune playlist (es. "Chill Tracks 2026") ripetono all'infinito l'ultima pagina con un
            // token sempre nuovo: una pagina di soli doppioni vuol dire che la playlist è finita, e
            // quei doppioni non sono della playlist.
            let before = skipped.len();
            if take(&items, &mut collected, &mut skipped, false) == 0 {
                skipped.truncate(before);
                token = None;
                break;
            }
            progress(&title, collected.len());
            let nt = continuation_token(&items);
            if nt.as_deref() == Some(tk.as_str()) {
                break;
            }
            token = nt;
            pages += 1;
        }
        // I video eliminati o privati spesso non arrivano proprio: si contano dal totale dichiarato.
        let second = runs_text(header.and_then(|h| h.get("secondSubtitle")));
        if let Some(declared) = declared_count(&second) {
            if collected.len() < max_tracks && token.is_none() {
                let hidden = declared as i64 - collected.len() as i64 - skipped.len() as i64;
                if hidden > 0 {
                    skipped.push(Skipped {
                        label: if hidden == 1 { tr("1 video").into() } else { format!("{hidden} video") },
                        reason: tr("eliminati o privati: YouTube li nasconde e non dice quali").into(),
                        count: hidden as u32,
                    });
                }
            }
        }
        let subtitle = [runs_text(header.and_then(|h| h.get("straplineTextOne"))), second].into_iter().filter(|s| !s.trim().is_empty()).collect::<Vec<_>>().join(" • ");
        Ok(PlaylistPage { id: browse_id.into(), title, subtitle, thumb, tracks: collected, skipped })
    }

    /// Radio di un brano (playlist "RDAMVM…"): brani simili, base dello shuffle intelligente e del Mix.
    pub fn radio(&self, video_id: &str) -> R<Vec<Track>> {
        let v = self.it.music("next", json!({"videoId": video_id, "playlistId": format!("RDAMVM{video_id}"), "isAudioOnly": true}))?;
        let mut out: Vec<Track> = Vec::new();
        for r in queue_panel(&v) {
            let id = str_of(r, "videoId");
            let title = runs_text(r.get("title"));
            if id.is_empty() || title.trim().is_empty() || id == video_id || out.iter().any(|t| t.id == id) {
                continue;
            }
            let byline = runs(r.get("longBylineText"));
            let linked: Vec<&str> = byline.iter().filter(|x| page_type(x.get("navigationEndpoint")) == Some(PAGE_ARTIST)).map(|x| str_of(x, "text").trim()).collect();
            let joined: String = byline.iter().map(|x| str_of(x, "text")).collect();
            let fields: Vec<&str> = joined.split(" • ").map(str::trim).filter(|f| !f.is_empty()).collect();
            let mut artist = if linked.is_empty() { String::new() } else { artist_field(&fields, &linked) };
            if artist.is_empty() {
                artist = byline.first().map(|x| str_of(x, "text").trim().to_string()).unwrap_or_default();
            }
            if artist.is_empty() {
                artist = "Artista sconosciuto".into();
            }
            let dur = parse_duration(&runs_text(r.get("lengthText"))).unwrap_or(0);
            let thumb = best_thumb(r.get("thumbnail"), 226);
            let mut t = make_track(id, &title, &with_title_feats(&title, &artist), dur, &thumb);
            t.main_artist = linked.first().map(|s| s.to_string()).unwrap_or_default();
            out.push(t);
        }
        Ok(out)
    }

    fn panel_row(&self, video_id: &str) -> R<Option<Value>> {
        let v = self.it.music("next", json!({"videoId": video_id, "isAudioOnly": true}))?;
        Ok(queue_panel(&v).into_iter().find(|r| str_of(r, "videoId") == video_id).cloned())
    }

    /// Giorno di pubblicazione su YouTube (per l'ordine delle nuove uscite).
    pub fn publish_date(&self, video_id: &str) -> R<Option<i64>> {
        let v = self.it.music("player", json!({"videoId": video_id}))?;
        let mf = v.pointer("/microformat/microformatDataRenderer");
        let text = mf.and_then(|m| m.get("publishDate").or_else(|| m.get("uploadDate"))).and_then(Value::as_str);
        Ok(text.and_then(crate::releases::parse_date))
    }

    /// Album, anno e durata di un brano (ordinamenti e durate a 0).
    pub fn track_meta(&self, video_id: &str) -> R<Option<TrackMeta>> {
        Ok(self.panel_row(video_id)?.map(|r| byline_meta(runs(r.get("longBylineText")), parse_duration(&runs_text(r.get("lengthText"))).unwrap_or(0))))
    }

    /// Artisti (con il loro canale) e album di un brano.
    pub fn song_links(&self, video_id: &str) -> R<SongLinks> {
        // Per un videoclip YouTube Music mette in cima il brano corrispondente, con il suo album
        // (Android 1.24): senza la riga con lo stesso ID si usa la prima.
        let v = self.it.music("next", json!({"videoId": video_id, "isAudioOnly": true}))?;
        let panel = queue_panel(&v);
        let Some(r) = panel.iter().find(|r| str_of(r, "videoId") == video_id).or_else(|| panel.first()).cloned() else { return Ok(SongLinks::default()) };
        let rs = runs(r.get("longBylineText"));
        let artists = dedup_by(
            rs.iter()
                .filter(|x| page_type(x.get("navigationEndpoint")) == Some(PAGE_ARTIST))
                .filter_map(|x| browse_ref(x.get("navigationEndpoint")).map(|rf| ArtistItem { id: rf.browse_id, name: str_of(x, "text").trim().into(), ..Default::default() }))
                .collect(),
            |a| a.id.clone(),
        );
        let album = rs
            .iter()
            .find(|x| page_type(x.get("navigationEndpoint")) == Some(PAGE_ALBUM))
            .and_then(|x| browse_ref(x.get("navigationEndpoint")).map(|rf| AlbumItem { id: rf.browse_id, title: str_of(x, "text").trim().into(), ..Default::default() }));
        Ok(SongLinks { artists, album, incomplete: false })
    }

    /// Come [song_links], ma pronto da mostrare: foto degli artisti, copertina dell'album e,
    /// se il brano è un videoclip senza album collegato, l'album trovato cercando il brano.
    /// Le richieste in più falliscono in silenzio: il pannello mostra comunque quello che ha.
    pub fn song_links_full(&self, track: &crate::queue::Track, swapped: Option<String>) -> R<SongLinks> {
        let mut l = self.song_links(&track.id)?;
        if l.album.is_none() && !track.title.is_empty() {
            // Videoclip (es. No Kizzy): l'album del brano corrispondente. Prima quello già scelto
            // per l'audio, poi la stessa scelta dello scambio video → brano sui risultati.
            let song_id = swapped.filter(|id| id != &track.id).or_else(|| {
                let q = format!("{} {}", track.title, track.artists);
                let found = self.search_songs(&q, 10).ok()?;
                let info = crate::songswap::VideoInfo {
                    kind: "MUSIC_VIDEO_TYPE_OMV".into(),
                    title: track.title.clone(),
                    author: track.artists.clone(),
                    length_sec: track.duration_sec(),
                    thumb: None,
                };
                crate::songswap::pick_song(&info, &found, &track.id).map(|t| t.id.clone())
            });
            if let Some(song_id) = song_id {
                {
                    if let Ok(other) = self.song_links(&song_id) {
                        l.album = other.album;
                        // Gli artisti del brano valgono più di quelli del video: nel video di
                        // "STRESSATA" YouTube collega "Mia" a un altro canale con lo stesso nome.
                        l.artists = prefer_song(std::mem::take(&mut l.artists), other.artists);
                    }
                }
            }
        }
        // Feat scritti solo nel titolo ("(con X e Y)"): si aggiungono se esiste un artista con
        // esattamente quel nome. Se una ricerca fallisce la risposta non è definitiva.
        let complete = add_title_feat_artists(&mut l.artists, &track.title, |name| {
            Ok(self.search_filtered(name, SearchFilter::Artists)?.into_iter().filter_map(|f| if let Filtered::Artist(a) = f { Some(a) } else { None }).collect())
        });
        l.incomplete = !complete;
        for a in l.artists.iter_mut().filter(|a| a.thumb.is_empty()) {
            if let Ok(page) = self.artist(&a.id) {
                a.thumb = page.image;
            }
        }
        if let Some(al) = l.album.as_mut().filter(|al| al.thumb.is_empty()) {
            if let Ok(page) = self.album(&al.id) {
                al.thumb = page.thumb;
                if al.subtitle.is_empty() && !page.type_and_year.is_empty() {
                    al.subtitle = page.type_and_year;
                }
            }
        }
        Ok(l)
    }

    /// Discografia completa (pulsante "Mostra tutta la discografia").
    pub fn discography(&self, rf: &BrowseRef) -> R<Vec<AlbumItem>> {
        let mut body = json!({"browseId": rf.browse_id});
        if let Some(p) = &rf.params {
            body["params"] = json!(p);
        }
        let v = self.it.music("browse", body)?;
        let items: Vec<AlbumItem> = arr(v.pointer("/contents/singleColumnBrowseResultsRenderer/tabs/0/tabRenderer/content/sectionListRenderer/contents"))
            .iter()
            .flat_map(|s| arr(get(s, &["gridRenderer", "items"])).iter())
            .filter_map(|x| x.get("musicTwoRowItemRenderer"))
            .filter_map(two_row_album)
            .collect();
        Ok(dedup_by(items, |a| a.id.clone()))
    }

    /// Prima pagina di "tutti i brani" di un artista con gli artisti accreditati (featuring).
    pub fn artist_credits(&self, rf: &BrowseRef) -> R<Vec<CreditedSong>> {
        let mut body = json!({"browseId": rf.browse_id});
        if let Some(p) = &rf.params {
            body["params"] = json!(p);
        }
        let v = self.it.music("browse", body)?;
        let mut rows = Vec::new();
        fn walk<'a>(e: &'a Value, rows: &mut Vec<&'a Value>) {
            match e {
                Value::Object(m) => {
                    if let Some(r) = m.get("musicResponsiveListItemRenderer") {
                        rows.push(r);
                    } else {
                        m.values().for_each(|x| walk(x, rows));
                    }
                }
                Value::Array(a) => a.iter().for_each(|x| walk(x, rows)),
                _ => {}
            }
        }
        if let Some(c) = v.get("contents") {
            walk(c, &mut rows);
        }
        let out: Vec<CreditedSong> = rows.into_iter().filter_map(|r| credited_song(r, 2)).collect();
        Ok(dedup_by(out, |c| c.track.id.clone()))
    }

    /// Brani di una ricerca (filtro "Brani") con gli artisti accreditati e l'album: per trovare i
    /// feat scritti solo nel titolo, che YouTube Music non accredita all'artista citato.
    pub fn search_song_credits(&self, query: &str) -> R<Vec<CreditedSong>> {
        let v = self.it.music("search", json!({"query": query, "params": SearchFilter::Songs.params()}))?;
        let out: Vec<CreditedSong> = collect_list_items(search_sections(&v)).into_iter().filter_map(|r| credited_song(r, 1)).collect();
        Ok(dedup_by(out, |c| c.track.id.clone()))
    }
}

/// Riga di un brano con i canali degli artisti accreditati; l'album si cerca dalla colonna
/// `album_from` in poi (2 in "tutti i brani" dell'artista, 1 nei risultati di ricerca).
fn credited_song(r: &Value, album_from: usize) -> Option<CreditedSong> {
    let Some(Parsed::Song(track, _)) = parse_list_item(r, None, "") else { return None };
    let cols = flex_columns(r);
    let second = runs(cols.get(1).copied().flatten());
    let artist_ids = second
        .iter()
        .filter(|x| page_type(x.get("navigationEndpoint")) == Some(PAGE_ARTIST))
        .filter_map(|x| browse_ref(x.get("navigationEndpoint")).map(|b| b.browse_id))
        .collect();
    let album_run = cols.iter().skip(album_from).flat_map(|c| runs(*c).iter()).find(|x| page_type(x.get("navigationEndpoint")) == Some(PAGE_ALBUM));
    Some(CreditedSong {
        track,
        artist_ids,
        album_id: album_run.and_then(|x| browse_ref(x.get("navigationEndpoint")).map(|b| b.browse_id)),
        album_title: album_run.map(|x| str_of(x, "text").to_string()).filter(|s| !s.is_empty()),
        credited_artists: split_subtitle(second).artists,
    })
}

fn declared_count(s: &str) -> Option<u64> {
    let re = regex_lite::Regex::new(r"(?i)(\d[\d.,]*)\s+(?:tracce|brani|tracks|songs)").ok()?;
    let c = re.captures(s)?;
    c.get(1)?.as_str().chars().filter(char::is_ascii_digit).collect::<String>().parse().ok()
}

pub fn parse_suggestions(v: &Value) -> Suggestions {
    let mut out = Suggestions::default();
    for sec in arr(v.get("contents")) {
        for c in arr(get(sec, &["searchSuggestionsSectionRenderer", "contents"])) {
            if let Some(s) = c.get("searchSuggestionRenderer") {
                let q = get(s, &["navigationEndpoint", "searchEndpoint", "query"])
                    .and_then(Value::as_str)
                    .map(str::to_string)
                    .unwrap_or_else(|| runs_text(s.get("suggestion")));
                if !q.trim().is_empty() && !out.texts.contains(&q) {
                    out.texts.push(q);
                }
            } else if let Some(r) = c.get("musicResponsiveListItemRenderer") {
                if let Some(p) = parse_list_item(r, None, "") {
                    out.items.push(match p {
                        Parsed::Song(t, _) => Filtered::Song(t),
                        Parsed::Artist(a) => Filtered::Artist(a),
                        Parsed::Album(a) => Filtered::Album(a),
                        Parsed::Playlist(p) => Filtered::Playlist(p),
                        // Suggerimenti della ricerca musicale: niente podcast.
                        Parsed::Episode(_) | Parsed::Podcast(_) => continue,
                    });
                }
            }
        }
    }
    out
}

pub fn parse_podcasts(shows: &Value, episodes: &Value) -> PodcastResults {
    let shows = collect_list_items(search_sections(shows)).into_iter().filter_map(|r| if let Some(Parsed::Podcast(p)) = parse_list_item(r, None, "") { Some(p) } else { None }).collect();
    let episodes = collect_list_items(search_sections(episodes)).into_iter().filter_map(|r| if let Some(Parsed::Episode(t)) = parse_list_item(r, None, "") { Some(t) } else { None }).collect();
    PodcastResults { shows: dedup_by(shows, |p: &PodcastItem| p.id.clone()), episodes: dedup_by(episodes, |t: &Track| t.id.clone()) }
}

pub fn parse_search_all(v: &Value) -> SearchAll {
    let sections = search_sections(v);
    let mut top = None;
    for sec in sections {
        if let Some(card) = sec.get("musicCardShelfRenderer") {
            if top.is_none() {
                top = parse_top_card(card);
            }
        }
    }
    let (mut songs, mut videos, mut artists, mut albums, mut playlists) = (vec![], vec![], vec![], vec![], vec![]);
    for r in collect_list_items(sections) {
        match parse_list_item(r, None, "") {
            Some(Parsed::Song(t, true)) => videos.push(t),
            Some(Parsed::Song(t, false)) => songs.push(t),
            Some(Parsed::Artist(a)) => artists.push(a),
            Some(Parsed::Album(a)) => albums.push(a),
            Some(Parsed::Playlist(p)) => playlists.push(p),
            // Le puntate e i programmi hanno la loro ricerca: qui solo musica.
            Some(Parsed::Episode(_) | Parsed::Podcast(_)) | None => {}
        }
    }
    let (top_artist_id, top_artist_name) = match &top {
        Some(TopResult::Artist(a)) => (Some(a.id.clone()), Some(a.name.clone())),
        _ => (None, None),
    };
    // I brani dentro la scheda dell'artista non riportano l'artista: è quello della scheda.
    if let Some(name) = &top_artist_name {
        for s in songs.iter_mut().filter(|s| s.artists == "Artista sconosciuto") {
            s.artists = name.clone();
            s.main_artist = name.clone();
        }
    }
    let is_fallback = songs.is_empty() && !videos.is_empty();
    let list = if songs.is_empty() { videos } else { songs };
    let mut songs = dedup_by(list, |t| t.id.clone());
    songs.truncate(10);
    SearchAll {
        top,
        songs,
        is_fallback,
        artists: dedup_by(artists, |a| a.id.clone()).into_iter().filter(|a| Some(&a.id) != top_artist_id.as_ref()).collect(),
        albums: dedup_by(albums, |a| a.id.clone()),
        playlists: dedup_by(playlists, |p| p.id.clone()),
    }
}

fn parse_artist(v: &Value, browse_id: &str) -> R<ArtistPage> {
    let header = v
        .get("header")
        .and_then(|h| h.get("musicImmersiveHeaderRenderer").or_else(|| h.get("musicVisualHeaderRenderer")))
        .ok_or(YtError::Missing(tr("Pagina artista non disponibile")))?;
    let mut p = ArtistPage { id: browse_id.into(), ..Default::default() };
    p.name = runs_text(header.get("title"));
    if p.name.trim().is_empty() {
        p.name = tr("Artista").into();
    }
    p.monthly_listeners = runs_text(header.get("monthlyListenerCount"));
    p.image = best_thumb(header.get("thumbnail"), 1080);
    if p.image.is_empty() {
        p.image = best_thumb(header.get("foregroundThumbnail"), 1080);
    }
    p.description = runs_text(header.get("description"));
    for sec in arr(v.pointer("/contents/singleColumnBrowseResultsRenderer/tabs/0/tabRenderer/content/sectionListRenderer/contents")) {
        if let Some(shelf) = sec.get("musicShelfRenderer") {
            if p.top_songs.is_empty() {
                p.top_songs = arr(shelf.get("contents"))
                    .iter()
                    .filter_map(|x| x.get("musicResponsiveListItemRenderer"))
                    .filter_map(|r| if let Some(Parsed::Song(t, _)) = parse_list_item(r, Some(&p.name), "") { Some(t) } else { None })
                    .collect();
                p.all_songs = browse_ref(shelf.get("bottomEndpoint")).or_else(|| browse_ref(runs(shelf.get("title")).first().and_then(|r| r.get("navigationEndpoint"))));
            }
        }
        if let Some(car) = sec.get("musicCarouselShelfRenderer") {
            let more = browse_ref(get(car, &["header", "musicCarouselShelfBasicHeaderRenderer", "moreContentButton", "buttonRenderer", "navigationEndpoint"]));
            let cards: Vec<&Value> = arr(car.get("contents")).iter().filter_map(|x| x.get("musicTwoRowItemRenderer")).collect();
            match page_type(cards.first().and_then(|c| c.get("navigationEndpoint"))) {
                Some(PAGE_ALBUM) => {
                    let parsed: Vec<AlbumItem> = cards.iter().filter_map(|c| two_row_album(c)).collect();
                    let singles = parsed.iter().filter(|a| a.is_single).count();
                    if singles * 2 > parsed.len() {
                        p.singles.extend(parsed);
                        if p.singles_more.is_none() {
                            p.singles_more = more;
                        }
                    } else {
                        p.albums.extend(parsed);
                        if p.albums_more.is_none() {
                            p.albums_more = more;
                        }
                    }
                }
                Some(PAGE_PLAYLIST) => p.playlists.extend(cards.iter().filter_map(|c| two_row_playlist(c))),
                Some(PAGE_ARTIST) => p.related.extend(cards.iter().filter_map(|c| two_row_artist(c))),
                _ => {}
            }
        }
        if let Some(d) = sec.get("musicDescriptionShelfRenderer") {
            if p.description.trim().is_empty() {
                p.description = runs_text(d.get("description"));
            }
        }
    }
    p.albums = dedup_by(p.albums, |a| a.id.clone());
    p.singles = dedup_by(p.singles, |a| a.id.clone());
    p.playlists = dedup_by(p.playlists, |a| a.id.clone());
    p.related = dedup_by(p.related, |a| a.id.clone());
    Ok(p)
}

fn parse_album(v: &Value, browse_id: &str, now: i64) -> R<AlbumPage> {
    let tab = v.pointer("/contents/twoColumnBrowseResultsRenderer").ok_or(YtError::Missing(tr("Album non disponibile")))?;
    let header = tab
        .pointer("/tabs/0/tabRenderer/content/sectionListRenderer/contents/0/musicResponsiveHeaderRenderer")
        .ok_or(YtError::Missing(tr("Album non disponibile")))?;
    let strap = header.get("straplineTextOne");
    let mut artist = runs_text(strap);
    if artist.trim().is_empty() {
        artist = "Artista sconosciuto".into();
    }
    let artist_id = runs(strap).iter().find_map(|r| browse_ref(r.get("navigationEndpoint")).map(|b| b.browse_id));
    let thumb = best_thumb(header.get("thumbnail"), 544);
    let mut grey = std::collections::HashSet::new();
    let tracks: Vec<Track> = arr(tab.pointer("/secondaryContents/sectionListRenderer/contents"))
        .iter()
        .flat_map(|s| arr(s.get("musicShelfRenderer").or_else(|| s.get("musicPlaylistShelfRenderer")).and_then(|x| x.get("contents"))).iter())
        .filter_map(|x| x.get("musicResponsiveListItemRenderer"))
        .filter_map(|r| {
            let Parsed::Song(t, _) = parse_list_item(r, Some(&artist), &thumb)? else { return None };
            if str_of(r, "musicItemRendererDisplayPolicy") == "MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT" {
                grey.insert(t.id.clone());
            }
            Some(t)
        })
        .collect();
    let artists = dedup_by(
        runs(strap)
            .iter()
            .filter_map(|r| {
                let b = browse_ref(r.get("navigationEndpoint"))?;
                let name = str_of(r, "text").trim();
                (b.browse_id.starts_with("UC") && !name.is_empty()).then(|| ArtistItem { id: b.browse_id, name: name.into(), ..Default::default() })
            })
            .collect(),
        |a| a.id.clone(),
    );
    let mut page = AlbumPage {
        id: browse_id.into(),
        title: runs_text(header.get("title")),
        type_and_year: runs_text(header.get("subtitle")),
        artist,
        artist_id,
        info: runs_text(header.get("secondSubtitle")),
        thumb,
        tracks: dedup_by(tracks, |t| t.id.clone()),
        artists,
        grey,
        upcoming: crate::upcoming::countdown(header, now),
        pending_date: false,
        released: None,
        loaded_at: now,
    };
    page.pending_date = page.upcoming.is_none() && page.maybe_unreleased();
    Ok(page)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn album_page_reads_countdown_and_grey_songs() {
        let album = |subtitle: &str, countdown: Option<&str>, grey: bool| {
            let mut song = song_item("due", "Due", vec![]);
            if grey {
                song["musicResponsiveListItemRenderer"]["musicItemRendererDisplayPolicy"] = json!("MUSIC_ITEM_RENDERER_DISPLAY_POLICY_GREY_OUT");
            }
            let mut header = json!({"title": {"runs": [{"text": "T"}]}, "subtitle": {"runs": [{"text": subtitle}]}});
            if let Some(ms) = countdown {
                header["countdownTimer"] = json!({"countdownTimerViewModel": {"countdownEndTimestampMs": ms}});
            }
            let v = json!({"contents": {"twoColumnBrowseResultsRenderer": {
                "tabs": [{"tabRenderer": {"content": {"sectionListRenderer": {"contents": [{"musicResponsiveHeaderRenderer": header}]}}}}],
                "secondaryContents": {"sectionListRenderer": {"contents": [{"musicShelfRenderer": {"contents": [song_item("uno", "Uno", vec![]), song]}}]}}
            }}});
            // 30 dicembre 2026.
            parse_album(&v, "MPRE1", 1_798_632_000_000).unwrap()
        };
        let exact = album("Album in uscita • 2027", Some("1799400000000"), true);
        assert_eq!(exact.upcoming, Some(crate::upcoming::Upcoming { at: 1_799_400_000_000, exact: true }));
        assert!(!exact.pending_date && exact.restricted());
        assert_eq!(exact.playable().len(), 1);
        // Senza conto alla rovescia, brani grigi: si chiede ad Apple.
        assert!(album("Album • 2027", None, true).pending_date);
        assert!(album("Album in uscita", Some("boh"), true).pending_date);
        // Vecchio album con blocchi geografici, o nessun brano grigio: pagina di sempre.
        for p in [album("Album • 2019", None, true), album("Album • 2027", None, false)] {
            assert!(!p.restricted() && p.playable().len() == 2);
        }
    }

    fn artist_run(name: &str, id: &str) -> Value {
        json!({"text": name, "navigationEndpoint": {"browseEndpoint": {"browseId": id, "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": PAGE_ARTIST}}}}})
    }

    fn song_item(id: &str, title: &str, sub: Vec<Value>) -> Value {
        json!({"musicResponsiveListItemRenderer": {
            "flexColumns": [
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": title, "navigationEndpoint": {"watchEndpoint": {"videoId": id}}}]}}},
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": sub}}}
            ]
        }})
    }

    #[test]
    fn podcasts_stay_out_of_music_search() {
        // Forme di dicembre 2026: puntata con il programma collegato sotto il titolo, programma
        // con la pagina "MPSP…".
        let show_run = json!({"text": "Il Programma", "navigationEndpoint": {"browseEndpoint": {"browseId": "MPSPPLshow", "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": PAGE_PODCAST_SHOW}}}}});
        let episode = song_item("eeeeeeeeeee", "Ep.1 Ospite", vec![json!({"text": "Puntata"}), json!({"text": " • "}), json!({"text": "23 nov"}), json!({"text": " • "}), show_run]);
        let show = json!({"musicResponsiveListItemRenderer": {
            "flexColumns": [
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Il Programma"}]}}},
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Podcast • Autore"}]}}}
            ],
            "navigationEndpoint": {"browseEndpoint": {"browseId": "MPSPPLshow", "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": PAGE_PODCAST_SHOW}}}}
        }});
        let song = song_item("sssssssssss", "Canzone", vec![json!({"text": "Brano • "}), artist_run("Cantante", "UC1"), json!({"text": " • 3:00"})]);
        let wrap = |items: Vec<Value>| json!({"contents": {"tabbedSearchResultsRenderer": {"tabs": [{"tabRenderer": {"content": {"sectionListRenderer": {"contents": [{"musicShelfRenderer": {"contents": items}}]}}}}]}}});
        let all = parse_search_all(&wrap(vec![show.clone(), episode.clone(), song]));
        assert_eq!(all.songs.iter().map(|t| t.id.as_str()).collect::<Vec<_>>(), vec!["sssssssssss"]);
        assert!(all.playlists.is_empty());
        let pod = parse_podcasts(&wrap(vec![show]), &wrap(vec![episode]));
        assert_eq!(pod.shows, vec![PodcastItem { id: "PLshow".into(), title: "Il Programma".into(), author: "Autore".into(), thumb: String::new() }]);
        assert_eq!(pod.episodes.len(), 1);
        assert_eq!(pod.episodes[0].artists, "Il Programma");
        assert_eq!(pod.episodes[0].plays, "23 nov");
    }

    #[test]
    fn parses_search_suggestions() {
        // Forma di music/get_search_suggestions (novembre 2026): frasi, poi artista e brano con
        // il collegamento sulla riga intera, non sul titolo.
        let v = json!({"contents": [
            {"searchSuggestionsSectionRenderer": {"contents": [
                {"searchSuggestionRenderer": {"suggestion": {"runs": [{"text": "taylor"}, {"text": " swift"}]}, "navigationEndpoint": {"searchEndpoint": {"query": "taylor swift"}}}},
                {"searchSuggestionRenderer": {"suggestion": {"runs": [{"text": "taylor swift patient zero"}]}}},
                {"searchSuggestionRenderer": {"navigationEndpoint": {"searchEndpoint": {"query": "taylor swift"}}}}
            ]}},
            {"searchSuggestionsSectionRenderer": {"contents": [
                {"musicResponsiveListItemRenderer": {
                    "flexColumns": [
                        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Taylor Swift"}]}}},
                        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "416 Mln ascoltatori mensili"}]}}}
                    ],
                    "navigationEndpoint": {"browseEndpoint": {"browseId": "UCPC0L1d253x-KuMNwa05TpA", "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": PAGE_ARTIST}}}}
                }},
                {"musicResponsiveListItemRenderer": {
                    "flexColumns": [
                        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Patient Zero"}]}}},
                        {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Brano"}, {"text": " • "}, artist_run("Taylor Swift", "UCPC0L1d253x-KuMNwa05TpA"), {"text": " • 71 Mln riproduzioni"}]}}}
                    ],
                    "navigationEndpoint": {"watchEndpoint": {"videoId": "V-uIp-WuD60"}}
                }}
            ]}}
        ]});
        let s = parse_suggestions(&v);
        assert_eq!(s.texts, ["taylor swift", "taylor swift patient zero"]);
        assert_eq!(s.items.len(), 2);
        assert!(matches!(&s.items[0], Filtered::Artist(a) if a.id == "UCPC0L1d253x-KuMNwa05TpA" && a.name == "Taylor Swift"));
        assert!(matches!(&s.items[1], Filtered::Song(t) if t.id == "V-uIp-WuD60" && t.title == "Patient Zero" && t.artists == "Taylor Swift"));
        assert!(parse_suggestions(&json!({})).texts.is_empty());
    }

    #[test]
    fn subtitle_keeps_separators_between_linked_artists() {
        let rs = vec![json!({"text": "Brano"}), json!({"text": " • "}), artist_run("The Chainsmokers", "UC1"), json!({"text": " e "}), artist_run("Coldplay", "UC2"), json!({"text": " • Memories • 4:03"})];
        let p = split_subtitle(&rs);
        assert_eq!(p.artists, "The Chainsmokers e Coldplay");
        assert_eq!(p.duration_sec, 243);
        assert_eq!(p.main_artist.as_deref(), Some("The Chainsmokers"));
        assert_eq!(p.type_label, "Brano");
        // Senza link: il primo campo che non è tipo, durata o ascolti.
        let rs = vec![json!({"text": "Video • Canale lyrics • 1,2 Mln visualizzazioni • 3:10"})];
        assert_eq!(split_subtitle(&rs).artists, "Canale lyrics");
    }

    #[test]
    fn subtitle_keeps_unlinked_artists_after_the_last_link() {
        // Riga reale di "Bosco Orizzontale": Rayan e Macello non hanno una pagina artista.
        let rs = vec![
            json!({"text": "Brano"}), json!({"text": " • "}),
            artist_run("Intifaya", "UC1"), json!({"text": ", Rayan, "}), artist_run("18K", "UC2"), json!({"text": " e Macello"}),
            json!({"text": " • RIVOLUZIONANDO MIXTAPE • 3:33"}),
        ];
        let p = split_subtitle(&rs);
        assert_eq!(p.artists, "Intifaya, Rayan, 18K e Macello");
        assert_eq!(p.duration_sec, 213);
        assert_eq!(p.main_artist.as_deref(), Some("Intifaya"));
        // Un solo artista con link seguito da uno senza: "MONOPOLIO".
        let rs = vec![
            artist_run("TY1", "UC3"), json!({"text": ", "}), artist_run("Kid Yugi", "UC4"), json!({"text": " e Nerissima Serpe"}),
            json!({"text": " • DJUNGLE UNCHAINED • 2:42"}),
        ];
        assert_eq!(split_subtitle(&rs).artists, "TY1, Kid Yugi e Nerissima Serpe");
    }

    #[test]
    fn featured_names_come_from_the_title() {
        assert_eq!(featured_names("KOPI LUWAK (con Kid Yugi e Marracash)"), ["Kid Yugi", "Marracash"]);
        assert_eq!(featured_names("SQUALI (feat. VillaBanks & Touché) (con VillaBanks e Touché)"), ["VillaBanks", "Touché"]);
        assert_eq!(featured_names("FANTASMI ( feat. Geolier & Marracash)"), ["Geolier", "Marracash"]);
        assert_eq!(featured_names("Brano [ft A, B / C + D x E] (featuring F)"), ["A", "B", "C", "D"], "al più 4");
        assert!(featured_names("Bosco Orizzontale").is_empty());
        assert!(featured_names("Remix (Official Video)").is_empty());
        assert!(featured_names("Canzone (contro tutti)").is_empty(), "\"con\" deve essere una parola intera");
        assert!(featured_names("").is_empty());
        assert_eq!(artist_name_parts("Intifaya, Rayan, 18K e Macello"), ["Intifaya", "Rayan", "18K", "Macello"]);
        assert_eq!(artist_name_parts("A feat. B with C"), ["A", "B", "C"]);
        assert!(artist_name_parts(" , & ").is_empty());
        assert_eq!(normalize_name("Touché!"), "touché");
    }

    #[test]
    fn title_feats_are_added_to_the_artist_line() {
        assert_eq!(with_title_feats("KOPI LUWAK (con Kid Yugi e Marracash)", "TY1"), "TY1, Kid Yugi e Marracash");
        assert_eq!(with_title_feats("Smokin' Hot (feat. 18K) (con 18K)", "Real Talk"), "Real Talk, 18K");
        // Già presenti: nessuna ripetizione. Senza feat nel titolo o senza artista: invariato.
        assert_eq!(with_title_feats("KOPI LUWAK (con Kid Yugi e Marracash)", "TY1, Kid Yugi e Marracash"), "TY1, Kid Yugi e Marracash");
        assert_eq!(with_title_feats("KOPI LUWAK (con Kid Yugi e Marracash)", "TY1 & KID YUGI"), "TY1 & KID YUGI, Marracash");
        assert_eq!(with_title_feats("Bosco Orizzontale", "Intifaya, Rayan, 18K e Macello"), "Intifaya, Rayan, 18K e Macello");
        assert_eq!(with_title_feats("X (con Y)", "Artista sconosciuto"), "Artista sconosciuto");
        assert_eq!(with_title_feats("X (con Y)", ""), "");
        assert_eq!(with_title_feats("X (con A, B e C)", "Z"), "Z, A, B e C");
    }

    #[test]
    fn title_feats_reach_parsed_rows_but_not_the_credited_field() {
        let album_run = json!({"text": "KOPI LUWAK", "navigationEndpoint": {"browseEndpoint": {"browseId": "MPREkopi", "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": PAGE_ALBUM}}}}});
        let row = song_item("kkkkkkkkkkk", "KOPI LUWAK (con Kid Yugi e Marracash)", vec![artist_run("TY1", "UCty1"), json!({"text": " • "}), album_run, json!({"text": " • 2:51"})]);
        let r = &row["musicResponsiveListItemRenderer"];
        let c = credited_song(r, 1).expect("brano");
        assert_eq!(c.track.artists, "TY1, Kid Yugi e Marracash");
        assert_eq!(c.track.main_artist, "TY1");
        assert_eq!(c.credited_artists, "TY1");
        assert_eq!(c.artist_ids, ["UCty1"]);
        assert_eq!(c.album_id.as_deref(), Some("MPREkopi"));
        // Risultato principale della ricerca: stessa regola.
        let card = json!({
            "title": {"runs": [{"text": "KOPI LUWAK (con Kid Yugi e Marracash)", "navigationEndpoint": {"watchEndpoint": {"videoId": "kkkkkkkkkkk"}}}]},
            "subtitle": {"runs": [{"text": "Brano"}, {"text": " • "}, artist_run("TY1", "UCty1"), {"text": " • 2:51"}]}
        });
        assert!(matches!(parse_top_card(&card), Some(TopResult::Song(t)) if t.artists == "TY1, Kid Yugi e Marracash"));
    }

    #[test]
    fn title_feat_artists_need_the_exact_name() {
        let a = |id: &str, name: &str| ArtistItem { id: id.into(), name: name.into(), ..Default::default() };
        let calls = std::cell::RefCell::new(Vec::<String>::new());
        let search = |q: &str| -> R<Vec<ArtistItem>> {
            calls.borrow_mut().push(q.to_string());
            match q {
                "Kid Yugi" => Ok(vec![a("UCother", "Kid Yugi Fan"), a("UCkid", "KID YUGI")]),
                "Marracash" => Ok(vec![a("UCwrong", "Marracasha")]),
                _ => Err(YtError::Missing("rete")),
            }
        };
        let mut artists = vec![a("UCty1", "TY1")];
        assert!(add_title_feat_artists(&mut artists, "KOPI LUWAK (con Kid Yugi e Marracash)", search));
        assert_eq!(artists.iter().map(|x| x.id.as_str()).collect::<Vec<_>>(), ["UCty1", "UCkid"], "mai il primo risultato");
        // Già tra gli artisti del brano: nessuna ricerca.
        calls.borrow_mut().clear();
        assert!(add_title_feat_artists(&mut artists, "X (con Kid Yugi)", search));
        assert!(calls.borrow().is_empty());
        assert_eq!(artists.len(), 2);
        // Ricerca fallita: risposta incompleta, il resto resta.
        assert!(!add_title_feat_artists(&mut artists, "Y (feat. Ignoto & Kid Yugi)", search));
        assert_eq!(artists.len(), 2);
        let mut none = Vec::new();
        assert!(add_title_feat_artists(&mut none, "Senza feat", search));
        assert!(none.is_empty());
    }

    #[test]
    fn search_all_top_artist_and_video_fallback() {
        let top = json!({"musicCardShelfRenderer": {
            "title": {"runs": [{"text": "Fabri Fibra", "navigationEndpoint": {"browseEndpoint": {"browseId": "UCff", "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": PAGE_ARTIST}}}}}]},
            "subtitle": {"runs": [{"text": "Artista"}]},
            "contents": [song_item("aaaaaaaaaaa", "In Italia", vec![json!({"text": "Brano • 3:00"})])]
        }});
        let videos = json!({"musicShelfRenderer": {"contents": [song_item("bbbbbbbbbbb", "Clip", vec![json!({"text": "Video • Qualcuno • 2:00"})])]}});
        let v = json!({"contents": {"tabbedSearchResultsRenderer": {"tabs": [{"tabRenderer": {"content": {"sectionListRenderer": {"contents": [top, videos]}}}}]}}});
        let r = parse_search_all(&v);
        assert!(matches!(&r.top, Some(TopResult::Artist(a)) if a.id == "UCff"));
        assert_eq!(r.songs.len(), 1);
        assert_eq!(r.songs[0].id, "aaaaaaaaaaa");
        // Brano dentro la scheda artista senza artista: prende quello della scheda.
        assert_eq!(r.songs[0].artists, "Fabri Fibra");
        assert!(!r.is_fallback);
        assert!(parse_search_all(&json!({})).is_empty());
    }

    #[test]
    fn byline_meta_and_counts() {
        let rs = vec![artist_run("Artista", "UC1"), json!({"text": " • "}), json!({"text": "Album X", "navigationEndpoint": {"browseEndpoint": {"browseId": "MPRE", "browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": PAGE_ALBUM}}}}}), json!({"text": " • "}), json!({"text": "2016"})];
        let m = byline_meta(&rs, 200);
        assert_eq!(m.album.as_deref(), Some("Album X"));
        assert_eq!(m.year, Some(2016));
        assert_eq!(declared_count("1.234 brani • 5 ore"), Some(1234));
        assert_eq!(declared_count("Playlist"), None);
        assert!(is_single_label("Singolo • 2024"));
        assert!(!is_single_label("Album • 2024"));
    }
}

/// Artisti di un videoclip corretti con quelli del brano corrispondente: prima quelli del brano
/// (canali giusti), poi quelli del video con un nome che il brano non ha.
pub fn prefer_song(video: Vec<ArtistItem>, song: Vec<ArtistItem>) -> Vec<ArtistItem> {
    let n = |a: &ArtistItem| a.name.to_lowercase().chars().filter(|c| c.is_alphanumeric()).collect::<String>();
    let names: std::collections::HashSet<String> = song.iter().map(n).collect();
    let extra: Vec<ArtistItem> = video.into_iter().filter(|a| !names.contains(&n(a))).collect();
    dedup_by(song.into_iter().chain(extra).collect(), |a| a.id.clone())
}

#[cfg(test)]
mod prefer_song_tests {
    use super::*;

    fn a(id: &str, name: &str) -> ArtistItem {
        ArtistItem { id: id.into(), name: name.into(), ..Default::default() }
    }

    #[test]
    fn video_artists_take_the_song_channels() {
        let video = vec![a("UCymZ", "Artthur Lima"), a("UCKwH", "Pucho"), a("UCuis", "Mia")];
        let song = vec![a("UCKwH", "Pucho"), a("UCEZf", "Mia"), a("UCymZ", "Artthur Lima")];
        let ids: Vec<String> = prefer_song(video, song).into_iter().map(|x| x.id).collect();
        assert_eq!(ids, ["UCKwH", "UCEZf", "UCymZ"]);
    }

    #[test]
    fn extra_video_artists_stay_and_no_song_keeps_the_video() {
        let ids: Vec<String> = prefer_song(vec![a("V1", "Pucho"), a("V2", "Ospite")], vec![a("S1", "PUCHO")]).into_iter().map(|x| x.id).collect();
        assert_eq!(ids, ["S1", "V2"]);
        let ids: Vec<String> = prefer_song(vec![a("V1", "Pucho")], vec![]).into_iter().map(|x| x.id).collect();
        assert_eq!(ids, ["V1"]);
    }
}
