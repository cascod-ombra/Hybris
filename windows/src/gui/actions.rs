//! Cosa succede toccando un blocco, una voce di menu o un pulsante di una finestra: ricerca,
//! riproduzione, playlist, tag, importazione, backup, Wrapped. Copiato da MainViewModel.kt.

use std::cell::RefCell;
use std::collections::{BTreeSet, HashMap};
use std::rc::Rc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::Arc;

use slint::{ComponentHandle, Model, ModelRc, SharedString, VecModel};

use super::model::{self, B, C, Ic};
use super::pages::{self, minutes_label, num, playlist_url, album_url, Act, Origin, PlayAct, SearchResult, Target, TrackAct};
use super::{
    friendly, spawn, with_app, App, ArtistView, BlockKind as K, Card, DialogState, Load, LocalView, MenuState, Page, SearchState, StoryCard, StoryState,
};
use crate::audio::Cmd;
use crate::backup;
use crate::covers;
use crate::diag;
use crate::extractor::AudioQuality;
use crate::importer;
use crate::library::{count_label, skipped_title};
use crate::queue::Track;
use crate::ranking;
use crate::releases::Release;
use crate::upcoming::Upcoming;
use crate::sort::{SortKey, TrackExtra};
use crate::stats::{self, Period, Summary};
use crate::tags::{self, TagFilter};
use crate::theme;
use crate::timeutil::{self, now_ms};
use crate::ytmusic::{Filtered, SearchFilter, SongLinks, TopResult};
use crate::i18n::tr;

pub struct MenuItem {
    pub label: String,
    pub action: MenuAction,
}

#[derive(Debug, PartialEq)]
pub enum MenuAction {
    /// Menu + e ⋮ della Libreria (LibraryScreen di Android).
    NewPlaylist,
    Import,
    AddFiles,
    History,
    Stats,
    Reorder,
    PlayNext(Track),
    Enqueue(Track),
    Links(Track),
    /// La stessa voce nel ⋮ di una riga.
    TrackLinks(Track),
    Tags(Track),
    AddTo(Track),
    RemoveFrom(String, Track),
    RemoveQueued(usize, String),
    Sort(String, SortKey),
    MovePlaylist(String, isize),
    Rename(String),
    Delete(String),
    Download(Track),
    DeleteDownload(Track),
    /// Salva o togli una puntata da Libreria › Podcast.
    SaveEpisode(Track),
    Favorite(Track),
    Downloading,
    Speed,
    /// Menu ⋮ e copertina della playlist: la voce `back_action` con questo numero.
    Local(usize),
    /// "Aggiungi brani" dal menu della playlist.
    AddTracks,
    /// "Scarica tutto" della playlist.
    DownloadAll,
}

impl MenuAction {
    fn danger(&self) -> bool {
        matches!(self, Self::Local(6) | Self::Delete(_) | Self::DeleteDownload(_) | Self::RemoveFrom(..) | Self::RemoveQueued(..))
    }
}

// Lo scorrimento è solo un'anteprima locale in Slint. Mai convertire un indice errato in 0 MB.
fn cache_change(kind: &str, sub: i32, current: u64) -> Option<u64> {
    let mb = match (kind, sub) {
        ("cache-release", i) => *crate::store::STOPS_MB.get(usize::try_from(i).ok()?)?,
        _ => return None,
    };
    (mb != current).then_some(mb)
}

#[test]
fn cache_commits_only_valid_final_stops() {
    for event in ["down", "drag", "move", "cancel", "key-pressed"] {
        assert_eq!(cache_change(event, 0, 100), None);
    }
    for i in [-1, 19, i32::MAX] { assert_eq!(cache_change("cache-release", i, 100), None); }
    for (i, &mb) in crate::store::STOPS_MB.iter().enumerate() {
        assert_eq!(cache_change("cache-release", i as i32, 99), Some(mb));
        assert_eq!(cache_change("cache-release", i as i32, mb), None);
    }
    assert_eq!(cache_change("button", 0, 100), None);
}

fn speed_rows(speed: f32) -> Vec<B> {
    crate::speed::STEPS.iter().map(|&s| {
        let mut title = crate::speed::label(s);
        if s == 1.0 {
            title = format!("{title} ({})", tr("normale"));
        }
        B { kind: K::Radio, title, current: s == speed, ..Default::default() }
    }).collect()
}

fn timer_rows(timer: &super::sleep::Sleep) -> Vec<B> {
    use super::sleep::{PRESETS, preset_label};
    PRESETS.into_iter().map(Some).chain([Some(0), None]).map(|m| {
        let title = match m {
            None => tr("Spento").into(),
            Some(0) => tr("Fine del brano").into(),
            Some(m) => preset_label(m),
        };
        B { kind: K::Radio, title, current: timer.selected() == m, ..Default::default() }
    }).collect()
}

pub enum Dialog {
    Choice(super::settings_ui::Choice),
    Timer,
    Speed,
    /// `move_from`: playlist da cui togliere i brani una volta creata (Crea e sposta).
    NewPlaylist { tracks: Vec<Track>, move_from: Option<String> },
    Rename { uid: String },
    DeletePlaylist { uid: String, name: String },
    ResetStats,
    Import { cancel: Arc<AtomicBool>, busy: bool },
    /// `move_from`: "Sposta in playlist" dalla selezione (i brani lasciano quella playlist).
    AddTo { tracks: Vec<Track>, move_from: Option<String> },
    Tags { tracks: Vec<Track> },
    /// Artisti e album di un brano, con Segui e ⊕ (foto degli artisti, album in salvataggio).
    Links { track: Track, load: Load<SongLinks>, photos: HashMap<String, String>, saving: bool },
    Skipped { uid: String },
    /// PIN di Connect in attesa del telefono.
    Pair,
    /// Dove suona la musica: questo PC o un telefono collegato (connect.rs).
    Devices,
    /// "Aggiungi a questa playlist": ricerca con un "+" per brano (suggest.rs).
    AddTracks(super::suggest::AddTracks),
    /// Nuova versione di Hybris (updates.rs).
    Update,
    /// Backup in una cartella (cloud.rs): conferme.
    CloudUnlink,
    /// Prima scelta della cartella su un dispositivo nuovo: ripristinare la copia più recente di un altro?
    CloudFirstRestore { path: String, label: String },
    /// AutoEQ: ricerca delle cuffie (sound.rs).
    AutoEq(super::sound::AutoEqDialog),
    /// Chromecast: TV aggiunta con l'indirizzo IP (cast.rs).
    CastAddress,
}

/// Storia del Wrapped aperta (le copertine arrivano dopo).
struct Story {
    model: Rc<VecModel<StoryCard>>,
    tracks: Vec<Track>,
    label: String,
    share: String,
    /// Dati e colori per l'immagine da condividere.
    summary: Summary,
    palette: theme::Palette,
}

thread_local! {
    static STORY: RefCell<Option<Story>> = const { RefCell::new(None) };
}

/// Le voci di + (`which` 0) e di ⋮ (1) della Libreria. "Riordina a mano" serve solo con almeno
/// due playlist e quando non si è già nell'elenco (dove ci sono le maniglie).
pub(super) fn library_menu(which: i32, playlists: usize, grid: bool, section: usize) -> Vec<MenuItem> {
    let item = |label: &str, action| MenuItem { label: label.into(), action };
    if which == 0 {
        return vec![
            item(tr("Nuova playlist"), MenuAction::NewPlaylist),
            item(tr("Importa da YouTube o Spotify"), MenuAction::Import),
            item(tr("Aggiungi i tuoi file"), MenuAction::AddFiles),
        ];
    }
    let mut v = vec![item(tr("Cronologia"), MenuAction::History), item(tr("Statistiche"), MenuAction::Stats)];
    if playlists > 1 && (grid || section != pages::LIB_PLAYLISTS) {
        v.push(item(tr("Riordina a mano"), MenuAction::Reorder));
    }
    v
}

/// Il menu ⋮ di una playlist, nello stesso ordine di Android (PlaylistDetail.kt). I numeri di
/// `Local` sono quelli di `back_action`.
pub(super) fn playlist_menu(tracks: usize, custom_cover: bool, not_offline: bool) -> Vec<MenuItem> {
    let item = |label: &str, action| MenuItem { label: label.into(), action };
    let mut v = vec![item(tr("Aggiungi brani"), MenuAction::AddTracks), item(tr("Modifica e riordina"), MenuAction::Local(2))];
    if tracks > 0 {
        v.push(item(tr("Seleziona brani"), MenuAction::Local(1)));
    }
    v.push(item(tr("Rinomina playlist"), MenuAction::Local(3)));
    v.push(item(tr("Cambia copertina"), MenuAction::Local(4)));
    if custom_cover {
        v.push(item(tr("Usa la copertina del primo brano"), MenuAction::Local(5)));
    }
    if not_offline {
        v.push(item(tr("Scarica tutto"), MenuAction::DownloadAll));
    }
    v.push(item(tr("Elimina playlist"), MenuAction::Local(6)));
    v
}

/// Le voci del tocco sulla copertina della playlist.
pub(super) fn cover_menu(custom_cover: bool) -> Vec<MenuItem> {
    let item = |label: &str, action| MenuItem { label: label.into(), action };
    let mut v = vec![item(tr("Scegli un'immagine"), MenuAction::Local(4))];
    if custom_cover {
        v.push(item(tr("Usa la copertina del primo brano"), MenuAction::Local(5)));
    }
    v
}

/// L'azione dell'elemento `sub` di un blocco a più elementi (tessere), altrimenti quella del blocco.
pub(super) fn sub_act(a: Act, sub: i32) -> Act {
    match a {
        Act::Cards(v) => v.get(sub.max(0) as usize).cloned().unwrap_or(Act::None),
        a => a,
    }
}

fn card(title: &str) -> C {
    C { title: title.into(), ..Default::default() }
}

impl App {
    pub(crate) fn top_local(&mut self) -> Option<&mut LocalView> {
        match self.stack.last_mut() {
            Some((Page::Local(v), _)) => Some(v),
            _ => None,
        }
    }

    // ------------------------------------------------------------------ menu

    pub fn close_menu(&mut self) {
        self.menu.clear();
        self.ui.global::<MenuState>().set_open(false);
    }

    fn open_menu(&mut self, items: Vec<MenuItem>, x: f32, y: f32) {
        let ms = self.ui.global::<MenuState>();
        let icons = self.ui.global::<super::Icons>();
        let rows: Vec<_> = items.iter().map(|m| {
            use MenuAction::*;
            let icon = match &m.action {
                PlayNext(_) => icons.get_play_next(),
                Enqueue(_) => icons.get_queue(),
                // Come su Android: la persona nel ⋮ di una riga, il disco nel menu del player.
                TrackLinks(_) => icons.get_person(),
                Links(_) => icons.get_disc(),
                Tags(_) => icons.get_tag(),
                AddTo(_) => icons.get_playlist_add(),
                RemoveFrom(..) | RemoveQueued(..) => icons.get_remove_circle(),
                Sort(_, key) => match key {
                    SortKey::Added => icons.get_history(),
                    SortKey::Title => icons.get_note(),
                    SortKey::Artist => icons.get_person(),
                    SortKey::Album => icons.get_disc(),
                    SortKey::Release => icons.get_clock(),
                    SortKey::Tag => icons.get_tag(),
                },
                MovePlaylist(_, d) => if *d < 0 { icons.get_arrow_up() } else { icons.get_arrow_down() },
                NewPlaylist => icons.get_add(),
                Import => icons.get_link(),
                AddFiles => icons.get_folder(),
                History => icons.get_history(),
                Stats => icons.get_chart(),
                Reorder => icons.get_drag(),
                Rename(_) => icons.get_edit(),
                Delete(_) | DeleteDownload(_) => icons.get_delete(),
                Download(_) => icons.get_download(),
                Favorite(t) => if self.lib.is_favorite(&t.id) { icons.get_heart_solid() } else { icons.get_heart() },
                SaveEpisode(t) => if self.lib.is_saved_episode(&t.id) { icons.get_bookmark_solid() } else { icons.get_bookmark() },
                Speed => icons.get_speed(),
                Downloading => icons.get_none(),
                Local(i) => match i {
                    1 => icons.get_select(),
                    2 => icons.get_drag(),
                    3 => icons.get_edit(),
                    4 => icons.get_image(),
                    5 => icons.get_restore(),
                    _ => icons.get_delete(),
                },
                AddTracks => icons.get_playlist_add(),
                DownloadAll => icons.get_download(),
            };
            let mut accessible_label = m.label.clone();
            let mut trailing = icons.get_none();
            if let Sort(uid, key) = &m.action {
                let st = self.lib.sort_state(uid);
                if *key == st.key {
                    trailing = if st.descending { icons.get_arrow_down() } else { icons.get_arrow_up() };
                    accessible_label = format!("{}, {}", m.label, tr(if st.descending { "Decrescente" } else { "Crescente" }));
                }
            }
            super::MenuEntry {
                label: m.label.as_str().into(), icon, trailing, accessible_label: accessible_label.into(),
                danger: m.action.danger(), busy: matches!(m.action, Downloading),
            }
        }).collect();
        ms.set_heading(match items.first().map(|m| &m.action) {
            Some(MenuAction::Sort(..)) => tr("Ordina per").into(),
            Some(MenuAction::NewPlaylist) => tr("Aggiungi").into(),
            _ => "".into(),
        });
        ms.set_items(ModelRc::new(VecModel::from(rows)));
        ms.set_x(x);
        ms.set_y(y);
        ms.set_open(true);
        self.menu = items;
    }

    /// Prove (HYBRIS_SHOTS): un menu aperto sopra il player, senza un brano vero.
    pub(super) fn open_menu_shot(&mut self) {
        let items = [
            MenuItem { label: tr("Riproduci dopo").into(), action: MenuAction::PlayNext(Track::default()) },
            MenuItem { label: tr("Aggiungi in coda").into(), action: MenuAction::Enqueue(Track::default()) },
            MenuItem { label: tr("Vai all'artista o all'album").into(), action: MenuAction::TrackLinks(Track::default()) },
            MenuItem { label: tr("Aggiungi a una playlist").into(), action: MenuAction::AddTo(Track::default()) },
        ];
        self.open_menu(items.into(), 400.0, 80.0);
    }

    fn list_act(&self, list: &str, block: usize) -> Act {
        match list {
            "page" => self.page.act(block),
            "sidebar" => self.sidebar.act(block),
            "fixed" => self.fixed.act(block),
            "dock" => self.dock.act(block),
            "dialog" => self.dialog_list.act(block),
            "upnext" => self.upnext_list.act(block),
            "links" => self.links_list.act(block),
            "queue" => self.queue_list.act(block),
            _ => Act::None,
        }
    }

    pub fn on_menu(&mut self, list: &str, kind: &str, block: usize, sub: i32, x: f32, y: f32) {
        // Il + e il ⋮ del titolo passano `sub` come numero del pulsante; le tessere come elemento.
        let act = if kind == "title" { self.list_act(list, block) } else { sub_act(self.list_act(list, block), sub).inner() };
        let items = match (kind, act) {
            ("title", _) if list == "sidebar" => library_menu(sub, self.lib.playlists().len(), true, self.libv.section),
            ("title", Act::Key("library-title")) => library_menu(sub, self.lib.playlists().len(), self.settings.library_grid, self.libv.section),
            // Puntata di podcast: niente playlist, tag né download, si salva in Libreria › Podcast.
            ("track", Act::Track(t)) if self.lib.is_podcast(&t.track().id) => {
                let trk = t.track().clone();
                let saved = self.lib.is_saved_episode(&trk.id);
                vec![
                    MenuItem { label: tr("Riproduci dopo").into(), action: MenuAction::PlayNext(trk.clone()) },
                    MenuItem { label: tr("Aggiungi in coda").into(), action: MenuAction::Enqueue(trk.clone()) },
                    MenuItem { label: if self.lib.is_favorite(&trk.id) { tr("Togli dai preferiti") } else { tr("Aggiungi ai preferiti") }.into(), action: MenuAction::Favorite(trk.clone()) },
                    MenuItem { label: if saved { tr("Togli dalle puntate salvate").into() } else { tr("Salva la puntata").into() }, action: MenuAction::SaveEpisode(trk) },
                ]
            }
            ("track", Act::Track(t)) => {
                let trk = t.track().clone();
                let mut v = vec![
                    MenuItem { label: tr("Riproduci dopo").into(), action: MenuAction::PlayNext(trk.clone()) },
                    MenuItem { label: tr("Aggiungi in coda").into(), action: MenuAction::Enqueue(trk.clone()) },
                    MenuItem { label: tr("Vai all'artista o all'album").into(), action: MenuAction::TrackLinks(trk.clone()) },
                    MenuItem { label: tr("Tag…").into(), action: MenuAction::Tags(trk.clone()) },
                    MenuItem { label: tr("Aggiungi a playlist").into(), action: MenuAction::AddTo(trk.clone()) },
                ];
                if crate::store::is_offline(&trk.id) {
                    v.push(MenuItem { label: tr("Elimina download").into(), action: MenuAction::DeleteDownload(trk.clone()) });
                } else if crate::store::is_downloading(&trk.id) {
                    v.push(MenuItem { label: tr("Download in corso…").into(), action: MenuAction::Downloading });
                } else {
                    v.push(MenuItem { label: tr("Scarica offline").into(), action: MenuAction::Download(trk.clone()) });
                }
                match &t.origin {
                    Origin::Local(uid) => v.push(MenuItem { label: tr("Rimuovi dalla playlist").into(), action: MenuAction::RemoveFrom(uid.clone(), trk) }),
                    Origin::Queue(i) if Some(*i) != self.now.queue.current => v.push(MenuItem { label: tr("Togli dalla coda").into(), action: MenuAction::RemoveQueued(*i, trk.id.clone()) }),
                    _ => {}
                }
                v
            }
            ("browse", Act::Open(Target::Local(uid))) => vec![
                MenuItem { label: tr("Sposta su").into(), action: MenuAction::MovePlaylist(uid.clone(), -1) },
                MenuItem { label: tr("Sposta giù").into(), action: MenuAction::MovePlaylist(uid.clone(), 1) },
                MenuItem { label: tr("Rinomina").into(), action: MenuAction::Rename(uid.clone()) },
                MenuItem { label: tr("Elimina").into(), action: MenuAction::Delete(uid) },
            ],
            ("cover", _) => {
                let Some(uid) = self.top_local().map(|v| v.uid.clone()) else { return };
                cover_menu(crate::playlistcover::get(&uid).is_some())
            }
            ("sort", _) => {
                let Some(uid) = self.top_local().map(|v| v.uid.clone()) else { return };
                SortKey::ALL
                    .iter()
                    .map(|k| MenuItem { label: k.label().into(), action: MenuAction::Sort(uid.clone(), *k) })
                    .collect()
            }
            _ => return,
        };
        self.open_menu(items, x, y);
    }

    /// Menu del player: ⋮ ("more"), download già fatto ("download") e timer ("sleep").
    pub fn open_player_menu(&mut self, which: &str, x: f32, y: f32) {
        let Some(t) = self.now.current_track().cloned() else { return };
        let items = match which {
            "more" => {
                let mut v = Vec::new();
                if crate::store::is_downloading(&t.id) {
                    v.push(MenuItem { label: tr("Download in corso…").into(), action: MenuAction::Downloading });
                } else if crate::store::is_offline(&t.id) {
                    v.push(MenuItem { label: tr("Elimina download").into(), action: MenuAction::DeleteDownload(t.clone()) });
                } else {
                    v.push(MenuItem { label: tr("Scarica offline").into(), action: MenuAction::Download(t.clone()) });
                }
                v.push(MenuItem { label: tr("Aggiungi a playlist").into(), action: MenuAction::AddTo(t.clone()) });
                v.push(MenuItem { label: tr("Modifica tag").into(), action: MenuAction::Tags(t.clone()) });
                v.push(MenuItem { label: tr("Vai all'artista o all'album").into(), action: MenuAction::Links(t) });
                v.push(MenuItem { label: tf!("Velocità: {}", crate::speed::label(self.settings.speed)), action: MenuAction::Speed });
                v
            }
            "speed" => return self.open_dialog(Dialog::Speed),
            // Brano già offline: il tocco sul download chiede prima di eliminarlo.
            "download" => vec![MenuItem { label: tr("Elimina download").into(), action: MenuAction::DeleteDownload(t) }],
            "sleep" => return self.open_dialog(Dialog::Timer),
            _ => return,
        };
        self.open_menu(items, x, y);
    }

    pub fn menu_picked(&mut self, i: usize) {
        if self.menu.get(i).is_some_and(|m| matches!(m.action, MenuAction::Downloading)) {
            return;
        }
        let items = std::mem::take(&mut self.menu);
        self.ui.global::<MenuState>().set_open(false);
        let Some(item) = items.into_iter().nth(i) else { return };
        match item.action {
            MenuAction::Local(i) => self.back_action(i),
            MenuAction::AddTracks => self.open_add_tracks(),
            MenuAction::DownloadAll => {
                if let Some(uid) = self.top_local().map(|v| v.uid.clone()) {
                    let all = self.lib.playlist_tracks(&uid);
                    self.download_tracks(all);
                }
            }
            MenuAction::NewPlaylist => self.open_dialog(Dialog::NewPlaylist { tracks: Vec::new(), move_from: None }),
            MenuAction::Import => self.open_import(),
            MenuAction::AddFiles => self.library_section(pages::LIB_FILES),
            MenuAction::History => self.open_target(Target::History),
            MenuAction::Stats => self.open_target(Target::Stats),
            MenuAction::Reorder => {
                self.settings.library_grid = false;
                self.save_settings();
                self.library_section(pages::LIB_PLAYLISTS);
            }
            MenuAction::PlayNext(t) | MenuAction::Enqueue(t) if !crate::personal::is_here(&t.id) => {
                self.toast(tr("Questo file è solo sull'altro dispositivo"));
            }
            MenuAction::PlayNext(t) => {
                self.player.send(Cmd::Enqueue(vec![t], true));
                self.toast(tr("Riprodotto dopo il brano in ascolto"));
            }
            MenuAction::Enqueue(t) => {
                self.player.send(Cmd::Add(t));
                self.toast(tr("Aggiunto alla coda"));
            }
            MenuAction::Links(t) | MenuAction::TrackLinks(t) => self.show_links(&t),
            MenuAction::Tags(t) => self.edit_tags(vec![t]),
            MenuAction::AddTo(t) => self.add_to_playlist(vec![t]),
            MenuAction::RemoveFrom(uid, t) => self.remove_with_undo(&uid, vec![t.id]),
            MenuAction::RemoveQueued(i, id) => self.player.send(Cmd::Remove(i, id)),
            MenuAction::Download(t) => self.download_tracks(vec![t]),
            MenuAction::Favorite(t) => self.toggle_favorite(&t),
            MenuAction::SaveEpisode(t) => self.toggle_saved(&t),
            MenuAction::Speed => self.open_dialog(Dialog::Speed),
            MenuAction::Downloading => {}
            MenuAction::DeleteDownload(t) => {
                if crate::store::delete_offline(&t.id) {
                    diag::log(format!("Offline: {} eliminato", t.id));
                    self.toast(tr("Download eliminato"));
                } else {
                    self.toast(tr("Download già eliminato"));
                }
                self.render();
            }
            MenuAction::Sort(uid, k) => {
                let previous = self.lib.sort_state(&uid);
                let st = previous.tap(k);
                self.lib.set_sort_state(&uid, st);
                self.fetch_meta_if_needed(&uid);
                self.render();
                // Invertire il criterio attivo lascia aperto il menu, come Android.
                if previous.key == k {
                    let ms = self.ui.global::<MenuState>();
                    self.on_menu("page", "sort", 0, 0, ms.get_x(), ms.get_y());
                }
            }
            MenuAction::MovePlaylist(uid, d) => {
                let pls = self.lib.playlists();
                if let Some(from) = pls.iter().position(|p| p.uid == uid) {
                    let to = from as isize + d;
                    if to >= 0 && (to as usize) < pls.len() {
                        self.lib.move_playlist(from, to as usize);
                        self.render();
                    }
                }
            }
            MenuAction::Rename(uid) => self.open_dialog(Dialog::Rename { uid }),
            MenuAction::Delete(uid) => {
                let name = self.lib.playlist(&uid).map(|p| p.name.clone()).unwrap_or_default();
                self.open_dialog(Dialog::DeletePlaylist { uid, name });
            }
        }
    }

    // ------------------------------------------------------------------ blocchi

    pub fn on_act(&mut self, list: &str, kind: &str, block: usize, sub: i32) {
        if list == "sidebar" {
            // Il clic a lato esce dal campo di ricerca: Spazio torna a fare pausa.
            self.ui.invoke_focus_keys();
        }
        let act = self.list_act(list, block);
        if list == "dialog" && kind == "pick" && matches!(self.dialog, Some(Dialog::Choice(_))) {
            // Anche "Personalizzato" chiude la finestra, senza modificare la curva.
            self.close_dialog();
        }
        // Il tasto play del risultato principale su artista, album e playlist suona, non apre.
        let top = list == "page" && self.page.data.get(block).is_some_and(|b| b.kind == K::Top);
        if let Some(target) = top_play_target(top, kind, &act) {
            self.play_top(target);
            return;
        }
        self.run_act(act, kind, sub, list, block);
    }

    fn play_ticket(&self) -> PlayTicket {
        PlayTicket { request: self.search.play_seq, search: self.search.seq, typed: self.search.suggest_seq, starts: self.player.starts() }
    }

    /// Come playTopResult di Android: carica artista, album o playlist e lo suona. La rete lavora
    /// fuori dal thread della finestra; una risposta arrivata tardi si scarta.
    fn play_top(&mut self, target: Target) {
        diag::log("UI: play sul risultato principale");
        self.search.play_seq += 1;
        let asked = self.play_ticket();
        let cached = match &target {
            Target::YtList { id, .. } => self.yt_lists.get(id).map(|p| (p.tracks.clone(), p.title.clone())),
            _ => None,
        };
        let known = match &target {
            Target::Album { id, .. } => self.rel.known(id),
            _ => None,
        };
        let wanted = target.clone();
        spawn(
            &self.net,
            move |n| cached.map_or_else(|| top_queue(n, &wanted, known), Ok),
            move |app, r| match top_outcome(&target, asked, app.play_ticket(), r) {
                TopOutcome::Stale => diag::log("UI: play del risultato principale superato, non parte"),
                TopOutcome::Play(tracks, source) => app.play_tracks(&tracks, 0, &source, false, false),
                TopOutcome::Notice(m) => app.toast(m),
            },
        );
    }

    fn run_act(&mut self, act: Act, kind: &str, sub: i32, list: &str, block: usize) {
        match act {
            Act::None => {}
            Act::Choice(c) => self.open_dialog(Dialog::Choice(c)),
            Act::Track(t) => self.track_act(t, kind, sub),
            Act::Open(target) => match kind {
                "move" => {
                    if let Target::Local(uid) = target {
                        let pls = self.lib.playlists();
                        if let Some(from) = pls.iter().position(|p| p.uid == uid) {
                            let to = (from as i64 + sub as i64).clamp(0, pls.len() as i64 - 1) as usize;
                            if to != from {
                                self.lib.move_playlist(from, to);
                                self.render();
                            }
                        }
                    }
                }
                _ => {
                    if list == "dialog" {
                        self.dialog_open_target(target);
                    } else {
                        self.open_target(target);
                    }
                }
            },
            Act::Play(p) => self.play_act(&p, kind, sub),
            Act::Release(r, src) => self.open_release(&r, &src),
            Act::Cards(v) => {
                if let Some(inner) = v.get(sub.max(0) as usize).cloned() {
                    let k = if matches!(inner, Act::Track(_)) { "play" } else { "open" };
                    self.run_act(inner, k, 0, list, block);
                }
            }
            Act::Key(k) => self.key(k, kind, sub, block),
            Act::KeyN(k, n) => self.key(k, kind, n as i32, block),
            Act::Story(p, o) => self.open_story(p, o),
            Act::Remember(r, inner) => match kind {
                "icon" => self.forget_search(&r),
                "play" | "open" => {
                    self.remember_search((*r).clone());
                    self.run_act((*inner).clone(), kind, sub, list, block);
                }
                _ => self.run_act((*inner).clone(), kind, sub, list, block),
            },
            Act::Search(text) => self.search_for(&text),
            Act::Add(t) => self.add_act(&t, list == "dialog"),
            Act::Mix(key) => self.play_mix(key),
        }
    }

    pub fn open_target(&mut self, t: Target) {
        // La playlist già in cima non si impila una seconda volta nella cronologia.
        if let (Target::Local(uid), Some((Page::Local(v), _))) = (&t, self.stack.last()) {
            if v.uid == *uid {
                return;
            }
        }
        diag::log("UI: apro una pagina");
        let page = match t {
            Target::Artist { id, name } => Page::Artist(ArtistView { id, name, load: Load::Loading, all: None, show_all: false, singles: false }),
            Target::Album { id, title } => Page::Album { id, title, load: Load::Loading },
            Target::YtList { id, title } => Page::YtList { id, title, load: Load::Loading },
            Target::Podcast(show) => Page::Podcast { show, load: Load::Loading },
            Target::Local(uid) => {
                self.sync_yt_playlists(Some(&uid), crate::ytsync::ON_OPEN_MIN);
                Page::Local(LocalView { uid, searching: false, query: String::new(), filter: TagFilter::default(), tags_open: false, selection: None, edit: false, undo: None, meta: None, suggest: None, round: 0 })
            }
            Target::Disco { title, rf } => Page::Disco { title, rf, load: Load::Loading },
            Target::Stats => Page::Stats { period: Period::Week, offset: 0 },
            Target::Settings(s) => Page::Settings(s),
            Target::Category { key, title } => Page::Category { key, title },
            Target::History => Page::History { filter: TagFilter::default(), tags_open: false },
        };
        self.open(page);
    }

    fn open_release(&mut self, r: &Release, source: &str) {
        match r.track() {
            Some(t) => self.play_tracks(&[t], 0, source, false, false),
            None => self.open_target(Target::Album { id: r.id.clone(), title: r.title.clone() }),
        }
    }

    /// Per le schermate di prova: apre la prima pagina di quel tipo fra quelle in vista. Le uscite
    /// che sono un brano solo si saltano: partirebbe la riproduzione.
    pub(super) fn shot_open(&mut self, want: impl Fn(&Target) -> bool) {
        let mut found = None;
        for i in 0..self.page.data.len() {
            let acts = match self.page.act(i) {
                Act::Cards(v) => v.to_vec(),
                a => vec![a],
            };
            found = acts.into_iter().find_map(|a| match match a {
                // I risultati di Cerca sono avvolti perché aprirli li ricordi.
                Act::Remember(_, a) => (*a).clone(),
                a => a,
            } {
                Act::Open(t) => Some(t),
                Act::Release(r, _) if r.track().is_none() => Some(Target::Album { id: r.id.clone(), title: r.title.clone() }),
                _ => None,
            }.filter(|t| want(t)));
            if found.is_some() {
                break;
            }
        }
        match found {
            Some(t) => self.open_target(t),
            None => crate::diag::log("shots: nessuna pagina di quel tipo".to_string()),
        }
    }

    fn play_act(&mut self, p: &PlayAct, kind: &str, sub: i32) {
        match (kind, sub) {
            ("button", 0) if self.list_is_current(&p.source) => self.list_play(&p.list, &p.source),
            ("button", 1) if self.list_is_current(&p.source) => self.list_shuffle(&p.list, &p.source),
            ("button", 0) | ("play", _) => self.play_tracks(&p.list, 0, &p.source, false, p.filtered),
            ("button", 1) | ("shuffle", _) => self.play_tracks(&p.list, 0, &p.source, true, p.filtered),
            ("button", 2) => self.play_smart(&p.list.clone(), &p.source.clone(), p.filtered),
            ("button", 3) => self.export_offline(&p.list.clone()),
            _ => {}
        }
    }

    fn track_act(&mut self, t: TrackAct, kind: &str, sub: i32) {
        let trk = t.track().clone();
        match kind {
            "play" | "open" => match &t.origin {
                Origin::Queue(i) => {
                    if Some(*i) != self.now.queue.current {
                        self.skip(Cmd::Jump(*i));
                    }
                }
                Origin::Local(_) if self.top_local().is_some_and(|v| v.selection.is_some()) => self.toggle_select(&trk.id),
                Origin::Local(_) if self.top_local().is_some_and(|v| v.edit) => {}
                _ if !crate::personal::is_here(&trk.id) => self.toast(tr("Questo file è solo sull'altro dispositivo: aggiungilo anche qui in \"I tuoi file\"")),
                _ => self.play_tracks(&t.list, t.index, &t.source, false, t.filtered),
            },
            "select" => self.toggle_select(&trk.id),
            "fav" => self.toggle_favorite(&trk),
            "bookmark" => self.toggle_saved(&trk),
            "remove" => match &t.origin {
                Origin::Queue(i) => self.player.send(Cmd::Remove(*i, trk.id.clone())),
                Origin::Local(uid) => {
                    let uid = uid.clone();
                    self.remove_with_undo(&uid, vec![trk.id.clone()]);
                }
                _ => {}
            },
            "move" => match &t.origin {
                Origin::Queue(i) => {
                    let len = self.now.queue.items.len() as i64;
                    let first = self.now.queue.current.map(|c| c as i64 + 1).unwrap_or(0);
                    let to = (*i as i64 + sub as i64).clamp(first, len - 1);
                    if to != *i as i64 {
                        self.player.send(Cmd::Move(*i, to as usize));
                    }
                }
                Origin::Local(uid) => {
                    let uid = uid.clone();
                    let tracks = self.lib.playlist_tracks(&uid);
                    if !self.top_local().is_some_and(|v| v.edit && v.uid == uid) || tracks.get(t.index).is_none_or(|x| x.id != trk.id) {
                        return;
                    }
                    let n = tracks.len() as i64;
                    let to = (t.index as i64 + sub as i64).clamp(0, n - 1) as usize;
                    if to != t.index {
                        self.lib.move_in_playlist(&uid, t.index, to);
                        self.render();
                    }
                }
                _ => {}
            },
            _ => {}
        }
    }

    /// Segnalibro di una puntata: la salva o la toglie da Libreria › Podcast.
    fn toggle_saved(&mut self, t: &Track) {
        let on = self.lib.toggle_saved_episode(t);
        self.toast(if on { tr("Puntata salvata in Libreria › Podcast") } else { tr("Puntata tolta dalle salvate") });
        self.render();
    }

    fn toggle_select(&mut self, id: &str) {
        if let Some(v) = self.top_local() {
            if let Some(sel) = v.selection.as_mut() {
                if !sel.remove(id) {
                    sel.insert(id.to_string());
                }
            }
        }
        self.render();
    }

    fn remove_with_undo(&mut self, uid: &str, ids: Vec<String>) {
        let removed = self.lib.remove_from_playlist(uid, &ids);
        if removed.is_empty() {
            return;
        }
        let n = removed.len();
        if let Some(v) = self.top_local() {
            if v.uid == uid {
                v.undo = Some((uid.to_string(), removed));
                if let Some(sel) = v.selection.as_mut() {
                    for id in &ids {
                        sel.remove(id);
                    }
                }
            }
        } else {
            self.toast(if n == 1 { tr("Brano rimosso dalla playlist").to_string() } else { tf!("{n} brani rimossi dalla playlist"; n = n) });
        }
        self.render();
    }

    /// Azioni con nome: dipendono dalla pagina aperta.
    fn key(&mut self, k: &str, kind: &str, sub: i32, block: usize) {
        let j = sub.max(0) as usize;
        match (k, kind) {
            ("unreleased", _) => self.toast(tr("Questo brano non è ancora uscito")),
            ("retry", _) => self.retry_top(),
            ("home-filter", "pill") => {
                // Segmentato come su Android: si sceglie, ritoccarlo non cambia niente.
                self.home_filter = j.min(2) as u8;
                self.home_loads();
                self.render();
            }
            ("history", _) => self.open_target(Target::History),
            ("welcome", "button") => {
                if j == 0 {
                    self.set_tab(1);
                    self.focus_field();
                } else {
                    self.open_import();
                }
            }
            ("recent-clear", "more") => {
                self.search.recents.clear();
                self.save_recents();
                self.render();
            }
            ("search-mode", "pill") | ("search-filter", "chip") => {
                if k == "search-mode" {
                    self.search.podcast = j == 1;
                } else {
                    self.search.filter = SearchFilter::ALL[j.min(4)];
                }
                if !self.search.query.trim().is_empty() {
                    self.do_search();
                } else {
                    self.render();
                }
            }
            ("library-view", "toggle") => {
                self.settings.library_grid = !self.settings.library_grid;
                self.save_settings();
                // Altre righe e altre altezze: la lista riparte da zero, in cima.
                self.page.clear();
                self.render_scrolled_top();
            }
            ("personal-add", "button") => self.personal_add(j),
            ("personal-source", "button") => {
                if let Some(s) = crate::personal::snapshot().sources.get(j).cloned() {
                    self.toast(tf!("Tolto \"{}\": i suoi brani restano in playlist, spenti finché non torna", s.name));
                    std::thread::spawn(move || crate::personal::remove(&s.path));
                }
            }
            ("sidebar-section", _) => self.library_section(j),
            ("library-pinned", _) => self.library_section(j.clamp(pages::LIB_FAVORITES, pages::LIB_OFFLINE)),
            ("library-section", "chip") => {
                // Toccare di nuovo la sezione aperta torna a Playlist (come Android).
                let s = j.min(pages::LIB_FILES);
                self.library_section(if self.libv.section == s { pages::LIB_PLAYLISTS } else { s });
            }
            ("tags", _) => self.tag_filter_act(kind, j),
            ("artist-head", _) => self.artist_head(kind),
            ("artist-more", _) => self.artist_more(),
            ("artist-disco-tab", "chip") => {
                if let Some((Page::Artist(a), _)) = self.stack.last_mut() {
                    if let Load::Ready(p) = &a.load {
                        a.singles = if p.albums.is_empty() { true } else { j == 1 };
                    }
                }
                self.render();
            }
            ("collection", _) => self.collection_act(kind),
            ("coll-strip", "button") => {
                if let Some(k) = ["play", "shuffle", "save"].get(j) {
                    self.collection_act(k);
                }
            }
            ("artist-strip", "button") => {
                if let Some(k) = ["play", "shuffle"].get(j) {
                    self.artist_head(k);
                }
            }
            ("show-strip", "button") => {
                if let Some(k) = ["save", "play", "shuffle"].get(j) {
                    self.collection_act(k);
                }
            }
            ("sort", "tag") => self.tag_filter_act("toggle", 0),
            ("sort", _) => {}
            ("selection-bar", "button") => self.selection_act(j),
            ("edit-bar", "button") if j == 0 => self.open_add_tracks(),
            ("edit-bar", "button") => {
                if let Some(v) = self.top_local() {
                    v.edit = false;
                }
                self.render();
            }
            ("suggested", "more") => self.refresh_suggested(),
            ("player-link", _) => self.player_link(kind, block),
            ("dialog-link", _) => self.dialog_link(kind, block),
            ("undo-bar", "button") => {
                if let Some(v) = self.top_local() {
                    if let Some((uid, removed)) = v.undo.take() {
                        if j == 0 {
                            self.lib.restore_in_playlist(&uid, &removed);
                        }
                    }
                }
                self.render();
            }
            ("stats-period", "pill") => {
                if let Some((Page::Stats { period, offset }, _)) = self.stack.last_mut() {
                    *period = Period::ALL[j.min(3)];
                    *offset = 0;
                }
                self.render_scrolled_top();
            }
            ("stats-pager", _) => {
                if let Some((Page::Stats { offset, period }, _)) = self.stack.last_mut() {
                    if *period != Period::All {
                        if kind == "prev" {
                            *offset -= 1;
                        } else if kind == "next" && *offset < 0 {
                            *offset += 1;
                        }
                    }
                }
                self.render_scrolled_top();
            }
            ("stats-top", "button") => {
                if let Some((Page::Stats { period, offset }, _)) = self.stack.last() {
                    let s = stats::summary(self.lib.plays(), &stats::range(*period, *offset, timeutil::today()), 10);
                    let (tracks, label) = top_tracks(&s);
                    if j == 0 {
                        self.play_tracks(&tracks, 0, &label, false, false);
                    } else {
                        self.save_tracks_as_playlist(&label, &tracks);
                    }
                }
            }
            ("stats-reset", "button") => self.open_dialog(Dialog::ResetStats),
            ("connect-on", _) | ("connect-off", _) | ("connect-pair", "button") | ("connect-remove", "button") => self.connect_key(k, j),
            ("dev-pc", _) | ("dev-phone", _) | ("dev-settings", _) | ("dev-cast", _) | ("dev-cast-add", _) | ("dev-cast-clear", _) => self.device_key(k, block),
            ("cache", "button") if j == 2 => {
                crate::store::clear_cache();
                diag::log("Cache audio svuotata");
                self.toast(tr("Cache audio svuotata"));
                self.render();
            }
            ("cache", _) => {
                if let Some(mb) = cache_change(kind, sub, crate::store::limit_mb()) {
                    crate::store::set_limit_mb(mb);
                    self.settings.cache_limit_mb = mb;
                    self.save_settings();
                    diag::log(format!("Limite cache audio: {mb} MB (in uso {} MB)", crate::store::cache_bytes() / (1024 * 1024)));
                    self.render();
                }
            }
            ("discord-on", _) | ("discord-off", _) => {
                let on = k == "discord-on";
                if self.settings.discord != on {
                    self.settings.discord = on;
                    self.save_settings();
                }
                self.render();
            }
            (k, _) if k.starts_with("country-") => {
                let choice = match &k[8..] {
                    "auto" => "",
                    c => c,
                };
                if self.settings.country != choice {
                    self.settings.country = choice.into();
                    self.save_settings();
                    pages::set_country(choice);
                }
                self.render();
            }
            (k, _) if k.starts_with("lang-") => {
                let choice = match &k[5..] {
                    "sys" => "",
                    c => c,
                };
                if self.settings.language != choice {
                    self.settings.language = choice.into();
                    // Prima di salvare: l'avviso di un salvataggio fallito deve restare.
                    self.toast = None;
                    self.save_settings();
                    crate::i18n::apply(choice);
                    self.upd.manual_note.clear();
                    self.show_toast();
                    if !self.np().get_lyrics_hint().is_empty() {
                        self.np().set_lyrics_hint(tr("Il testo è di un'altra versione del brano: il tempo può non tornare.").into());
                    }
                    self.render_queue(false);
                    self.render_up_next();
                    self.render_links();
                    // Tutta la pagina da capo: anche le righe uguali hanno ora un altro testo.
                    self.relayout_page();
                } else {
                    self.render();
                }
            }
            ("render-light", _) | ("render-gpu", _) => {
                let gpu = k == "render-gpu";
                if self.settings.gpu() != gpu {
                    self.settings.renderer = if gpu { "gpu" } else { "software" }.into();
                    self.save_settings();
                    self.toast(tr("Grafica cambiata: vale dal prossimo avvio di Hybris"));
                }
                self.render();
            }
            ("autostart-on", _) | ("autostart-off", _) => {
                let on = k == "autostart-on";
                match crate::startup::set_autostart(on) {
                    Ok(()) => self.toast(if on { tr("Hybris partirà con il PC") } else { tr("Hybris non partirà più con il PC") }),
                    Err(e) => {
                        crate::diag::log(format!("Avvio con il PC: {e}"));
                        self.toast(tr("Non riesco a cambiare l'avvio con il PC"));
                    }
                }
                self.render();
            }
            ("norm-on", _) | ("norm-off", _) => {
                self.settings.normalize = k == "norm-on";
                self.apply_fx();
                self.toast(if self.settings.normalize { tr("Normalizzazione accesa") } else { tr("Normalizzazione spenta") });
            }
            ("eq-on", _) | ("eq-off", _) => {
                self.settings.eq_on = k == "eq-on";
                self.apply_fx();
                self.toast(if self.settings.eq_on { tr("Equalizzatore acceso") } else { tr("Equalizzatore spento") });
            }
            ("autoeq", "button") => self.open_autoeq(),
            ("speed-pick", _) if matches!(self.dialog, Some(Dialog::Speed)) => {
                let Some(&speed) = crate::speed::STEPS.get(j) else { return };
                self.close_dialog();
                self.settings.speed = speed;
                self.save_settings();
                self.player.send(Cmd::Speed(speed));
                self.toast(if speed == 1.0 { tr("Velocità normale").to_string() } else { tf!("Velocità {}: vale finché non la cambi", crate::speed::label(speed)) });
                self.render();
            }
            ("timer-pick", _) if matches!(self.dialog, Some(Dialog::Timer)) => {
                use super::sleep::{PRESETS, Sleep};
                let now = std::time::Instant::now();
                self.now.sleep = match PRESETS.get(j) {
                    Some(&m) => Sleep::minutes(m, now),
                    None if j == PRESETS.len() => Sleep::EndOfTrack(self.now.current_id.clone()),
                    None if j == PRESETS.len() + 1 => Sleep::Off,
                    None => return,
                };
                self.close_dialog();
                match PRESETS.get(j) {
                    Some(&m) => self.toast(tf!("La musica va in pausa tra {}", super::sleep::preset_label(m))),
                    None => self.toast(self.now.sleep.description(now)),
                }
            }
            ("autoeq-pick", _) => self.autoeq_pick(j),
            ("eq-preset", "pick") => {
                if let Some((_, name, g)) = crate::dsp::PRESETS.get(j) {
                    self.settings.eq_gains = g.to_vec();
                    // Scegliere un preset accende l'equalizzatore (Piatto no: è come spento).
                    self.settings.eq_on = j != 0 || self.settings.eq_on;
                    self.apply_fx();
                    self.toast(format!("{} · {}", tr("Equalizzatore"), tr(name)));
                }
            }
            ("eq-band", "band") => {
                let (band, step) = (j / 100, (j % 100).min(48));
                if band < crate::dsp::BANDS.len() {
                    let mut g = crate::dsp::gains_from(&self.settings.eq_gains);
                    g[band] = step as f32 / 2.0 - crate::dsp::BAND_MAX_DB;
                    self.settings.eq_gains = g.to_vec();
                    self.settings.eq_on = true;
                    self.apply_fx();
                }
            }
            ("crossfade", "pick") => {
                if let Some(&s) = crate::dsp::CROSSFADE_STEPS.get(j) {
                    self.settings.crossfade_s = s;
                    self.save_settings();
                    self.player.send(Cmd::Crossfade(s));
                    self.toast(if s == 0 { tr("Crossfade spento").to_string() } else { tf!("Crossfade: {s} secondi"; s = s) });
                    self.render();
                }
            }
            ("quality-saver", _) | ("quality-high", _) => {
                let q = if k == "quality-saver" { AudioQuality::DataSaver } else { AudioQuality::High };
                self.settings.set_quality(q);
                self.save_settings();
                self.player.send(Cmd::Quality(q));
                self.toast(if q == AudioQuality::DataSaver { tr("Qualità: Risparmio dati") } else { tr("Qualità: Alta") });
                self.render();
            }
            ("theme", _) => {
                if let Some(&(key, ..)) = theme::THEMES.get(j) {
                    self.settings.pick_theme(key);
                    self.save_settings();
                    self.apply_theme_now();
                    self.render();
                }
            }
            ("home-section", _) => {
                if let Some(&(id, _)) = super::home::sections().get(j) {
                    let hidden = &mut self.settings.hidden_home_sections;
                    if !hidden.remove(id) {
                        hidden.insert(id.into());
                    }
                    self.save_settings();
                    self.home_loads();
                    self.render();
                }
            }
            ("follow-system", _) => {
                self.settings.theme_follow_system = !self.settings.theme_follow_system;
                self.save_settings();
                self.system_dark = crate::win::system_dark();
                self.apply_theme_now();
                self.render();
            }
            ("backup", "button") => {
                if j == 0 {
                    self.export_backup();
                } else {
                    self.import_backup();
                }
            }
            ("cloud-pick", "button") | ("cloud-drive", "button") | ("cloud-unlink", "button") | ("cloud-auto-on", _) | ("cloud-auto-off", _) | ("cloud-copy", _) | ("cloud-part", _) | ("cloud-restore-go", "button") => self.cloud_key(k, j),
            ("kofi", _) => {
                let _ = std::process::Command::new("explorer.exe").arg(crate::KOFI_URL).spawn();
            }
            ("update-check", "button") => self.check_update(true),
            ("update-open", _) => {
                self.open_dialog(Dialog::Update);
                self.update_dialog_status();
            }
            ("licenses", "button") => self.open_licenses(),
            ("open-data-dir", "button") => {
                let _ = std::process::Command::new("explorer.exe").arg(crate::diag::data_dir()).spawn();
            }
            ("addto-new", _) => {
                if let Some(Dialog::AddTo { tracks, move_from }) = self.dialog.take() {
                    self.open_dialog(Dialog::NewPlaylist { tracks, move_from });
                }
            }
            ("tags-dialog", "pill") => {
                // Toglie un tag dal brano (finestra dei tag di un solo brano).
                if let Some(Dialog::Tags { tracks }) = &self.dialog {
                    if let [t] = tracks.as_slice() {
                        let t = t.clone();
                        let mut cur = self.lib.tags_of(&t.id);
                        if let Some(tag) = cur.iter().nth(j).cloned() {
                            cur.remove(&tag);
                            self.lib.set_tags(&t, &cur);
                            self.after_tags_changed();
                        }
                    }
                }
            }
            ("tags-dialog", "chip") => {
                if let Some(Dialog::Tags { tracks }) = &self.dialog {
                    let tracks = tracks.clone();
                    let used = self.unused_tags(&tracks);
                    if let Some(tag) = used.get(j) {
                        self.lib.add_tags(&tracks, std::slice::from_ref(tag));
                        self.after_tags_changed();
                    }
                }
            }
            ("skipped", _) => {}
            _ => {}
        }
    }

    /// Apre una sezione della Libreria, senza filtri e in cima.
    fn library_section(&mut self, section: usize) {
        self.ui.invoke_focus_keys();
        if self.tab != 2 || !self.stack.is_empty() {
            self.set_tab(2);
        }
        self.libv.section = section;
        if section == pages::LIB_OFFLINE {
            crate::store::rescan_offline();
        }
        self.libv.filter = TagFilter::default();
        self.libv.tags_open = false;
        self.render_scrolled_top();
    }

    /// Mette il cursore nel campo in alto (ricerca), anche se nasce solo al prossimo disegno.
    fn focus_field(&self) {
        self.ui.set_field_autofocus(true);
        self.ui.set_field_focus(self.ui.get_field_focus() + 1);
    }

    pub(super) fn render_scrolled_top(&mut self) {
        self.render();
        self.ui.set_page_y(0.0);
    }

    pub(super) fn save_settings(&mut self) {
        if let Err(e) = self.settings.save_to(&crate::settings::Settings::path()) {
            self.toast(tf!("Impostazioni non salvate: {e}"; e = e));
        }
    }

    /// Normalizzazione ed equalizzatore: salvati e mandati al player (valgono sul brano in corso).
    pub(super) fn apply_fx(&mut self) {
        self.save_settings();
        self.player.send(Cmd::Fx(self.settings.fx()));
        self.render();
    }

    /// Tasti tondi in cima a una playlist: cerca (se ha brani) e il menu ⋮.
    pub fn bar_action(&mut self, i: usize, x: f32, y: f32) {
        let Some((uid, edit)) = self.top_local().map(|v| (v.uid.clone(), v.edit)) else { return };
        let tracks = self.lib.playlist_tracks(&uid);
        if i == 0 && !tracks.is_empty() && !edit {
            self.back_action(0);
            return;
        }
        let offline = crate::store::rescan_offline();
        let not_offline = tracks.iter().any(|t| !offline.set.contains(&t.id) && !crate::personal::is_personal(&t.id));
        self.open_menu(playlist_menu(tracks.len(), crate::playlistcover::get(&uid).is_some(), not_offline), x, y);
    }

    pub fn back_action(&mut self, i: usize) {
        let Some(v) = self.top_local() else { return };
        let uid = v.uid.clone();
        match i {
            0 => {
                if v.edit { return; }
                v.searching = !v.searching;
                v.query.clear();
                let on = v.searching;
                self.ui.set_field_text(SharedString::new());
                self.render();
                if on {
                    self.focus_field();
                }
            }
            1 => {
                v.selection = if v.selection.is_some() { None } else { Some(BTreeSet::new()) };
                v.edit = false;
                self.render();
            }
            2 => {
                v.edit = !v.edit;
                v.selection = None;
                if v.edit {
                    v.searching = false;
                    v.query.clear();
                    v.tags_open = false;
                    v.filter = TagFilter::default();
                }
                self.render();
            }
            3 => self.open_dialog(Dialog::Rename { uid }),
            4 => self.pick_playlist_cover(uid),
            5 if crate::playlistcover::get(&uid).is_some() => {
                crate::playlistcover::clear(&uid);
                self.toast(tr("Copertina automatica"));
                self.render();
            }
            _ => {
                let name = self.lib.playlist(&uid).map(|p| p.name.clone()).unwrap_or_default();
                self.open_dialog(Dialog::DeletePlaylist { uid, name });
            }
        }
    }

    /// Copertina della playlist da un'immagine scelta dal PC (fuori dal thread dell'interfaccia).
    fn pick_playlist_cover(&mut self, uid: String) {
        let owner = crate::win::foreground();
        std::thread::spawn(move || {
            let filter = tr("Immagini\0*.jpg;*.jpeg;*.png;*.webp\0Tutti i file\0*.*\0\0");
            let Some(path) = crate::win::open_files(owner, tr("Scegli un'immagine"), filter).into_iter().next() else { return };
            let r = crate::playlistcover::set(&uid, &path);
            if let Err(e) = &r {
                crate::diag::log(format!("{}: {e}", tr("Copertina della playlist non salvata")));
            }
            let _ = slint::invoke_from_event_loop(move || {
                with_app(move |app| {
                    app.toast(if r.is_ok() { tr("Copertina cambiata") } else { tr("Immagine non usabile come copertina") });
                    app.render();
                })
            });
        });
    }

    /// Brani offline con i loro dati dalla libreria, dal più recente.
    /// Pulsanti di "I tuoi file": 0 cartella, 1 file, 2 rileggi.
    fn personal_add(&mut self, j: usize) {
        if j == 2 {
            std::thread::spawn(crate::personal::rescan);
            return;
        }
        let owner = crate::win::foreground();
        std::thread::spawn(move || {
            let (paths, folder) = if j == 0 {
                (crate::win::pick_folder(owner, tr("Scegli una cartella di musica")).into_iter().collect::<Vec<_>>(), true)
            } else {
                let filter = tr("File audio\0*.mp3;*.flac;*.m4a;*.aac;*.ogg;*.oga;*.opus;*.wav;*.aiff;*.aif;*.webm;*.mka\0Tutti i file\0*.*\0\0");
                let files: Vec<_> = crate::win::open_files(owner, tr("Scegli dei file audio"), filter).into_iter().filter(|p| crate::personal::is_audio_name(&p.to_string_lossy())).collect();
                (files, false)
            };
            if paths.is_empty() {
                return;
            }
            let added = crate::personal::add(&paths, folder);
            let n = crate::personal::snapshot().entries.len();
            let _ = slint::invoke_from_event_loop(move || {
                with_app(move |app| {
                    app.toast(if added == 0 { tr("Era già tra i tuoi file").to_string() } else { tf!("I tuoi file: {}", count_label(n)) });
                })
            });
        });
    }

    /// I tuoi file sono cambiati (aggiunte, rimozioni, nuova lettura): i brani entrano nella
    /// libreria e la pagina si ridisegna.
    pub fn personal_tick(&mut self) {
        crate::personal::start();
        let g = crate::personal::generation();
        if g == self.libv.personal_gen {
            return;
        }
        self.libv.personal_gen = g;
        let ix = crate::personal::snapshot();
        let tracks: Vec<Track> = ix.entries.iter().map(crate::personal::to_track).collect();
        self.lib.remember_many(&tracks);
        self.render();
    }

    /// Esporta i brani offline mostrati (col filtro per tag, se c'è) in una cartella scelta.
    fn export_offline(&mut self, list: &[Track]) {
        let items: Vec<(String, String, std::path::PathBuf)> =
            list.iter().filter_map(|t| crate::store::offline_file(&t.id).map(|p| (t.artists.clone(), t.title.clone(), p))).collect();
        if items.is_empty() {
            self.toast(tr("Nessun brano scaricato da esportare"));
            return;
        }
        let owner = crate::win::foreground();
        std::thread::spawn(move || {
            let Some(dir) = crate::win::pick_folder_with(owner, tr("Dove esportare i brani scaricati?"), true) else { return };
            let n = items.len();
            let _ = slint::invoke_from_event_loop(move || with_app(move |app| app.toast(tf!("Esporto i brani scaricati ({})…", n))));
            let r = crate::export::export(&items, &dir);
            crate::diag::log(format!("Esportazione in {}: {} copiati, {} già presenti, {} non riusciti", dir.display(), r.copied, r.already, r.failed));
            if r.copied + r.already > 0 {
                let _ = std::process::Command::new("explorer").arg(&dir).spawn();
            }
            let msg = match (r.copied, r.already, r.failed) {
                (c, 0, 0) => tf!("Brani esportati: {}. La cartella si è aperta in Esplora file", c),
                (c, a, 0) => tf!("Brani esportati: {}; già nella cartella: {}", c, a),
                (c, _, f) => tf!("Brani esportati: {}; non riusciti: {} (spazio o permessi della cartella?)", c, f),
            };
            let _ = slint::invoke_from_event_loop(move || with_app(move |app| app.toast(msg)));
        });
    }

    pub fn offline_tracks(&self) -> Vec<Track> {
        crate::store::offline_index().ids.iter().filter_map(|id| self.lib.track(id)).collect()
    }

    /// Scarica i brani scelti due alla volta (come downloadTracks su Android); quelli già offline
    /// o in corso si saltano.
    pub fn download_tracks(&mut self, tracks: Vec<Track>) {
        let mut seen = BTreeSet::new();
        // I tuoi file sono già su disco: non si scaricano.
        let n_in = tracks.len();
        let tracks: Vec<Track> = tracks.into_iter().filter(|t| !crate::personal::is_personal(&t.id)).collect();
        if n_in > 0 && tracks.is_empty() {
            self.toast(if n_in == 1 { tr("È già un tuo file, non serve scaricarlo") } else { tr("Sono già tuoi file, non serve scaricarli") });
            return;
        }
        let offline = crate::store::rescan_offline();
        let todo: Vec<Track> = tracks
            .into_iter()
            .filter(|t| seen.insert(t.id.clone()) && !offline.set.contains(&t.id) && !crate::store::is_downloading(&t.id))
            .collect();
        if todo.is_empty() {
            self.toast(tr("Sono già tutti offline"));
            return;
        }
        self.lib.remember_many(&todo);
        for t in &todo {
            crate::store::set_downloading(&t.id, true);
        }
        let n = todo.len();
        self.toast(if n == 1 { tf!("Scarico {}…", todo[0].title) } else { tf!("Scarico {n} brani…"; n = n) });
        let q = self.settings.quality();
        spawn(
            &self.net,
            move |net| {
                let http = crate::audio::stream_agent();
                let queue = std::sync::Mutex::new(todo.into_iter().collect::<std::collections::VecDeque<_>>());
                let results = std::sync::Mutex::new(Vec::new());
                std::thread::scope(|s| {
                    for _ in 0..2 {
                        s.spawn(|| loop {
                            let Some(t) = queue.lock().unwrap().pop_front() else { break };
                            let r = crate::store::download_offline(&net.ex, &http, &t.id, q);
                            if let Err(e) = &r {
                                diag::log(format!("Download {} non riuscito: {e}", t.id));
                            }
                            crate::store::set_downloading(&t.id, false);
                            results.lock().unwrap().push((t, r));
                        });
                    }
                });
                results.into_inner().unwrap()
            },
            move |app, results: Vec<(Track, Result<u64, String>)>| {
                let failed = results.iter().filter(|r| r.1.is_err()).count();
                let ok = results.len() - failed;
                let first_err = results.iter().find_map(|r| r.1.as_ref().err().cloned());
                app.toast(match (results.len(), first_err) {
                    (1, None) => tf!("Disponibile offline: {}", results[0].0.title),
                    (1, Some(e)) => tf!("Download non riuscito: {e}"; e = e),
                    (_, None) => tf!("Scaricati {ok} brani"; ok = ok),
                    _ => tf!("Scaricati {ok} brani, {failed} non riusciti"; ok = ok, failed = failed),
                });
                app.render();
            },
        );
    }

    fn selection_act(&mut self, j: usize) {
        let Some(v) = self.top_local() else { return };
        let uid = v.uid.clone();
        let sel = v.selection.clone().unwrap_or_default();
        let lv = LocalView { uid: uid.clone(), searching: v.searching, query: v.query.clone(), filter: v.filter.clone(), tags_open: false, selection: None, edit: false, undo: None, meta: None, suggest: None, round: 0 };
        let (visible, _) = self.local_visible(&lv);
        let chosen: Vec<Track> = visible.iter().filter(|t| sel.contains(&t.id)).cloned().collect();
        // Stesso ordine dei pulsanti della barra (build_local): come BulkBar di Android.
        let here: Vec<Track> = chosen.iter().filter(|t| crate::personal::is_here(&t.id)).cloned().collect();
        match j {
            0 => {
                let all: BTreeSet<String> = visible.iter().map(|t| t.id.clone()).collect();
                if let Some(v) = self.top_local() {
                    v.selection = Some(if all.is_subset(&sel) { BTreeSet::new() } else { all });
                }
                self.render();
            }
            1 if !here.is_empty() => {
                let name = self.lib.playlist(&uid).map(|p| p.name.clone()).unwrap_or_default();
                self.play_tracks(&here, 0, &name, false, false);
            }
            2 if !here.is_empty() => {
                self.player.send(Cmd::Enqueue(here, true));
                self.toast(tr("Riprodotto dopo il brano in ascolto"));
            }
            3 if !here.is_empty() => {
                self.player.send(Cmd::Enqueue(here, false));
                self.toast(tr("Aggiunto alla coda"));
            }
            1..=3 if !chosen.is_empty() => self.toast(tr("Questo file è solo sull'altro dispositivo")),
            4 if !chosen.is_empty() => self.add_to_playlist(chosen),
            5 if !chosen.is_empty() => self.move_to_playlist(chosen, uid),
            6 if !chosen.is_empty() => self.download_tracks(chosen),
            7 if !chosen.is_empty() => {
                let all_fav = chosen.iter().all(|t| self.lib.is_favorite(&t.id));
                self.lib.set_favorites(&chosen, !all_fav);
                self.toast(if all_fav { tr("Tolti dai preferiti") } else { tr("Aggiunti ai preferiti") });
                self.update_track_flags();
                self.render();
            }
            8 if !chosen.is_empty() => self.edit_tags(chosen),
            9 if !chosen.is_empty() => {
                let ids = chosen.iter().map(|t| t.id.clone()).collect();
                self.remove_with_undo(&uid, ids);
            }
            10 => {
                if let Some(v) = self.top_local() {
                    v.selection = None;
                }
                self.render();
            }
            _ => {}
        }
    }

    // ------------------------------------------------------------------ tag

    /// Tag della lista mostrata, nello stesso ordine dei chip del filtro.
    fn available_tags(&mut self) -> Vec<String> {
        let tagmap = self.lib.tag_map();
        let empty = BTreeSet::new();
        let (tracks, filter) = match self.stack.last() {
            Some((Page::Local(v), _)) => (self.lib.playlist_tracks(&v.uid), v.filter.clone()),
            Some((Page::History { filter, .. }, _)) => (self.lib.recent(200), filter.clone()),
            _ => (
                match self.libv.section {
                    pages::LIB_FAVORITES => self.lib.favorites(),
                    pages::LIB_OFFLINE => self.offline_tracks(),
                    pages::LIB_FILES => crate::personal::snapshot().entries.iter().map(crate::personal::to_track).collect(),
                    _ => Vec::new(),
                },
                self.libv.filter.clone(),
            ),
        };
        TagFilter::available(tracks.iter().map(|t| tagmap.get(&t.id).unwrap_or(&empty)), &filter)
    }

    fn tag_filter_act(&mut self, kind: &str, j: usize) {
        let available = self.available_tags();
        let (filter, open) = match self.stack.last_mut() {
            Some((Page::Local(v), _)) => (&mut v.filter, &mut v.tags_open),
            Some((Page::History { filter, tags_open }, _)) => (filter, tags_open),
            _ => (&mut self.libv.filter, &mut self.libv.tags_open),
        };
        match kind {
            "toggle" => *open = !*open,
            "clear" => *filter = TagFilter::default(),
            "inc" => {
                if let Some(t) = available.get(j) {
                    filter.toggle_include(t);
                }
            }
            "exc" => {
                if let Some(t) = available.get(j) {
                    filter.toggle_exclude(t);
                }
            }
            "all" => filter.match_all = j == 1,
            _ => {}
        }
        self.render();
    }

    pub fn edit_tags(&mut self, tracks: Vec<Track>) {
        if tracks.is_empty() {
            return;
        }
        self.open_dialog(Dialog::Tags { tracks });
    }

    fn unused_tags(&self, tracks: &[Track]) -> Vec<String> {
        let mine: BTreeSet<String> = if let [t] = tracks { self.lib.tags_of(&t.id) } else { BTreeSet::new() };
        self.lib.all_tags().into_iter().filter(|t| !mine.contains(t)).collect()
    }

    fn after_tags_changed(&mut self) {
        self.update_track_flags();
        self.show_dialog();
        self.render();
        self.render_queue(false);
    }

    fn submit_tags(&mut self, text: &str) -> bool {
        let Some(Dialog::Tags { tracks }) = &self.dialog else { return true };
        let tracks = tracks.clone();
        if text.trim().is_empty() {
            return true;
        }
        let parsed = tags::parse_many(text);
        if parsed.is_empty() {
            self.ui.global::<DialogState>().set_error(tr("Usa lettere, numeri, - o _").into());
            return false;
        }
        self.lib.add_tags(&tracks, &parsed);
        let ds = self.ui.global::<DialogState>();
        ds.set_text(SharedString::new());
        ds.set_error(SharedString::new());
        self.after_tags_changed();
        true
    }

    // ------------------------------------------------------------------ artista, raccolte

    fn artist_head(&mut self, kind: &str) {
        let Some((Page::Artist(a), _)) = self.stack.last() else { return };
        let Load::Ready(p) = &a.load else { return };
        let (id, name, image, top) = (p.id.clone(), p.name.clone(), p.image.clone(), p.top_songs.clone());
        match kind {
            "follow" => {
                let on = !self.lib.is_following(&id);
                self.lib.set_following(&id, &name, &image, on);
                if on {
                    self.toast(if self.settings.hidden_home_sections.contains(super::home::RELEASES) {
                        tf!("Ora segui {0}", name)
                    } else {
                        tf!("Segui {name}: le sue uscite in Home"; name = name)
                    });
                    self.check_artist_releases(id);
                } else {
                    self.rel.forget(&id);
                    self.toast(tf!("Non segui più {name}"; name = name));
                }
                self.render();
            }
            "play" => self.list_play(&top, &name),
            "shuffle" => self.list_shuffle(&top, &name),
            _ => {}
        }
    }

    fn artist_more(&mut self) {
        let Some((Page::Artist(a), _)) = self.stack.last_mut() else { return };
        let Load::Ready(p) = &a.load else { return };
        if matches!(a.all, Some(Load::Loading)) {
            return;
        }
        if a.show_all {
            a.show_all = false;
        } else if p.top_songs.len() > 5 && (p.all_songs.is_none() || matches!(a.all, Some(Load::Ready(_)))) {
            a.show_all = true;
        } else if let Some(rf) = p.all_songs.clone() {
            a.all = Some(Load::Loading);
            let id = a.id.clone();
            spawn(
                &self.net,
                move |n| n.yt().playlist(&rf.browse_id, rf.params.as_deref(), 50, |_, _| {}).map(|pl| pl.tracks).map_err(|e| e.to_string()),
                move |app, r| {
                    for (pg, _) in app.stack.iter_mut() {
                        if let Page::Artist(v) = pg {
                            if v.id == id {
                                match &r {
                                    Ok(t) if !t.is_empty() => v.all = Some(Load::Ready(t.clone())),
                                    _ => v.all = None,
                                }
                                v.show_all = true;
                            }
                        }
                    }
                },
            );
        }
        self.render();
    }

    fn collection_act(&mut self, kind: &str) {
        let Some((top, _)) = self.stack.last() else { return };
        match top {
            Page::Local(v) => {
                let uid = v.uid.clone();
                match kind {
                    "skipped" => self.open_dialog(Dialog::Skipped { uid }),
                    "add" => self.open_add_tracks(),
                    "rename" => self.open_dialog(Dialog::Rename { uid }),
                    _ => {}
                }
            }
            Page::Album { id, load: Load::Ready(p), .. } => {
                let (id, p) = (id.clone(), p.clone());
                match kind {
                    "play" => self.list_play(&p.playable(), &p.title),
                    "shuffle" if !p.restricted() => self.list_shuffle(&p.tracks, &p.title),
                    "save" if !p.restricted() => self.save_collection(&p.title, "youtube", &album_url(&id), &p.tracks),
                    "owner" => {
                        let artist = p.artist_id.clone().map(|i| (i, p.artist.clone())).or_else(|| p.artists.first().map(|a| (a.id.clone(), a.name.clone())));
                        if let Some((id, name)) = artist {
                            self.open_target(Target::Artist { id, name });
                        }
                    }
                    _ => {}
                }
            }
            Page::Podcast { show, load: Load::Ready(p) } => {
                let (show, p) = (show.clone(), p.clone());
                let name = pages::podcast_name(&show.title, &p.title);
                let source = format!("Podcast: {name}");
                match kind {
                    "play" => self.list_play(&p.tracks, &source),
                    // Una riga avvia una sola puntata. Casuale deve poter scegliere fra tutte.
                    "shuffle" if self.list_is_current(&source) && self.now.queue.items.len() == 1 && p.tracks.len() > 1 => {
                        self.play_tracks(&p.tracks, 0, &source, true, false);
                    }
                    "shuffle" => self.list_shuffle(&p.tracks, &source),
                    "save" => {
                        let mut s = show.clone();
                        s.title = name;
                        if !p.thumb.is_empty() {
                            s.thumb = p.thumb.clone();
                        }
                        let on = self.lib.toggle_follow_show(&s);
                        self.toast(if on { tr("Programma seguito: lo trovi in Libreria › Podcast") } else { tr("Non segui più il programma") });
                        self.render();
                    }
                    _ => {}
                }
            }
            Page::YtList { id, title, load: Load::Ready(p) } => {
                let (id, name, p) = (id.clone(), if p.title.is_empty() { title.clone() } else { p.title.clone() }, p.clone());
                match kind {
                    "play" => self.list_play(&p.tracks, &name),
                    "shuffle" => self.list_shuffle(&p.tracks, &name),
                    "save" => self.save_collection(&name, "youtube", &playlist_url(&id), &p.tracks),
                    _ => {}
                }
            }
            _ => {}
        }
    }

    pub(crate) fn save_collection(&mut self, name: &str, source: &str, url: &str, tracks: &[Track]) {
        if let Some(uid) = self.saved_uid(url) {
            self.toast(tr("Già nella libreria"));
            self.open_target(Target::Local(uid));
            return;
        }
        self.lib.create_playlist(name, source, Some(url), tracks);
        self.toast(tf!("\"{name}\" salvata nella libreria"; name = name));
        self.render();
    }

    fn save_tracks_as_playlist(&mut self, name: &str, tracks: &[Track]) {
        if tracks.is_empty() {
            return;
        }
        self.lib.create_playlist(name, "local", None, tracks);
        self.toast(tf!("Playlist \"{name}\" salvata"; name = name));
    }

    // ------------------------------------------------------------------ playlist locali

    /// Album e anni per ordinare (solo se l'ordine scelto li usa), un brano alla volta.
    pub fn fetch_meta_if_needed(&mut self, uid: &str) {
        let st = self.lib.sort_state(uid);
        if !st.key.needs_meta() {
            return;
        }
        let missing: Vec<String> = self.lib.playlist_tracks(uid).into_iter().filter(|t| !self.lib.has_meta(&t.id) && !crate::personal::is_personal(&t.id)).map(|t| t.id).collect();
        if missing.is_empty() {
            return;
        }
        if let Some(v) = self.top_local() {
            if v.meta.is_some() {
                return;
            }
            v.meta = Some((0, missing.len()));
        }
        let net = self.net.clone();
        let uid = uid.to_string();
        std::thread::spawn(move || {
            let total = missing.len();
            for (i, id) in missing.into_iter().enumerate() {
                let meta = net.yt().track_meta(&id).ok().flatten();
                let extra = meta.map(|m| TrackExtra { album: m.album, year: m.year }).unwrap_or(TrackExtra { album: None, year: None });
                let uid = uid.clone();
                let last = i + 1 == total;
                let _ = slint::invoke_from_event_loop(move || {
                    with_app(move |app| {
                        app.lib.set_meta(vec![(id, extra)]);
                        if let Some(v) = app.top_local() {
                            if v.uid == uid {
                                v.meta = if last { None } else { Some((i + 1, total)) };
                            }
                        }
                        app.render();
                    })
                });
            }
        });
    }

    pub fn add_to_playlist(&mut self, tracks: Vec<Track>) {
        if tracks.is_empty() {
            return;
        }
        self.open_dialog(Dialog::AddTo { tracks, move_from: None });
    }

    /// "Sposta" della selezione (Android 1.30+): si sceglie la playlist, i brani lasciano questa
    /// (con Annulla, come Rimuovi).
    fn move_to_playlist(&mut self, tracks: Vec<Track>, from: String) {
        if tracks.is_empty() {
            return;
        }
        self.open_dialog(Dialog::AddTo { tracks, move_from: Some(from) });
    }

    /// Dopo un "Sposta": via dalla playlist di partenza e messaggio come Android (moveTracks).
    fn finish_move(&mut self, from: &str, tracks: &[Track], name: &str) {
        let ids: Vec<String> = tracks.iter().map(|t| t.id.clone()).collect();
        self.remove_with_undo(from, ids);
        if let Some(v) = self.top_local() {
            v.selection = None;
        }
        self.toast(if tracks.len() == 1 { tf!("Spostato in \"{0}\"", name) } else { tf!("{0} brani spostati in \"{1}\"", tracks.len(), name) });
    }

    // ------------------------------------------------------------------ ricerca

    pub fn field_edited(&mut self, text: String) {
        if let Some(v) = self.top_local() {
            v.query = text;
            self.render();
            return;
        }
        if self.tab == 1 && self.stack.is_empty() {
            self.search.query = text;
            self.request_suggestions();
        }
    }

    /// Campo di Cerca attivo o no: a campo vuoto cambia tra ricerche recenti e Sfoglia tutto.
    pub fn field_focus_changed(&mut self, focused: bool) {
        if self.tab != 1 || !self.stack.is_empty() || self.search.focused == focused {
            return;
        }
        self.search.focused = focused;
        if self.search.query.trim().is_empty() && !self.search.recents.is_empty() {
            self.render();
        }
    }

    /// Suggerimenti per il testo scritto: quelli delle statistiche subito, quelli di YouTube
    /// Music dopo una breve pausa nella scrittura (180 ms, come su Android).
    fn request_suggestions(&mut self) {
        self.search.suggest_seq += 1;
        let q = self.search.query.trim().to_string();
        if q.is_empty() {
            self.search.seq += 1;
            self.search.state = SearchState::Idle;
            self.search.suggest = Default::default();
            self.search.timer.stop();
            self.render();
            return;
        }
        if matches!(self.search.state, SearchState::Failed(_)) {
            self.search.state = SearchState::Idle;
        }
        let pool = self.local_pool();
        self.search.suggest.query = q.clone();
        // Le voci di YouTube Music del testo precedente restano finché arrivano le nuove.
        self.search.suggest.local = crate::searchhist::local(&q, &pool.items, 3);
        diag::log(format!("UI: suggerimenti per \"{q}\": {} dalle statistiche (su {} voci)", self.search.suggest.local.len(), pool.items.len()));
        self.render();
        let seq = self.search.suggest_seq;
        self.search.timer.start(slint::TimerMode::SingleShot, std::time::Duration::from_millis(180), move || {
            let q = q.clone();
            with_app(move |app| app.fetch_suggestions(seq, q));
        });
    }

    fn fetch_suggestions(&mut self, seq: u64, q: String) {
        if self.search.suggest_seq != seq {
            return;
        }
        let artists = self.local_pool().artists.clone();
        spawn(
            &self.net,
            move |n| n.yt().suggestions(&q).map_err(|e| e.to_string()),
            move |app, r| {
                if app.search.suggest_seq != seq {
                    return;
                }
                match r {
                    Ok(s) => {
                        let norm = crate::songswap::normalize;
                        let local: std::collections::HashSet<String> = app.search.suggest.local.iter().map(|l| norm(&l.title)).collect();
                        let title = |f: &Filtered| match f {
                            Filtered::Song(t) => t.title.clone(),
                            Filtered::Artist(a) => a.name.clone(),
                            Filtered::Album(a) => a.title.clone(),
                            Filtered::Playlist(p) => p.title.clone(),
                        };
                        app.search.suggest.items = s.items.into_iter().filter(|i| !local.contains(&norm(&title(i)))).take(4).collect();
                        app.search.suggest.texts = crate::searchhist::personalize(&s.texts, &artists).into_iter().take(6).collect();
                    }
                    Err(e) => diag::log(format!("UI: suggerimenti non riusciti: {e}")),
                }
            },
        );
    }

    /// Artisti e brani più ascoltati di sempre, rifatti al massimo ogni 5 minuti.
    fn local_pool(&mut self) -> Rc<super::LocalPool> {
        if let Some((at, p)) = &self.search.pool {
            if at.elapsed() < std::time::Duration::from_secs(300) {
                return p.clone();
            }
        }
        use crate::searchhist::{LocalSuggestion, RecentKind};
        let s = stats::summary(self.lib.plays(), &stats::range(Period::All, 0, timeutil::today()), 200);
        let mut items: Vec<LocalSuggestion> = s
            .top_artists
            .iter()
            .map(|a| LocalSuggestion { kind: RecentKind::Artist, id: a.name.clone(), title: a.name.clone(), subtitle: tf!("Artista • ascoltato {} {}", a.plays, if a.plays == 1 { "volta" } else { "volte" }), thumb: a.thumb_url.clone(), artist: String::new(), plays: a.plays })
            .collect();
        items.extend(s.top_tracks.iter().map(|t| LocalSuggestion {
            kind: RecentKind::Song,
            id: t.track_id.clone(),
            title: t.title.clone(),
            subtitle: tf!("Brano • {}", t.artist),
            thumb: t.thumb_url.clone(),
            artist: t.artist.clone(),
            plays: t.plays,
        }));
        let p = Rc::new(super::LocalPool { items, artists: s.top_artists.iter().map(|a| a.name.clone()).collect() });
        self.search.pool = Some((std::time::Instant::now(), p.clone()));
        p
    }

    pub fn remember_search(&mut self, mut r: crate::searchhist::RecentSearch) {
        r.at = now_ms();
        self.search.recents = crate::searchhist::add_recent(&self.search.recents, r, crate::searchhist::MAX_RECENT);
        self.save_recents();
    }

    fn forget_search(&mut self, r: &crate::searchhist::RecentSearch) {
        self.search.recents.retain(|x| !(x.kind == r.kind && x.id == r.id));
        self.save_recents();
        self.render();
    }

    fn save_recents(&self) {
        if let Err(e) = crate::searchhist::save(&crate::searchhist::path(), &self.search.recents) {
            diag::log(format!("UI: ricerche recenti non salvate: {e}"));
        }
    }

    /// Cerca subito un testo scelto (suggerimento o ricerca recente).
    pub fn search_for(&mut self, text: &str) {
        self.search.suggest_seq += 1;
        self.search.timer.stop();
        self.ui.set_field_text(text.into());
        self.search.query = text.to_string();
        self.do_search();
    }

    pub fn field_accepted(&mut self, text: String) {
        if self.top_local().is_some() {
            return;
        }
        if self.tab == 1 && self.stack.is_empty() {
            self.search.query = text;
            self.do_search();
        }
    }

    pub fn do_search(&mut self) {
        let q = self.search.query.trim().to_string();
        if q.is_empty() {
            return;
        }
        diag::log(format!("UI: cerco \"{q}\""));
        self.search.seq += 1;
        let seq = self.search.seq;
        let filter = self.search.filter;
        let podcast = self.search.podcast;
        self.search.state = SearchState::Loading;
        self.render_scrolled_top();
        spawn(
            &self.net,
            move |n| search(n, &q, filter, podcast),
            move |app, r| {
                if app.search.seq != seq {
                    return;
                }
                app.search.state = match r {
                    Ok(res) => {
                        // Puntate trovate: subito fuori da statistiche, Wrapped e ascoltati di recente.
                        if !res.episodes.is_empty() {
                            let ids: Vec<String> = res.episodes.iter().map(|t| t.id.clone()).collect();
                            app.lib.mark_podcasts(&ids);
                        }
                        diag::log(format!("UI: {} brani trovati", res.results.len()));
                        if !res.is_empty() {
                            app.remember_search(query_recent(&res));
                        }
                        if std::env::var_os("HYBRIS_DEMO").is_some() && !app.now.queue.current.is_some() && !res.results.is_empty() {
                            let src = format!("Ricerca: {}", res.query);
                            app.play_tracks(&res.results, 0, &src, false, false);
                        }
                        SearchState::Ready(res)
                    }
                    Err(e) => {
                        diag::log(format!("UI: ricerca non riuscita: {e}"));
                        SearchState::Failed(friendly(&e))
                    }
                };
            },
        );
    }

    pub fn demo(&mut self, q: String) {
        self.set_tab(1);
        self.ui.set_field_text(q.as_str().into());
        self.search.query = q;
        self.do_search();
    }

    // ------------------------------------------------------------------ Home

    /// Aggiorna anche i lavori in attesa quando cambiano filtri o preferenze.
    pub fn home_loads(&mut self) {
        use super::home;
        for section in [home::MIXES, home::LOCAL, home::GLOBAL] {
            let enabled = self.home_shows(section);
            self.home_requests.entry(section).or_default().store(enabled, Ordering::Relaxed);
        }
        if self.home_shows(home::MIXES) {
            self.refresh_mix_profiles(self.home_requests[home::MIXES].clone());
        }
        self.update_home_releases();
        for (section, _, trends) in self.home_trends() {
            self.load_trends(trends, self.home_requests[section].clone());
        }
    }

    fn load_trends(&mut self, trends: &[pages::Trend], enabled: Arc<AtomicBool>) {
        for (id, _, _) in trends {
            if self.yt_lists.contains_key(*id) || !self.yt_loading.insert(id.to_string()) {
                continue;
            }
            let id = id.to_string();
            spawn(
                &self.net,
                {
                    let id = id.clone();
                    let enabled = enabled.clone();
                    move |n| super::with_retries(|| {
                        if !enabled.load(Ordering::Relaxed) { return Ok(None); }
                        n.yt().playlist(&id, None, 200, |_, _| {}).map(Some)
                    }).ok().flatten()
                },
                move |app, r| {
                    app.yt_loading.remove(&id);
                    if let Some(pl) = r {
                        // Mai al posto di quella completa, se una pagina l'ha letta nel frattempo.
                        app.yt_lists.entry(id).or_insert(pl);
                    }
                },
            );
        }
    }

    // ------------------------------------------------------------------ finestre

    pub fn open_dialog(&mut self, d: Dialog) {
        self.close_menu();
        // La finestra nasconde il campo in alto: senza focus Esc non la chiuderebbe. Le finestre
        // con un campo o un elenco di scelte lo riprendono subito dopo, quando nascono.
        self.ui.invoke_focus_keys();
        let ds = self.ui.global::<DialogState>();
        ds.set_text(SharedString::new());
        ds.set_error(SharedString::new());
        ds.set_progress(SharedString::new());
        ds.set_busy(false);
        if let Dialog::Rename { uid } = &d {
            ds.set_text(self.lib.playlist(uid).map(|p| p.name.clone()).unwrap_or_default().into());
        }
        self.dialog = Some(d);
        self.show_dialog();
        let ds = self.ui.global::<DialogState>();
        ds.set_focus_serial(ds.get_focus_serial() + 1);
        ds.set_open(true);
        self.load_dialog();
    }

    pub fn close_dialog(&mut self) {
        if let Some(Dialog::Import { cancel, .. }) = &self.dialog {
            cancel.store(true, Ordering::Relaxed);
        }
        if matches!(self.dialog, Some(Dialog::Update)) {
            self.update_dialog_closed();
        }
        if matches!(self.dialog, Some(Dialog::Pair)) {
            self.cancel_pairing_if_open();
        }
        self.cloud_dialog_closed();
        self.dialog = None;
        self.dialog_list.clear();
        self.ui.global::<DialogState>().set_open(false);
        self.ui.invoke_focus_keys();
    }

    /// Riempie la finestra dallo stato (`self.dialog`).
    pub(crate) fn show_dialog(&mut self) {
        let Some(d) = &self.dialog else { return };
        let ds = self.ui.global::<DialogState>();
        let mut blocks: Vec<B> = Vec::new();
        let mut acts: Vec<Act> = Vec::new();
        let (style, title, body, input, placeholder, confirm, danger, cancel) = match d {
            Dialog::Choice(choice) => {
                let options = choice.options(&self.settings);
                blocks = options.rows;
                acts = options.acts;
                (2, options.title.into(), options.hint.into(), false, "", "", false, tr("Annulla"))
            }
            Dialog::Timer => {
                blocks = timer_rows(&self.now.sleep);
                acts.extend((0..blocks.len()).map(|i| Act::KeyN("timer-pick", i)));
                (2, tr("Timer di spegnimento").into(), self.now.sleep.description(std::time::Instant::now()), false, "", "", false, tr("Annulla"))
            }
            Dialog::Speed => {
                blocks = speed_rows(self.settings.speed);
                acts.extend((0..blocks.len()).map(|i| Act::KeyN("speed-pick", i)));
                (2, tr("Velocità di riproduzione").into(), tr("Vale per tutto quello che ascolti finché non la cambi; il tono della voce resta lo stesso.").into(), false, "", "", false, tr("Annulla"))
            }
            Dialog::NewPlaylist { .. } => (0, tr("Nuova playlist").to_string(), String::new(), true, tr("Nome della playlist"), tr("Crea"), false, tr("Annulla")),
            Dialog::Rename { .. } => (0, tr("Rinomina playlist").into(), String::new(), true, tr("Nome della playlist"), tr("Salva"), false, tr("Annulla")),
            Dialog::DeletePlaylist { name, .. } => (0, tr("Eliminare la playlist?").into(), tf!("\"{name}\" verrà rimossa. I preferiti restano."; name = name), false, "", tr("Elimina"), true, tr("Annulla")),
            Dialog::ResetStats => (
                0,
                tr("Azzerare le statistiche?").into(),
                tr("Cancella tutti gli ascolti registrati: classifiche e Wrapped ripartono da zero. Non si può annullare.").into(),
                false,
                "",
                tr("Azzera"),
                true,
                tr("Annulla"),
            ),
            Dialog::Import { busy, .. } => (0, tr("Importa playlist").into(), tr("Incolla il link di una playlist pubblica YouTube o Spotify.").into(), !*busy, "https://…", if *busy { "" } else { tr("Importa") }, false, tr("Annulla")),
            Dialog::AddTo { move_from, .. } => {
                let moving = move_from.is_some();
                blocks.push(B { kind: K::Browse, title: if moving { tr("Crea e sposta").into() } else { tr("Nuova playlist").into() }, extra: if moving { tr("Crea e sposta").into() } else { tr("Nuova playlist").into() }, icon: Ic::Add, ..Default::default() });
                acts.push(Act::Key("addto-new"));
                for p in self.lib.playlists().into_iter().filter(|p| move_from.as_deref() != Some(p.uid.as_str())) {
                    blocks.push(B { kind: K::Browse, title: p.name.clone(), subtitle: count_label(p.count), cover: p.thumb.clone(), ..Default::default() });
                    acts.push(Act::Open(Target::Local(p.uid.clone())));
                }
                (2, if moving { tr("Sposta in playlist").into() } else { tr("Aggiungi a playlist").into() }, String::new(), false, "", "", false, tr("Annulla"))
            }
            Dialog::Tags { tracks } => {
                let (title, body) = match tracks.as_slice() {
                    [t] => (tr("Tag del brano").to_string(), t.title.clone()),
                    many => (tf!("Tag di {} brani", many.len()), tr("I tag si aggiungono a tutti i brani scelti.").to_string()),
                };
                if let [t] = tracks.as_slice() {
                    let cur = self.lib.tags_of(&t.id);
                    if cur.is_empty() {
                        blocks.push(B { kind: K::Text, subtitle: tr("Ancora nessun tag.").into(), ..Default::default() });
                        acts.push(Act::None);
                    } else {
                        blocks.push(B { kind: K::Pills, cards: cur.iter().map(|t| C { title: tags::label(t), icon: Ic::Close, ..Default::default() }).collect(), ..Default::default() });
                        acts.push(Act::Key("tags-dialog"));
                    }
                }
                let unused = self.unused_tags(tracks);
                if !unused.is_empty() {
                    blocks.push(B { kind: K::Text, title: tr("Già usati").into(), value: 12.0, ..Default::default() });
                    acts.push(Act::None);
                    blocks.push(B { kind: K::Chips, cards: unused.iter().map(|t| card(&tags::label(t))).collect(), ..Default::default() });
                    acts.push(Act::Key("tags-dialog"));
                }
                (0, title, body, true, tr("Nuovo tag (es. corsa chill)"), tr("Fatto"), false, "")
            }
            Dialog::Links { load, track, photos, saving } => {
                // Righe come la scheda "Artisti e album" del player (LinkRow): attesa ed errori
                // vanno nel testo della finestra.
                let mut body = String::new();
                ds.set_busy(matches!(load, Load::Loading));
                ds.set_progress(if matches!(load, Load::Loading) { tr("Cerco artisti e album…").into() } else { SharedString::new() });
                match load {
                    Load::Loading => {}
                    Load::Failed(e) => body = e.clone(),
                    Load::Ready(l) => {
                        blocks = self.link_rows(l, &track.thumbnail, photos, *saving);
                        acts = vec![Act::Key("dialog-link"); blocks.len()];
                        if blocks.is_empty() {
                            body = tr("Nessun artista o album collegato a questo brano.").into();
                        }
                    }
                }
                (2, tr("Artisti e album").into(), body, false, "", "", false, tr("Chiudi"))
            }
            Dialog::Pair => {
                let (title, body) = self.pair_dialog_text();
                (0, title, body, false, "", "", false, tr("Annulla"))
            }
            Dialog::Devices => {
                self.devices_blocks(&mut blocks, &mut acts);
                (2, tr("Dove ascolti").into(), String::new(), false, "", "", false, tr("Chiudi"))
            }
            Dialog::AddTracks(a) => {
                let title = self.add_tracks_blocks(a, &ds.get_text(), &mut blocks, &mut acts);
                (1, title, String::new(), true, tr("Cerca brani"), tr("Fine"), false, "")
            }
            Dialog::AutoEq(a) => {
                let title = self.autoeq_blocks(a, &ds.get_text(), &mut blocks, &mut acts);
                (1, title, String::new(), true, tr("Marca e modello"), tr("Chiudi"), false, "")
            }
            Dialog::Update => {
                let (title, body, confirm, cancel) = self.update_dialog_parts();
                (0, title, body, false, "", confirm, false, cancel)
            }
            Dialog::CloudUnlink | Dialog::CloudFirstRestore { .. } => {
                let (title, body, input, placeholder, confirm, danger, cancel) = self.cloud_dialog_parts(d).unwrap_or_default();
                (0, title, body, input, placeholder, confirm, danger, cancel)
            }
            Dialog::CastAddress => (
                0,
                tr("Aggiungi una TV").into(),
                tr("Indirizzo IP della TV o della cassa con Chromecast. Lo trovi nelle impostazioni di rete della TV.").into(),
                true,
                "192.168.1.20",
                tr("Aggiungi"),
                false,
                tr("Annulla"),
            ),
            Dialog::Skipped { uid } => {
                let rows = self.lib.skipped(uid);
                for r in &rows {
                    let label = if r.count > 1 { format!("{} (×{})", r.label, r.count) } else { r.label.clone() };
                    blocks.push(B { kind: K::Info, title: r.reason.clone(), subtitle: label, ..Default::default() });
                    acts.push(Act::None);
                }
                (0, skipped_title(&rows), tr("Non trovati su YouTube Music durante l'importazione.").into(), false, "", tr("Non mostrare più"), false, tr("Chiudi"))
            }
        };
        ds.set_links(matches!(d, Dialog::Links { .. }));
        ds.set_devices(matches!(d, Dialog::Devices));
        ds.set_option_index(if matches!(d, Dialog::Choice(_)) {
            blocks.iter().position(|b| b.current).unwrap_or_default() as i32
        } else { -1 });
        // Larghezza utile dei testi di una riga (OptionRow): serve a contare le righe a capo.
        let line = (self.ui.window().size().width as f32 / self.ui.window().scale_factor() - 32.0).min(480.0) - 88.0;
        ds.set_rows_height(blocks.iter().map(|b| match b.kind {
            K::Browse if matches!(d, Dialog::Devices) => {
                let lines = |s: &str, char_w: f32| (s.chars().count() as f32 * char_w / line).ceil();
                (18.0 + 20.0 * lines(&b.title, 7.9) + 16.0 * lines(&b.subtitle, 6.6)).max(52.0)
            }
            K::Radio if matches!(d, Dialog::Choice(_)) => {
                let lines = (b.title.chars().count() as f32 * 8.5 / line.max(1.0)).ceil();
                (16.0 + 20.0 * lines).max(50.0)
            }
            K::Radio if b.subtitle.is_empty() => 50.0,
            K::Text | K::Chips | K::Pills => 48.0,
            _ => 72.0,
        }).sum());
        ds.set_style(style);
        ds.set_title(title.into());
        ds.set_body(body.into());
        ds.set_has_input(input);
        ds.set_placeholder(placeholder.into());
        ds.set_confirm(confirm.into());
        ds.set_danger(danger);
        ds.set_cancel(cancel.into());
        let enabled = match d {
            Dialog::NewPlaylist { .. } | Dialog::Rename { .. } | Dialog::Import { .. } => !ds.get_text().trim().is_empty(),
            _ => true,
        };
        ds.set_confirm_enabled(enabled);
        let ui = self.ui.clone_strong();
        self.dialog_list.sync(blocks, acts, &ui);
    }

    /// Lavoro di rete che parte con la finestra (link del brano).
    fn load_dialog(&mut self) {
        self.load_add_tracks();
        let Some(Dialog::Links { track, load: Load::Loading, .. }) = &self.dialog else { return };
        let t = track.clone();
        let id2 = t.id.clone();
        spawn(
            &self.net,
            move |n| {
                let swapped = n.ex.swap_known(&t.id).flatten().map(|s| s.id);
                n.yt().song_links_full(&t, swapped).map_err(|e| e.to_string())
            },
            move |app, r| {
                if let Some(Dialog::Links { track, load, .. }) = &mut app.dialog {
                    if track.id == id2 {
                        *load = match r {
                            Ok(l) => Load::Ready(l),
                            Err(e) => Load::Failed(friendly(&e)),
                        };
                        app.show_dialog();
                        app.load_dialog_link_photos();
                    }
                }
            },
        );
    }

    pub fn show_links(&mut self, t: &Track) {
        self.open_dialog(Dialog::Links { track: t.clone(), load: Load::Loading, photos: HashMap::new(), saving: false });
    }

    fn dialog_open_target(&mut self, target: Target) {
        match (&self.dialog, target) {
            (Some(Dialog::AddTo { tracks, move_from }), Target::Local(uid)) => {
                let (tracks, move_from) = (tracks.clone(), move_from.clone());
                let n = self.lib.add_to_playlist(&uid, &tracks);
                let name = self.lib.playlist(&uid).map(|p| p.name.clone()).unwrap_or_default();
                self.close_dialog();
                if let Some(from) = move_from {
                    self.finish_move(&from, &tracks, &name);
                    self.render();
                    return;
                }
                self.toast(if n == 0 { tf!("Già in \"{name}\""; name = name) } else { tf!("Aggiunto a \"{name}\""; name = name) });
                self.render();
            }
            (Some(Dialog::Links { .. }), t) => {
                self.close_dialog();
                self.open_target(t);
            }
            _ => {}
        }
    }

    pub fn dialog_edited(&mut self, text: String) {
        if matches!(self.dialog, Some(Dialog::AutoEq(_))) {
            // L'elenco è già qui: si filtra mentre scrivi.
            self.show_dialog();
            return;
        }
        if matches!(self.dialog, Some(Dialog::AddTracks(_))) {
            self.add_tracks_edited(&text);
            return;
        }
        let ds = self.ui.global::<DialogState>();
        ds.set_error(SharedString::new());
        if matches!(self.dialog, Some(Dialog::NewPlaylist { .. } | Dialog::Rename { .. } | Dialog::Import { busy: false, .. })) {
            ds.set_confirm_enabled(!text.trim().is_empty());
        }
    }

    pub fn dialog_accepted(&mut self, text: String) {
        // Invio nella ricerca dei brani: si cerca già mentre si scrive, la finestra resta aperta.
        if matches!(self.dialog, Some(Dialog::AddTracks(_) | Dialog::AutoEq(_))) {
            return;
        }
        if matches!(self.dialog, Some(Dialog::Tags { .. })) {
            self.submit_tags(&text);
            return;
        }
        if !text.trim().is_empty() {
            self.dialog_confirmed();
        }
    }

    pub fn dialog_confirmed(&mut self) {
        let text = self.ui.global::<DialogState>().get_text().trim().to_string();
        let Some(d) = self.dialog.take() else { return };
        let d = match self.cloud_dialog_confirmed(d, &text) {
            Ok(()) => return,
            Err(d) => d,
        };
        match d {
            Dialog::NewPlaylist { tracks, move_from } => {
                if text.is_empty() {
                    self.dialog = Some(Dialog::NewPlaylist { tracks, move_from });
                    return;
                }
                let uid = self.lib.create_playlist(&text, "local", None, &tracks);
                self.close_dialog();
                if let Some(from) = move_from {
                    self.finish_move(&from, &tracks, &text);
                    self.render();
                } else if tracks.is_empty() {
                    self.toast(tf!("Playlist \"{text}\" creata"; text = text));
                    self.open_target(Target::Local(uid));
                } else {
                    self.toast(tf!("Aggiunto a \"{text}\""; text = text));
                    self.render();
                }
            }
            Dialog::Rename { uid } => {
                if !text.is_empty() {
                    self.lib.rename_playlist(&uid, &text);
                }
                self.close_dialog();
                self.render();
            }
            Dialog::DeletePlaylist { uid, name } => {
                self.lib.delete_playlist(&uid);
                self.close_dialog();
                if matches!(self.stack.last(), Some((Page::Local(v), _)) if v.uid == uid) {
                    self.back();
                }
                self.toast(tf!("\"{name}\" eliminata"; name = name));
                self.render();
            }
            Dialog::ResetStats => {
                self.lib.clear_plays();
                self.close_dialog();
                self.toast(tr("Statistiche azzerate"));
                self.render();
            }
            Dialog::Import { cancel, .. } => {
                self.dialog = Some(Dialog::Import { cancel: cancel.clone(), busy: true });
                self.start_import(text, cancel);
            }
            Dialog::Tags { tracks } => {
                self.dialog = Some(Dialog::Tags { tracks });
                if self.submit_tags(&text) {
                    self.close_dialog();
                }
            }
            Dialog::Update => {
                self.dialog = Some(Dialog::Update);
                self.update_confirmed();
            }
            Dialog::CastAddress => {
                if self.cast_add_address(&text) {
                    self.close_dialog();
                    self.open_devices();
                } else {
                    self.dialog = Some(Dialog::CastAddress);
                    self.ui.global::<DialogState>().set_error(tr("Indirizzo non valido: scrivi per esempio 192.168.1.20").into());
                }
            }
            Dialog::Skipped { uid } => {
                self.lib.hide_skipped(&uid);
                self.close_dialog();
                self.render();
            }
            other => {
                self.dialog = Some(other);
                self.close_dialog();
            }
        }
    }

    // ------------------------------------------------------------------ importazione

    pub(super) fn open_import(&mut self) {
        self.open_dialog(Dialog::Import { cancel: Arc::new(AtomicBool::new(false)), busy: false });
    }

    fn start_import(&mut self, url: String, cancel: Arc<AtomicBool>) {
        if url.is_empty() {
            return;
        }
        diag::log(format!("UI: importo {url}"));
        self.show_dialog();
        let ds = self.ui.global::<DialogState>();
        ds.set_busy(true);
        ds.set_progress(tr("Leggo la playlist…").into());
        let net = self.net.clone();
        std::thread::spawn(move || {
            let r = importer::import(&net.ex.it, &url, &cancel, |p| {
                let text = if p.total > 0 { tf!("{} • {}/{} • trovati {}", p.title, p.processed, p.total, p.matched) } else { p.label.clone() };
                let _ = slint::invoke_from_event_loop(move || {
                    with_app(move |app| {
                        if matches!(app.dialog, Some(Dialog::Import { .. })) {
                            app.ui.global::<DialogState>().set_progress(text.into());
                        }
                    })
                });
            });
            let cancelled = cancel.load(Ordering::Relaxed);
            let _ = slint::invoke_from_event_loop(move || {
                with_app(move |app| {
                    if cancelled {
                        return;
                    }
                    match r {
                        Ok(res) => {
                            let uid = app.lib.create_playlist(&res.name, res.source, Some(&res.url), &res.tracks);
                            if res.source == "youtube" {
                                // Base dell'aggiornamento automatico: l'elenco appena letto.
                                let p = crate::ytsync::path();
                                let mut bases = crate::ytsync::Bases::load(&p);
                                bases.remember(&uid, res.tracks.iter().map(|t| t.id.clone()).collect(), crate::timeutil::now_ms());
                                bases.save(&p);
                            }
                            if !res.skipped.is_empty() {
                                app.lib.set_skipped(&uid, res.skipped.clone());
                            }
                            app.close_dialog();
                            let skipped = if res.skipped.is_empty() {
                                String::new()
                            } else if res.skipped.iter().any(|s| s.count == 0) {
                                tr(" (alcuni non importati)").into()
                            } else {
                                tf!(" ({} non importati)", res.skipped.iter().map(|s| s.count).sum::<u32>())
                            };
                            app.toast(tf!("Importata \"{}\": {} brani{skipped}", res.name, res.tracks.len(); skipped = skipped));
                            app.open_target(Target::Local(uid));
                        }
                        Err(e) => {
                            if let Some(Dialog::Import { cancel, .. }) = app.dialog.take() {
                                app.dialog = Some(Dialog::Import { cancel: Arc::new(AtomicBool::new(false)), busy: false });
                                drop(cancel);
                            }
                            app.show_dialog();
                            let ds = app.ui.global::<DialogState>();
                            ds.set_busy(false);
                            ds.set_progress(SharedString::new());
                            ds.set_error(friendly(&e).into());
                        }
                    }
                })
            });
        });
    }

    // ------------------------------------------------------------------ playlist YouTube aggiornate

    /// Rilegge da YouTube le playlist importate (tutte o solo `only`) la cui ultima lettura ha
    /// più di `min`, in un thread; poi applica l'unione a tre vie (ytsync.rs) sul thread della UI.
    pub(crate) fn sync_yt_playlists(&mut self, only: Option<&str>, min: std::time::Duration) {
        use crate::ytsync;
        if diag::shots() || ytsync::RUNNING.swap(true, Ordering::SeqCst) {
            return;
        }
        let bases = ytsync::Bases::load(&ytsync::path());
        let now = crate::timeutil::now_ms();
        let due: Vec<(String, String, String)> = self
            .lib
            .playlists()
            .into_iter()
            .filter(|p| p.source == "youtube" && only.is_none_or(|u| u == p.uid))
            .filter_map(|p| {
                let url = self.lib.playlist(&p.uid)?.source_url.clone()?;
                let list = importer::youtube_list_id(&url)?;
                (ytsync::is_followable(&list) && bases.due(&p.uid, now, min)).then_some((p.uid, url, p.name))
            })
            .collect();
        if due.is_empty() {
            ytsync::RUNNING.store(false, Ordering::SeqCst);
            return;
        }
        let net = self.net.clone();
        std::thread::spawn(move || {
            let never = AtomicBool::new(false);
            let mut got: Vec<(String, String, Vec<Track>)> = Vec::new();
            for (uid, url, name) in due {
                match importer::import(&net.ex.it, &url, &never, |_| {}) {
                    Ok(r) if !r.tracks.is_empty() => got.push((uid, name, r.tracks)),
                    Ok(_) => {}
                    Err(e) => diag::log(format!("Playlist \"{name}\": aggiornamento da YouTube non riuscito ({e})")),
                }
            }
            let _ = slint::invoke_from_event_loop(move || {
                with_app(move |app| {
                    app.apply_yt_sync(got);
                    crate::ytsync::RUNNING.store(false, Ordering::SeqCst);
                })
            });
        });
    }

    fn apply_yt_sync(&mut self, got: Vec<(String, String, Vec<Track>)>) {
        use crate::ytsync;
        let path = ytsync::path();
        let mut bases = ytsync::Bases::load(&path);
        let mut changed: Vec<String> = Vec::new();
        for (uid, name, remote) in got {
            // Cancellata mentre si leggeva: niente da fare.
            let Some(local) = self.lib.playlist(&uid).map(|p| p.track_ids.clone()) else { continue };
            let remote_ids: Vec<String> = remote.iter().map(|t| t.id.clone()).collect();
            let plan = ytsync::plan(bases.lists.get(&uid).map(|e| e.ids.as_slice()), &remote_ids, &local);
            if !plan.is_empty() {
                let add: Vec<Track> = plan.add.iter().filter_map(|id| remote.iter().find(|t| &t.id == id).cloned()).collect();
                if !add.is_empty() {
                    self.lib.add_to_playlist(&uid, &add);
                }
                if !plan.remove.is_empty() {
                    self.lib.remove_from_playlist(&uid, &plan.remove);
                }
                diag::log(format!("Playlist \"{name}\" aggiornata da YouTube: +{} −{}", plan.add.len(), plan.remove.len()));
                changed.push(name);
            }
            bases.remember(&uid, remote_ids, crate::timeutil::now_ms());
        }
        bases.save(&path);
        match changed.as_slice() {
            [] => {}
            [one] => self.toast(tf!("Playlist \"{one}\" aggiornata da YouTube"; one = one)),
            many => self.toast(tf!("{} playlist aggiornate da YouTube", many.len())),
        }
        if !changed.is_empty() {
            self.render();
        }
    }

    // ------------------------------------------------------------------ backup

    fn export_backup(&mut self) {
        let snap = self.lib.snapshot(env!("CARGO_PKG_VERSION"));
        let n = snap.playlists.len();
        let text = match serde_json::to_string_pretty(&snap) {
            Ok(t) => t,
            Err(e) => {
                self.toast(tf!("Backup non salvato: {e}"; e = e));
                return;
            }
        };
        let owner = crate::win::foreground();
        let name = format!("hybris-backup-{}.json", timeutil::today().iso());
        std::thread::spawn(move || {
            let Some(path) = crate::win::file_dialog(owner, true, tr("Esporta la libreria"), &name) else { return };
            let r = std::fs::write(&path, text);
            let _ = slint::invoke_from_event_loop(move || {
                with_app(move |app| match r {
                    Ok(()) => {
                        diag::log(format!("Backup salvato in {}", path.display()));
                        app.toast(tf!("Backup salvato: {n} playlist, cuori, tag e ascolti"; n = n));
                    }
                    Err(e) => app.toast(tf!("Backup non salvato: {e}"; e = e)),
                })
            });
        });
    }

    fn import_backup(&mut self) {
        let owner = crate::win::foreground();
        std::thread::spawn(move || {
            let Some(path) = crate::win::file_dialog(owner, false, tr("Importa un backup"), "") else { return };
            let r = std::fs::read_to_string(&path).map_err(|e| e.to_string()).and_then(|t| backup::parse(&t));
            let _ = slint::invoke_from_event_loop(move || {
                with_app(move |app| match r {
                    Ok(b) => {
                        let plan = backup::plan(&app.lib.snapshot(env!("CARGO_PKG_VERSION")), &b);
                        if plan.is_empty() {
                            app.toast(tr("Backup importato: la libreria aveva già tutto"));
                            return;
                        }
                        let what = plan.describe();
                        app.lib.apply(plan);
                        app.toast(tf!("Backup importato: {what}"; what = what));
                        app.update_track_flags();
                        app.render();
                    }
                    Err(e) => app.toast(tf!("Backup non importato: {e}"; e = e)),
                })
            });
        });
    }

    // ------------------------------------------------------------------ Wrapped

    pub fn open_story(&mut self, period: Period, offset: i32) {
        let range = stats::range(period, offset, timeutil::today());
        let s = stats::summary(self.lib.plays(), &range, 5);
        // La storia è scura in ogni tema, come su Android; le pagine hanno i fondi di StatsScreens.kt.
        let p = self.palette().dark_of();
        let themed = p.story;
        let icons = self.ui.global::<super::Icons>();
        let mut cards: Vec<StoryCard> = Vec::new();
        let mut urls: Vec<String> = Vec::new();
        let mut push = |label: String, big: String, title: String, subtitle: String, cover: String, lines: Vec<C>, bg: [theme::Rgb; 2]| {
            let size = covers::BIG;
            if !cover.is_empty() {
                model::request(&cover, size, false);
            }
            for l in &lines {
                if !l.cover.is_empty() {
                    model::request(&l.cover, covers::SMALL, false);
                }
            }
            cards.push(StoryCard {
                label: label.into(),
                big: big.into(),
                title: title.into(),
                subtitle: subtitle.into(),
                color1: model::rgb(Some(bg[0])),
                color2: model::rgb(Some(bg[1])),
                cover: model::image(&cover, size),
                cover_url: cover.as_str().into(),
                lines: ModelRc::new(VecModel::from(lines.iter().map(|l| model::to_card(l, &icons, covers::SMALL)).collect::<Vec<Card>>())),
            });
            urls.push(cover);
        };
        if s.is_empty() {
            push(tr("Il tuo Wrapped").into(), String::new(), tr("Ancora niente da raccontare").into(), tr("Ascolta un po' di musica e torna qui.").into(), String::new(), Vec::new(), theme::STORY_DARK);
        } else {
            push(tr("Il tuo Wrapped").into(), String::new(), range.label.clone(), tf!("{}. Ecco com'è andata, tocca per andare avanti.", range.label), String::new(), Vec::new(), theme::STORY_PURPLE);
            push(tr("Hai ascoltato").into(), minutes_label(s.minutes), tr("di musica").into(), tf!("{} ascolti, {} brani diversi", num(s.plays), num(s.distinct_tracks)), String::new(), Vec::new(), themed);
            if let Some(a) = s.top_artists.first() {
                push(tr("Il tuo artista n. 1").into(), String::new(), a.name.clone(), tf!("{} · {} brani", minutes_label(a.listened_ms / 60_000), a.tracks), a.thumb_url.clone(), Vec::new(), theme::STORY_PINK);
            }
            if s.top_artists.len() > 1 {
                let lines = s.top_artists.iter().enumerate().map(|(i, a)| C { title: format!("{}. {}", i + 1, a.name), subtitle: minutes_label(a.listened_ms / 60_000), cover: a.thumb_url.clone(), round: true, ..Default::default() }).collect();
                push(tr("I tuoi artisti top").into(), String::new(), String::new(), String::new(), String::new(), lines, theme::STORY_ORANGE);
            }
            if let Some(t) = s.top_tracks.first() {
                push(tr("La tua canzone").into(), String::new(), t.title.clone(), tf!("{} · L'hai ascoltata {} volte", t.artist, t.plays), t.thumb_url.clone(), Vec::new(), theme::STORY_BLUE);
            }
            if s.top_tracks.len() > 1 {
                let lines = s.top_tracks.iter().enumerate().map(|(i, t)| C { title: format!("{}. {}", i + 1, t.title), subtitle: t.artist.clone(), cover: t.thumb_url.clone(), ..Default::default() }).collect();
                push(tr("Le tue canzoni top").into(), String::new(), String::new(), String::new(), String::new(), lines, theme::STORY_PURPLE);
            }
            let (kind, line) = stats::listener_type(s.peak_hour());
            let mut sub = line.to_string();
            if let Some(h) = s.peak_hour() {
                sub.push_str(&tf!("\nIl tuo picco: alle {h}:00"; h = h));
            }
            if let Some((d, m)) = s.busiest_day() {
                sub.push_str(&tf!("\nIl giorno più intenso: {} ({})", timeutil::day_month(d), minutes_label(m)));
            }
            push(tr("Che ascoltatore sei?").into(), String::new(), kind.into(), sub, String::new(), Vec::new(), theme::STORY_DARK);
            if s.new_artists > 0 {
                push(tr("Esploratore").into(), num(s.new_artists), tr("artisti scoperti per la prima volta").into(), String::new(), String::new(), Vec::new(), themed);
            }
            let mut lines = vec![
                C { title: minutes_label(s.minutes), subtitle: tr("di musica").into(), ..Default::default() },
                C { title: num(s.distinct_tracks), subtitle: tr("brani diversi").into(), ..Default::default() },
                C { title: num(s.distinct_artists), subtitle: "artisti".into(), ..Default::default() },
            ];
            if s.best_streak_days > 1 {
                lines.push(C { title: s.best_streak_days.to_string(), subtitle: tr("giorni di fila con la musica").into(), ..Default::default() });
            }
            push(tf!("Hybris Wrapped · {}", range.fixed_label()), String::new(), String::new(), String::new(), String::new(), lines, theme::STORY_PINK);
        }
        let (tracks, label) = top_tracks(&s);
        // Anche l'immagine da condividere usa la palette scura (WrappedShare.kt).
        let palette = p;
        let share = {
            let mut t = tf!("Il mio Hybris Wrapped · {}\n", range.fixed_label());
            t.push_str(&tf!("{} di musica\n", minutes_label(s.minutes)));
            if let Some(a) = s.top_artists.first() {
                t.push_str(&tf!("Artista n. 1: {}\n", a.name));
            }
            if let Some(tr) = s.top_tracks.first() {
                t.push_str(&tf!("Canzone: {} – {}\n", tr.title, tr.artist));
            }
            t
        };
        let model = Rc::new(VecModel::from(cards));
        let st = self.ui.global::<StoryState>();
        st.set_cards(ModelRc::from(model.clone()));
        st.set_index(0);
        st.set_open(true);
        let _ = urls;
        STORY.with(|c| *c.borrow_mut() = Some(Story { model, tracks, label, share, summary: s, palette }));
    }

    pub fn story_cover_arrived(&self, url: &str) {
        STORY.with(|c| {
            let c = c.borrow();
            let Some(s) = c.as_ref() else { return };
            let icons = self.ui.global::<super::Icons>();
            for i in 0..s.model.row_count() {
                let Some(mut card) = s.model.row_data(i) else { continue };
                let mut hit = false;
                if card.cover_url == url {
                    card.cover = model::image(url, covers::BIG);
                    hit = true;
                }
                let lines: Vec<Card> = card.lines.iter().collect();
                if lines.iter().any(|l| l.cover_url == url) {
                    let fixed: Vec<Card> = lines
                        .into_iter()
                        .map(|mut l| {
                            if l.cover_url == url {
                                l.cover = model::image(url, covers::SMALL);
                            }
                            l
                        })
                        .collect();
                    card.lines = ModelRc::new(VecModel::from(fixed));
                    hit = true;
                }
                if hit {
                    s.model.set_row_data(i, card);
                }
            }
            let _ = icons;
        });
    }

    /// Immagine del Wrapped (PNG per le storie): salvata in un file o copiata negli appunti.
    fn share_image(&mut self, to_clipboard: bool) {
        let data = STORY.with(|c| c.borrow().as_ref().map(|s| (s.summary.clone(), s.palette.clone())));
        let Some((summary, palette)) = data else { return };
        if summary.is_empty() {
            self.toast(tr("Ancora niente da condividere: ascolta un po' di musica"));
            return;
        }
        let owner = crate::win::foreground();
        let http = self.net.http.clone();
        let name = format!("hybris-wrapped-{}.png", timeutil::today().iso());
        self.toast(if to_clipboard { tr("Preparo l'immagine…") } else { tr("Scegli dove salvare l'immagine") });
        std::thread::spawn(move || {
            let path = if to_clipboard {
                None
            } else {
                match crate::win::file_dialog_for(owner, true, tr("Salva l'immagine del Wrapped"), &name, tr("Immagine PNG (*.png)\0*.png\0Tutti i file\0*.*\0\0"), "png") {
                    Some(p) => Some(p),
                    None => return,
                }
            };
            let png = build_wrapped_png(&http, &summary, &palette);
            let msg = png.and_then(|(png, img)| match &path {
                Some(p) => std::fs::write(p, &png).map(|_| tr("Immagine salvata").to_string()).map_err(|e| e.to_string()),
                None if crate::win::copy_image(&crate::wrapped_image::to_dib(&img), &png) => Ok(tr("Immagine copiata: incollala dove vuoi").to_string()),
                None => Err(tr("appunti non disponibili, riprova").to_string()),
            });
            let _ = slint::invoke_from_event_loop(move || {
                with_app(move |app| match msg {
                    Ok(m) => {
                        diag::log(format!("Wrapped come immagine: {m}"));
                        app.toast(m);
                    }
                    Err(e) => app.toast(tf!("Immagine non creata: {e}"; e = e)),
                })
            });
        });
    }

    pub fn story_action(&mut self, i: i32) {
        let data = STORY.with(|c| c.borrow().as_ref().map(|s| (s.tracks.clone(), s.label.clone(), s.share.clone())));
        let Some((tracks, label, share)) = data else { return };
        match i {
            0 => {
                if !tracks.is_empty() {
                    self.ui.global::<StoryState>().set_open(false);
                    self.play_tracks(&tracks, 0, &label, false, false);
                }
            }
            1 => self.save_tracks_as_playlist(&label, &tracks),
            3 | 4 => self.share_image(i == 4),
            _ => {
                if crate::win::copy_text(&share) {
                    self.toast(tr("Testo copiato negli appunti: incollalo dove vuoi"));
                } else {
                    self.toast(tr("Appunti non disponibili, riprova"));
                }
            }
        }
    }
}

/// Scarica le copertine (in parallelo; quelle che mancano restano segnaposto) e disegna il PNG.
fn build_wrapped_png(http: &ureq::Agent, s: &Summary, pal: &theme::Palette) -> Result<(Vec<u8>, image::RgbaImage), String> {
    use crate::wrapped_image as wi;
    let mut data = wi::data_from(s);
    let urls = wi::cover_urls(s);
    let covers: Vec<Option<image::RgbaImage>> = std::thread::scope(|sc| {
        let hs: Vec<_> = urls.iter().map(|u| sc.spawn(move || if u.is_empty() { None } else { covers::load_image(http, u, wi::COVER_PX * 2) })).collect();
        hs.into_iter().map(|h| h.join().ok().flatten()).collect()
    });
    wi::attach_covers(&mut data, covers);
    let img = wi::render(&data, pal);
    let png = wi::encode_png(&img)?;
    Ok((png, img))
}

/// Brani più ascoltati del periodo come coda, con il nome della playlist del Wrapped.
fn top_tracks(s: &Summary) -> (Vec<Track>, String) {
    let tracks = s.top_tracks.iter().map(|t| Track { id: t.track_id.clone(), title: t.title.clone(), artists: t.artist.clone(), thumbnail: t.thumb_url.clone(), ..Default::default() }).collect();
    (tracks, tf!("Wrapped · {}", s.range.fixed_label()))
}

/// Ricerca come MainViewModel.search: in "Tutto" anche la lista completa dei brani, in parallelo.
fn search(n: &super::Net, q: &str, filter: SearchFilter, podcast: bool) -> Result<SearchResult, String> {
    let yt = n.yt();
    if podcast {
        let p = yt.search_podcasts(q).map_err(|e| e.to_string())?;
        return Ok(SearchResult { query: q.to_string(), shows: p.shows, episodes: p.episodes, ..Default::default() });
    }
    if filter == SearchFilter::All {
        let (all, songs) = std::thread::scope(|s| {
            let h = s.spawn(|| {
                n.yt()
                    .search_filtered(q, SearchFilter::Songs)
                    .map(|v| v.into_iter().filter_map(|f| if let Filtered::Song(t) = f { Some(t) } else { None }).collect::<Vec<_>>())
                    .unwrap_or_else(|e| {
                        diag::log(format!("Ricerca brani (per Tutto) fallita: {e}"));
                        Vec::new()
                    })
            });
            let all = yt.search_all(q);
            (all, h.join().unwrap_or_default())
        });
        let mut all = ranking::fill_durations(all.map_err(|e| e.to_string())?, &songs);
        if let Some(TopResult::Song(t)) = &all.top {
            if let Some(s) = crate::songswap::top_song(t, &songs) {
                diag::log(format!("Risultato principale: videoclip {} → brano {}", t.id, s.id));
                all.top = Some(TopResult::Song(s.clone()));
            }
        }
        let top_song: std::collections::HashSet<String> = match &all.top {
            Some(TopResult::Song(t)) => [t.id.clone()].into_iter().collect(),
            _ => Default::default(),
        };
        let top_artist = match &all.top {
            Some(TopResult::Artist(a)) => Some(a.name.clone()),
            _ => None,
        };
        let results = ranking::with_exact_from(q, all.songs.clone(), &songs, &top_song, top_artist.as_deref());
        Ok(SearchResult { query: q.to_string(), results, is_fallback: all.is_fallback, top: all.top, artists: all.artists, albums: all.albums, playlists: all.playlists, ..Default::default() })
    } else {
        let items = yt.search_filtered(q, filter).map_err(|e| e.to_string())?;
        let mut r = SearchResult { query: q.to_string(), ..Default::default() };
        let mut songs = Vec::new();
        for it in items {
            match it {
                Filtered::Song(t) => songs.push(t),
                Filtered::Artist(a) => r.artists.push(a),
                Filtered::Album(a) => r.albums.push(a),
                Filtered::Playlist(p) => r.playlists.push(p),
            }
        }
        r.results = ranking::rank(q, songs);
        Ok(r)
    }
}

/// Il testo cercato tra le ricerche recenti, con l'immagine del risultato principale.
fn query_recent(res: &SearchResult) -> crate::searchhist::RecentSearch {
    let q = res.query.trim();
    let (thumb, what) = match &res.top {
        Some(TopResult::Artist(a)) => (a.thumb.clone(), tr("Artista").to_string()),
        Some(TopResult::Album(a)) => (a.thumb.clone(), tr("Album").to_string()),
        Some(TopResult::Playlist(p)) => (p.thumb.clone(), tr("Playlist").to_string()),
        Some(TopResult::Song(t)) => (t.thumbnail.clone(), tf!("Brano • {}", t.artists)),
        None => (
            res.results.first().map(|t| t.thumbnail.clone()).or_else(|| res.shows.first().map(|s| s.thumb.clone())).or_else(|| res.episodes.first().map(|t| t.thumbnail.clone())).unwrap_or_default(),
            tr("Ricerca").to_string(),
        ),
    };
    crate::searchhist::RecentSearch::new(crate::searchhist::RecentKind::Query, q, q, &what, &thumb)
}

/// Cosa valeva quando si è toccato il play del risultato principale.
#[derive(Clone, Copy, PartialEq, Eq, Debug)]
struct PlayTicket {
    /// Richiesta di play: una nuova annulla la precedente.
    request: u64,
    /// Ricerca fatta e testo del campo.
    search: u64,
    typed: u64,
    /// Comandi di ascolto passati dal player (`Player::starts`).
    starts: u64,
}

#[derive(Debug, PartialEq)]
enum TopOutcome {
    /// Nel frattempo è partito altro o è cambiata la ricerca: non succede niente.
    Stale,
    Play(Vec<Track>, String),
    Notice(String),
}

/// Che cosa suonare se il tocco è il tasto play della scheda del risultato principale. Nei
/// risultati l'azione è avvolta da `Remember`: il play non lascia traccia nelle recenti (come
/// Android, che ci mette solo i brani), aprire la scheda sì.
fn top_play_target(top_card: bool, kind: &str, act: &Act) -> Option<Target> {
    match act.clone().inner() {
        Act::Open(target) if top_card && kind == "play" => Some(target),
        _ => None,
    }
}

/// Che cosa fare con la risposta della rete. `loaded`: brani e nome da mostrare come provenienza.
fn top_outcome(target: &Target, asked: PlayTicket, now: PlayTicket, loaded: Result<(Vec<Track>, String), String>) -> TopOutcome {
    if asked != now {
        return TopOutcome::Stale;
    }
    match loaded {
        Ok((tracks, name)) if tracks.is_empty() => TopOutcome::Notice(tf!("Nessun brano disponibile per {0}", name)),
        Ok((tracks, name)) => TopOutcome::Play(tracks, name),
        Err(e) => {
            let why = friendly(&e);
            // Quando è la pagina a mancare il motivo è già la frase intera: non si ripete.
            let whole = [tr("Pagina artista non disponibile"), tr("Album non disponibile"), tr("Playlist non disponibile")];
            if whole.contains(&why.as_str()) {
                return TopOutcome::Notice(why);
            }
            TopOutcome::Notice(match target {
                Target::Artist { .. } => tf!("Artista non disponibile: {0}", why),
                Target::Album { .. } => tf!("Album non disponibile: {0}", why),
                _ => tf!("Playlist non disponibile: {0}", why),
            })
        }
    }
}

/// Coda di un artista, come playArtist di Android: tutti i suoi brani, altrimenti i popolari.
fn artist_queue(all: Result<Vec<Track>, String>, top: Vec<Track>) -> Result<Vec<Track>, String> {
    match all {
        Ok(ts) if ts.is_empty() => Ok(top),
        Err(_) if !top.is_empty() => Ok(top),
        other => other,
    }
}

/// I brani dietro il risultato principale (chiamate di rete: mai dal thread della finestra).
fn top_queue(n: &super::Net, target: &Target, known: Option<Upcoming>) -> Result<(Vec<Track>, String), String> {
    let yt = n.yt();
    match target {
        Target::Artist { id, .. } => {
            let page = yt.artist(id).map_err(|e| e.to_string())?;
            let all = page.all_songs.as_ref().map_or_else(
                || Ok(Vec::new()),
                |rf| yt.playlist(&rf.browse_id, rf.params.as_deref(), 500, |_, _| {}).map(|p| p.tracks).map_err(|e| e.to_string()),
            );
            Ok((artist_queue(all, page.top_songs)?, page.name))
        }
        Target::Album { id, .. } => {
            let mut p = crate::upcoming::reread(yt.album(id).map_err(|e| e.to_string())?, &yt);
            p.prefill(known, now_ms());
            let _ = p.resolve_date(&n.http);
            Ok((p.playable(), p.title))
        }
        Target::YtList { id, .. } => yt.playlist(id, None, 500, |_, _| {}).map(|p| (p.tracks, p.title)).map_err(|e| e.to_string()),
        _ => Err(String::new()),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn song(id: &str) -> Track {
        Track { id: id.into(), title: id.into(), ..Default::default() }
    }

    #[test]
    fn player_choices_have_exactly_one_selection() {
        use super::super::sleep::{Sleep, PRESETS};
        let selected = |rows: Vec<B>| rows.into_iter().enumerate().filter(|(_, b)| b.current).map(|(i, _)| i).collect::<Vec<_>>();
        for (i, &s) in crate::speed::STEPS.iter().enumerate() {
            assert_eq!(selected(speed_rows(s)), [i]);
        }
        assert!(speed_rows(1.5)[2].title.contains(tr("normale")));
        for (i, m) in PRESETS.into_iter().enumerate() {
            let at = std::time::Instant::now();
            let timer = Sleep::minutes(m, at);
            let later = at + std::time::Duration::from_secs(61);
            assert!(timer.description(later).contains(&timer.label(later)));
            assert_eq!(selected(timer_rows(&timer)), [i]);
        }
        assert_eq!(selected(timer_rows(&Sleep::EndOfTrack("a".into()))), [6]);
        assert_eq!(selected(timer_rows(&Sleep::Off)), [7]);
    }

    #[test]
    fn danger_follows_the_action_not_the_translation() {
        use MenuAction::*;
        for action in [Delete("a".into()), Local(6), RemoveFrom("a".into(), song("b")), RemoveQueued(1, "b".into()), DeleteDownload(song("a"))] {
            assert!(action.danger());
        }
        for action in [Speed, Downloading, Download(song("a")), Local(5), AddTo(song("a"))] {
            assert!(!action.danger());
        }
    }

    #[test]
    fn playlist_menu_keeps_every_action_of_the_old_buttons() {
        // I tasti di prima in cima alla playlist (back_action 1..6) restano tutti nel menu; 0 è la
        // ricerca, che ha il suo tasto.
        let locals = |v: &[MenuItem]| v.iter().filter_map(|m| if let MenuAction::Local(i) = m.action { Some(i) } else { None }).collect::<Vec<_>>();
        let full = playlist_menu(3, true, true);
        assert_eq!(locals(&full), vec![2, 1, 3, 4, 5, 6]);
        assert!(matches!(full[0].action, MenuAction::AddTracks));
        assert!(full.iter().any(|m| matches!(m.action, MenuAction::DownloadAll)));
        // Senza brani: niente selezione; senza copertina propria o con tutto offline: niente voci in più.
        let empty = playlist_menu(0, false, false);
        assert_eq!(locals(&empty), vec![2, 3, 4, 6]);
        assert!(!empty.iter().any(|m| matches!(m.action, MenuAction::DownloadAll)));
        assert_eq!(locals(&cover_menu(false)), vec![4]);
        assert_eq!(locals(&cover_menu(true)), vec![4, 5]);
    }

    #[test]
    fn top_result_play_starts_only_if_nothing_else_happened() {
        let asked = PlayTicket { request: 1, search: 4, typed: 9, starts: 2 };
        let artist = Target::Artist { id: "UC1".into(), name: "A".into() };
        let loaded = || Ok((vec![song("a"), song("b")], "A".to_string()));
        assert_eq!(top_outcome(&artist, asked, asked, loaded()), TopOutcome::Play(vec![song("a"), song("b")], "A".into()));
        // Altro tocco su play, altra ricerca, testo cambiato, altro avviato: niente, neanche l'avviso.
        for now in [
            PlayTicket { request: 2, ..asked },
            PlayTicket { search: 5, ..asked },
            PlayTicket { typed: 10, ..asked },
            PlayTicket { starts: 3, ..asked },
        ] {
            assert_eq!(top_outcome(&artist, asked, now, loaded()), TopOutcome::Stale);
            assert_eq!(top_outcome(&artist, asked, now, Err("dns".into())), TopOutcome::Stale);
        }
    }

    #[test]
    fn top_result_play_says_what_failed() {
        let t = PlayTicket { request: 1, search: 1, typed: 1, starts: 0 };
        let offline = friendly("dns error");
        for (target, expected) in [
            (Target::Artist { id: "UC1".into(), name: "A".into() }, tf!("Artista non disponibile: {0}", offline)),
            (Target::Album { id: "MPRE1".into(), title: "B".into() }, tf!("Album non disponibile: {0}", offline)),
            (Target::YtList { id: "VL1".into(), title: "C".into() }, tf!("Playlist non disponibile: {0}", offline)),
        ] {
            assert_eq!(top_outcome(&target, t, t, Err("dns error".into())), TopOutcome::Notice(expected));
            assert_eq!(top_outcome(&target, t, t, Ok((Vec::new(), "X".into()))), TopOutcome::Notice(tf!("Nessun brano disponibile per {0}", "X")));
        }
        let album = Target::Album { id: "MPRE1".into(), title: "B".into() };
        assert_eq!(top_outcome(&album, t, t, Err(tr("Album non disponibile").into())), TopOutcome::Notice(tr("Album non disponibile").into()));
    }

    #[test]
    fn top_result_play_button_plays_and_the_card_opens() {
        let open = Act::Open(Target::Album { id: "MPRE1".into(), title: "B".into() });
        let recent = crate::searchhist::RecentSearch::new(crate::searchhist::RecentKind::Album, "MPRE1", "B", "", "");
        // Com'è nei risultati: avvolta perché aprirla la ricordi.
        let wrapped = Act::Remember(Rc::new(recent), Rc::new(open.clone()));
        for act in [&open, &wrapped] {
            assert!(matches!(top_play_target(true, "play", act), Some(Target::Album { id, .. }) if id == "MPRE1"));
            assert!(top_play_target(true, "open", act).is_none());
            assert!(top_play_target(false, "play", act).is_none());
        }
        assert!(top_play_target(true, "play", &Act::None).is_none());
    }

    #[test]
    fn top_result_artist_plays_all_songs_or_the_popular_ones() {
        let top = vec![song("top")];
        assert_eq!(artist_queue(Ok(vec![song("x"), song("y")]), top.clone()).unwrap(), vec![song("x"), song("y")]);
        assert_eq!(artist_queue(Ok(Vec::new()), top.clone()).unwrap(), top);
        assert_eq!(artist_queue(Err("dns".into()), top.clone()).unwrap(), top);
        assert_eq!(artist_queue(Err("dns".into()), vec![]), Err("dns".into()));
        assert_eq!(artist_queue(Ok(vec![]), vec![]), Ok(vec![]));
    }

    #[test]
    fn library_menus_offer_what_android_offers() {
        let actions = |which, pls, grid, section| library_menu(which, pls, grid, section).into_iter().map(|m| m.action).collect::<Vec<_>>();
        use MenuAction::*;
        assert_eq!(actions(0, 0, true, 0), [NewPlaylist, Import, AddFiles]);
        assert_eq!(actions(1, 2, true, pages::LIB_PLAYLISTS), [History, Stats, Reorder]);
        // Nell'elenco le maniglie ci sono già; da un'altra sezione ci si arriva.
        assert_eq!(actions(1, 2, false, pages::LIB_PLAYLISTS), [History, Stats]);
        assert_eq!(actions(1, 2, false, pages::LIB_PODCAST), [History, Stats, Reorder]);
        // Con meno di due playlist non c'è niente da riordinare.
        for n in [0, 1] {
            assert_eq!(actions(1, n, true, pages::LIB_PLAYLISTS), [History, Stats]);
        }
    }
}
