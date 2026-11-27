//! Finestra Slint con la grafica dell'app Android: Cerca, mini player, player grande, coda e
//! Impostazioni. La rete gira su thread separati; l'interfaccia legge lo stato del player 5 volte
//! al secondo. Le copertine arrivano da `covers` e restano in una cache del thread della finestra.

use std::cell::{Cell, RefCell};
use std::collections::{HashMap, HashSet};
use std::rc::Rc;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use slint::{ComponentHandle, Model, ModelRc, SharedString, VecModel};

use crate::audio::{Cmd, PlayState, Player};
use crate::config::{CONFIG_URL, ConfigRepository};
use crate::covers::{self, Loader};
use crate::diag;
use crate::extractor::{AudioQuality, Extractor};
use crate::innertube::{InnerTube, SearchItem};
use crate::queue::Track;
use crate::settings::Settings;

slint::include_modules!();

fn mmss(ms: u64) -> String {
    let s = ms / 1000;
    if s >= 3600 { format!("{}:{:02}:{:02}", s / 3600, s / 60 % 60, s % 60) } else { format!("{}:{:02}", s / 60, s % 60) }
}

/// Data (UTC) di un istante Unix in giorni/mesi/anni, senza librerie: algoritmo "civil from
/// days" di H. Hinnant. Serve a mostrare quando è stata emessa la configurazione remota.
fn date_utc(unix: i64) -> String {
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

fn subtitle(artists: &str, duration: &str) -> String {
    match (artists.is_empty(), duration.is_empty()) {
        (false, false) => format!("{artists} • {duration}"),
        (false, true) => artists.to_string(),
        (true, false) => duration.to_string(),
        (true, true) => String::new(),
    }
}

/// Copertina pronta: l'immagine (vuota se lo scaricamento è fallito) e il colore, se chiesto.
#[derive(Clone)]
struct CoverEntry {
    image: slint::Image,
    tint: Option<[u8; 3]>,
}

thread_local! {
    /// Risultati della ricerca mostrata (letti dal thread dell'interfaccia).
    static ITEMS: RefCell<Vec<SearchItem>> = const { RefCell::new(Vec::new()) };
    static COVERS: RefCell<HashMap<String, CoverEntry>> = RefCell::new(HashMap::new());
    static IN_FLIGHT: RefCell<HashSet<String>> = RefCell::new(HashSet::new());
    static LOADER: RefCell<Option<Loader>> = const { RefCell::new(None) };
    /// Copertina del brano in ascolto (URL della miniatura).
    static NOW_URL: RefCell<String> = const { RefCell::new(String::new()) };
}

/// La copertina se è già pronta; altrimenti la chiede (una volta sola) e torna None.
fn cover(url: &str, size: u32, tint: bool) -> Option<CoverEntry> {
    if url.is_empty() {
        return None;
    }
    let key = covers::key(url, size);
    if let Some(c) = COVERS.with(|c| c.borrow().get(&key).cloned()) {
        return Some(c);
    }
    if IN_FLIGHT.with(|f| f.borrow_mut().insert(key)) {
        LOADER.with(|l| {
            if let Some(l) = l.borrow().as_ref() {
                l.request(url, size, tint);
            }
        });
    }
    None
}

fn small_image(url: &str) -> slint::Image {
    cover(url, covers::SMALL, false).map(|c| c.image).unwrap_or_default()
}

/// Copertine e colore del brano in ascolto. `fresh` = il brano è appena cambiato.
fn show_now_cover(ui: &AppWindow, url: &str, fresh: bool) {
    ui.set_now_cover(small_image(url));
    match cover(url, covers::BIG, true) {
        Some(c) => {
            ui.set_now_big_cover(c.image);
            set_tint(ui, c.tint);
        }
        None => {
            if fresh {
                ui.set_now_big_cover(slint::Image::default());
            }
            // Senza copertina si torna al colore di base; altrimenti si tiene il colore di prima
            // finché arriva quello nuovo (niente lampo grigio a ogni brano).
            if url.is_empty() {
                set_tint(ui, None);
            }
        }
    }
}

fn set_tint(ui: &AppWindow, tint: Option<[u8; 3]>) {
    match tint {
        Some([r, g, b]) => {
            ui.set_now_tint(slint::Color::from_rgb_u8(r, g, b));
            ui.set_has_tint(true);
        }
        None => ui.set_has_tint(false),
    }
}

/// Copertina arrivata: in cache e su tutte le righe che la aspettano.
fn cover_arrived(ui: &AppWindow, done: covers::Loaded) {
    IN_FLIGHT.with(|f| f.borrow_mut().remove(&done.key));
    let image = match done.pixels {
        Some(px) => {
            let (w, h) = px.dimensions();
            let buf = slint::SharedPixelBuffer::<slint::Rgba8Pixel>::clone_from_slice(px.as_raw(), w, h);
            slint::Image::from_rgba8(buf)
        }
        None => slint::Image::default(),
    };
    COVERS.with(|c| c.borrow_mut().insert(done.key.clone(), CoverEntry { image: image.clone(), tint: done.tint }));
    let Some((size, url)) = done.key.split_once('|') else { return };
    if size == covers::SMALL.to_string() {
        let results = ui.get_results();
        for i in 0..results.row_count() {
            if let Some(mut r) = results.row_data(i) {
                if r.cover_url == url {
                    r.cover = image.clone();
                    results.set_row_data(i, r);
                }
            }
        }
        let queue = ui.get_queue();
        for i in 0..queue.row_count() {
            if let Some(mut r) = queue.row_data(i) {
                if r.cover_url == url {
                    r.cover = image.clone();
                    queue.set_row_data(i, r);
                }
            }
        }
    }
    if NOW_URL.with(|n| *n.borrow() == url) {
        if size == covers::SMALL.to_string() {
            ui.set_now_cover(image);
        } else {
            ui.set_now_big_cover(image);
            set_tint(ui, done.tint);
        }
    }
}

fn track_row(i: &SearchItem) -> TrackRow {
    let url = i.thumbnail.clone().unwrap_or_default();
    TrackRow {
        id: i.video_id.as_str().into(),
        title: i.title.as_str().into(),
        subtitle: subtitle(&i.artists, &i.duration).into(),
        cover: small_image(&url),
        cover_url: url.into(),
    }
}

pub fn run(http: ureq::Agent, repo: Arc<ConfigRepository>) -> Result<(), slint::PlatformError> {
    // Config remota all'avvio, in sottofondo (come su Android).
    {
        let (repo, http) = (repo.clone(), http.clone());
        std::thread::spawn(move || {
            repo.refresh(&http, CONFIG_URL);
        });
    }
    let quality = Settings::load_from(&Settings::path()).quality();
    let ex = Arc::new(Extractor::new(InnerTube::new(http.clone(), repo.clone())));
    let player = Rc::new(Player::new(ex.clone(), quality));
    let ui = AppWindow::new()?;
    {
        let weak = ui.as_weak();
        let loader = Loader::new(http, move |done| {
            let _ = weak.upgrade_in_event_loop(move |ui| cover_arrived(&ui, done));
        });
        LOADER.with(|l| *l.borrow_mut() = Some(loader));
    }
    let results: Rc<VecModel<TrackRow>> = Rc::new(VecModel::default());
    ui.set_results(ModelRc::from(results.clone()));
    let queue_model: Rc<VecModel<QueueRow>> = Rc::new(VecModel::default());
    ui.set_queue(ModelRc::from(queue_model.clone()));
    ui.set_data_saver(quality == AudioQuality::DataSaver);
    ui.set_info_version(format!("Hybris {} per Windows", env!("CARGO_PKG_VERSION")).into());
    ui.set_info_log(diag::data_dir().join("diagnostics.log").display().to_string().into());
    // Ricerche in volo: si mostra solo l'ultima.
    let search_seq = Arc::new(Mutex::new(0u64));
    // Ultima ricerca fatta: diventa "In riproduzione da" quando si tocca un risultato.
    let last_query: Rc<RefCell<String>> = Rc::default();
    // Avviso breve in basso (snackbar), finché non scade.
    let toast: Rc<RefCell<Option<(String, Instant)>>> = Rc::default();

    player.send(Cmd::Volume(ui.get_volume()));

    {
        let (weak, ex, seq, results, last_query) = (ui.as_weak(), ex.clone(), search_seq.clone(), results.clone(), last_query.clone());
        ui.on_search(move |q| {
            let q = q.trim().to_string();
            if q.is_empty() {
                return;
            }
            diag::log(format!("UI: cerco \"{q}\""));
            let my = {
                let mut s = seq.lock().unwrap();
                *s += 1;
                *s
            };
            *last_query.borrow_mut() = q.clone();
            if let Some(ui) = weak.upgrade() {
                ui.set_searching(true);
                ui.set_has_searched(true);
                ui.set_search_error(SharedString::new());
                results.set_vec(Vec::new());
            }
            let (weak, ex, seq) = (weak.clone(), ex.clone(), seq.clone());
            std::thread::spawn(move || {
                let res = ex.it.search_songs(&q);
                let _ = weak.upgrade_in_event_loop(move |ui| {
                    if *seq.lock().unwrap() != my {
                        return;
                    }
                    ui.set_searching(false);
                    let model = ui.get_results();
                    let model = model.as_any().downcast_ref::<VecModel<TrackRow>>().expect("VecModel");
                    match res {
                        Ok(list) => {
                            diag::log(format!("UI: {} risultati", list.len()));
                            model.set_vec(list.iter().map(track_row).collect::<Vec<_>>());
                            let first = !list.is_empty();
                            ITEMS.with(|cell| *cell.borrow_mut() = list);
                            // Prova senza mouse (HYBRIS_DEMO): suona il primo risultato.
                            if first && std::env::var_os("HYBRIS_DEMO").is_some() && ui.get_current_id().is_empty() {
                                ui.invoke_play(0);
                            }
                        }
                        Err(e) => {
                            diag::log(format!("UI: ricerca non riuscita: {e}"));
                            model.set_vec(Vec::new());
                            ITEMS.with(|cell| cell.borrow_mut().clear());
                            ui.set_search_error(format!("{e}. Controlla la connessione e riprova.").into());
                        }
                    }
                });
            });
        });
    }
    {
        let (weak, seq, results) = (ui.as_weak(), search_seq.clone(), results.clone());
        ui.on_clear_search(move || {
            diag::log("UI: cancello la ricerca");
            *seq.lock().unwrap() += 1;
            results.set_vec(Vec::new());
            ITEMS.with(|cell| cell.borrow_mut().clear());
            if let Some(ui) = weak.upgrade() {
                ui.set_searching(false);
                ui.set_has_searched(false);
                ui.set_search_error(SharedString::new());
            }
        });
    }
    {
        // Tocco su un risultato: tutta la lista diventa la coda e si parte da lì.
        let (player, weak, last_query) = (player.clone(), ui.as_weak(), last_query.clone());
        ui.on_play(move |i| {
            let tracks: Vec<Track> = ITEMS.with(|cell| cell.borrow().iter().map(Track::from).collect());
            if (i as usize) < tracks.len() {
                diag::log(format!("UI: suono il risultato {}", i + 1));
                if let Some(ui) = weak.upgrade() {
                    ui.set_source_label(format!("Ricerca: {}", last_query.borrow()).into());
                }
                player.send(Cmd::SetQueue(tracks, i as usize));
            }
        });
    }
    {
        let (player, toast, weak) = (player.clone(), toast.clone(), ui.as_weak());
        ui.on_add(move |i| {
            let Some(t) = ITEMS.with(|cell| cell.borrow().get(i as usize).map(Track::from)) else { return };
            diag::log(format!("UI: aggiungo il risultato {} alla coda", i + 1));
            if let Some(ui) = weak.upgrade() {
                if !ui.get_has_current() {
                    ui.set_source_label("Coda".into());
                }
            }
            *toast.borrow_mut() = Some(("Aggiunto alla coda".into(), Instant::now()));
            player.send(Cmd::Add(t));
        });
    }
    {
        let player = player.clone();
        ui.on_toggle(move || {
            diag::log("UI: play/pausa");
            player.send(Cmd::Toggle)
        });
    }
    {
        let player = player.clone();
        ui.on_next(move || {
            diag::log("UI: Avanti");
            player.send(Cmd::Next)
        });
    }
    {
        let player = player.clone();
        ui.on_prev(move || {
            diag::log(format!("UI: Indietro a {} ms", player.status().position_ms));
            player.send(Cmd::Prev)
        });
    }
    {
        let player = player.clone();
        ui.on_jump(move |i| {
            diag::log(format!("UI: salto alla posizione {} della coda", i + 1));
            player.send(Cmd::Jump(i as usize))
        });
    }
    {
        let player = player.clone();
        ui.on_remove(move |i, id| {
            diag::log(format!("UI: tolgo la posizione {} ({id}) dalla coda", i + 1));
            player.send(Cmd::Remove(i as usize, id.to_string()))
        });
    }
    {
        let player = player.clone();
        ui.on_seek(move |f| {
            let s = player.status();
            if s.duration_ms > 0 && matches!(s.state, PlayState::Playing | PlayState::Paused | PlayState::Ended) {
                let to = (s.duration_ms as f64 * f as f64) as u64;
                diag::log(format!("UI: sposto a {} ms", to));
                player.send(Cmd::Seek(to));
            }
        });
    }
    {
        let player = player.clone();
        let logged = Cell::new(Instant::now() - Duration::from_secs(10));
        ui.on_volume_changed(move |v| {
            // Trascinando arrivano molti valori: nel registro al massimo uno al secondo.
            if logged.get().elapsed() > Duration::from_secs(1) {
                diag::log(format!("UI: volume {:.0}%", v * 100.0));
                logged.set(Instant::now());
            }
            player.send(Cmd::Volume(v))
        });
    }
    {
        let (player, toast) = (player.clone(), toast.clone());
        ui.on_quality_changed(move |saver| {
            let q = if saver { AudioQuality::DataSaver } else { AudioQuality::High };
            let text = if saver { "Qualità: Risparmio dati" } else { "Qualità: Alta" };
            diag::log(format!("UI: {text}"));
            *toast.borrow_mut() = Some((text.into(), Instant::now()));
            player.send(Cmd::Quality(q));
        });
    }

    // Aggiornamento di mini player, player grande, coda e avvisi.
    let timer = slint::Timer::default();
    {
        let (weak, player, repo, queue_model, toast) = (ui.as_weak(), player.clone(), repo.clone(), queue_model.clone(), toast.clone());
        let shown_version = Cell::new(u64::MAX);
        let last_note = RefCell::new(String::new());
        let last_error = RefCell::new(String::new());
        timer.start(slint::TimerMode::Repeated, Duration::from_millis(200), move || {
            let Some(ui) = weak.upgrade() else { return };
            let s = player.status();
            if player.queue_version() != shown_version.get() {
                let qv = player.queue();
                shown_version.set(qv.version);
                // Nella coda si vedono solo i brani dopo quello in ascolto (come su Android).
                let start = qv.current.map(|c| c + 1).unwrap_or(0);
                queue_model.set_vec(
                    qv.items
                        .iter()
                        .enumerate()
                        .skip(start)
                        .map(|(i, q)| QueueRow {
                            index: i as i32,
                            id: q.track.id.as_str().into(),
                            title: q.track.title.as_str().into(),
                            subtitle: q.track.artists.as_str().into(),
                            cover: small_image(&q.track.thumbnail),
                            cover_url: q.track.thumbnail.as_str().into(),
                        })
                        .collect::<Vec<_>>(),
                );
                let cur = qv.current.and_then(|c| qv.items.get(c));
                ui.set_has_current(cur.is_some());
                ui.set_has_next(qv.current.is_some_and(|c| c + 1 < qv.items.len()));
                ui.set_now_title(cur.map(|q| q.track.title.as_str()).unwrap_or("").into());
                ui.set_now_artist(cur.map(|q| q.track.artists.as_str()).unwrap_or("").into());
                ui.set_current_id(cur.map(|q| q.track.id.as_str()).unwrap_or("").into());
                let url = cur.map(|q| q.track.thumbnail.clone()).unwrap_or_default();
                let fresh = NOW_URL.with(|n| *n.borrow() != url);
                NOW_URL.with(|n| *n.borrow_mut() = url.clone());
                show_now_cover(&ui, &url, fresh);
                if cur.is_none() {
                    ui.set_show_full(false);
                    ui.set_show_queue(false);
                }
            }
            let w = ui.window();
            ui.set_wide(w.size().width as f32 / w.scale_factor() >= 600.0);
            ui.set_playing(s.state == PlayState::Playing);
            ui.set_loading(s.state == PlayState::Loading);
            let dur = s.duration_ms.max(1);
            ui.set_progress((s.position_ms.min(dur) as f64 / dur as f64) as f32);
            ui.set_position_text(mmss(s.position_ms).into());
            ui.set_duration_text(mmss(s.duration_ms).into());
            let cfg = repo.state();
            let cfg_text = if cfg.active.is_none() {
                "Integrata nell'app (quella remota non è ancora arrivata)".to_string()
            } else if cfg.on_trial() {
                format!("Remota, emessa il {} (in prova)", date_utc(cfg.active_issued_at))
            } else {
                format!("Remota, emessa il {}", date_utc(cfg.active_issued_at))
            };
            ui.set_info_config(cfg_text.into());
            let source = match &s.state {
                PlayState::Playing | PlayState::Paused | PlayState::Ended if !s.codec.is_empty() => {
                    format!("{} · {} {} kbps · {} kHz", s.client, s.codec, s.kbps, s.rate as f32 / 1000.0)
                }
                PlayState::Loading => "Carico…".to_string(),
                PlayState::Error(e) => format!("Errore: {e}"),
                _ => "Nessun brano in ascolto".to_string(),
            };
            ui.set_info_source(source.into());
            // Avvisi del player (rete persa, errore) come snackbar, una volta per avviso.
            let mut t = toast.borrow_mut();
            if let PlayState::Error(e) = &s.state {
                if *last_error.borrow() != *e {
                    *last_error.borrow_mut() = e.clone();
                    *t = Some((format!("Errore: {e}"), Instant::now()));
                }
            } else {
                last_error.borrow_mut().clear();
            }
            if s.note != *last_note.borrow() {
                *last_note.borrow_mut() = s.note.clone();
                if !s.note.is_empty() {
                    *t = Some((s.note.clone(), Instant::now()));
                }
            }
            match &*t {
                Some((msg, at)) if at.elapsed() < Duration::from_secs(3) => ui.set_toast(msg.as_str().into()),
                Some(_) => {
                    *t = None;
                    ui.set_toast(SharedString::new());
                }
                None => {}
            }
        });
    }
    if let Some(q) = std::env::var_os("HYBRIS_DEMO") {
        let q = q.to_string_lossy().to_string();
        ui.set_volume(0.3);
        ui.invoke_volume_changed(0.3);
        ui.set_query(q.as_str().into());
        ui.invoke_search(q.as_str().into());
    }
    ui.run()
}

#[cfg(test)]
mod tests {
    use super::*;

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
}
