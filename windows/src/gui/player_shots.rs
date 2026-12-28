//! Dati deterministici per HYBRIS_SHOTS. Nessun comando al player, nessuna richiesta di testi o link.
use super::{actions::Dialog, playercards::LinksCard, *};
use crate::queue::{QueueItem, Track};
use crate::ytmusic::{ArtistItem, SongLinks};
use slint::platform::{self, Platform, WindowAdapter, EventLoopProxy};
use slint::Model;
use std::sync::mpsc;

pub const STEPS: &[&str] = &[
    "finto", "player", "player-velocita", "player-lungo", "player-senza-cover",
    "player-sincronizzato", "player-finale", "player-corto", "player-semplice", "player-caricamento", "player-senza-testo", "player-bianco",
    "finto-menu", "player-menu", "timer", "timer-spento", "velocita", "schede", "testo", "testo-sincronizzato",
    "pannello", "pannello-giu", "coda", "coda-giu", "coda-vuota", "coda-mille",
    "aggiungi-playlist", "tag", "dispositivi", "importa", "aggiungi-brani", "autoeq", "aggiornamento", "onedrive-dialogo",
];

pub(super) fn prepare(app: &mut App, step: &str) {
    crate::diag::go_offline();
    let ui = app.ui.clone_strong();
    let np = ui.global::<NowPlaying>();
    app.close_menu();
    ui.global::<StoryState>().set_open(false);
    ui.global::<ToastState>().set_text(SharedString::new());
    app.toast = None;
    app.set_tab(0);
    let scale = ui.window().scale_factor();
    let w = ui.window().size().width as f32 / scale;
    let h = ui.window().size().height as f32 / scale;
    let panel = step.starts_with("pannello");
    let queue = step.starts_with("coda");
    let lyrics = step.starts_with("testo");
    let full = lyrics || step.starts_with("player") || matches!(step, "finto-menu" | "schede" | "timer" | "timer-spento" | "velocita" | "dispositivi" | "collegamenti");
    if panel { ui.set_side_open(true); }
    ui.set_show_full(full);
    ui.set_show_queue(queue);
    np.set_lyrics_open(lyrics);
    np.set_shots_scroll(0.0);

    let recent = app.lib.recent(18);
    let cover = |i: usize| recent.get(i % recent.len().max(1)).map(Track::low_thumb).unwrap_or_default();
    let long = step == "player-lungo";
    let track = Track {
        id: "shot-0".into(),
        title: if long { "Il viaggio più lungo della notte, tra le colline e il mare — versione dal vivo con orchestra" } else { "Sulla strada" }.into(),
        artists: if long { "Giulia Riva, Quartetto delle Alpi, Marco Silvestri e Orchestra della città di Torino" } else { "Giulia Riva" }.into(),
        thumbnail: if step == "player-senza-cover" { String::new() } else { cover(0) },
        ..Default::default()
    };
    let count = match step { "coda-vuota" => 0, "coda-mille" => 1000, _ => 18 };
    let names = ["Riflessi", "Tra le luci della città e le strade deserte di un inverno senza fine", "La terrazza", "Ventidue", "Giorni di pioggia", "Fari nella nebbia"];
    let tracks: Vec<_> = (1..=count).map(|i| Track {
        id: format!("shot-{i}"), title: format!("{} · {i}", names[(i-1) % names.len()]),
        artists: ["Alba", "Marco Valli", "Le Onde"][i % 3].into(), thumbnail: cover(i), ..Default::default()
    }).collect();
    app.now.current_id = track.id.clone();
    app.now.queue = crate::audio::QueueView {
        source: "Viaggio in auto".into(), current: Some(0),
        items: std::iter::once(&track).chain(&tracks).cloned().map(|track| QueueItem { track, user_queued: false, order: None }).collect(),
        ..Default::default()
    };
    let links = SongLinks {
        artists: vec![ArtistItem { id: "shot-artist".into(), name: track.artists.clone(), thumb: cover(1), ..Default::default() }],
        album: Some(AlbumItem { id: "shot-album".into(), title: "Luci sul porto".into(), thumb: cover(0), ..Default::default() }),
        ..Default::default()
    };
    let photos = HashMap::from([("shot-artist".into(), cover(1))]);
    app.links = Some(LinksCard {
        track_id: track.id.clone(), thumb: track.thumbnail.clone(), links: Some(links.clone()),
        photos: photos.clone(), saving: false, retry: false,
    });
    np.set_has_current(true);
    np.set_title(track.title.as_str().into());
    np.set_artist(track.artists.as_str().into());
    np.set_source(app.now.queue.source.as_str().into());
    np.set_position_text("1:05".into());
    np.set_remaining_text("-2:35".into());
    np.set_duration_text("3:40".into());
    np.set_progress(65.0 / 220.0);
    np.set_favorite(true);
    np.set_has_next(count > 0);
    np.set_connected(step == "finto");
    app.settings.speed = if matches!(step, "player-velocita" | "velocita" | "player-lungo") { 1.5 } else { 1.0 };
    app.now.sleep = match step {
        "timer" | "player-velocita" => sleep::Sleep::minutes(15, Instant::now()),
        "player-lungo" => sleep::Sleep::EndOfTrack(track.id.clone()),
        _ => sleep::Sleep::Off,
    };
    np.set_sleep_active(app.now.sleep.active());
    np.set_sleep_label(app.now.sleep.label(Instant::now()).into());
    app.player_shot_content(&track, step == "player-sincronizzato");
    if step.starts_with("player") && step != "player-senza-cover" {
        let white = step == "player-bianco";
        let file = std::env::var_os("HYBRIS_SHOTS_COVER");
        if white || file.is_some() || track.thumbnail.is_empty() {
            let px = if white {
                image::RgbaImage::from_pixel(64, 64, image::Rgba([255; 4]))
            } else if let Some(img) = file.and_then(|path| image::open(path).ok()) {
                img.to_rgba8()
            } else {
                image::RgbaImage::from_fn(256, 256, |x, y| image::Rgba([x as u8, 100, 255 - y as u8, 255]))
            };
            np.set_big_cover(backdrop::to_image(&px));
            app.now.cover_url = Some(if white { "shot-white" } else { "shot-cover" }.into());
        }
    }
    app.apply_player_backdrop();
    match step {
        "player-sincronizzato" => {
            np.set_progress(0.5);
            np.set_position_text("1:50".into());
            np.set_remaining_text("-1:50".into());
        }
        "player-finale" => np.set_lyrics_current(np.get_lyrics().row_count() as i32 - 1),
        "player-corto" => app.show_lyrics(crate::lyrics::LyricsResult::Plain("Sul vetro appannato\nuna linea sottile".into())),
        "player-semplice" => {
            let text = np.get_lyrics().iter().map(|l| l.text.to_string()).collect::<Vec<_>>().join("\n");
            app.show_lyrics(crate::lyrics::LyricsResult::Plain(text));
        }
        "player-lungo" => {
            let mut lines: Vec<_> = np.get_lyrics().iter().collect();
            lines[4].text = "Sulla strada di casa le finestre si accendono e il vento solleva le foglie lungo il viale, una curva, un lampione, poi la piazza deserta".into();
            np.set_lyrics(ModelRc::new(VecModel::from(lines)));
        }
        "player-caricamento" => np.set_lyrics_state(0),
        "player-senza-testo" => app.show_lyrics(crate::lyrics::LyricsResult::NotFound),
        _ => {}
    }
    app.render_links();
    app.render_up_next();
    app.render();
    if queue { app.render_queue(true); }
    match step {
        "player-menu" | "finto-menu" => app.open_player_menu("more", w - 24.0, 64.0),
        "timer" | "timer-spento" => app.open_player_menu("sleep", 0.0, 0.0),
        "velocita" => app.open_player_menu("speed", 0.0, 0.0),
        "schede" => np.set_shots_scroll(h - 72.0),
        "pannello-giu" => np.set_shots_scroll(550.0),
        "coda-giu" | "coda-mille" => ui.set_queue_y(if count == 1000 { -32000.0 } else { -600.0 }),
        "aggiungi-playlist" => app.open_dialog(Dialog::AddTo { tracks: vec![track], move_from: None }),
        "tag" => app.open_dialog(Dialog::Tags { tracks: vec![track] }),
        "dispositivi" => app.open_dialog(Dialog::Devices),
        "importa" => app.open_import(),
        "collegamenti" => app.open_dialog(Dialog::Links { track, load: Load::Ready(links), photos, saving: false }),
        "aggiungi-brani" => app.open_dialog(Dialog::AddTracks(suggest::AddTracks {
            uid: "shot".into(), name: "Viaggio in auto".into(), seq: 0, results: vec![], error: None, loading: false, suggest: Some(tracks),
        })),
        "autoeq" => {
            app.open_dialog(Dialog::AutoEq(sound::AutoEqDialog {
                entries: Some(crate::autoeq::with_built_in(vec![crate::autoeq::Entry { name: "Studio 500".into(), path: String::new(), source: "Studio".into() }])),
                error: None, offline: None, busy: None,
            }));
            ui.global::<DialogState>().set_text("Buds 5 Pro".into());
            app.show_dialog();
        }
        "aggiornamento" => app.open_dialog(Dialog::Update),
        "onedrive-dialogo" => app.open_dialog(Dialog::CloudUnlink),
        _ => {}
    }
}

// Opzionale: le stesse schermate senza creare finestre né prendere il focus sul desktop.
pub(super) fn headless() -> bool {
    // Con HYBRIS_SHOTS_NET senza finestra ma con la rete vera: su dati isolati (APPDATA altrove).
    diag::shots() && std::env::var_os("HYBRIS_SHOTS_PLAY").is_none() && std::env::var_os("HYBRIS_SHOTS_HEADLESS").is_some()
}

type Event = Option<Box<dyn FnOnce() + Send>>;
struct Proxy(mpsc::Sender<Event>);
struct Offscreen(mpsc::Sender<Event>, mpsc::Receiver<Event>);

impl EventLoopProxy for Proxy {
    fn quit_event_loop(&self) -> Result<(), slint::EventLoopError> {
        self.0.send(None).map_err(|_| slint::EventLoopError::EventLoopTerminated)
    }
    fn invoke_from_event_loop(&self, event: Box<dyn FnOnce() + Send>) -> Result<(), slint::EventLoopError> {
        self.0.send(Some(event)).map_err(|_| slint::EventLoopError::EventLoopTerminated)
    }
}

impl Platform for Offscreen {
    fn create_window_adapter(&self) -> Result<std::rc::Rc<dyn WindowAdapter>, slint::PlatformError> {
        use platform::software_renderer::{MinimalSoftwareWindow, RepaintBufferType};
        Ok(MinimalSoftwareWindow::new(RepaintBufferType::NewBuffer))
    }
    fn new_event_loop_proxy(&self) -> Option<Box<dyn EventLoopProxy>> {
        Some(Box::new(Proxy(self.0.clone())))
    }
    fn run_event_loop(&self) -> Result<(), slint::PlatformError> {
        loop {
            platform::update_timers_and_animations();
            let wait = platform::duration_until_next_timer_update().unwrap_or(Duration::from_secs(1));
            match self.1.recv_timeout(wait) {
                Ok(Some(f)) => f(),
                Err(mpsc::RecvTimeoutError::Timeout) => continue,
                _ => return Ok(()),
            }
        }
    }
}

pub(super) fn install() -> Result<(), slint::PlatformError> {
    let (tx, rx) = mpsc::channel();
    platform::set_platform(Box::new(Offscreen(tx, rx))).map_err(|e| e.to_string().into())
}
