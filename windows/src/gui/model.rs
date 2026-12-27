//! Blocchi lato Rust (confrontabili, senza immagini) e loro conversione nei `Block` di Slint;
//! cache delle copertine; liste che si aggiornano solo nelle righe cambiate.

use std::cell::RefCell;
use std::collections::{HashMap, HashSet};
use std::rc::Rc;

use slint::{Color, ComponentHandle, Image, Model, ModelRc, VecModel};

use super::pages::Act;
use super::{AppWindow, Block, BlockKind, Card, Glyph, Icons, Swatch};
use crate::covers::{self, Loader};
use crate::theme::{Palette, Rgb};

/// Icone usate dai blocchi (tracciati nel global `Icons` di Slint).
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub enum Ic {
    #[default]
    None,
    Add,
    AddCircle,
    ArrowDown,
    ArrowUp,
    AudioFile,
    Backup,
    Chart,
    CheckCircle,
    Clock,
    Close,
    Computer,
    Cup,
    Devices,
    Disc,
    Done,
    Download,
    DownloadDone,
    Equalizer,
    Flag,
    Folder,
    Globe,
    Grid,
    Headphones,
    Heart,
    HeartSolid,
    Info,
    Link,
    ListLines,
    More,
    MoveTo,
    Note,
    Pause,
    Person,
    Phone,
    Play,
    PlayNext,
    PlaylistAdd,
    Queue,
    Refresh,
    RemoveCircle,
    Restore,
    Search,
    Shuffle,
    Smart,
    Storage,
    Tag,
    Theme,
    Tv,
    Upload,
}

pub fn icon(i: &Icons, ic: Ic) -> Glyph {
    match ic {
        Ic::None => Glyph::default(),
        Ic::Add => i.get_add(),
        Ic::AddCircle => i.get_add_circle(),
        Ic::ArrowDown => i.get_arrow_down(),
        Ic::ArrowUp => i.get_arrow_up(),
        Ic::AudioFile => i.get_audio_file(),
        Ic::Backup => i.get_backup(),
        Ic::Chart => i.get_chart(),
        Ic::CheckCircle => i.get_check_circle_solid(),
        Ic::Clock => i.get_clock(),
        Ic::Close => i.get_close(),
        Ic::Computer => i.get_computer(),
        Ic::Cup => i.get_cup(),
        Ic::Devices => i.get_devices(),
        Ic::Disc => i.get_disc(),
        Ic::Done => i.get_done(),
        Ic::Download => i.get_download(),
        Ic::DownloadDone => i.get_download_done(),
        Ic::Equalizer => i.get_equalizer(),
        Ic::Flag => i.get_flag(),
        Ic::Folder => i.get_folder(),
        Ic::Globe => i.get_globe(),
        Ic::Grid => i.get_grid(),
        Ic::Headphones => i.get_headphones(),
        Ic::Heart => i.get_heart(),
        Ic::HeartSolid => i.get_heart_solid(),
        Ic::Info => i.get_info(),
        Ic::Link => i.get_link(),
        Ic::ListLines => i.get_list_lines(),
        Ic::More => i.get_more(),
        Ic::MoveTo => i.get_move_to(),
        Ic::Note => i.get_note(),
        Ic::Pause => i.get_pause(),
        Ic::Person => i.get_person(),
        Ic::Phone => i.get_phone(),
        Ic::Play => i.get_play(),
        Ic::PlayNext => i.get_play_next(),
        Ic::PlaylistAdd => i.get_playlist_add(),
        Ic::Queue => i.get_queue(),
        Ic::Refresh => i.get_refresh(),
        Ic::RemoveCircle => i.get_remove_circle(),
        Ic::Restore => i.get_restore(),
        Ic::Search => i.get_search(),
        Ic::Shuffle => i.get_shuffle(),
        Ic::Smart => i.get_smart(),
        Ic::Storage => i.get_storage(),
        Ic::Tag => i.get_tag(),
        Ic::Theme => i.get_theme(),
        Ic::Tv => i.get_tv(),
        Ic::Upload => i.get_upload(),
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
    /// Palette di un'anteprima dei temi (Aspetto).
    pub swatch: Option<Palette>,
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
    /// Riga spenta: brano che su questo dispositivo non c'è (file solo sull'altro).
    pub dim: bool,
    pub mode: i32,
    pub part: super::CardPart,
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
            dim: false,
            mode: 0,
            part: super::CardPart::None,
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
        BlockKind::Artist => covers::HERO,
        BlockKind::Collection => covers::MEDIUM,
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

fn swatch(p: Palette) -> Swatch {
    let c = |c: Rgb| rgb(Some(c));
    Swatch {
        top: c(p.halo.unwrap_or(p.background)),
        background: c(p.background),
        ink: c(p.text_primary),
        accent: c(p.accent),
        elevated: c(p.elevated_surface),
        card: c(p.card_surface),
        muted: c(p.text_secondary),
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
        swatch: c.swatch.map(swatch).unwrap_or_default(),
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
        dim: b.dim,
        mode: b.mode,
        part: b.part,
        value: b.value,
        color: rgb(b.color),
        color2: rgb(b.color2),
        cards: ModelRc::new(VecModel::from(b.cards.iter().map(|c| to_card(c, icons, cs)).collect::<Vec<_>>())),
    }
}

/// Bande e temi si aggiornano sul posto: con un modello nuovo Slint ricreerebbe i comandi e quello
/// col focus sparirebbe, lasciando la tastiera senza risposta.
fn keep_controls(old: &Block, new: &mut Block) {
    if old.kind == new.kind && matches!(new.kind, BlockKind::Eq | BlockKind::Themes) && old.cards.row_count() == new.cards.row_count() {
        for (j, card) in new.cards.iter().enumerate() {
            old.cards.set_row_data(j, card);
        }
        new.cards = old.cards.clone();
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
                    let mut block = to_block(b, &icons);
                    if let Some(old) = self.model.row_data(i) {
                        keep_controls(&old, &mut block);
                    }
                    self.model.set_row_data(i, block);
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

/// Tetto della cache delle copertine (pixel RGBA in memoria): ~140 copertine delle schede.
const CACHE_BYTES: usize = 32 * 1024 * 1024;
/// Copertine grandi (player a 1080 px: fino a 7 MB l'una): ne restano al massimo due in cache,
/// quella appena arrivata e la precedente (tornare al brano di prima resta immediato).
const BIG_ENTRY: usize = 1024 * 1024;
const MAX_BIG: usize = 2;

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
        if bytes >= BIG_ENTRY {
            let mut big: Vec<(u64, String, usize)> = self.map.iter().filter(|(k, (_, _, b))| **k != key && *b >= BIG_ENTRY).map(|(k, (_, u, b))| (*u, k.clone(), *b)).collect();
            big.sort_unstable();
            let extra = (big.len() + 1).saturating_sub(MAX_BIG);
            for (_, k, b) in big.into_iter().take(extra) {
                self.map.remove(&k);
                self.bytes -= b;
            }
        }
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
    /// Tentativi già fatti per le copertine non arrivate per un errore di rete.
    static RETRY: RefCell<HashMap<String, u32>> = RefCell::new(HashMap::new());
    /// Copertine non trovate (né l'indirizzo né le sue riserve), con l'ora: non si chiedono di
    /// continuo, ma passato [MISS_FOR] una riga ridisegnata la richiede (come Coil su Android,
    /// che non ricorda gli errori). Prima restavano vuote fino al riavvio.
    static MISSED: RefCell<HashMap<String, (std::time::Instant, std::time::Duration)>> = RefCell::new(HashMap::new());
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

/// Colore scurito della copertina già caricata (None finché non arriva).
pub fn tone(url: &str, size: u32) -> Option<Rgb> {
    let e = cached(url, size)?;
    let [r, g, b] = match e.tint {
        Some(t) => t,
        None => {
            let px = e.image.to_rgba8()?;
            covers::tone(&image::RgbaImage::from_raw(px.width(), px.height(), px.as_bytes().to_vec())?)
        }
    };
    Some(Rgb(r, g, b))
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
    if !RETRY.with(|r| r.borrow().contains_key(&key)) && !MISSED.with(|m| m.borrow().get(&key).is_some_and(|(at, wait)| at.elapsed() < *wait)) {
        enqueue_cover(key, url, size, tint);
    }
    false
}

/// Segna una copertina non trovata e butta le attese già scadute: l'elenco non cresce all'infinito.
fn missed(key: &str, wait: std::time::Duration) {
    MISSED.with(|m| {
        let mut m = m.borrow_mut();
        m.retain(|_, (at, wait)| at.elapsed() < *wait);
        m.insert(key.into(), (std::time::Instant::now(), wait));
    });
}

fn enqueue_cover(key: String, url: &str, size: u32, tint: bool) {
    if IN_FLIGHT.with(|f| f.borrow_mut().insert(key)) {
        LOADER.with(|l| {
            if let Some(l) = l.borrow().as_ref() {
                l.request(url, size, tint);
            }
        });
    }
}

/// Altri tentativi per una copertina non arrivata per un errore di rete (dopo 8, 16, 24 s).
const RETRIES: u32 = 3;

/// Dopo quanto una copertina non trovata si può richiedere.
const MISS_FOR: std::time::Duration = std::time::Duration::from_secs(90);

/// Come [MISS_FOR], ma dopo un errore di rete: tornata la rete basta riaprire la pagina.
const OFFLINE_FOR: std::time::Duration = std::time::Duration::from_secs(10);

/// Copertina scaricata, o mancante: allora non entra in cache (si ricorda solo in MISSED, a tempo).
pub fn store(done: covers::Loaded) -> (String, u32, CoverEntry) {
    IN_FLIGHT.with(|f| f.borrow_mut().remove(&done.key));
    let found = done.pixels.is_some();
    let (image, bytes) = match done.pixels {
        Some(px) => {
            let (w, h) = px.dimensions();
            let buf = slint::SharedPixelBuffer::<slint::Rgba8Pixel>::clone_from_slice(px.as_raw(), w, h);
            (Image::from_rgba8(buf), (w * h * 4) as usize)
        }
        None => (Image::default(), 64),
    };
    let entry = CoverEntry { image, tint: done.tint, accent: done.accent };
    let (size, url) = done.key.split_once('|').unwrap_or(("0", ""));
    let size: u32 = size.parse().unwrap_or(0);
    if done.transient {
        // Un errore di rete non si ricorda come copertina mancante: si riprova più tardi, fino a
        // RETRIES volte (la riga già a schermo non la richiederebbe da sola).
        let n = RETRY.with(|r| {
            let mut r = r.borrow_mut();
            let n = r.entry(done.key.clone()).or_insert(0);
            *n += 1;
            *n
        });
        if n <= RETRIES {
            let (u, tint) = (url.to_string(), done.wants_tint);
            slint::Timer::single_shot(std::time::Duration::from_secs(8 * n as u64), move || {
                // Solo il timer può riaprire la richiesta. Il contatore resta fino al risultato.
                let key = covers::key(&u, size);
                if RETRY.with(|r| r.borrow().get(&key).copied()) == Some(n) {
                    enqueue_cover(key, &u, size, tint);
                }
            });
        } else {
            RETRY.with(|r| r.borrow_mut().remove(&done.key));
            missed(&done.key, OFFLINE_FOR);
        }
    } else if found {
        RETRY.with(|r| r.borrow_mut().remove(&done.key));
        MISSED.with(|m| m.borrow_mut().remove(&done.key));
        COVERS.with(|c| c.borrow_mut().insert(done.key.clone(), entry.clone(), bytes));
    } else {
        RETRY.with(|r| r.borrow_mut().remove(&done.key));
        missed(&done.key, MISS_FOR);
    }
    (url.to_string(), size, entry)
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn redraw_cannot_bypass_cover_backoff() {
        for size in [covers::MEDIUM, covers::HERO] {
            let key = covers::key("retry", size);
            RETRY.with(|r| r.borrow_mut().insert(key.clone(), 1));
            for _ in 0..3 {
                assert!(!request("retry", size, false));
                assert!(!IN_FLIGHT.with(|f| f.borrow().contains(&key)));
            }
            RETRY.with(|r| r.borrow_mut().insert(key.clone(), RETRIES));
            store(covers::Loaded { key: key.clone(), pixels: None, tint: None, accent: None, transient: true, wants_tint: false });
            assert!(!request("retry", size, false));
            assert!(!IN_FLIGHT.with(|f| f.borrow().contains(&key)));
            // Un errore di rete si dimentica presto: passata l'attesa la richiesta riparte.
            MISSED.with(|m| {
                let mut m = m.borrow_mut();
                let e = m.get_mut(&key).unwrap();
                assert_eq!(e.1, OFFLINE_FOR);
                e.1 = std::time::Duration::ZERO;
            });
            assert!(!request("retry", size, false));
            assert!(IN_FLIGHT.with(|f| f.borrow_mut().remove(&key)));
            MISSED.with(|m| m.borrow_mut().remove(&key));
        }
    }

    fn entry() -> CoverEntry {
        CoverEntry { image: Image::default(), tint: None, accent: None }
    }

    #[test]
    fn cache_drops_least_recently_used_over_budget() {
        let mut c = Cache::default();
        // Copertine appena sotto la misura "grande": conta solo il tetto totale.
        let sz = BIG_ENTRY - 1;
        let n = CACHE_BYTES / sz;
        for i in 0..n {
            c.insert(format!("k{i}"), entry(), sz);
        }
        assert_eq!(c.map.len(), n, "fino al tetto non si toglie niente");
        assert!(c.get("k0").is_some()); // "k0" ora è la più recente
        c.insert("d".into(), entry(), sz);
        assert!(c.bytes <= CACHE_BYTES * 4 / 5 + sz);
        assert!(c.map.contains_key("d") && c.map.contains_key("k0"));
        assert!(!c.map.contains_key("k1"));
        // Rimettere la stessa chiave non conta due volte i byte.
        let before = c.bytes;
        c.insert("d".into(), entry(), sz);
        assert_eq!(c.bytes, before);
    }

    #[test]
    fn cache_keeps_only_two_big_covers() {
        let mut c = Cache::default();
        c.insert("small".into(), entry(), 1000);
        for k in ["p1", "p2", "p3"] {
            c.insert(k.into(), entry(), BIG_ENTRY * 3);
        }
        assert!(!c.map.contains_key("p1"), "la più vecchia delle grandi va via");
        assert!(c.map.contains_key("p2") && c.map.contains_key("p3") && c.map.contains_key("small"));
        assert_eq!(c.bytes, 1000 + BIG_ENTRY * 6);
        // Usata di recente: resta lei e va via l'altra.
        assert!(c.get("p2").is_some());
        c.insert("p4".into(), entry(), BIG_ENTRY * 3);
        assert!(c.map.contains_key("p2") && c.map.contains_key("p4") && !c.map.contains_key("p3"));
    }
}
