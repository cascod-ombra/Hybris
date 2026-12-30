//! Finestra Slint con le schermate dell'app Android (Home, Cerca, Libreria, Impostazioni, pagine di
//! artisti, album e playlist, statistiche, player, coda, testi). Lo stato vive nel thread
//! dell'interfaccia (`APP`); la rete gira su thread separati e torna qui con `spawn`.

mod accent;
mod arrival;
mod home;
mod backdrop;
pub(crate) mod sleep;
mod actions;
mod cloud;
mod cast;
mod connect;
mod model;
mod nowplaying;
pub(crate) mod pages;
pub(crate) mod browse;
mod playercards;
pub(crate) mod player_shots;
mod suggest;
mod sound;
mod settings_ui;
pub(crate) use settings_ui::SHOTS as SETTINGS_SHOTS;
mod mixes;
mod tour;
mod updates;

use std::cell::RefCell;
use std::collections::{BTreeSet, HashMap};
use std::path::PathBuf;
use std::sync::Arc;
use std::time::{Duration, Instant};

use slint::{ComponentHandle, ModelRc, SharedString, VecModel};

use self::pages::{Act, Target};
use crate::audio::{Cmd, Player};
use crate::config::{CONFIG_URL, ConfigRepository};
use crate::covers::{self, Loader};
use crate::diag;
use crate::extractor::Extractor;
use crate::innertube::InnerTube;
use crate::library::Library;
use crate::releases::ReleaseStore;
use crate::settings::Settings;
use crate::stats::Period;
use crate::tags::TagFilter;
use crate::theme::{self, Rgb};
use crate::ytmusic::{AlbumItem, AlbumPage, ArtistPage, BrowseRef, PlaylistPage, SearchFilter, YtMusic};

use model::List;
use crate::i18n::tr;

slint::include_modules!();

pub(crate) fn mmss(ms: u64) -> String {
    let s = ms / 1000;
    if s >= 3600 { format!("{}:{:02}:{:02}", s / 3600, s / 60 % 60, s % 60) } else { format!("{}:{:02}", s / 60, s % 60) }
}

/// Data (UTC) di un istante Unix, senza librerie: algoritmo "civil from days" di H. Hinnant.
pub(crate) fn date_utc(unix: i64) -> String {
    let z = unix.div_euclid(86_400) + 719_468;
    let era = z.div_euclid(146_097);
    let doe = z - era * 146_097;
    let yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365;
    let doy = doe - (365 * yoe + yoe / 4 - yoe / 100);
    let mp = (5 * doy + 2) / 153;
    let d = doy - (153 * mp + 2) / 5 + 1;
    let m = if mp < 10 { mp + 3 } else { mp - 9 };
    let y = yoe + era * 400 + if m <= 2 { 1 } else { 0 };
    format!("{d:02}/{m:02}/{y}")
}

/// Errore di rete in parole semplici (come friendlyError su Android).
pub(crate) fn friendly(e: &str) -> String {
    let l = e.to_lowercase();
    if l.contains("dns") || l.contains("resolve") || l.contains("connection refused") || l.contains("unreachable") || l.contains("no such host") {
        tr("nessuna connessione a Internet").into()
    } else if l.contains("timed out") || l.contains("timeout") {
        tr("la rete è troppo lenta, riprova").into()
    } else if l.contains("429") || l.contains("captcha") || l.contains("bot") {
        tr("YouTube ha chiesto una verifica (troppe richieste): riprova più tardi").into()
    } else {
        e.to_string()
    }
}

pub(crate) enum Load<T> {
    Loading,
    Failed(String),
    Ready(T),
}

pub(crate) struct ArtistView {
    pub id: String,
    pub name: String,
    pub load: Load<ArtistPage>,
    /// "Mostra tutto" dei popolari: la playlist di tutti i brani.
    pub all: Option<Load<Vec<crate::queue::Track>>>,
    pub show_all: bool,
    pub singles: bool,
}

pub(crate) struct LocalView {
    pub uid: String,
    pub searching: bool,
    pub query: String,
    pub filter: TagFilter,
    pub tags_open: bool,
    pub selection: Option<BTreeSet<String>>,
    pub edit: bool,
    pub undo: Option<(String, Vec<(usize, String)>)>,
    /// Album e date in arrivo per l'ordinamento: (fatti, totale).
    pub meta: Option<(usize, usize)>,
    /// Brani consigliati in fondo (None finché arrivano) e giro di "Aggiorna".
    pub suggest: Option<Vec<crate::queue::Track>>,
    pub round: u32,
}

#[derive(Clone, Copy, PartialEq)]
pub(crate) enum SettingsPage {
    Sound,
    Appearance,
    Privacy,
    /// Avvio di Hybris con il PC.
    Startup,
    Storage,
    Backup,
    Connect,
    /// Ripristino selettivo dalla cartella del backup (quale copia, cosa).
    CloudRestore,
    Info,
}

pub(crate) enum Page {
    Artist(ArtistView),
    Album { id: String, title: String, load: Load<AlbumPage> },
    YtList { id: String, title: String, load: Load<PlaylistPage> },
    /// Programma podcast: le puntate si leggono come la sua playlist.
    Podcast { show: crate::ytmusic::PodcastItem, load: Load<PlaylistPage> },
    Local(LocalView),
    Disco { title: String, rf: BrowseRef, load: Load<Vec<AlbumItem>> },
    Stats { period: Period, offset: i32 },
    Settings(SettingsPage),
    Category { key: String, title: String },
    /// Cronologia: brani ascoltati, col suo filtro per tag.
    History { filter: TagFilter, tags_open: bool },
}

pub(crate) enum SearchState {
    Idle,
    Loading,
    Failed(String),
    Ready(pages::SearchResult),
}

pub(crate) struct SearchView {
    pub query: String,
    pub filter: SearchFilter,
    /// Cerca podcast invece di musica: due ricerche separate, mai mescolate.
    pub podcast: bool,
    pub seq: u64,
    /// Tasto play del risultato principale: conta solo l'ultima richiesta.
    pub play_seq: u64,
    pub state: SearchState,
    /// Suggerimenti per il testo scritto (statistiche subito, YouTube Music dopo una pausa).
    pub suggest: Suggest,
    pub suggest_seq: u64,
    pub recents: Vec<crate::searchhist::RecentSearch>,
    /// Campo di ricerca attivo: a campo vuoto mostra le ricerche recenti invece di Sfoglia tutto.
    pub focused: bool,
    /// Artisti e brani ascoltati, per i suggerimenti personali (rifatti ogni 5 minuti).
    pub pool: Option<(std::time::Instant, std::rc::Rc<LocalPool>)>,
    pub timer: slint::Timer,
}

#[derive(Default)]
pub(crate) struct Suggest {
    pub query: String,
    pub local: Vec<crate::searchhist::LocalSuggestion>,
    pub items: Vec<crate::ytmusic::Filtered>,
    pub texts: Vec<String>,
}

pub(crate) struct LocalPool {
    pub items: Vec<crate::searchhist::LocalSuggestion>,
    pub artists: Vec<String>,
}

pub(crate) struct LibraryView {
    pub section: usize,
    pub filter: TagFilter,
    pub tags_open: bool,
    /// Ultimo cambio dei tuoi file già mostrato (personal::generation).
    pub personal_gen: u64,
}

/// Quello che serve ai thread di rete.
pub(crate) struct Net {
    pub http: ureq::Agent,
    pub ex: Arc<Extractor>,
}

impl Net {
    pub fn yt(&self) -> YtMusic<'_> {
        YtMusic { it: &self.ex.it }
    }
}

pub(crate) struct App {
    pub ui: AppWindow,
    pub net: Arc<Net>,
    pub repo: Arc<ConfigRepository>,
    pub player: Player,
    pub lib: Library,
    pub rel: ReleaseStore,
    pub settings: Settings,
    pub tab: usize,
    pub tab_y: [Spot; 4],
    /// Tessera e larghezza della Libreria quando si apre una pagina o si cambia scheda.
    /// Tessera in cima alla griglia e numero di colonne di quando la si è lasciata.
    library_position: Option<(usize, usize)>,
    /// Cresce a ogni pagina rifatta da capo: ferma i ritorni in posizione della pagina di prima.
    layout: u32,
    /// Pagine aperte sopra la scheda, con la posizione di scorrimento di quella sotto.
    pub stack: Vec<(Page, Spot)>,
    forward: Vec<(Page, Spot)>,
    sidebar: List,
    pub search: SearchView,
    pub libv: LibraryView,
    pub page: List,
    pub fixed: List,
    /// Barra in basso della pagina (selezione multipla).
    pub dock: List,
    pub backdrop: backdrop::Backdrops,
    pub dialog_list: List,
    pub queue_list: List,
    /// Schede del player: "In coda" e "Artisti e album" (playercards.rs).
    pub upnext_list: List,
    pub links_list: List,
    pub links: Option<playercards::LinksCard>,
    pub menu: Vec<actions::MenuItem>,
    pub dialog: Option<actions::Dialog>,
    /// Aggiornamento dall'app (updates.rs).
    pub upd: updates::UpdateView,
    pub toast: Option<(String, Instant)>,
    /// Playlist di YouTube già caricate (Tendenze, pagine aperte).
    pub yt_lists: HashMap<String, PlaylistPage>,
    pub browse: browse::BrowseCovers,
    /// "Mix per te" delle categorie (mixes.rs).
    pub mixes: mixes::Mixes,
    /// Playlist in arrivo: mai due richieste per la stessa.
    pub yt_loading: std::collections::HashSet<String>,
    arrival: arrival::Arrival,
    pub now: nowplaying::NowState,
    pub connect: connect::ConnectView,
    /// Chromecast: dispositivo che suona la coda del PC (cast.rs).
    pub cast: cast::CastView,
    /// Backup in una cartella (cloud.rs).
    pub cloud: cloud::CloudView,
    /// Filtro della Home: 0 Tutto, 1 Playlist, 2 Brani.
    pub home_filter: u8,
    /// Anche i tentativi in attesa devono fermarsi se si nasconde la sezione.
    home_requests: HashMap<&'static str, Arc<std::sync::atomic::AtomicBool>>,
    /// Colore della copertina in riproduzione: mini player e tema Adattivo (accent.rs).
    pub accent: RefCell<accent::AccentAnim>,
    /// Chiaro o scuro di Windows, per «Segui il sistema».
    pub system_dark: bool,
    /// Player, coda o Wrapped aperti: i colori sono quelli scuri anche con un tema chiaro.
    pub dark_overlay: bool,
}

thread_local! {
    static APP: RefCell<Option<App>> = const { RefCell::new(None) };
}

/// Esegue `f` sullo stato dell'app; se è già in uso (chiamata annidata) riprova subito dopo.
pub(crate) fn with_app(f: impl FnOnce(&mut App) + 'static) {
    let pending = APP.with(|cell| match cell.try_borrow_mut() {
        Ok(mut g) => {
            if let Some(app) = g.as_mut() {
                f(app);
            }
            None
        }
        Err(_) => Some(f),
    });
    if let Some(f) = pending {
        slint::Timer::single_shot(Duration::ZERO, move || with_app(f));
    }
}

/// Ripete una lettura fallita (rete assente per un attimo) con attese crescenti, circa un minuto in
/// tutto: prima un solo errore lasciava la copertina grigia fino al riavvio. Solo dentro `spawn`.
pub(crate) fn with_retries<T, E>(mut work: impl FnMut() -> Result<T, E>) -> Result<T, E> {
    for wait in [2, 4, 8, 16, 32] {
        if let Ok(v) = work() {
            return Ok(v);
        }
        std::thread::sleep(Duration::from_secs(wait));
    }
    work()
}

/// Lavoro di rete in un thread; `done` torna nel thread dell'interfaccia e poi si ridisegna.
pub(crate) fn spawn<T: Send + 'static>(net: &Arc<Net>, work: impl FnOnce(&Net) -> T + Send + 'static, done: impl FnOnce(&mut App, T) + Send + 'static) {
    if diag::offline_shots() { return; }
    let net = net.clone();
    std::thread::spawn(move || {
        let out = work(&net);
        let _ = slint::invoke_from_event_loop(move || {
            with_app(move |app| {
                done(app, out);
                app.render();
            })
        });
    });
}

/// Se la griglia cambia numero di colonne rifà la pagina (`render`) tenendo in vista la tessera
/// che era in alto.
fn regrid<T>(ui: &AppWindow, ctx: &mut T, data: fn(&T) -> &[model::B], render: fn(&mut T)) {
    let cols = pages::grid_columns(ui.get_page_width()) as i32;
    if data(ctx).iter().any(|b| b.kind == BlockKind::LibGrid && b.number != cols) {
        let tile = top_tile(ui, data(ctx));
        render(ctx);
        show_tile(ui, data(ctx), tile);
    }
}

/// Dove era scorsa una pagina. `page-y` da solo non basta: uscita la prima riga la ListView lo
/// ricalcola sull'altezza media, e rifatta la pagina lo stesso numero cade in un altro punto.
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Spot {
    y: f32,
    /// Riga che attraversava la fascia in cima e la sua posizione nella finestra.
    row: i32,
    offset: f32,
    /// Cosa mostrava quella riga: se intanto ne compaiono altre sopra l'indice non basta.
    name: Option<(BlockKind, String)>,
}

impl Spot {
    /// La riga da rimettere in cima; `None` se basta `y` (in cima, o ancora sulla prima riga).
    fn target(&self) -> Option<i32> {
        (self.y > 0.0 && self.row > 0).then_some(self.row)
    }

    /// Dove si trova adesso la riga `row`: la più vicina con lo stesso contenuto, o lo stesso indice.
    fn find(&self, row: i32, data: &[model::B], acts: &[Act]) -> i32 {
        let same = self.name.as_ref().and_then(|_| {
            (0..data.len()).filter(|&i| spot_name(&data[i], acts.get(i)) == self.name).min_by_key(|&i| (i as i32 - row).abs())
        });
        same.map_or(row.min(data.len() as i32 - 1), |i| i as i32)
    }
}

/// Riconosce una riga fra due versioni della pagina (gli spazi e i separatori non hanno nome).
/// Le proprie playlist si riconoscono dall'id: il nome può cambiare, o essere uguale a un altro.
fn spot_name(b: &model::B, act: Option<&Act>) -> Option<(BlockKind, String)> {
    let first = match act {
        Some(Act::Cards(cards)) => cards.first(),
        a => a,
    };
    if let Some(Act::Open(Target::Local(uid))) = first {
        return Some((b.kind, format!("\u{1}{uid}")));
    }
    let mut text = format!("{}\n{}", b.title, b.cover);
    if let Some(c) = b.cards.first() {
        text = format!("{text}\n{}\n{}", c.title, c.cover);
    }
    (!text.trim().is_empty()).then_some((b.kind, text))
}

/// Posizione, nella griglia, della prima tessera della riga in cima alla pagina scorsa.
fn top_tile(ui: &AppWindow, data: &[model::B]) -> Option<usize> {
    let row = usize::try_from(ui.get_page_top_row()).ok()?;
    if ui.get_page_y() >= 0.0 || data.get(row)?.kind != BlockKind::LibGrid {
        return None;
    }
    let first = data[..row].iter().filter(|b| b.kind == BlockKind::LibGrid).map(|b| b.cards.len()).sum();
    // Se è ancora la riga della tessera originale, non arrotondare di nuovo verso sinistra.
    let anchor = usize::try_from(ui.get_grid_anchor()).ok().filter(|t| (first..first + data[row].cards.len()).contains(t));
    Some(anchor.unwrap_or(first))
}

/// Porta a vista la riga che ora contiene quella tessera: la ListView conserva l'indice della
/// riga, che con un altro numero di colonne mostra tessere diverse.
fn show_tile(ui: &AppWindow, data: &[model::B], tile: Option<usize>) {
    ui.set_grid_anchor(tile.map_or(-1, |t| t as i32));
    // La prima tessera sta nella prima riga: il suo indice non cambia.
    let Some(tile) = tile.filter(|&t| t > 0) else { return };
    let mut seen = 0;
    for (row, b) in data.iter().enumerate().filter(|(_, b)| b.kind == BlockKind::LibGrid) {
        seen += b.cards.len();
        if seen > tile {
            ui.invoke_show_page_row(row as i32, 0.0);
            return;
        }
    }
}

fn color(c: Rgb) -> slint::Color {
    slint::Color::from_rgb_u8(c.0, c.1, c.2)
}

// Il player grande usa playerTone, il mini lo scurisce ancora con miniTone.
fn set_player_tone(np: &NowPlaying, tone: Rgb) {
    np.set_tint(color(tone));
    np.set_mini_tint(color(theme::mini_tone(tone)));
    np.set_has_tint(true);
}

/// Token dell'interfaccia dalla palette `p` del tema. `overlay`: sono aperti player, coda o Wrapped,
/// che su Android hanno il tema scuro (con un tema chiaro diventa Scuro tutto ciò che sta sopra,
/// come PlayerOverlayTheme). I token `dark-*` sono sempre quelli scuri.
pub(crate) fn apply_palette(ui: &AppWindow, p: &theme::Palette, overlay: bool, icon: bool) {
    let t = ui.global::<Theme>();
    let d = p.dark_of();
    let p = if overlay { &d } else { p };
    let alpha = |c: Rgb, a: f32| slint::Color::from_argb_u8((a * 255.0).round() as u8, c.0, c.1, c.2);
    t.set_light(p.light);
    t.set_glass(p.glass);
    t.set_text(color(p.text_primary));
    t.set_exclude(color(p.danger));
    t.set_on_danger(color(p.on_danger));
    t.set_halo_on(p.halo.is_some());
    t.set_page_top(color(p.halo.unwrap_or(if p.light { p.background } else { p.story[0] })));
    // La barra senza sfocatura: velo quasi pieno, come il ripiego di appleGlass.
    t.set_bar_veil(alpha(p.card_surface, 0.98));
    t.set_bar_pill(alpha(p.accent, p.bar_pill()));
    t.set_mini_card(color(theme::mini_tone(d.card_surface)));
    t.set_mini_secondary(alpha(Rgb(255, 255, 255), theme::MINI_SECONDARY));
    t.set_bar_icon(color(p.bar_icon()));
    t.set_panel_veil(alpha(p.card_surface, p.panel_veil()));
    t.set_panel_dim(alpha(Rgb(0, 0, 0), p.panel_dim()));
    t.set_dark_background(color(d.background));
    t.set_dark_card(color(d.card_surface));
    t.set_dark_elevated(color(d.elevated_surface));
    t.set_dark_accent(color(d.accent));
    t.set_dark_accent_light(color(d.accent_light));
    t.set_dark_on_accent(color(d.on_accent));
    t.set_dark_text(color(d.text_primary));
    t.set_dark_text_secondary(color(d.text_secondary));
    t.set_background(color(p.background));
    t.set_surface(color(p.dark_surface));
    t.set_card(color(p.card_surface));
    t.set_elevated(color(p.elevated_surface));
    t.set_accent(color(p.accent));
    t.set_on_accent(color(p.on_accent));
    t.set_accent_light(color(p.accent_light));
    t.set_accent_deep(color(p.accent_deep));
    t.set_text_secondary(color(p.text_secondary));
    t.set_outline(color(p.outline));
    t.set_cta1(color(p.cta[0]));
    t.set_cta2(color(p.cta[1]));
    t.set_cta_ink(color(p.cta_ink));
    t.set_story1(color(p.story[0]));
    t.set_story2(color(p.story[1]));
    // Il logo è sempre cromatico: si mette una volta sola.
    if icon && ui.get_app_icon().size().width == 0 {
        ui.set_app_icon(app_icon());
    }
}

impl App {
    /// Tema scelto applicato subito (con Adattivo il colore attuale della copertina, senza attesa).
    pub fn apply_theme_now(&mut self) {
        let key = self.theme_key();
        self.accent.borrow_mut().jump(key);
        self.ui.global::<Theme>().set_fading(false);
        self.ui.global::<Theme>().set_adaptive(theme::is_adaptive(key));
        self.apply_colors(true);
    }

    /// Colori del tema nell'interfaccia e nella barra del titolo di Windows.
    pub fn apply_colors(&self, icon: bool) {
        let p = self.palette();
        apply_palette(&self.ui, &p, self.dark_overlay, icon);
        crate::win::title_bar(!p.light || self.dark_overlay);
    }

    /// Player, coda o Wrapped aperti o chiusi.
    pub fn set_dark_overlay(&mut self, on: bool) {
        if self.dark_overlay != on {
            self.dark_overlay = on;
            self.apply_colors(false);
        }
    }

    pub fn on_appearance(&self) -> bool {
        matches!(self.stack.last(), Some((Page::Settings(SettingsPage::Appearance), _)))
    }

    /// Windows è passato tra chiaro e scuro mentre l'app è aperta.
    pub fn system_theme_changed(&mut self, dark: bool) {
        if self.system_dark == dark {
            return;
        }
        let before = self.theme_key();
        self.system_dark = dark;
        let now = self.theme_key();
        diag::log(format!("UI: Windows {}, tema {now}", if dark { "scuro" } else { "chiaro" }));
        if now != before {
            self.apply_theme_now();
            self.render();
        }
    }
}

/// Icona della finestra e della barra delle applicazioni: il logo cromatico, sempre lo stesso
/// (come l'icona dell'eseguibile), qualunque sia il tema.
fn app_icon() -> slint::Image {
    static LOGO: &[u8] = include_bytes!("../../assets/logo_chroma_256.png");
    let Ok(img) = image::load_from_memory_with_format(LOGO, image::ImageFormat::Png) else { return slint::Image::default() };
    let rgba = img.to_rgba8();
    let (w, h) = rgba.dimensions();
    slint::Image::from_rgba8(slint::SharedPixelBuffer::clone_from_slice(rgba.as_raw(), w, h))
}

impl App {
    pub fn toast(&mut self, msg: impl Into<String>) {
        let msg = msg.into();
        diag::log(format!("UI: avviso \"{msg}\""));
        self.toast = Some((msg, Instant::now()));
        self.show_toast();
    }

    pub fn show_toast(&self) {
        let ts = self.ui.global::<ToastState>();
        match &self.toast {
            Some((m, at)) if at.elapsed() < Duration::from_secs(3) => {
                ts.set_text(m.as_str().into());
                ts.set_top(self.ui.get_show_full());
            }
            _ => ts.set_text(SharedString::new()),
        }
    }

    fn save_y(&mut self) {
        if self.stack.is_empty() {
            self.tab_y[self.tab] = self.spot();
            if self.tab == 2 {
                self.library_position = top_tile(&self.ui, &self.page.data).map(|tile| (tile, pages::grid_columns(self.ui.get_page_width())));
            }
        }
        self.ui.set_grid_anchor(-1);
    }

    fn restore_position(&mut self, spot: Spot) {
        let grid = self.library_position.filter(|_| self.stack.is_empty() && self.tab == 2);
        let changed = grid.is_some_and(|(_, cols)| cols != pages::grid_columns(self.ui.get_page_width()));
        self.render_at(if changed { Spot::default() } else { spot });
        if let Some((tile, _)) = grid {
            if changed {
                show_tile(&self.ui, &self.page.data, Some(tile));
            } else {
                self.ui.set_grid_anchor(tile as i32);
            }
        }
    }

    /// Apre una pagina sopra quella attuale.
    pub fn open(&mut self, p: Page) {
        let spot = self.spot();
        self.save_y();
        self.forward.clear();
        self.stack.push((p, spot));
        self.ui.invoke_focus_keys();
        // Come closeKeyboard() di Android: aprendo una pagina il campo di Cerca non è più attivo.
        self.search.focused = false;
        self.close_overlays();
        self.render_scrolled(0.0);
        self.load_top();
    }

    fn close_overlays(&mut self) {
        if self.ui.get_show_queue() {
            self.ui.set_show_queue(false);
        }
        if self.ui.get_show_full() {
            self.ui.set_show_full(false);
        }
        self.ui.global::<MenuState>().set_open(false);
    }

    pub fn back(&mut self) {
        let current = self.spot();
        if let Some((page, spot)) = self.stack.pop() {
            if !matches!(&page, Page::Local(v) if self.lib.playlist(&v.uid).is_none()) {
                self.forward.push((page, current));
            }
            self.restore_position(spot);
        }
    }

    fn forward(&mut self) {
        let Some((page, spot)) = self.forward.pop() else { return };
        let current = self.spot();
        self.save_y();
        self.search.focused = false;
        self.stack.push((page, current));
        self.ui.invoke_focus_keys();
        self.restore_position(spot);
        // I risultati asincroni aggiornano solo le pagine ancora nello stack.
        if matches!(self.stack.last().map(|(p, _)| p),
            Some(Page::Artist(ArtistView { load: Load::Loading, .. }) | Page::Album { load: Load::Loading, .. }
                | Page::YtList { load: Load::Loading, .. } | Page::Podcast { load: Load::Loading, .. }
                | Page::Disco { load: Load::Loading, .. } | Page::Category { .. })) {
            self.load_top();
        }
    }

    pub fn set_tab(&mut self, t: usize) {
        self.forward.clear();
        if t == self.tab && self.stack.is_empty() {
            // Seconda pressione sulla scheda: torna in cima.
            self.render_scrolled(0.0);
            return;
        }
        self.save_y();
        self.stack.clear();
        self.search.focused = false;
        self.tab = t;
        self.ui.set_tab(t as i32);
        // Prima di disegnare: aprendo Cerca si richiedono le copertine ancora mancanti.
        self.browse.checked = false;
        self.restore_position(self.tab_y[t].clone());
        if t == 0 {
            self.home_loads();
        }
    }

    /// Finestra o pannello cambiati di larghezza: la Libreria a griglia si rifà solo se cambia il
    /// numero di colonne, e la tessera che era in alto resta visibile.
    fn page_resized(&mut self) {
        let ui = self.ui.clone_strong();
        regrid(&ui, self, |a| &a.page.data, App::render);
    }

    /// `shown`: i dati sono della pagina che si sta guardando. Se intanto si è andati altrove
    /// quella pagina non va rifatta da capo.
    pub(crate) fn page_loaded(&mut self, shown: bool) {
        if shown {
            self.relayout_page();
        } else {
            self.render();
        }
    }

    /// Dati della pagina arrivati dalla rete: la lista si ricostruisce da zero alla stessa posizione.
    /// La ListView di Slint stima l'altezza delle righe da quelle già viste: passando da una sola
    /// riga "caricamento" a decine di righe, senza questo i brani di un album comparivano solo
    /// scorrendo.
    pub(crate) fn relayout_page(&mut self) {
        let spot = self.spot();
        self.render_at(spot);
    }

    /// Il punto a cui è scorsa la pagina mostrata.
    fn spot(&self) -> Spot {
        let row = self.ui.get_page_top_row();
        let name = usize::try_from(row).ok().and_then(|r| spot_name(self.page.data.get(r)?, self.page.acts.get(r)));
        Spot { y: -self.ui.get_page_y(), row, offset: self.ui.get_page_top_y(), name }
    }

    /// Rifà la pagina da capo e la riporta a quel punto.
    fn render_at(&mut self, spot: Spot) {
        match spot.target() {
            None => self.render_scrolled(spot.y),
            Some(row) => {
                self.render_scrolled(0.0);
                self.ui.invoke_show_page_row(spot.find(row, &self.page.data, &self.page.acts), spot.offset);
            }
        }
    }

    fn render_scrolled(&mut self, y: f32) {
        self.layout = self.layout.wrapping_add(1);
        self.ui.invoke_forget_page_row();
        self.page.clear();
        self.fixed.clear();
        self.dock.clear();
        self.render();
        self.ui.set_page_y(-y);
        if y == 0.0 && self.ui.get_settings_page() {
            self.ui.invoke_first_page_row();
        }
        if y > 0.0 {
            // Appena create le righe non hanno ancora la loro altezza: la ListView crede la pagina
            // corta e la riporta in cima. Fatto quel giro, si rimette il punto lasciato.
            let layout = self.layout;
            slint::Timer::single_shot(Duration::ZERO, move || {
                with_app(move |app| {
                    if app.layout == layout && app.ui.get_page_y() > -y {
                        app.ui.set_page_y(-y);
                    }
                })
            });
        }
    }

    /// Rifà la pagina mostrata (solo le righe cambiate arrivano a Slint).
    pub fn render(&mut self) {
        self.np().set_speed_label(if self.settings.speed == 1.0 { SharedString::new() } else { crate::speed::label(self.settings.speed).into() });
        let mut built = self.build();
        self.arrival.cards_at = built.cards_at;
        self.arrival_clock(crate::timeutil::now_ms());
        built.bottom_inset(self.now.queue.current.is_some() || (diag::shots() && self.np().get_has_current()));
        let ui = self.ui.clone_strong();
        self.ui.set_has_back(!self.stack.is_empty());
        self.ui.set_has_forward(!self.forward.is_empty());
        self.render_sidebar();
        let local = match self.stack.last() {
            Some((Page::Local(v), _)) if v.searching => Some(v.query.as_str()),
            _ => None,
        };
        let query = if self.tab == 1 && self.stack.is_empty() { self.search.query.as_str() } else { "" };
        if self.ui.get_global_query() != query { self.ui.set_global_query(query.into()); }
        let field = local.unwrap_or(query);
        if self.ui.get_field_text() != field { self.ui.set_field_text(field.into()); }
        self.ui.set_back_title(built.back_title.as_str().into());
        let icons = self.ui.global::<Icons>();
        let actions: Vec<Card> = built.back_actions.iter().map(|c| model::to_card(c, &icons, covers::SMALL)).collect();
        self.ui.set_back_actions(ModelRc::new(VecModel::from(actions)));
        self.ui.set_field_at(built.field_at);
        self.ui.set_field_placeholder(built.placeholder.as_str().into());
        self.ui.set_field_search(built.field_search);
        self.ui.set_has_halo(built.halo.is_some());
        self.ui.set_page_halo(model::rgb(built.halo));
        self.ui.set_flat_top(built.flat_top);
        self.ui.set_bar_style(built.bar);
        let was_settings = self.ui.get_settings_page();
        let rows = self.page.data.len();
        self.ui.set_settings_page(matches!(self.stack.last(), Some((Page::Settings(_), _))) || (self.stack.is_empty() && self.tab == 3));
        if self.stack.is_empty() && self.tab == 1 && self.search.query.trim().is_empty() {
            self.refresh_browse_covers();
        }
        self.fixed.sync(built.fixed, built.fixed_acts, &ui);
        self.page.sync(built.blocks, built.acts, &ui);
        // Righe ricreate: il comando che aveva il focus non c'è più e la tastiera (Spazio, Esc,
        // Ctrl+frecce) resterebbe muta. Le finestre aperte tengono il loro.
        if (was_settings || self.ui.get_settings_page()) && rows != self.page.data.len() && self.dialog.is_none() && !(self.tab == 1 && self.stack.is_empty()) {
            self.ui.invoke_focus_keys();
        }
        self.dock.sync(built.dock, built.dock_acts, &ui);
        self.backdrop.set_want(built.backdrop);
        self.apply_backdrop();
    }

    /// Carica quello che serve alla pagina in cima appena aperta.
    fn load_top(&mut self) {
        let net = self.net.clone();
        let Some((top, _)) = self.stack.last() else { return };
        match top {
            Page::Artist(a) => {
                let id = a.id.clone();
                spawn(&net, move |n| n.yt().artist(&id).map_err(|e| e.to_string()), {
                    let id = a.id.clone();
                    move |app, r: Result<ArtistPage, String>| {
                        for (p, _) in app.stack.iter_mut() {
                            if let Page::Artist(v) = p {
                                if v.id == id {
                                    v.load = match r.clone() {
                                        Ok(pg) => {
                                            v.name = pg.name.clone();
                                            Load::Ready(pg)
                                        }
                                        Err(e) => Load::Failed(friendly(&e)),
                                    };
                                }
                            }
                        }
                        let shown = matches!(app.stack.last(), Some((Page::Artist(v), _)) if v.id == id);
                    app.page_loaded(shown);
                    }
                });
                let id = a.id.clone();
                self.check_artist_page(id);
            }
            Page::Album { id, .. } => self.load_album(id.clone(), false),
            Page::YtList { id, .. } => {
                let id = id.clone();
                if let Some(pg) = self.yt_lists.get(&id).cloned() {
                    if let Some((Page::YtList { load, .. }, _)) = self.stack.last_mut() {
                        *load = Load::Ready(pg);
                    }
                    self.render();
                    return;
                }
                let id2 = id.clone();
                spawn(&net, move |n| n.yt().playlist(&id, None, 500, |_, _| {}).map_err(|e| e.to_string()), move |app, r| {
                    if let Ok(pg) = &r {
                        app.browse_cover_seen(&id2, &pg.thumb);
                        app.yt_lists.insert(id2.clone(), pg.clone());
                    }
                    for (p, _) in app.stack.iter_mut() {
                        if let Page::YtList { id, load, .. } = p {
                            if *id == id2 {
                                *load = match r.clone() {
                                    Ok(pg) => Load::Ready(pg),
                                    Err(e) => Load::Failed(friendly(&e)),
                                };
                            }
                        }
                    }
                    let shown = matches!(app.stack.last(), Some((Page::YtList { id, .. }, _)) if *id == id2);
                    app.page_loaded(shown);
                });
            }
            Page::Podcast { show, .. } => {
                let id2 = show.id.clone();
                let id = show.id.clone();
                spawn(&net, move |n| n.yt().playlist(&id, None, 500, |_, _| {}).map_err(|e| e.to_string()), move |app, r| {
                    if let Ok(pg) = &r {
                        // Puntate: subito fuori da statistiche, Wrapped e ascoltati di recente.
                        let ids: Vec<String> = pg.tracks.iter().map(|t| t.id.clone()).collect();
                        app.lib.mark_podcasts(&ids);
                    }
                    for (p, _) in app.stack.iter_mut() {
                        if let Page::Podcast { show, load } = p {
                            if show.id == id2 {
                                *load = match r.clone() {
                                    Ok(pg) => Load::Ready(pg),
                                    Err(e) => Load::Failed(friendly(&e)),
                                };
                            }
                        }
                    }
                    let shown = matches!(app.stack.last(), Some((Page::Podcast { show, .. }, _)) if show.id == id2);
                    app.page_loaded(shown);
                });
            }
            Page::Disco { rf, .. } => {
                let rf = rf.clone();
                let key = rf.browse_id.clone();
                spawn(&net, move |n| n.yt().discography(&rf).map_err(|e| e.to_string()), move |app, r| {
                    for (p, _) in app.stack.iter_mut() {
                        if let Page::Disco { rf, load, .. } = p {
                            if rf.browse_id == key {
                                *load = match r.clone() {
                                    Ok(v) => Load::Ready(v),
                                    Err(e) => Load::Failed(friendly(&e)),
                                };
                            }
                        }
                    }
                    let shown = matches!(app.stack.last(), Some((Page::Disco { rf, .. }, _)) if rf.browse_id == key);
                    app.page_loaded(shown);
                });
            }
            Page::Local(v) => {
                let uid = v.uid.clone();
                self.fetch_meta_if_needed(&uid);
                self.load_suggested();
            }
            Page::Category { key, .. } => {
                let key = key.clone();
                self.load_category(&key);
            }
            _ => {}
        }
    }

    pub fn retry_top(&mut self) {
        if let Some((p, _)) = self.stack.last_mut() {
            match p {
                Page::Artist(a) => a.load = Load::Loading,
                Page::Album { load, .. } => *load = Load::Loading,
                Page::YtList { load, .. } => *load = Load::Loading,
                Page::Podcast { load, .. } => *load = Load::Loading,
                Page::Disco { load, .. } => *load = Load::Loading,
                _ => {}
            }
        }
        self.render();
        self.load_top();
    }

    /// Copertina arrivata: righe, player e storia del Wrapped che la usano.
    fn cover_arrived(&mut self, done: covers::Loaded) {
        let (url, size, entry) = model::store(done);
        let ui = self.ui.clone_strong();
        // Risultato principale: il fondo prende il colore della copertina appena arrivata.
        if self.page.data.iter().any(|b| b.kind == BlockKind::Top && b.cover == url) {
            self.render();
        }
        self.page.cover_arrived(&url, &ui);
        self.sidebar.cover_arrived(&url, &ui);
        self.fixed.cover_arrived(&url, &ui);
        if entry.image.size().width > 0 && self.backdrop.wants(&url) {
            self.apply_backdrop();
        }
        self.dialog_list.cover_arrived(&url, &ui);
        self.queue_list.cover_arrived(&url, &ui);
        self.upnext_list.cover_arrived(&url, &ui);
        self.links_list.cover_arrived(&url, &ui);
        self.now_cover_arrived(&url, size, &entry);
        self.story_cover_arrived(&url);
    }
}

pub fn run(http: ureq::Agent, repo: Arc<ConfigRepository>) -> Result<(), slint::PlatformError> {
    // Una sola Hybris con gli stessi dati: un secondo avvio porta avanti la finestra già aperta.
    if !diag::shots() && !crate::win::single_instance(&diag::data_dir()) {
        diag::log("Hybris è già aperta: porto avanti la sua finestra e chiudo questa copia");
        return Ok(());
    }
    // Grafica con la scheda video (FemtoVG su OpenGL, di base) o Leggera (renderer software):
    // la scelta è in Impostazioni > Aspetto e vale dal prossimo avvio; HYBRIS_RENDERER la scavalca.
    let wanted = std::env::var("HYBRIS_RENDERER").unwrap_or_default();
    let gpu = match wanted.as_str() {
        "software" => false,
        "femtovg" | "gpu" => true,
        _ => Settings::load_from(&Settings::path()).gpu(),
    };
    let renderer = if gpu { "femtovg" } else { "software" };
    if player_shots::headless() {
        player_shots::install()?;
    } else if let Err(e) = slint::BackendSelector::new().backend_name("winit".into()).renderer_name(renderer.into()).select() {
        diag::log(format!("UI: renderer {renderer} non disponibile ({e}), uso software"));
        slint::BackendSelector::new().backend_name("winit".into()).renderer_name("software".into()).select()?;
    }
    diag::log(format!("UI: renderer {renderer}"));
    if !diag::shots() {
        let (repo, http) = (repo.clone(), http.clone());
        std::thread::spawn(move || {
            repo.refresh(&http, CONFIG_URL);
        });
    }
    let app = create_app(http.clone(), repo)?;
    let ui = app.ui.clone_strong();
    {
        let weak = ui.as_weak();
        let loader = Loader::new(http, move |done| {
            let _ = weak.upgrade_in_event_loop(move |_| with_app(move |app| app.cover_arrived(done)));
        });
        model::set_loader(loader);
    }
    APP.with(|cell| *cell.borrow_mut() = Some(app));
    run_window(ui)
}

fn create_app(http: ureq::Agent, repo: Arc<ConfigRepository>) -> Result<App, slint::PlatformError> {
    let mut settings = Settings::load_from(&Settings::path());
    if diag::shots() {
        if let Ok(key) = std::env::var("HYBRIS_SHOTS_THEME") {
            settings.theme_follow_system = false;
            settings.pick_theme(&key);
        }
        if let Ok(lang) = std::env::var("HYBRIS_SHOTS_LANG") { settings.language = lang; }
    }
    if !diag::shots() {
        crate::store::set_limit_mb(settings.cache_limit_mb);
    }
    let ex = Arc::new(Extractor::new(InnerTube::new(http.clone(), repo.clone())));
    let player = Player::new(ex.clone(), settings.quality());
    player.send(Cmd::Volume(settings.volume));
    player.send(Cmd::Fx(settings.fx()));
    player.send(Cmd::Crossfade(settings.crossfade_s));
    player.send(Cmd::Speed(settings.speed));
    let ui = AppWindow::new()?;
    // Lingua: dopo la finestra, perché anche i testi dei file .slint la seguano.
    diag::log(format!("UI: lingua {}", crate::i18n::apply(&settings.language)));
    pages::set_country(&settings.country);
    covers::set_scale(ui.window().scale_factor());
    ui.global::<NowPlaying>().set_volume(settings.volume.clamp(0.0, 1.0));
    ui.set_side_open(settings.side_panel);
    ui.set_library_width(settings.library_width as f32);
    ui.set_panel_width(settings.panel_width as f32);
    let system_dark = crate::win::system_dark();
    let key = settings.active_theme(system_dark);
    let accent = accent::AccentAnim::new(settings.last_accent, key);
    let cloud_view = cloud::CloudView::new();
    ui.global::<Theme>().set_adaptive(theme::is_adaptive(key));
    apply_palette(&ui, &accent.shown, false, true);
    crate::win::title_bar(!accent.shown.light);
    if let Some(area) = crate::win::work_area() {
        let (x, y, w, h) = crate::win::initial_geometry(area, ui.window().scale_factor());
        ui.window().set_position(slint::PhysicalPosition::new(x, y));
        ui.window().set_size(slint::PhysicalSize::new(w as u32, h as u32));
    }
    let dir = diag::data_dir();
    let mut app = App {
        ui: ui.clone_strong(),
        net: Arc::new(Net { http, ex }),
        repo,
        player,
        lib: Library::open(&dir),
        rel: ReleaseStore::open(&dir),
        settings,
        tab: 0,
        tab_y: Default::default(),
        library_position: None,
        layout: 0,
        stack: Vec::new(),
        forward: Vec::new(),
        sidebar: List::new(),
        search: SearchView {
            query: String::new(),
            filter: SearchFilter::All,
            podcast: false,
            seq: 0,
            play_seq: 0,
            state: SearchState::Idle,
            suggest: Suggest::default(),
            suggest_seq: 0,
            recents: crate::searchhist::load(&crate::searchhist::path()),
            focused: false,
            pool: None,
            timer: slint::Timer::default(),
        },
        libv: LibraryView { section: 0, filter: TagFilter::default(), tags_open: false, personal_gen: 0 },
        page: List::new(),
        fixed: List::new(),
        dock: List::new(),
        backdrop: Default::default(),
        dialog_list: List::new(),
        queue_list: List::new(),
        upnext_list: List::new(),
        links_list: List::new(),
        links: None,
        menu: Vec::new(),
        dialog: None,
        upd: updates::UpdateView::default(),
        toast: None,
        yt_lists: HashMap::new(),
        browse: browse::BrowseCovers::load(),
        mixes: mixes::Mixes::load(),
        yt_loading: Default::default(),
        arrival: arrival::Arrival::default(),
        now: nowplaying::NowState::new(),
        connect: if diag::shots() { Default::default() } else { connect::ConnectView::new() },
        cast: Default::default(),
        cloud: cloud_view,
        home_filter: 0,
        home_requests: Default::default(),
        accent: RefCell::new(accent),
        system_dark,
        dark_overlay: false,
    };
    ui.set_page_blocks(app.page.rc());
    ui.set_library_rows(app.sidebar.rc());
    ui.set_fixed_blocks(app.fixed.rc());
    ui.set_dock_blocks(app.dock.rc());
    ui.set_queue_blocks(app.queue_list.rc());
    ui.global::<NowPlaying>().set_up_next(app.upnext_list.rc());
    ui.global::<NowPlaying>().set_links(app.links_list.rc());
    ui.global::<DialogState>().set_blocks(app.dialog_list.rc());
    app.cloud.start_gen(app.lib.sync_gen());
    app.now.attach(&ui);
    if let Some(e) = app.lib.save_error.clone() {
        app.toast(e);
    }
    Ok(app)
}

fn run_window(ui: AppWindow) -> Result<(), slint::PlatformError> {
    wire(&ui);
    with_app(|app| {
        app.render();
        app.home_loads();
        if !diag::shots() { app.start_update_checks(); }
    });
    // Barra del titolo del tema e «Segui il sistema»: serve la finestra di Windows, che nasce col
    // ciclo degli eventi.
    if !player_shots::headless() { hook_window(50); }
    // Tasti multimediali della tastiera (anche a finestra in secondo piano).
    if !diag::shots() {
        crate::win::media_keys(|k| {
            let _ = slint::invoke_from_event_loop(move || with_app(move |app| app.media_key(k)));
        });
    }
    let timer = slint::Timer::default();
    if !diag::shots() || std::env::var_os("HYBRIS_SHOTS_PLAY").is_some() {
        timer.start(slint::TimerMode::Repeated, Duration::from_millis(200), || with_app(|app| app.tick()));
    }
    // Playlist importate da YouTube: si allineano a quella online poco dopo l'avvio e poi ogni
    // mezz'ora con l'app aperta (ytsync.rs).
    if !diag::shots() {
        std::thread::spawn(|| {
            std::thread::sleep(Duration::from_secs(20));
            loop {
                let _ = slint::invoke_from_event_loop(|| with_app(|app| app.sync_yt_playlists(None, crate::ytsync::PERIOD)));
                std::thread::sleep(crate::ytsync::PERIOD);
            }
        });
    }
    if let Some(q) = std::env::var_os("HYBRIS_DEMO") {
        let q = q.to_string_lossy().to_string();
        with_app(move |app| app.demo(q));
    }
    if let Some(dir) = std::env::var_os("HYBRIS_SHOTS") {
        shots(&ui, PathBuf::from(dir));
    }
    // Prova della sfumatura Adattivo: suona i recenti, poi passa al brano dopo due
    // volte (sempre in pausa), registra i fotogrammi (accent.rs) e si chiude.
    if std::env::var_os("HYBRIS_ACCENT_REC").is_some() {
        ui.window().set_size(slint::LogicalSize::new(1280.0, 860.0));
        slint::Timer::single_shot(Duration::from_secs(2), || {
            with_app(|app| {
                let recent = app.lib.recent(40);
                app.play_tracks(&recent, 0, tr("Ascoltati di recente"), false, false);
            })
        });
        slint::Timer::single_shot(Duration::from_millis(3000), || with_app(|app| app.player.send(Cmd::Toggle)));
        for at in [8_000u64, 15_000] {
            slint::Timer::single_shot(Duration::from_millis(at), || with_app(|app| app.player.send(Cmd::Next)));
            slint::Timer::single_shot(Duration::from_millis(at + 600), || with_app(|app| app.player.send(Cmd::Toggle)));
        }
        slint::Timer::single_shot(Duration::from_secs(22), || {
            let _ = slint::quit_event_loop();
        });
    }
    if std::env::var_os("HYBRIS_TOUR").is_some() {
        tour::start(&ui);
    }
    // Partito da solo con il PC: finestra ridotta a icona, il player si usa dalla barra delle applicazioni.
    // set_minimized prima del ciclo degli eventi viene ignorato (la finestra di sistema non c'è ancora):
    // si ripete dentro il ciclo, un paio di volte, e si smette se la finestra è già a icona.
    if crate::startup::started_by_autostart() && ui.show().is_ok() {
        for ms in [300u64, 1200, 3000] {
            let weak = ui.as_weak();
            slint::Timer::single_shot(std::time::Duration::from_millis(ms), move || {
                if let Some(ui) = weak.upgrade() {
                    if !ui.window().is_minimized() {
                        ui.window().set_minimized(true);
                    }
                }
            });
        }
    }
    // Collegamento sul desktop al primo avvio (una volta sola, fuori dal thread dell'interfaccia).
    if !diag::shots() {
        std::thread::spawn(|| crate::startup::ensure_desktop_shortcut(&crate::diag::data_dir()));
    }
    let res = ui.run();
    with_app(|app| app.shutdown());
    res
}

/// Prova visiva (HYBRIS_SHOTS=cartella): la finestra, visibile, passa da sola per le schede e
/// il player e salva un PNG di ognuna, per confrontarle con il tablet. Poi l'app si chiude.
fn shots(ui: &AppWindow, dir: PathBuf) {
    let _ = std::fs::create_dir_all(&dir);
    let mut steps: Vec<(&'static str, u64)> = vec![
        ("home", 9), ("cerca", 4), ("cerca-recenti", 3), ("cerca-suggerimenti", 6), ("categoria", 6), ("ricerca", 6), ("libreria", 3), ("libreria-elenco", 3), ("libreria-piu", 2), ("libreria-altro", 2), ("cronologia", 3), ("lista", 3), ("ordina", 2), ("ordina-inverso", 2), ("casuale-spento", 2), ("casuale-attivo", 2), ("lista-menu", 2), ("lista-cerca", 2), ("lista-modifica", 2), ("lista-tag", 2), ("lista-caricamento", 2), ("lista-errore", 2), ("lista-vuota", 2), ("lista-uno", 2), ("lista-titolo", 3), ("lista-mille", 4), ("lista-mille-giu", 3), ("statistiche", 3), ("statistiche-giu", 2), ("statistiche-sempre", 3), ("cerca-artista", 6), ("artista", 9), ("artista-giu", 2), ("artista-poco", 2), ("album", 8), ("artista-torna", 3), ("cerca-podcast", 6), ("podcast", 9), ("lista-sel", 3), ("lista-attiva", 8), ("lista-pausa", 3),
    ];
    steps.extend(settings_ui::SHOTS.iter().map(|&name| (name, 2)));
    steps.extend([("menu", 3), ("dialogo", 3), ("elimina", 3), ("collegamenti", 8), ("storia", 3), ("storia-2", 3), ("storia-fine", 3), ("avviso", 2)]);
    steps.extend(player_shots::STEPS.iter().map(|&name| (name, 2)));
    // Uscite in arrivo (dati finti): solo se chieste con HYBRIS_SHOTS_ONLY.
    steps.extend([("arrivo-album", 2), ("arrivo-giorno", 2), ("arrivo-ore", 2), ("arrivo-home", 2), ("arrivo-artista", 2)]);
    steps.push(("fine", 1));
    // HYBRIS_SHOTS_ONLY=suono,aspetto: solo quelle schermate (più la Home iniziale e la fine).
    let steps: Vec<(&'static str, u64)> = match std::env::var("HYBRIS_SHOTS_ONLY") {
        Ok(only) => steps.into_iter().filter(|s| s.0 == "home" || s.0 == "fine" || only.split(',').any(|o| o.trim() == s.0)).collect(),
        Err(_) => steps.into_iter().filter(|s| !matches!(s.0, "ordina" | "ordina-inverso" | "casuale-spento" | "casuale-attivo") && !["lista-", "statistiche", "cerca-artista", "artista", "album", "cerca-podcast", "podcast", "arrivo"].iter().any(|p| s.0.starts_with(p) && !matches!(s.0, "lista-sel" | "lista-attiva" | "lista-pausa"))).collect(),
    };
    // Con HYBRIS_SHOTS_WIDE la finestra è larga come un monitor: si vede il pannello In riproduzione.
    if std::env::var_os("HYBRIS_SHOTS_WIDE").is_some() {
        ui.window().set_size(slint::LogicalSize::new(1280.0, 860.0));
    }
    if player_shots::headless() {
        if let Some(scale_factor) = std::env::var("HYBRIS_SHOTS_SCALE").ok().and_then(|v| v.parse::<f32>().ok()).filter(|v| (1.0..=3.0).contains(v)) {
            ui.window().dispatch_event(slint::platform::WindowEvent::ScaleFactorChanged { scale_factor });
        }
    }
    // HYBRIS_SHOTS_SIZE=1000x1800: misura libera, per vedere le sezioni in fondo alla Home.
    if let Some((w, h)) = std::env::var("HYBRIS_SHOTS_SIZE").ok().and_then(|s| {
        let (w, h) = s.split_once('x')?;
        Some((w.trim().parse::<f32>().ok()?, h.trim().parse::<f32>().ok()?))
    }) {
        ui.window().set_size(slint::LogicalSize::new(w, h));
    }
    // Con HYBRIS_SHOTS_PANEL un brano finto, senza audio: il pannello In riproduzione resta aperto
    // e si vede la pagina più stretta.
    if std::env::var_os("HYBRIS_SHOTS_PANEL").is_some() {
        let np = ui.global::<NowPlaying>();
        np.set_has_current(true);
        np.set_links_state(2);
        np.set_lyrics_state(4);
        np.set_source("Viaggio in auto".into());
        np.set_title("Canzone di prova".into());
        np.set_artist("Artista di prova".into());
    }
    // Con HYBRIS_SHOTS_PLAY si carica l'ultimo brano ascoltato (e si mette subito in pausa), per
    // vedere mini player e colore Adattivo.
    if std::env::var_os("HYBRIS_SHOTS_PLAY").is_some() {
        slint::Timer::single_shot(Duration::from_secs(2), || {
            with_app(|app| {
                let recent = app.lib.recent(40);
                app.play_tracks(&recent, 0, tr("Ascoltati di recente"), false, false);
            })
        });
        // In pausa e a metà brano: il testo ha una riga accesa, senza suonare (né contare ascolti).
        // Con HYBRIS_SHOTS_PLAY=suona il brano continua (prove di consumo durante l'ascolto).
        let keep = std::env::var("HYBRIS_SHOTS_PLAY").is_ok_and(|v| v == "suona");
        slint::Timer::single_shot(Duration::from_millis(3500), move || {
            with_app(move |app| {
                if !keep {
                    app.player.send(Cmd::Toggle);
                }
                app.player.send(Cmd::Seek(60_000));
            })
        });
    }
    let weak = ui.as_weak();
    fn go(weak: slint::Weak<AppWindow>, dir: PathBuf, steps: std::rc::Rc<Vec<(&'static str, u64)>>, i: usize, restore_y: Option<f32>) {
        let Some((name, wait)) = steps.get(i).copied() else { return };
        let delay = if player_shots::headless() && std::env::var_os("HYBRIS_SHOTS_NET").is_none() { Duration::from_millis(450) } else { Duration::from_secs(wait) };
        // Senza finestra le copertine si chiedono solo disegnando: un disegno prima dello scatto.
        if std::env::var_os("HYBRIS_SHOTS_NET").is_some() {
            let weak = weak.clone();
            slint::Timer::single_shot(delay.saturating_sub(Duration::from_millis(1900)), move || {
                if let Some(ui) = weak.upgrade() { let _ = ui.window().take_snapshot(); }
            });
        }
        slint::Timer::single_shot(delay, move || {
            let Some(ui) = weak.upgrade() else { return };
            if name == "fine" {
                let _ = slint::quit_event_loop();
                return;
            }
            if name == "finto" {
                ui.global::<NowPlaying>().set_connected(true);
                ui.global::<NowPlaying>().set_progress(0.295);
            }
            match ui.window().take_snapshot() {
                Ok(buf) => {
                    let (w, h) = (buf.width(), buf.height());
                    if let Some(img) = image::RgbaImage::from_raw(w, h, buf.as_bytes().to_vec()) {
                        let _ = img.save(dir.join(format!("{name}.png")));
                    }
                }
                Err(e) => diag::log(format!("shots: {e}")),
            }
            // HYBRIS_SHOTS_BURST=<schermata>: altri 4 fotogrammi di quella schermata a 0,9 s l'uno
            // dall'altro, per vedere le animazioni (es. i titoli lunghi che scorrono).
            if std::env::var("HYBRIS_SHOTS_BURST").is_ok_and(|v| v == name) {
                for k in 1..=4u64 {
                    let (weak, dir) = (ui.as_weak(), dir.clone());
                    slint::Timer::single_shot(Duration::from_millis(900 * k), move || {
                        let Some(ui) = weak.upgrade() else { return };
                        if let Ok(buf) = ui.window().take_snapshot() {
                            if let Some(img) = image::RgbaImage::from_raw(buf.width(), buf.height(), buf.as_bytes().to_vec()) {
                                let _ = img.save(dir.join(format!("{name}-{k}.png")));
                            }
                        }
                    });
                }
            }
            if let Some(y) = restore_y {
                with_app(move |app| {
                    app.ui.set_page_blocks(app.page.rc());
                    app.ui.set_page_y(y);
                });
            }
            let mut restore_y = None;
            // Anche con ONLY il passo successivo non deve ereditare la conferma di eliminazione.
            if ui.global::<DialogState>().get_open() {
                with_app(|app| app.close_dialog());
            }
            // Prepara la schermata successiva.
            match steps.get(i + 1).map(|s| s.0) {
                Some("cerca") => with_app(|app| app.set_tab(1)),
                // Ricerche recenti finte (in memoria, niente su disco) e suggerimenti mentre si scrive.
                Some("cerca-recenti") => with_app(|app| {
                    use crate::searchhist::{RecentKind, RecentSearch};
                    let cover = app.lib.recent(1).first().map(|t| t.low_thumb()).unwrap_or_default();
                    app.set_tab(1);
                    app.search.focused = true;
                    app.search.recents = vec![
                        RecentSearch::new(RecentKind::Query, "lucio dalla", "lucio dalla", "Ricerca", ""),
                        RecentSearch::new(RecentKind::Song, "a", "Un brano dal titolo davvero molto lungo che non ci sta", "Brano • Artista", &cover),
                        RecentSearch::new(RecentKind::Artist, "b", "Artista di prova", "Artista", &cover),
                        RecentSearch::new(RecentKind::Album, "c", "Album senza copertina", "Album • 2025", ""),
                    ];
                    app.render_scrolled_top();
                }),
                Some("cerca-suggerimenti") => with_app(|app| {
                    app.set_tab(1);
                    app.ui.set_field_text("never".into());
                    app.field_edited("never".into());
                }),
                Some("categoria") => with_app(|app| app.open_target(pages::Target::Category { key: "pop".into(), title: tr("Pop").into() })),
                Some("ricerca") => with_app(|app| {
                    app.set_tab(1);
                    app.search_for("lucio dalla");
                }),
                Some("libreria") => with_app(|app| {
                    app.set_tab(2);
                    app.libv.section = pages::LIB_PLAYLISTS;
                    app.settings.library_grid = true;
                    app.page.clear();
                    app.render_scrolled_top();
                }),
                // L'altra vista della Libreria (senza salvare la scelta).
                Some("libreria-elenco") => with_app(|app| {
                    app.set_tab(2);
                    app.settings.library_grid = false;
                    app.page.clear();
                    app.render_scrolled_top();
                }),
                Some("libreria-piu") => with_app(|app| {
                    app.set_tab(2);
                    let w = app.ui.get_page_width();
                    app.on_menu("fixed", "title", 0, 0, w - 60.0, 64.0);
                }),
                Some("libreria-altro") => with_app(|app| {
                    app.close_menu();
                    app.settings.library_grid = true;
                    app.page.clear();
                    app.render_scrolled_top();
                    let w = app.ui.get_page_width();
                    app.on_menu("fixed", "title", 0, 1, w - 20.0, 64.0);
                }),
                Some("cronologia") => with_app(|app| {
                    app.close_menu();
                    app.open_target(pages::Target::History);
                }),
                // Pulsanti di una playlist: normali, poi Pausa e Casuale accesi mentre suona, poi in pausa.
                Some("lista") => with_app(|app| {
                    if let Some(p) = app.lib.playlists().into_iter().find(|p| p.count > 0) {
                        // Copertina di prova solo in memoria (playlistcover::set).
                        if let Some(img) = std::env::var_os("HYBRIS_SHOTS_COVER") {
                            if let Err(e) = crate::playlistcover::set(&p.uid, std::path::Path::new(&img)) {
                                diag::log(format!("shots: copertina: {e}"));
                            }
                        }
                        app.open_target(pages::Target::Local(p.uid));
                    }
                }),
                Some("ordina") => with_app(|app| app.on_menu("page", "sort", 0, 0, 300.0, 250.0)),
                Some("ordina-inverso") => with_app(|app| {
                    if let Some(uid) = app.top_local().map(|v| v.uid.clone()) {
                        let key = app.lib.sort_state(&uid).key;
                        app.on_menu("page", "sort", 0, 0, 300.0, 250.0);
                        if let Some(i) = app.menu.iter().position(|m| matches!(&m.action, actions::MenuAction::Sort(_, k) if *k == key)) {
                            app.menu_picked(i);
                        }
                    }
                }),
                // La striscia dei pulsanti con il casuale spento e acceso (dati finti, nessun comando).
                Some(step @ ("casuale-spento" | "casuale-attivo")) => {
                    with_app(|app| app.close_menu());
                    restore_y = Some(ui.get_page_y());
                    ui.set_page_y(0.0);
                    let icons = ui.global::<Icons>();
                    let on = step == "casuale-attivo";
                    let cards = vec![
                        Card { title: tr("Riproduci").into(), icon: icons.get_play(), ..Default::default() },
                        Card { title: tr("Casuale").into(), icon: icons.get_shuffle(), selected: on, ..Default::default() },
                    ];
                    ui.set_page_blocks(ModelRc::new(VecModel::from(vec![Block {
                        kind: BlockKind::Buttons,
                        mode: pages::STRIP,
                        cards: ModelRc::new(VecModel::from(cards)),
                        ..Default::default()
                    }])));
                }
                Some("lista-menu") => with_app(|app| {
                    let w = app.ui.get_page_width();
                    app.bar_action(1, w - 24.0, 60.0);
                }),
                Some("lista-cerca") => with_app(|app| {
                    app.close_menu();
                    app.back_action(0);
                }),
                Some("lista-modifica") => with_app(|app| {
                    app.back_action(0);
                    app.back_action(2);
                }),
                Some("lista-tag") => with_app(|app| {
                    app.close_menu();
                    if let Some(v) = app.top_local() {
                        v.edit = false;
                        v.searching = false;
                        v.tags_open = true;
                        app.render_scrolled_top();
                    }
                }),
                Some(step @ ("lista-caricamento" | "lista-errore")) => with_app(move |app| {
                    // Stati ripetibili senza simulare un guasto della rete del PC.
                    let load = if step == "lista-caricamento" { Load::Loading } else { Load::Failed(friendly("dns")) };
                    app.stack.push((Page::Album { id: String::new(), title: tr("Album").into(), load }, Spot::default()));
                    app.render_scrolled(0.0);
                }),
                // Playlist di prova con questi nomi (se nei dati ci sono): vuota, un brano, titolo
                // lunghissimo, mille brani.
                Some(step @ ("lista-vuota" | "lista-uno" | "lista-titolo" | "lista-mille")) => {
                    let uid = step.trim_start_matches("lista-").to_string();
                    with_app(|app| {
                        app.close_menu();
                        if app.lib.playlists().iter().any(|p| p.uid == uid) {
                            app.open_target(pages::Target::Local(uid));
                        }
                    });
                }
                Some("lista-mille-giu") => ui.set_page_y(-20000.0),
                Some("statistiche-giu") => ui.set_page_y(-520.0),
                Some("statistiche-sempre") => with_app(|app| {
                    if let Some((Page::Stats { period, .. }, _)) = app.stack.last_mut() {
                        *period = Period::All;
                    }
                    app.page.clear();
                    app.render_scrolled_top();
                }),
                Some("cerca-artista" | "cerca-podcast") => {
                    let podcast = steps.get(i + 1).is_some_and(|s| s.0 == "cerca-podcast");
                    with_app(move |app| {
                        app.close_menu();
                        app.set_tab(1);
                        app.search.podcast = podcast;
                        app.search_for("coldplay");
                    });
                }
                // Il primo risultato dell'artista, poi il primo album della sua pagina, poi il primo programma.
                Some("artista") => with_app(|app| app.shot_open(|t| matches!(t, pages::Target::Artist { .. }))),
                Some("artista-giu") => ui.set_page_y(-520.0),
                // Poco sotto la testata, poi un album e indietro: la foto deve tornare al suo posto.
                Some("artista-poco") => ui.set_page_y(-200.0),
                Some("artista-torna") => with_app(|app| app.back()),
                Some("album") => with_app(|app| app.shot_open(|t| matches!(t, pages::Target::Album { .. }))),
                Some("podcast") => with_app(|app| app.shot_open(|t| matches!(t, pages::Target::Podcast(_)))),
                Some("statistiche") => with_app(|app| {
                    app.close_menu();
                    app.open_target(pages::Target::Stats);
                }),
                // Barra di selezione (tasto "Seleziona brani" della playlist aperta).
                Some("lista-sel") => with_app(|app| {
                    app.close_menu();
                    if app.top_local().is_none() {
                        app.set_tab(2);
                        if let Some(p) = app.lib.playlists().into_iter().find(|p| p.count > 0) {
                            app.open_target(pages::Target::Local(p.uid));
                        }
                    }
                    app.back_action(1);
                }),
                Some(step @ ("lista-attiva" | "lista-pausa")) => with_app(move |app| {
                    if let Some(p) = app.lib.playlists().into_iter().find(|p| p.count > 0) {
                        let list = app.lib.playlist_tracks(&p.uid);
                        if list.is_empty() { return; }
                        app.set_tab(2);
                        app.now.list_playing = step == "lista-attiva";
                        app.now.current_id = list[0].id.clone();
                        app.now.queue = crate::audio::QueueView {
                            source: p.name,
                            current: Some(0),
                            shuffle: crate::audio::ShuffleMode::On,
                            items: list.into_iter().map(|track| crate::queue::QueueItem { track, user_queued: false, order: None }).collect(),
                            ..Default::default()
                        };
                        app.update_track_flags();
                        app.np().set_has_current(true);
                        app.np().set_playing(app.now.list_playing);
                        app.open_target(pages::Target::Local(p.uid));
                    }
                }),
                Some(step) if settings_ui::SHOTS.contains(&step) => with_app(move |app| app.settings_shot(step)),
                // Menu di un brano, finestre, storia del Wrapped e avviso: colori sopra la pagina.
                Some("menu") => {
                    with_app(|app| {
                        app.set_tab(2);
                        if let Some(p) = app.lib.playlists().into_iter().find(|p| p.count > 0) {
                            app.open_target(pages::Target::Local(p.uid));
                        }
                    });
                    with_app(|app| {
                        if let Some(i) = (0..app.page.data.len()).find(|&i| matches!(app.page.act(i), pages::Act::Track(_))) {
                            app.on_menu("page", "track", i, 0, 380.0, 260.0);
                        }
                    });
                }
                Some("dialogo") => with_app(|app| app.open_dialog(actions::Dialog::NewPlaylist { tracks: Vec::new(), move_from: None })),
                Some("elimina") => with_app(|app| {
                    if let Some(p) = app.lib.playlists().into_iter().next() {
                        app.open_dialog(actions::Dialog::DeletePlaylist { uid: p.uid, name: p.name });
                    }
                }),
                Some("collegamenti") if !diag::offline_shots() => with_app(|app| {
                    app.close_dialog();
                    if let Some(t) = app.lib.recent(1).first() {
                        app.show_links(t);
                    }
                }),
                Some("storia") => with_app(|app| {
                    app.close_dialog();
                    app.open_story(Period::Week, 0);
                }),
                Some("storia-2") => ui.global::<StoryState>().set_index(1),
                Some("storia-fine") => {
                    let st = ui.global::<StoryState>();
                    st.set_index(slint::Model::row_count(&st.get_cards()).saturating_sub(1) as i32);
                }
                Some("avviso") => {
                    ui.global::<StoryState>().set_open(false);
                    ui.set_show_full(false);
                    ui.set_show_queue(false);
                    with_app(|app| {
                        app.back();
                        app.set_tab(0);
                        app.toast("Avviso di prova");
                    });
                }
                Some(step) if (player_shots::STEPS.contains(&step) || step == "collegamenti") && std::env::var_os("HYBRIS_SHOTS_PLAY").is_none() => {
                    with_app(move |app| player_shots::prepare(app, step));
                }
                Some("player") => {
                    ui.set_show_full(true);
                    ui.invoke_player_opened(true);
                }
                Some("finto-menu") => with_app(|app| app.open_menu_shot()),
                Some("schede") => {
                    with_app(|app| app.close_menu());
                    ui.global::<NowPlaying>().set_shots_scroll(ui.window().size().height as f32 / ui.window().scale_factor() - 120.0);
                }
                Some("testo") => ui.global::<NowPlaying>().invoke_lyrics_toggled(),
                Some("pannello") => {
                    ui.global::<NowPlaying>().set_lyrics_open(false);
                    ui.set_show_full(false);
                    ui.invoke_player_opened(false);
                }
                Some("pannello-giu") => ui.global::<NowPlaying>().set_shots_scroll(560.0),
                Some("coda") => {
                    ui.set_show_queue(true);
                    ui.invoke_queue_opened(true);
                }
                Some("coda-giu") => ui.set_queue_y(-1500.0),
                Some(step) if step.starts_with("arrivo-") => with_app(move |app| app.arrival_shot(step)),
                _ => {}
            }
            // Il renderer in memoria non ha un compositor che esegua il primo layout.
            if player_shots::headless() { let _ = ui.window().take_snapshot(); }
            go(weak, dir, steps, i + 1, restore_y);
        });
    }
    go(weak, dir, std::rc::Rc::new(steps), 0, None);
}

fn hook_window(tries: u32) {
    slint::Timer::single_shot(if tries == 50 { Duration::ZERO } else { Duration::from_millis(100) }, move || {
        let changed = || {
            // Dopo il messaggio di Windows, non dentro.
            let _ = slint::invoke_from_event_loop(|| with_app(|app| app.system_theme_changed(crate::win::system_dark())));
        };
        if !crate::win::theme_window(changed) && tries > 0 {
            hook_window(tries - 1);
        }
    });
}

/// Collega i callback di Slint allo stato.
fn wire(ui: &AppWindow) {
    ui.on_window_command(crate::win::window_command);
    ui.on_caption_areas(crate::win::caption_areas);
    ui.invoke_report_caption();
    ui.on_tab_clicked(|t| with_app(move |app| {
        app.ui.invoke_focus_keys();
        app.set_tab(t as usize);
    }));
    ui.on_forward(|| with_app(|app| app.forward()));
    ui.on_browse(|| with_app(|app| {
        app.set_tab(1);
        app.search.focused = false;
        app.field_edited(String::new());
        app.ui.set_page_y(0.);
    }));
    ui.on_global_focus(|focused| with_app(move |app| {
        if focused && (app.tab != 1 || !app.stack.is_empty()) {
            app.set_tab(1);
            // Fuori da Cerca il campo si vede vuoto: la ricerca di prima torna tutta selezionata,
            // così ciò che si scrive la sostituisce invece di accodarsi.
            app.ui.set_global_select_serial(app.ui.get_global_select_serial().wrapping_add(1));
        }
        app.field_focus_changed(focused);
    }));
    ui.on_library_filter(|| with_app(|app| app.render_sidebar()));
    ui.on_save_widths(|| with_app(|app| {
        app.settings.library_width = app.ui.get_library_width().round() as u32;
        app.settings.panel_width = app.ui.get_panel_width().round() as u32;
        app.save_settings();
    }));
    // Connect dal mini player: dove suona la musica (questo PC o un telefono).
    ui.on_connect_clicked(|| with_app(|app| app.open_devices()));
    ui.on_back(|| with_app(|app| app.back()));
    ui.on_back_action(|i, x, y| with_app(move |app| app.bar_action(i.max(0) as usize, x, y)));
    ui.on_field_edited(|t| with_app(move |app| app.field_edited(t.to_string())));
    ui.on_field_focus_changed(|f| with_app(move |app| app.field_focus_changed(f)));
    ui.on_field_accepted(|t| with_app(move |app| app.field_accepted(t.to_string())));
    ui.on_field_cleared(|| with_app(|app| app.field_edited(String::new())));
    ui.on_player_opened(|open| {
        with_app(move |app| {
            if open {
                app.close_menu();
            }
            app.lyrics_visibility_changed();
            app.show_toast();
        })
    });
    ui.on_queue_opened(|_| with_app(|app| app.render_queue(true)));
    ui.on_dark_overlay_changed(|on| with_app(move |app| app.set_dark_overlay(on)));
    // Pannello In riproduzione: comparso (finestra allargata, primo brano) → testo e schede.
    ui.on_side_changed(|_| with_app(|app| app.lyrics_visibility_changed()));
    ui.on_page_resized(|| with_app(|app| app.page_resized()));
    ui.on_side_toggled(|open| {
        with_app(move |app| {
            app.settings.side_panel = open;
            let _ = app.settings.save_to(&crate::settings::Settings::path());
        })
    });
    let b = ui.global::<Bridge>();
    b.on_act(|list, kind, block, sub| with_app(move |app| app.on_act(&list, &kind, block.max(0) as usize, sub)));
    b.on_menu(|list, kind, block, sub, x, y| with_app(move |app| app.on_menu(&list, &kind, block.max(0) as usize, sub, x, y)));
    // FemtoVG scarta segmenti lunghi 0,01 px o meno. Disegna il contorno
    // esatto di ciascun h.01 con estremi tondi e spessore DOT (2,7 dp).
    b.on_dot_contours(|dots| {
        dots.replace("h.01", "m0 -1.35h.01a1.35 1.35 0 0 1 0 2.7h-.01a1.35 1.35 0 0 1 0 -2.7Z").into()
    });
    b.on_need_cover(|url, size| {
        model::request(&url, size.max(1) as u32, false);
    });
    ui.global::<MenuState>().on_picked(|i| with_app(move |app| app.menu_picked(i.max(0) as usize)));
    let d = ui.global::<DialogState>();
    d.on_edited(|t| with_app(move |app| app.dialog_edited(t.to_string())));
    d.on_accepted(|t| with_app(move |app| app.dialog_accepted(t.to_string())));
    d.on_confirmed(|| with_app(|app| app.dialog_confirmed()));
    d.on_cancelled(|| with_app(|app| app.close_dialog()));
    ui.global::<StoryState>().on_action(|i| with_app(move |app| app.story_action(i)));
    nowplaying::wire(ui);
}

#[cfg(test)]
mod tests {
    use super::*;

    // Processo separato per non cambiare APPDATA o la modalità audio degli altri test.
    #[test]
    fn spot_follows_the_row_when_others_appear_above() {
        let row = |title: &str| model::B { title: title.into(), ..Default::default() };
        let spot = |i: i32, title: &str| Spot { y: 300.0, row: i, offset: -20.0, name: spot_name(&row(title), None) };
        let page = [row("Ascoltati"), row("Mix"), row(""), row("Tendenze"), row("Uscite")];
        assert_eq!(spot(1, "Tendenze").find(1, &page, &[]), 3, "due righe nuove sopra");
        assert_eq!(spot(3, "Sparita").find(3, &page, &[]), 3, "riga tolta: stesso indice");
        assert_eq!(spot(9, "").find(9, &page, &[]), 4, "pagina più corta");
        // Lo stesso brano due volte: vale la copia più vicina.
        let twice = [row("A"), row("B"), row("A"), row("C")];
        assert_eq!(spot(3, "A").find(3, &twice, &[]), 2);
        // Due playlist con lo stesso nome, quella in cima rinominata: resta lei.
        let open = |uid: &str| Act::Open(Target::Local(uid.into()));
        let (before, acts) = ([row("X"), row("Uguale"), row("Y"), row("Uguale")], [open("x"), open("uno"), open("y"), open("due")]);
        let first = Spot { y: 300.0, row: 1, offset: 0.0, name: spot_name(&before[1], acts.get(1)) };
        assert_eq!(first.find(1, &[row("X"), row("Nuovo"), row("Y"), row("Uguale")], &acts), 1);
        assert_eq!(Spot::default().target(), None);
    }

    #[test]
    fn detail_actions_and_shots_are_isolated() {
        use slint::platform::{self, Platform, WindowAdapter};
        use slint::platform::software_renderer::{MinimalSoftwareWindow, RepaintBufferType};
        use crate::queue::Track;
        if std::env::var_os("HYBRIS_DETAIL_TEST").is_none() {
            let dir = std::env::temp_dir().join(format!("hybris-detail-{}", fastrand::u64(..)));
            std::fs::create_dir(&dir).unwrap();
            let status = std::process::Command::new(std::env::current_exe().unwrap())
                .args(["--exact", "gui::tests::detail_actions_and_shots_are_isolated", "--nocapture"])
                .env("HYBRIS_DETAIL_TEST", "1").env("HYBRIS_SHOTS", &dir).env("HYBRIS_SHOTS_ONLY", "player").env_remove("HYBRIS_SHOTS_PLAY")
                .env("APPDATA", &dir).env("LOCALAPPDATA", &dir).status().unwrap();
            assert!(status.success());
            let data = dir.join("Hybris");
            let files: Vec<_> = std::fs::read_dir(&data).unwrap().map(|e| e.unwrap().file_name()).collect();
            assert!(files.is_empty(), "modificati i dati della prova: {files:?}");
            std::fs::remove_dir(data).unwrap();
            std::fs::remove_dir(dir).unwrap();
            return;
        }

        struct Headless;
        impl Platform for Headless {
            fn create_window_adapter(&self) -> Result<std::rc::Rc<dyn WindowAdapter>, slint::PlatformError> {
                Ok(MinimalSoftwareWindow::new(RepaintBufferType::NewBuffer))
            }
        }
        assert!(diag::shots() && std::env::var_os("HYBRIS_SHOTS_PLAY").is_none());
        platform::set_platform(Box::new(Headless)).unwrap();
        let repo = ConfigRepository::new(diag::data_dir().join("config.json"), crate::config::CONFIG_PUBLIC_KEY);
        let mut app = create_app(crate::innertube::http_agent(), Arc::new(repo)).unwrap();
        let ui = app.ui.clone_strong();
        ui.show().unwrap();
        let settle = || {
            for _ in 0..3 {
                ui.window().take_snapshot().unwrap();
                platform::update_timers_and_animations();
            }
        };
        ui.window().set_size(slint::LogicalSize::new(360.0, 660.0));
        settings_ui::check_settings(&mut app, settle);
        let tracks: Vec<_> = (0..20).map(|i| Track { id: format!("id{i}"), title: format!("Brano {i}"), ..Default::default() }).collect();
        let uid = app.lib.create_playlist("Test", "local", None, &tracks);
        home::check_home_sections(&mut app);
        let mut filter = TagFilter::default();
        filter.toggle_include("Rock");
        app.lib.add_tags(&tracks[1..3], &["Rock".into()]);
        let view = LocalView {
            uid: uid.clone(), searching: true, query: "Brano 1".into(), filter, tags_open: true, selection: None,
            edit: false, undo: None, meta: None, suggest: Some(vec![]), round: 0,
        };
        assert_eq!(app.local_visible(&view).0.len(), 1);
        app.stack.push((Page::Local(view), Spot::default()));
        app.back_action(2);
        app.back_action(0);
        let v = app.top_local().unwrap();
        assert!(v.edit && !v.searching && v.query.is_empty() && !v.tags_open && !v.filter.is_active());
        let first = app.page.data.iter().position(|b| b.kind == BlockKind::Track).unwrap();
        app.on_act("page", "move", first + 1, 1);
        assert_eq!(&app.lib.playlist(&uid).unwrap().track_ids[..3], ["id0", "id2", "id1"]);
        app.back_action(2);
        app.back_action(0);
        settle();
        // La riga di ordinamento (44 px) esce prima del fondo dietro Cerca.
        let mut last = ui.get_head_y();
        for _ in 0..36 {
            ui.set_page_y(ui.get_page_y() - 8.0);
            settle();
            let y = ui.get_head_y();
            assert!((y - last).abs() < 12.0, "salto del fondo: {last} → {y}");
            last = y;
        }
        assert!(last < -245.0, "fondo fermo a {last}");
        app.back_action(1);
        app.on_act("dock", "button", 0, 0);
        app.field_edited("Brano 19".into());
        app.on_act("dock", "button", 0, 7);
        assert!(app.lib.is_favorite("id19") && !app.lib.is_favorite("id0"));
        app.on_act("dock", "button", 0, 0);
        assert!(app.top_local().unwrap().selection.as_ref().unwrap().is_empty());
        app.field_edited(String::new());
        app.back_action(0);
        app.on_menu("page", "sort", 0, 0, 0.0, 0.0);
        app.menu_picked(0);
        app.close_menu();
        // A cavallo di 640 px l'ultima riga resta raggiungibile sopra la barra.
        let hit = std::rc::Rc::new(std::cell::Cell::new(-1));
        let target = hit.clone();
        ui.global::<Bridge>().on_act(move |list, _, block, _| if list == "page" { target.set(block) });
        let last = app.page.data.iter().rposition(|b| b.kind == BlockKind::Track).unwrap();
        for width in [640.0, 639.0, 360.0, 700.0] {
            ui.window().set_size(slint::LogicalSize::new(width, 660.0));
            settle();
            ui.set_page_y(-100000.0);
            settle();
            hit.set(-1);
            let position = slint::LogicalPosition::new(120.0, if width >= 640.0 { 411.0 } else { 345.0 });
            let button = platform::PointerEventButton::Left;
            ui.window().dispatch_event(platform::WindowEvent::PointerPressed { position, button });
            ui.window().dispatch_event(platform::WindowEvent::PointerReleased { position, button });
            assert_eq!(hit.get(), last as i32, "ultima riga a {width} px");
        }
        let show = crate::ytmusic::PodcastItem { id: "show".into(), title: "Titolo noto".into(), ..Default::default() };
        let page = PlaylistPage { title: "Playlist".into(), tracks: tracks[..2].to_vec(), ..Default::default() };
        app.lib.mark_podcasts(&["id0".into(), "id1".into()]);
        app.stack.push((Page::Podcast { show, load: Load::Ready(page) }, Spot::default()));
        app.render_scrolled(0.0);
        assert_eq!(app.page.data[1].cards.len(), 3);
        app.on_act("page", "button", 1, 0);
        assert_eq!(app.lib.podcast_shows()[0].title, "Titolo noto");
        app.on_act("page", "button", 1, 1);
        app.on_act("page", "button", 1, 2);
        assert_eq!(app.player.starts(), 0);
        app.now.queue.source = "Podcast: Titolo noto".into();
        app.now.queue.current = Some(0);
        app.now.list_playing = true;
        app.render();
        assert_eq!(app.page.data[1].cards[1].icon, model::Ic::Pause);
        for on in [true, false] {
            app.on_menu("page", "track", 3, 0, 0.0, 0.0);
            let fav = app.menu.iter().position(|m| matches!(m.action, actions::MenuAction::Favorite(_))).unwrap();
            app.menu_picked(fav);
            assert_eq!(app.lib.is_favorite("id0"), on);
            assert!(!app.lib.is_saved_episode("id0"));
        }
        // Apri e torna davvero dalla cronologia dopo il cambio di colonne.
        for n in 0..96 {
            app.lib.create_playlist(&format!("Lista {n}"), "local", None, &[]);
        }
        app.settings.library_grid = true;
        app.set_tab(2);
        settle();
        ui.set_page_y(-1900.0);
        settle();
        let tile = top_tile(&ui, &app.page.data).unwrap();
        app.open_target(pages::Target::History);
        ui.window().set_size(slint::LogicalSize::new(360.0, 660.0));
        settle();
        app.back();
        settle();
        assert_eq!(top_tile(&ui, &app.page.data), Some(tile));
        // Il primo elemento della coda comprende l'intestazione. Il modello non perde gli indici
        // neppure a metà lista e il menu della riga corrente non offre la rimozione.
        player_shots::prepare(&mut app, "coda-mille");
        settle();
        assert_eq!(app.queue_list.data.len(), 1002);
        assert!(ui.get_queue_y() < -1000.0);
        for i in [0, 2, 502, 1001] {
            app.on_menu("queue", "track", i, 0, 10.0, 10.0);
            let remove = app.menu.iter().find_map(|m| match m.action {
                actions::MenuAction::RemoveQueued(index, _) => Some(index),
                _ => None,
            });
            assert_eq!(remove, if i == 0 { None } else { Some(i - 1) });
        }
        player_shots::prepare(&mut app, "timer");
        app.on_act("dialog", "pick", 6, 0);
        assert_eq!(app.now.sleep.selected(), Some(0));
        app.open_dialog(actions::Dialog::Timer);
        app.on_act("dialog", "pick", 7, 0);
        assert!(!app.now.sleep.active());
        player_shots::prepare(&mut app, "player-menu");
        assert_eq!(app.menu.len(), 5);
        app.menu_picked(4);
        assert!(matches!(app.dialog, Some(actions::Dialog::Speed)));
        app.on_act("dialog", "pick", 4, 0);
        assert_eq!(app.settings.speed, 1.5);
        assert!(!ui.global::<DialogState>().get_open());
        assert_eq!(app.player.starts(), 0);
        // Album in uscita: conto alla rovescia, un solo pulsante, brani grigi spenti. Il passare del
        // tempo cambia solo il testo.
        app.arrival_shot("arrivo-album");
        let blocks = app.build().blocks;
        assert!(blocks.iter().any(|b| b.kind == BlockKind::Countdown));
        assert_eq!(blocks.iter().filter(|b| b.kind == BlockKind::Track && b.mode == 5).count(), 3);
        assert_eq!(blocks.iter().filter(|b| b.kind == BlockKind::Buttons).map(|b| b.cards.len()).collect::<Vec<_>>(), [1]);
        let clock = ui.global::<ListNow>();
        let before = clock.get_countdown();
        assert!(before.starts_with("9 g 04:12:3"), "{before}");
        app.arrival_clock(crate::timeutil::now_ms() + 60_000);
        assert!(clock.get_countdown().starts_with("9 g 04:11:3"));
        app.rel.put("artist", vec![], 123);
        app.save_settings();
        crate::playlistcover::set(&uid, std::path::Path::new("cover.jpg")).unwrap();
        assert!(crate::playlistcover::get(&uid).is_some());
        crate::searchhist::save(&crate::searchhist::path(), &[]).unwrap();

        // Stesso percorso dell'app, con mouse e tastiera inviati al renderer in memoria.
        app.close_overlays();
        app.set_tab(0);
        ui.set_side_open(true);
        app.np().set_has_current(true);
        wire(&ui);
        APP.with(|cell| *cell.borrow_mut() = Some(app));
        let size = |w| {
            ui.window().set_size(slint::LogicalSize::new(w, 800.));
            settle();
        };
        let pointer = |x, end, y| {
            use platform::WindowEvent::*;
            let pos = |x| slint::LogicalPosition::new(x, y);
            let button = platform::PointerEventButton::Left;
            ui.window().dispatch_event(PointerPressed { position: pos(x), button });
            if end != x {
                for step in 1..=4 {
                    ui.window().dispatch_event(PointerMoved { position: pos(x + (end - x) * step as f32 / 4.) });
                }
            }
            ui.window().dispatch_event(PointerReleased { position: pos(end), button });
            settle();
        };
        let click = |x, y| pointer(x, x, y);
        let type_char = |c: &str| {
            ui.window().dispatch_event(platform::WindowEvent::KeyPressed { text: c.into() });
            ui.window().dispatch_event(platform::WindowEvent::KeyReleased { text: c.into() });
            settle();
        };
        size(1400.);
        assert_eq!((ui.get_library_w(), ui.get_side_w(), ui.get_page_width()), (0., 312., 1064.));
        pointer(1076., 976., 300.);
        assert_eq!(ui.get_side_w(), 412.);
        with_app(|app| assert_eq!(app.settings.panel_width, 412));
        for w in [1024., 1023., 360., 1024., 1400.] {
            size(w);
            assert_eq!(ui.get_side_shown(), w >= 1024.);
            if w < 1024. {
                assert_eq!((ui.get_page_x(), ui.get_page_width()), (0., w));
            } else {
                assert!(ui.get_page_width() >= 480. && ui.get_side_w() >= 240.);
            }
        }
        let actions = std::rc::Rc::new(RefCell::new(Vec::new()));
        let received = actions.clone();
        ui.on_window_command(move |command| received.borrow_mut().push(command));
        for w in [1400., 360.] {
            size(w);
            for offset in [115., 69., 23.] { click(w - offset, 16.); }
        }
        assert_eq!(*actions.borrow(), [0, 1, 2, 0, 1, 2]);

        // Spazio arriva al player: i tasti sono vivi e il cursore non è rimasto in un campo.
        let toggles = std::rc::Rc::new(std::cell::Cell::new(0));
        let counted = toggles.clone();
        ui.global::<NowPlaying>().on_toggle(move || counted.set(counted.get() + 1));
        let space = |why: &str| {
            let before = toggles.get();
            type_char(" ");
            assert_eq!(toggles.get(), before + 1, "Spazio muto: {why}");
        };
        let text = |s: &str| s.chars().for_each(|c| type_char(&c.to_string()));
        // La ricerca è il campo dentro la pagina Cerca, anche nella finestra larga.
        size(1400.);
        with_app(|app| app.set_tab(1));
        settle();
        click(500., 106.);
        type_char("z");
        assert!(ui.get_field_text().contains('z'), "campo di Cerca non preso");
        ui.invoke_tab_clicked(0);
        settle();
        space("dopo Cerca");
        // Player e coda si chiudono con Esc.
        for queue in [false, true] {
            if queue { ui.set_show_queue(true) } else { ui.set_show_full(true) }
            settle();
            space("player o coda");
            type_char(&SharedString::from(platform::Key::Escape));
            assert!(!ui.get_show_queue() && !ui.get_show_full());
        }
        // Una finestra aperta: Esc la chiude, il suo campo scrive.
        with_app(|app| app.open_dialog(actions::Dialog::DeletePlaylist { uid: "nessuna".into(), name: "x".into() }));
        settle();
        type_char(&SharedString::from(platform::Key::Escape));
        assert!(!ui.global::<DialogState>().get_open());
        with_app(|app| app.open_dialog(actions::Dialog::NewPlaylist { tracks: Vec::new(), move_from: None }));
        settle();
        text("n");
        assert_eq!(ui.global::<DialogState>().get_text(), "n");
        with_app(|app| app.close_dialog());
        settle();
        // Con un menu aperto la fascia del titolo non trascina e il clic lì lo chiude.
        let caption = std::rc::Rc::new(std::cell::Cell::new(-1.));
        let reported = caption.clone();
        ui.on_caption_areas(move |height, _, _, _, _| reported.set(height));
        ui.global::<MenuState>().set_open(true);
        settle();
        assert_eq!(caption.get(), 0.);
        click(200., 16.);
        assert!(!ui.global::<MenuState>().get_open());
        assert_eq!(caption.get(), 32.);
        // Il pannello destro si stringe fino a 240 e la misura resta salvata.
        size(1400.);
        let divider = ui.get_page_x() + ui.get_page_width() + 4.;
        pointer(divider, 1390., 300.);
        assert_eq!(ui.get_side_w(), 240.);
        with_app(|app| assert_eq!(app.settings.panel_width, 240));
        APP.with(|cell| cell.borrow_mut().take());
    }

    #[test]
    fn icons_match_android_paths_and_paint() {
        use std::collections::BTreeMap;

        let kotlin = include_str!("../../../android/app/src/main/java/com/hybris/app/ui/components/HybrisIcons.kt");
        let slint = include_str!("../../ui/theme.slint");
        let icons = slint.split_once("export global Icons {").unwrap().1;
        let mut checked = 0;
        // Gli argomenti di icon() sono letterali. Confronta per nome anche
        // i ritagli e le opzioni, senza dipendere dall'ordine dei campi.
        for entry in icons.split("out property <Glyph> ").skip(1) {
            let (entry, _) = entry.split_once(';').unwrap();
            let Some((name, value)) = entry.split_once(':') else { continue };
            if matches!(name, "side" | "open-full" | "more-horiz" | "volume-down" | "volume-off"
                | "checkbox-off" | "checkbox-on" | "radio-off" | "radio-on") {
                continue;
            }
            let android: String = name.split('-').map(|s| s[..1].to_uppercase() + &s[1..]).collect();
            let header = format!("val {android}: ImageVector by lazy {{");
            let body = kotlin.split_once(&header).unwrap_or_else(|| panic!("Manca {android}")).1;
            let fields = body.split_once(')').unwrap().0;
            let expected: BTreeMap<_, _> = fields.split(',').filter_map(|field| {
                let (key, val) = field.trim().split_once(" = ")?;
                match key {
                    "mirror" => None, // Lingue Windows tutte da sinistra a destra.
                    "width" => Some(("weight", val.trim_end_matches('f'))),
                    _ => Some((key, val)),
                }
            }).collect();
            let actual: BTreeMap<_, _> = value.trim().trim_matches(['{', '}']).split(',')
                .map(|field| field.trim().split_once(": ").unwrap()).collect();
            assert_eq!(actual, expected, "{android}");
            checked += 1;
        }
        assert_eq!(checked, 80);
        assert!(kotlin.contains("const val DOT = 2.7f"));
        assert!(kotlin.contains("const val STROKE = 1.8f"));
        assert!(Glyph::default().outlined);
        assert_eq!(Glyph::default().weight, 1.8);
    }

    #[test]
    fn player_resize_and_actions_in_memory() {
        use slint::platform::{self, Key, Platform, PointerEventButton, WindowAdapter, WindowEvent};
        use slint::platform::software_renderer::{MinimalSoftwareWindow, RepaintBufferType};
        use std::{cell::Cell, rc::Rc};

        struct Headless;
        impl Platform for Headless {
            fn create_window_adapter(&self) -> Result<Rc<dyn WindowAdapter>, slint::PlatformError> {
                Ok(MinimalSoftwareWindow::new(RepaintBufferType::NewBuffer))
            }
        }
        platform::set_platform(Box::new(Headless)).unwrap();
        let ui = AppWindow::new().unwrap();
        ui.show().unwrap();
        let np = ui.global::<NowPlaying>();
        np.set_has_current(true);
        np.set_has_next(true);
        np.set_links_state(2);
        np.set_lyrics_state(4);
        ui.set_show_full(true);
        let draw = || {
            platform::update_timers_and_animations();
            ui.window().take_snapshot().unwrap();
        };
        let click = |x, y| {
            let position = slint::LogicalPosition::new(x, y + ui.get_title_h());
            let button = PointerEventButton::Left;
            ui.window().dispatch_event(WindowEvent::PointerPressed { position, button });
            ui.window().dispatch_event(WindowEvent::PointerReleased { position, button });
        };
        let key = |k: SharedString| {
            ui.window().dispatch_event(WindowEvent::KeyPressed { text: k.clone() });
            ui.window().dispatch_event(WindowEvent::KeyReleased { text: k });
        };
        let hit = Rc::new(Cell::new(""));
        macro_rules! watch {
            ($callback:ident, $name:literal) => {{
                let h = hit.clone();
                np.$callback(move || h.set($name));
            }};
        }
        watch!(on_prev, "prev");
        watch!(on_next, "next");
        watch!(on_toggle, "toggle");
        watch!(on_shuffle_clicked, "shuffle");
        watch!(on_repeat_clicked, "repeat");
        watch!(on_speed_clicked, "speed");
        watch!(on_add_to_playlist, "add");
        watch!(on_favorite_clicked, "fav");
        watch!(on_connect_clicked, "devices");
        watch!(on_share_clicked, "share");
        let h = hit.clone();
        np.on_sleep_clicked(move |_, _| h.set("timer"));
        let h = hit.clone();
        np.on_download_clicked(move |_, _| h.set("download"));
        let h = hit.clone();
        np.on_seek(move |_| h.set("seek"));
        let h = hit.clone();
        np.on_volume_changed(move |_| h.set("volume"));
        let h = hit.clone();
        np.on_lyrics_toggled(move || h.set("lyrics"));
        let check = |x, y, name| {
            hit.set("");
            click(x, y);
            assert_eq!(hit.get(), name, "clic a {x},{y}");
        };
        // Il cambio di lato di un pixel non deve spostare di nuovo il layout al frame successivo.
        for w in [699., 700., 701., 700., 699., 701.] {
            ui.window().set_size(slint::LogicalSize::new(w, 732.));
            for _ in 0..2 {
                draw();
                assert_eq!(np.invoke_landscape(w, 700.), w > 700.);
                if w > 700. { check(530., 393., "toggle"); } else { check(350., 598., "toggle"); }
            }
        }
        ui.window().set_size(slint::LogicalSize::new(1280., 896.));
        draw();
        for (x, y, name) in [
            (692., 507., "shuffle"), (814., 507., "prev"), (951., 507., "toggle"),
            (1089., 507., "next"), (1211., 507., "repeat"), (951., 430., "seek"),
            (1115., 375., "add"), (1163., 375., "download"), (1211., 375., "fav"),
            (692., 577., "devices"), (774., 577., "lyrics"), (855., 577., "timer"),
            (937., 577., "share"), (1160., 577., "volume"),
        ] { check(x, y, name); }
        click(1019., 577.);
        assert!(ui.get_show_queue());
        key(Key::Escape.into());
        assert!(!ui.get_show_queue() && ui.get_show_full());
        // L'anteprima salta alla riga scelta e lascia utilizzabili i comandi sotto.
        ui.global::<Theme>().set_fading(true);
        np.set_lyrics_state(1);
        np.set_lyrics_current(0);
        np.set_lyrics(ModelRc::new(VecModel::from(vec![LyricLine { text: "Riga".into(), time_ms: 1100 }; 14])));
        let h = hit.clone();
        np.on_lyrics_seek(move |ms| if ms == 1100 { h.set("line") });
        draw();
        draw();
        check(700., 244., "line");
        check(951., 679., "toggle");
        // Un testo nuovo e il brano che ricomincia ripartono dal primo verso, non da dov'era il precedente.
        let row = Rc::new(std::cell::Cell::new(-1));
        let r = row.clone();
        np.on_lyrics_seek(move |ms| r.set(ms));
        let song = || ModelRc::new(VecModel::from((0..30).map(|i| LyricLine { text: "Riga".into(), time_ms: i }).collect::<Vec<_>>()));
        let clicked = || {
            draw();
            draw();
            row.set(-1);
            click(700., 244.);
            row.get()
        };
        np.set_lyrics(song());
        np.set_lyrics_current(9);
        assert_eq!(clicked(), 9);
        np.set_lyrics_current(-1);
        assert_eq!(clicked(), 0, "brano ricominciato");
        np.set_lyrics_current(9);
        assert_eq!(clicked(), 9);
        np.set_lyrics_current(-1);
        np.set_lyrics(song());
        np.set_lyrics_serial(1);
        assert_eq!(clicked(), 0, "testo nuovo");
        np.set_lyrics(song());
        np.set_lyrics_serial(2);
        np.set_lyrics_current(5);
        assert_eq!(clicked(), 5, "testo nuovo a brano iniziato");
        ui.global::<Theme>().set_fading(false);
        ui.window().set_size(slint::LogicalSize::new(360., 836.));
        np.set_speed_label("1,5×".into());
        np.set_sleep_label("15:00".into());
        draw();
        check(130., 766., "speed");
        check(182., 766., "volume");
        check(80., 766., "timer");
        hit.set("");
        ui.window().dispatch_event(WindowEvent::PointerScrolled {
            position: slint::LogicalPosition::new(240., 766. + ui.get_title_h()), delta_x: 0., delta_y: -24.,
        });
        assert_eq!(hit.get(), "volume", "rotella sulla barra stretta");
        hit.set("");
        key(" ".into());
        assert_eq!(hit.get(), "toggle");

        // Testo e pillola: i tre clic inviano sempre millisecondi, anche con la virgola.
        np.set_lyrics_open(true);
        np.set_lyrics_state(1);
        np.set_lyrics_current(0);
        np.set_lyrics(ModelRc::new(VecModel::from(vec![LyricLine { text: "Riga".into(), time_ms: 1100 }; 14])));
        np.set_position_text("1:05".into());
        np.set_remaining_text("-2:35".into());
        let shift = Rc::new(Cell::new(1));
        let offset = shift.clone();
        np.on_lyrics_shift(move |ms| offset.set(ms));
        draw();
        for (x, expected) in [(70., -500), (290., 500), (180., 0)] {
            click(x, 655.);
            assert_eq!(shift.get(), expected);
        }
        let h = hit.clone();
        np.on_lyrics_seek(move |ms| if ms == 1100 { h.set("line") });
        check(50., 256., "line");
        // Anche il testo semplice riparte dall'inizio quando cambia.
        np.set_lyrics_plain("Riga lunga\n".repeat(80).into());
        np.set_lyrics_state(2);
        let frame = || {
            draw();
            draw();
            ui.window().take_snapshot().unwrap().as_bytes().to_vec()
        };
        let top = frame();
        ui.window().dispatch_event(WindowEvent::PointerScrolled {
            position: slint::LogicalPosition::new(180., 400. + ui.get_title_h()), delta_x: 0., delta_y: -333.,
        });
        assert!(frame() != top, "la rotella non ha mosso il testo");
        np.set_lyrics_serial(3);
        assert!(frame() == top, "testo semplice nuovo a metà");
        np.set_lyrics_open(false);

        // Coda: gli indici inviati al bridge sono quelli delle righe, anche con un doppio clic.
        let row = || Block { kind: BlockKind::Track, mode: 3, title: "Test".into(), ..Default::default() };
        ui.set_queue_blocks(ModelRc::new(VecModel::from(vec![row(), row(), row()])));
        let bridge = ui.global::<Bridge>();
        let h = hit.clone();
        bridge.on_act(move |list, kind, i, sub| {
            assert_eq!(list, "queue");
            assert_eq!(i, 0);
            h.set(match (kind.as_str(), sub) {
                ("play", 0) => "play",
                ("remove", 0) => "remove",
                ("move", 1) => "move",
                _ => "unexpected",
            });
        });
        let h = hit.clone();
        bridge.on_menu(move |list, kind, i, _, _, _| {
            if list == "queue" && kind == "track" && i == 0 { h.set("menu"); }
        });
        ui.set_show_queue(true);
        draw();
        check(100., 96., "play");
        check(100., 96., "play");
        check(278., 96., "remove");
        let position = slint::LogicalPosition::new(100., 96. + ui.get_title_h());
        let button = PointerEventButton::Right;
        ui.window().dispatch_event(WindowEvent::PointerPressed { position, button });
        ui.window().dispatch_event(WindowEvent::PointerReleased { position, button });
        assert_eq!(hit.get(), "menu");
        let button = PointerEventButton::Left;
        ui.window().dispatch_event(WindowEvent::PointerPressed { position: slint::LogicalPosition::new(334., 96. + ui.get_title_h()), button });
        for y in [110., 130., 148.] {
            ui.window().dispatch_event(WindowEvent::PointerMoved { position: slint::LogicalPosition::new(334., y + ui.get_title_h()) });
            draw();
        }
        let position = slint::LogicalPosition::new(334., 160. + ui.get_title_h());
        ui.window().dispatch_event(WindowEvent::PointerMoved { position });
        ui.window().dispatch_event(WindowEvent::PointerReleased { position, button });
        assert_eq!(hit.get(), "move");
        key(Key::Escape.into());
        let ds = ui.global::<DialogState>();
        ds.set_has_input(true);
        ds.set_open(true);
        let h = hit.clone();
        ds.on_accepted(move |text| if text == "a b" { h.set("enter") });
        draw();
        key("a".into());
        key(" ".into());
        key("b".into());
        key(Key::Return.into());
        assert_eq!(hit.get(), "enter");
        ds.set_open(false);
        ui.invoke_focus_keys();
        key(Key::Escape.into());
        assert!(!ui.get_show_full());
        ui.hide().unwrap();
    }

    #[test]
    fn vetro_glow_fades_only_on_top_level_tabs_with_a_track() {
        use slint::platform::{self, Platform, WindowAdapter};
        use slint::platform::software_renderer::{MinimalSoftwareWindow, RepaintBufferType};
        use std::{cell::Cell, rc::Rc, time::Duration};

        // Tempo simulato e pixel in memoria, senza finestra di sistema né player.
        struct Headless(Rc<Cell<u64>>);
        impl Platform for Headless {
            fn duration_since_start(&self) -> Duration { Duration::from_millis(self.0.get()) }
            fn create_window_adapter(&self) -> Result<Rc<dyn WindowAdapter>, slint::PlatformError> {
                Ok(MinimalSoftwareWindow::new(RepaintBufferType::NewBuffer))
            }
        }
        let clock = Rc::new(Cell::new(0));
        platform::set_platform(Box::new(Headless(clock.clone()))).unwrap();
        let ui = AppWindow::new().unwrap();
        ui.show().unwrap();
        ui.window().set_size(slint::LogicalSize::new(400., 836.));
        let sample = |ms| {
            clock.set(clock.get() + ms);
            platform::update_timers_and_animations();
            let frame = ui.window().take_snapshot().unwrap();
            [(40, 64), (380, 160), (200, 520)].map(|(x, y)| {
                let px = frame.as_slice()[(y + ui.get_title_h() as usize) * 400 + x];
                px.r as i32 - px.g as i32
            })
        };
        let t = ui.global::<Theme>();
        let np = ui.global::<NowPlaying>();
        apply_palette(&ui, &theme::palette("vetro"), false, false);
        t.set_cover_glow(color(Rgb(255, 0, 0)));
        assert_eq!(sample(0), [0; 3]);
        np.set_has_current(true);
        sample(0);
        let half = sample(300);
        let full = sample(300);
        assert!(half[0] > 0 && half[0] < full[0], "{half:?} -> {full:?}");
        assert!((full[0] - 81).abs() <= 3 && (full[1] - 40).abs() <= 3, "{full:?}");
        assert_eq!(full[2], 0);
        ui.set_has_back(true);
        assert_eq!(sample(0), [0; 3]);
        ui.set_has_back(false);
        for (key, ..) in theme::THEMES {
            if key == "vetro" { continue; }
            apply_palette(&ui, &theme::palette(key), false, false);
            t.set_cover_glow(color(Rgb(255, 0, 0)));
            let before = sample(600);
            t.set_cover_glow(color(Rgb(0, 255, 0)));
            assert_eq!(sample(600), before, "{key}");
        }
        // Finestra larga: il pannello ha la stessa luce del riquadro centrale, alla
        // stessa altezza. Si confrontano punti senza contenuto, a 3 px dai bordi.
        ui.window().set_size(slint::LogicalSize::new(1280., 836.));
        ui.set_side_open(true);
        apply_palette(&ui, &theme::palette("vetro"), false, false);
        t.set_cover_glow(color(Rgb(255, 0, 0)));
        {
            sample(600);
            let frame = ui.window().take_snapshot().unwrap();
            let at = |x: f32, y: f32| {
                let px = frame.as_slice()[y as usize * 1280 + x as usize];
                [px.r as i32, px.g as i32, px.b as i32]
            };
            let (center, width) = (ui.get_page_x(), ui.get_page_width());
            assert!(ui.get_side_shown());
            for down in [30., 150., 300., 600.] {
                let y = ui.get_title_h() + down;
                for (side, middle) in [(1280. - 8. - 3., center + width - 3.)] {
                    let (a, b) = (at(side, y), at(middle, y));
                    assert!((0..3).all(|i| (a[i] - b[i]).abs() <= 3), "a {side},{y}: {a:?} invece di {b:?}");
                }
            }
            let lit = at(1269., ui.get_title_h() + 30.);
            assert!(lit[0] - lit[1] > 40, "luce assente a lato: {lit:?}");
        }
        for (key, ..) in theme::THEMES {
            // L'Adattivo sfumato ha un suo alone al centro, che non dipende da questa luce.
            if key == "vetro" { continue; }
            apply_palette(&ui, &theme::palette(key), false, false);
            let sides = || {
                let frame = ui.window().take_snapshot().unwrap();
                [11, 1269].map(|x| { let px = frame.as_slice()[(ui.get_title_h() as usize + 30) * 1280 + x]; [px.r, px.g, px.b] })
            };
            t.set_cover_glow(color(Rgb(255, 0, 0)));
            sample(600);
            let before = sides();
            t.set_cover_glow(color(Rgb(0, 255, 0)));
            sample(600);
            assert_eq!(sides(), before, "{key}");
        }
        ui.hide().unwrap();
    }

    #[test]
    fn mini_player_progress_opens_player_and_tabs_do_not() {
        use slint::platform::{self, Platform, PointerEventButton, WindowAdapter, WindowEvent};
        use slint::platform::software_renderer::{MinimalSoftwareWindow, RepaintBufferType};
        use std::{cell::Cell, rc::Rc};

        // Finestra in memoria, senza backend di sistema, audio o dati dell'utente.
        struct Headless;
        impl Platform for Headless {
            fn create_window_adapter(&self) -> Result<Rc<dyn WindowAdapter>, slint::PlatformError> {
                Ok(MinimalSoftwareWindow::new(RepaintBufferType::NewBuffer))
            }
        }
        platform::set_platform(Box::new(Headless)).unwrap();
        let ui = AppWindow::new().unwrap();
        ui.show().unwrap();
        let np = ui.global::<NowPlaying>();
        np.set_has_current(true);
        let white = theme::palette_with("bianco", None);
        apply_palette(&ui, &white, false, false);
        assert!(ui.global::<Theme>().get_light());
        assert_eq!(ui.global::<Theme>().get_mini_card(), color(theme::mini_tone(white.dark_of().card_surface)));
        let seek = Rc::new(Cell::new(-1.0));
        let tab = Rc::new(Cell::new(-1));
        let (s, t) = (seek.clone(), tab.clone());
        np.on_seek(move |v| s.set(v));
        ui.on_tab_clicked(move |i| t.set(i));
        let click = |x, y| {
            let position = slint::LogicalPosition::new(x, y);
            let button = PointerEventButton::Left;
            ui.window().dispatch_event(WindowEvent::PointerPressed { position, button });
            ui.window().dispatch_event(WindowEvent::PointerReleased { position, button });
        };
        for width in [360.0, 1280.0] {
            ui.window().set_size(slint::LogicalSize::new(width, 860.0));
            let page = ui.get_page_width();
            let x = ui.get_page_x();
            let dy = if ui.get_side_wide() { -8. } else { 0. };
            // Barra a 20 dp dal bordo, progressione rientrata di altri 14.
            for fraction in [0.01, 0.5, 0.99] {
                click(x + 34.0 + (page - 68.0) * fraction, 780.0 + dy);
                assert_eq!(seek.get(), -1.0);
                assert!(ui.get_show_full());
                ui.set_show_full(false);
            }
            {
                for i in 0..4 {
                    click(x + 24.0 + (page - 48.0) * (i as f32 + 0.5) / 4.0, 822.0 + dy);
                    assert_eq!(tab.get(), i);
                }
            }
            if width == 1280.0 {
                assert!(ui.get_side_shown());
                let volume = Rc::new(Cell::new(-1.0));
                let v = volume.clone();
                np.on_volume_changed(move |x| v.set(x));
                // Centro del cursore e pulsante del pannello, prima dei tre comandi comuni.
                click(x + page - 260.0, 749.0 + dy);
                assert!((volume.get() - 0.5).abs() < 0.01);
                click(x + page - 188.0, 749.0 + dy);
                assert!(!ui.get_side_shown());
                assert!(!ui.get_show_full());
            }
            click(x + 60.0, 745.0 + dy);
            assert!(ui.get_show_full());
            ui.set_show_full(false);
        }
        ui.hide().unwrap();
    }

    /// 200 playlist a griglia in una finestra in memoria: cambiando larghezza (finestra o pannello
    /// destro) la tessera che era in alto resta visibile. Le tessere in vista si leggono cliccandole.
    #[test]
    fn library_grid_keeps_the_top_tile_visible_when_the_width_changes() {
        use slint::platform::{self, Platform, PointerEventButton, WindowAdapter, WindowEvent};
        use slint::platform::software_renderer::{MinimalSoftwareWindow, RepaintBufferType};
        use std::{cell::RefCell, collections::BTreeSet, rc::Rc};

        struct Headless;
        impl Platform for Headless {
            fn create_window_adapter(&self) -> Result<Rc<dyn WindowAdapter>, slint::PlatformError> {
                Ok(MinimalSoftwareWindow::new(RepaintBufferType::NewBuffer))
            }
        }
        struct Page {
            ui: AppWindow,
            list: model::List,
            pls: Vec<crate::library::PlaylistSummary>,
        }
        fn render(p: &mut Page) {
            let mut out = pages::Built::new();
            pages::playlists_section(&mut out, &p.pls, 0, 0, true, pages::grid_columns(p.ui.get_page_width()));
            p.list.sync(out.blocks, out.acts, &p.ui);
        }
        fn settle(ui: &AppWindow) {
            for _ in 0..6 {
                // Prima il disegno, poi i gestori `changed`: e' l'ordine dell'app vera, dove la ListView
                // si e' gia' rimessa a posto quando arriva page-resized.
                ui.window().take_snapshot().unwrap();
                platform::update_timers_and_animations();
            }
        }
        fn click(ui: &AppWindow, x: f32, y: f32) {
            let position = slint::LogicalPosition::new(x, y);
            let button = PointerEventButton::Left;
            ui.window().dispatch_event(WindowEvent::PointerPressed { position, button });
            ui.window().dispatch_event(WindowEvent::PointerReleased { position, button });
        }

        platform::set_platform(Box::new(Headless)).unwrap();
        let ui = AppWindow::new().unwrap();
        ui.show().unwrap();
        ui.global::<NowPlaying>().set_has_current(true);
        let pls = (0..200)
            .map(|i| crate::library::PlaylistSummary { uid: format!("u{i}"), name: if i % 4 == 2 { "Una playlist dal nome lunghissimo che non ci sta mai per intero".into() } else { format!("Lista {i}") }, source: "local".into(), count: i, thumb: String::new() })
            .collect();
        let page = Rc::new(RefCell::new(Page { ui: ui.clone_strong(), list: model::List::new(), pls }));
        ui.set_page_blocks(page.borrow().list.rc());
        let (p, weak) = (page.clone(), ui.as_weak());
        ui.on_page_resized(move || regrid(&weak.unwrap(), &mut *p.borrow_mut(), |p| &p.list.data, render));
        let clicked = Rc::new(RefCell::new(Vec::new()));
        let c = clicked.clone();
        ui.global::<Bridge>().on_act(move |_, _, block, sub| c.borrow_mut().push((block as usize, sub as usize)));
        // Indice di playlist delle tessere cliccate (la riga 0 è l'intestazione).
        let tiles = |points: &[(f32, f32)]| -> BTreeSet<usize> {
            clicked.borrow_mut().clear();
            for &(x, y) in points {
                click(&ui, x + ui.get_page_x(), y + ui.get_title_h());
            }
            let p = page.borrow();
            let before = |block: usize| p.list.data[..block].iter().map(|b| b.cards.len()).sum::<usize>();
            clicked.borrow().iter().map(|&(block, sub)| before(block) + sub).collect()
        };
        let visible = || {
            let width = ui.get_page_width() as i32;
            let points: Vec<(f32, f32)> = (8..(640 - ui.get_title_h() as i32)).step_by(48).flat_map(|y| (30..width - 16).step_by(64).map(move |x| (x as f32, y as f32))).collect();
            let seen = tiles(&points);
            // Sotto ci sono mini player e schede: se si fosse aperto il player, i clic dopo andrebbero a lui.
            assert!(!ui.get_show_full());
            seen
        };
        let shape = |width: f32, panel: bool| {
            ui.set_side_open(panel);
            ui.window().set_size(slint::LogicalSize::new(width, 800.0));
            settle(&ui);
            let cols = pages::grid_columns(ui.get_page_width()) as i32;
            let p = page.borrow();
            assert!(p.list.data.iter().all(|b| b.kind != BlockKind::LibGrid || b.number == cols), "{width} {panel}: griglia non rifatta");
        };

        ui.window().set_size(slint::LogicalSize::new(1280.0, 800.0));
        ui.set_side_open(false);
        settle(&ui);
        render(&mut page.borrow_mut());
        settle(&ui);
        let mut columns = BTreeSet::new();
        let mut checked = 0;
        for scroll in [700.0, 2000.0, 3300.0, 100_000.0] {
            shape(1280.0, false);
            ui.set_page_y(-scroll);
            settle(&ui);
            let original = top_tile(&ui, &page.borrow().list.data).unwrap();
            // Pannello aperto e chiuso, finestra stretta, di nuovo larga.
            for (width, panel) in [(1280.0, true), (1280.0, false), (360.0, false), (1280.0, false), (1000.0, true), (1000.0, false), (700.0, false), (1520.0, false)] {
                // La tessera in alto: la prima della riga che passa a 48 px dal bordo.
                let top = (0..30).find_map(|i| tiles(&[(40.0, 48.0 + 4.0 * i as f32)]).first().copied()).expect("nessuna tessera in alto");
                shape(width, panel);
                let seen = visible();
                assert!(seen.contains(&original), "scorrimento {scroll}, {width} px pannello {panel}: tessera {original} persa (ultima riga da {top}), in vista {seen:?}");
                columns.insert(pages::grid_columns(ui.get_page_width()));
                checked += 1;
            }
        }
        assert_eq!(checked, 32);
        assert!(columns.len() >= 4, "{columns:?}");

        // ⋮ sulle tessere: col Tab si raggiunge, Invio e spazio aprono il menu di quella tessera.
        shape(1280.0, false);
        ui.set_page_y(0.0);
        settle(&ui);
        ui.invoke_focus_keys();
        let menus = Rc::new(RefCell::new(Vec::new()));
        let m = menus.clone();
        ui.global::<Bridge>().on_menu(move |list, kind, block, sub, _, _| m.borrow_mut().push((list.to_string(), kind.to_string(), block, sub)));
        let key = |k: slint::SharedString| {
            ui.window().dispatch_event(WindowEvent::KeyPressed { text: k.clone() });
            ui.window().dispatch_event(WindowEvent::KeyReleased { text: k });
        };
        // Il primo Tab può raggiungere la ricerca della Libreria prima della griglia.
        for _ in 0..3 {
            key(slint::platform::Key::Tab.into());
            key(slint::platform::Key::Return.into());
            if !menus.borrow().is_empty() { break; }
        }
        key(slint::platform::Key::Tab.into());
        key(" ".into());
        let tile = |sub| ("page".to_string(), "browse".to_string(), 1, sub);
        // Preferiti e Download (0 e 1) non hanno menu: il primo ⋮ e' della prima playlist.
        assert_eq!(*menus.borrow(), [tile(2), tile(3)]);
    }

    #[test]
    fn date_utc_matches_known_days() {
        assert_eq!(date_utc(0), "01/01/1970");
        assert_eq!(date_utc(951_782_400), "29/02/2000");
        assert_eq!(date_utc(1_795_702_113), "26/11/2026");
        assert_eq!(date_utc(-1), "31/12/1969");
    }

    #[test]
    fn mmss_formats_minutes_and_hours() {
        assert_eq!(mmss(0), "0:00");
        assert_eq!(mmss(228_999), "3:48");
        assert_eq!(mmss(3_600_000), "1:00:00");
    }

    #[test]
    fn friendly_errors() {
        assert_eq!(friendly("io: Connection timed out"), "la rete è troppo lenta, riprova");
        assert_eq!(friendly("dns failed: no such host"), "nessuna connessione a Internet");
        assert_eq!(friendly("HTTP 429"), "YouTube ha chiesto una verifica (troppe richieste): riprova più tardi");
        assert_eq!(friendly("altro"), "altro");
    }
}
