//! Blocchi lato Rust (confrontabili, senza immagini) e loro conversione nei `Block` di Slint;
//! cache delle copertine; liste che si aggiornano solo nelle righe cambiate.

use std::cell::RefCell;
use std::collections::{HashMap, HashSet};
use std::rc::Rc;

use slint::{Color, ComponentHandle, Image, Model, ModelRc, SharedString, VecModel};

use super::pages::Act;
use super::{AppWindow, Block, BlockKind, Card, Icons};
use crate::covers::{self, Loader};
use crate::theme::Rgb;

/// Icone usate dai blocchi (tracciati nel global `Icons` di Slint).
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub enum Ic {
    #[default]
    None,
    Play,
    Shuffle,
    Smart,
    Add,
    Search,
    Edit,
    Checklist,
    Delete,
    BarChart,
    Upload,
    PlaylistAdd,
    Equalizer,
    Palette,
    Info,
    Backup,
    ArrowUp,
    ArrowDown,
    Close,
    PlayNext,
    Queue,
    Tag,
    LibraryAdd,
    Check,
    CheckCircle,
    AddCircle,
    Download,
    Share,
    Favorite,
    FavoriteBorder,
    // A contorno, per le Impostazioni.
    GraphicEq,
    StorageOutline,
    PaletteOutline,
    InsightsOutline,
    BackupOutline,
    Devices,
    InfoOutline,
    Link,
    DownloadDone,
}

pub fn icon(i: &Icons, ic: Ic) -> SharedString {
    match ic {
        Ic::None => SharedString::new(),
        Ic::Play => i.get_play(),
        Ic::Shuffle => i.get_shuffle(),
        Ic::Smart => i.get_auto_awesome(),
        Ic::Add => i.get_add(),
        Ic::Search => i.get_search(),
        Ic::Edit => i.get_edit(),
        Ic::Checklist => i.get_checklist(),
        Ic::Delete => i.get_delete(),
        Ic::BarChart => i.get_bar_chart(),
        Ic::Upload => i.get_upload(),
        Ic::PlaylistAdd => i.get_playlist_add(),
        Ic::Equalizer => i.get_equalizer(),
        Ic::Palette => i.get_palette(),
        Ic::Info => i.get_info(),
        Ic::Backup => i.get_backup(),
        Ic::ArrowUp => i.get_arrow_upward(),
        Ic::ArrowDown => i.get_arrow_downward(),
        Ic::Close => i.get_close(),
        Ic::PlayNext => i.get_play_next(),
        Ic::Queue => i.get_queue(),
        Ic::Tag => i.get_tag(),
        Ic::LibraryAdd => i.get_library_add(),
        Ic::Check => i.get_check(),
        Ic::CheckCircle => i.get_check_circle(),
        Ic::AddCircle => i.get_add_circle(),
        Ic::Download => i.get_download(),
        Ic::Share => i.get_share(),
        Ic::Favorite => i.get_favorite(),
        Ic::FavoriteBorder => i.get_favorite_border(),
        Ic::GraphicEq => i.get_graphic_eq(),
        Ic::StorageOutline => i.get_storage_outline(),
        Ic::PaletteOutline => i.get_palette_outline(),
        Ic::InsightsOutline => i.get_insights_outline(),
        Ic::BackupOutline => i.get_backup_outline(),
        Ic::Devices => i.get_devices(),
        Ic::InfoOutline => i.get_info_outline(),
        Ic::Link => i.get_link(),
        Ic::DownloadDone => i.get_download_done(),
    }
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct C {
    pub title: String,
    pub subtitle: String,
    pub cover: String,
    pub round: bool,
    pub selected: bool,
    pub state: i32,
    pub icon: Ic,
    pub value: f32,
    pub color: Option<Rgb>,
    pub color2: Option<Rgb>,
    pub note: String,
}

#[derive(Clone, Debug, PartialEq)]
pub struct B {
    pub kind: BlockKind,
    pub title: String,
    pub subtitle: String,
    pub meta: String,
    pub extra: String,
    pub tags: String,
    pub cover: String,
    pub round: bool,
    pub icon: Ic,
    pub number: i32,
    pub current: bool,
    pub favorite: bool,
    pub flag: bool,
    pub flag2: bool,
    pub mode: i32,
    pub value: f32,
    pub color: Option<Rgb>,
    pub color2: Option<Rgb>,
    pub cards: Vec<C>,
}

impl Default for B {
    fn default() -> Self {
        B {
            kind: BlockKind::Space,
            title: String::new(),
            subtitle: String::new(),
            meta: String::new(),
            extra: String::new(),
            tags: String::new(),
            cover: String::new(),
            round: false,
            icon: Ic::None,
            number: 0,
            current: false,
            favorite: false,
            flag: false,
            flag2: false,
            mode: 0,
            value: 0.0,
            color: None,
            color2: None,
            cards: Vec::new(),
        }
    }
}

impl B {
    pub fn new(kind: BlockKind) -> B {
        B { kind, ..Default::default() }
    }
    pub fn titled(kind: BlockKind, title: impl Into<String>) -> B {
        B { kind, title: title.into(), ..Default::default() }
    }
    fn uses(&self, url: &str) -> bool {
        self.cover == url || self.cards.iter().any(|c| c.cover == url)
    }
}

pub fn rgb(c: Option<Rgb>) -> Color {
    c.map(|Rgb(r, g, b)| Color::from_rgb_u8(r, g, b)).unwrap_or_default()
}

/// Misura della copertina principale secondo il tipo di blocco (la stessa che chiede Slint).
fn main_size(kind: BlockKind) -> u32 {
    match kind {
        BlockKind::Track | BlockKind::Browse => covers::SMALL,
        BlockKind::Artist | BlockKind::Collection => covers::BIG,
        _ => covers::MEDIUM,
    }
}

fn card_size(kind: BlockKind) -> u32 {
    match kind {
        BlockKind::Shortcuts => covers::SMALL,
        BlockKind::Tiles => covers::TILE,
        _ => covers::MEDIUM,
    }
}

pub fn to_card(c: &C, icons: &Icons, size: u32) -> Card {
    Card {
        title: c.title.as_str().into(),
        subtitle: c.subtitle.as_str().into(),
        cover: image(&c.cover, size),
        cover_url: c.cover.as_str().into(),
        round: c.round,
        selected: c.selected,
        state: c.state,
        icon: icon(icons, c.icon),
        value: c.value,
        color: rgb(c.color),
        color2: rgb(c.color2),
        note: c.note.as_str().into(),
    }
}

pub fn to_block(b: &B, icons: &Icons) -> Block {
    let cs = card_size(b.kind);
    Block {
        kind: b.kind,
        title: b.title.as_str().into(),
        subtitle: b.subtitle.as_str().into(),
        meta: b.meta.as_str().into(),
        extra: b.extra.as_str().into(),
        tags: b.tags.as_str().into(),
        cover: image(&b.cover, main_size(b.kind)),
        cover_url: b.cover.as_str().into(),
        round: b.round,
        icon: icon(icons, b.icon),
        number: b.number,
        current: b.current,
        favorite: b.favorite,
        flag: b.flag,
        flag2: b.flag2,
        mode: b.mode,
        value: b.value,
        color: rgb(b.color),
        color2: rgb(b.color2),
        cards: ModelRc::new(VecModel::from(b.cards.iter().map(|c| to_card(c, icons, cs)).collect::<Vec<_>>())),
    }
}

/// Una lista di blocchi mostrata da Slint, con l'azione di ogni blocco.
pub struct List {
    pub model: Rc<VecModel<Block>>,
    pub data: Vec<B>,
    pub acts: Vec<Act>,
}

impl List {
    pub fn new() -> List {
        List { model: Rc::new(VecModel::default()), data: Vec::new(), acts: Vec::new() }
    }

    pub fn rc(&self) -> ModelRc<Block> {
        ModelRc::from(self.model.clone())
    }

    /// Mostra `data`: se la lunghezza è la stessa cambia solo le righe diverse (niente salti né lampi).
    pub fn sync(&mut self, data: Vec<B>, acts: Vec<Act>, ui: &AppWindow) {
        let icons = ui.global::<Icons>();
        if data.len() == self.data.len() {
            for (i, b) in data.iter().enumerate() {
                if self.data[i] != *b {
                    self.model.set_row_data(i, to_block(b, &icons));
                }
            }
        } else {
            self.model.set_vec(data.iter().map(|b| to_block(b, &icons)).collect::<Vec<_>>());
        }
        self.data = data;
        self.acts = acts;
    }

    pub fn clear(&mut self) {
        self.data.clear();
        self.acts.clear();
        self.model.set_vec(Vec::new());
    }

    /// Copertina arrivata: si rifanno le righe che la usano.
    pub fn cover_arrived(&self, url: &str, ui: &AppWindow) {
        let icons = ui.global::<Icons>();
        for (i, b) in self.data.iter().enumerate() {
            if b.uses(url) && i < self.model.row_count() {
                self.model.set_row_data(i, to_block(b, &icons));
            }
        }
    }

    pub fn act(&self, i: usize) -> Act {
        self.acts.get(i).cloned().unwrap_or(Act::None)
    }
}

// ------------------------------------------------------------------ copertine

#[derive(Clone)]
pub struct CoverEntry {
    pub image: Image,
    pub tint: Option<[u8; 3]>,
    pub accent: Option<[u8; 3]>,
}

/// Copertine pronte, con un tetto di memoria: oltre si tolgono le meno usate di recente. Quelle
/// mostrate restano comunque a schermo (Slint tiene l'immagine) e, se servono di nuovo, si richiedono.
#[derive(Default)]
struct Cache {
    map: HashMap<String, (CoverEntry, u64, usize)>,
    clock: u64,
    bytes: usize,
}

/// Tetto della cache delle copertine (pixel RGBA in memoria).
const CACHE_BYTES: usize = 48 * 1024 * 1024;

impl Cache {
    fn get(&mut self, key: &str) -> Option<CoverEntry> {
        self.clock += 1;
        let now = self.clock;
        self.map.get_mut(key).map(|(e, used, _)| {
            *used = now;
            e.clone()
        })
    }

    fn insert(&mut self, key: String, e: CoverEntry, bytes: usize) {
        self.clock += 1;
        if let Some((_, _, old)) = self.map.insert(key.clone(), (e, self.clock, bytes)) {
            self.bytes -= old;
        }
        self.bytes += bytes;
        if self.bytes > CACHE_BYTES {
            // Si scende all'80 %, così non si ripulisce a ogni copertina nuova.
            let mut by_age: Vec<(u64, String, usize)> = self.map.iter().filter(|(k, _)| **k != key).map(|(k, (_, u, b))| (*u, k.clone(), *b)).collect();
            by_age.sort_unstable();
            for (_, k, b) in by_age {
                if self.bytes <= CACHE_BYTES * 4 / 5 {
                    break;
                }
                self.map.remove(&k);
                self.bytes -= b;
            }
        }
    }
}

thread_local! {
    static COVERS: RefCell<Cache> = RefCell::new(Cache::default());
    static IN_FLIGHT: RefCell<HashSet<String>> = RefCell::new(HashSet::new());
    static LOADER: RefCell<Option<Loader>> = const { RefCell::new(None) };
}

pub fn set_loader(l: Loader) {
    LOADER.with(|c| *c.borrow_mut() = Some(l));
}

/// L'immagine se è già in cache (vuota altrimenti); non la chiede.
pub fn image(url: &str, size: u32) -> Image {
    if url.is_empty() {
        return Image::default();
    }
    COVERS.with(|c| c.borrow_mut().get(&covers::key(url, size)).map(|e| e.image)).unwrap_or_default()
}

pub fn cached(url: &str, size: u32) -> Option<CoverEntry> {
    COVERS.with(|c| c.borrow_mut().get(&covers::key(url, size)))
}

/// Chiede la copertina (una volta sola). Restituisce true se è già in cache.
pub fn request(url: &str, size: u32, tint: bool) -> bool {
    if url.is_empty() {
        return false;
    }
    let key = covers::key(url, size);
    if COVERS.with(|c| c.borrow().map.contains_key(&key)) {
        return true;
    }
    if IN_FLIGHT.with(|f| f.borrow_mut().insert(key)) {
        LOADER.with(|l| {
            if let Some(l) = l.borrow().as_ref() {
                l.request(url, size, tint);
            }
        });
    }
    false
}

/// Copertina scaricata (o fallita: immagine vuota, così non si richiede di continuo).
pub fn store(done: covers::Loaded) -> (String, u32, CoverEntry) {
    IN_FLIGHT.with(|f| f.borrow_mut().remove(&done.key));
    let (image, bytes) = match done.pixels {
        Some(px) => {
            let (w, h) = px.dimensions();
            let buf = slint::SharedPixelBuffer::<slint::Rgba8Pixel>::clone_from_slice(px.as_raw(), w, h);
            (Image::from_rgba8(buf), (w * h * 4) as usize)
        }
        None => (Image::default(), 64),
    };
    let entry = CoverEntry { image, tint: done.tint, accent: done.accent };
    COVERS.with(|c| c.borrow_mut().insert(done.key.clone(), entry.clone(), bytes));
    let (size, url) = done.key.split_once('|').unwrap_or(("0", ""));
    (url.to_string(), size.parse().unwrap_or(0), entry)
}

#[cfg(test)]
mod tests {
    use super::*;

    fn entry() -> CoverEntry {
        CoverEntry { image: Image::default(), tint: None, accent: None }
    }

    #[test]
    fn cache_drops_least_recently_used_over_budget() {
        let mut c = Cache::default();
        let third = CACHE_BYTES / 3;
        c.insert("a".into(), entry(), third);
        c.insert("b".into(), entry(), third);
        c.insert("c".into(), entry(), third);
        assert!(c.get("a").is_some()); // "a" ora è la più recente dopo "c"
        c.insert("d".into(), entry(), third);
        assert!(c.bytes <= CACHE_BYTES);
        assert!(c.map.contains_key("d") && c.map.contains_key("a"));
        assert!(!c.map.contains_key("b"));
        // Rimettere la stessa chiave non conta due volte i byte.
        let before = c.bytes;
        c.insert("d".into(), entry(), third);
        assert_eq!(c.bytes, before);
    }
}
