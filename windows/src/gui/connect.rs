//! Connect nell'interfaccia del PC: comandi e sincronizzazione che arrivano dal telefono, stato
//! del player mandato ai telefoni collegati, pagina delle impostazioni e finestra del PIN.

use std::collections::HashMap;
use std::time::{Duration, Instant};

use crate::audio::{Cmd, PlayState, Repeat, ShuffleMode};
use crate::connect::crypto::{hex, random};
use crate::connect::proto::{self, ServerMsg, Snapshot, State, WTrack};
use crate::connect::store;
use crate::connect::{Command, Connect, Request, merge};
use crate::queue::{Track, format_duration};

use super::actions::Dialog;
use super::model::{B, Ic};
use super::pages::Act;
use super::BlockKind as K;
use super::{App, Page, SettingsPage, with_app};
use crate::i18n::tr;

/// Brani della coda mandati al telefono: un po' prima del corrente e parecchi dopo.
const QUEUE_BEFORE: usize = 20;
const QUEUE_WINDOW: usize = 150;

#[derive(Default)]
pub(crate) struct ConnectView {
    pub c: Option<Connect>,
    pub shot_enabled: bool,
    /// Posizione da raggiungere quando parte il brano mandato dal telefono (passaggio di ascolto).
    pending_seek: Option<(String, u64, Instant)>,
    pub volume_dirty: Option<Instant>,
    shown_left: u64,
    /// Dove suona ogni telefono collegato (ClientMsg::Route).
    routes: HashMap<String, Route>,
}

#[derive(Clone, Default, PartialEq)]
struct Route {
    on: bool,
    playing: bool,
    title: String,
}

/// Brani passati al telefono con la musica: al massimo quelli che il protocollo accetta, attorno
/// al brano corrente.
const HANDOFF_BEFORE: usize = 2_000;

impl ConnectView {
    pub fn new() -> ConnectView {
        ConnectView { c: start(), ..Default::default() }
    }
}

fn start() -> Option<Connect> {
    let handler = Box::new(|r: Request| {
        let _ = slint::invoke_from_event_loop(move || with_app(move |app| app.connect_request(r)));
    });
    // Solo nelle build di prova: abbinamento senza leggere il PIN sullo schermo, e senza
    // annunciarsi sulla rete (i telefoni veri non vedono il PC di prova).
    #[cfg(debug_assertions)]
    let test_pin = std::env::var("HYBRIS_TEST_PIN_FILE").ok();
    #[cfg(not(debug_assertions))]
    let test_pin: Option<String> = None;
    let started = match &test_pin {
        Some(_) => Connect::start_on(&crate::diag::data_dir(), crate::connect::server::PORT, Some(true), false, handler),
        None => Connect::start(&crate::diag::data_dir(), None, handler),
    };
    match started {
        Ok(c) => {
            if let Some(f) = test_pin {
                // "PIN porta", sempre valido finché nessun telefono è abbinato (il PIN dura 60 s).
                let c2 = c.clone();
                std::thread::spawn(move || {
                    while c2.devices().is_empty() {
                        if c2.port() > 0 {
                            if let Some(p) = c2.pairing().or_else(|| c2.start_pairing()) {
                                let _ = std::fs::write(&f, format!("{} {}", p.pin, c2.port()));
                            }
                        }
                        std::thread::sleep(Duration::from_millis(500));
                    }
                });
            }
            Some(c)
        }
        Err(e) => {
            crate::diag::log(format!("Connect non avviato: {e}"));
            None
        }
    }
}

fn w_track(t: &Track) -> WTrack {
    WTrack {
        id: t.id.clone(),
        title: proto::clean(&t.title, 300),
        artists: proto::clean(&t.artists, 300),
        dur: t.duration_sec().min(24 * 3600) as u32,
        thumb: proto::safe_url(&t.thumbnail),
    }
}

/// Brano della coda per lo stato: un tuo file va col segnaposto al posto del suo ID.
fn queue_track(t: &Track) -> WTrack {
    let mut w = w_track(t);
    if crate::personal::is_personal(&t.id) {
        w.id = proto::queue_placeholder(&t.id);
    }
    w
}

fn track_of(w: &WTrack) -> Track {
    Track {
        id: w.id.clone(),
        title: w.title.clone(),
        artists: w.artists.clone(),
        duration: if w.dur > 0 { format_duration(w.dur as u64) } else { String::new() },
        thumbnail: w.thumb.clone(),
        ..Default::default()
    }
}

fn when(ms: i64) -> String {
    if ms <= 0 {
        return "mai".into();
    }
    super::date_utc(ms / 1000)
}

impl App {
    fn connect_page_open(&self) -> bool {
        (self.stack.is_empty() && self.tab == 3) || matches!(self.stack.last(), Some((Page::Settings(SettingsPage::Connect), _)))
    }

    pub fn connect_request(&mut self, r: Request) {
        match r {
            Request::Command { dev, cmd: Command::Pull } => self.handoff_to_phone(&dev),
            Request::Command { cmd, .. } => self.remote_command(cmd),
            Request::Route { dev, on, playing, title } => {
                // Solo quando lo sceglie, non a ogni ricollegamento.
                let was_on = self.connect.routes.get(&dev).map(|x| x.on);
                if on && was_on == Some(false) {
                    let name = self.device_name(&dev);
                    self.toast(tf!("\"{name}\" ascolta da questo PC"; name = name));
                }
                self.connect.routes.insert(dev, Route { on, playing, title });
                self.refresh_devices();
            }
            Request::Sync { dev, name, snap, bid, v, reply } => {
                let res = self.remote_sync(&dev, &name, &snap, &bid, v);
                let _ = reply.send(res);
            }
            Request::Paired { name, .. } => {
                if matches!(self.dialog, Some(Dialog::Pair)) {
                    self.close_dialog();
                }
                self.toast(tf!("\"{name}\" abbinato"; name = name));
                if self.connect_page_open() {
                    self.render();
                }
            }
            Request::Status => {
                if let Some(c) = &self.connect.c {
                    self.connect.routes.retain(|d, _| c.is_connected(d));
                }
                self.refresh_devices();
                if self.connect_page_open() {
                    self.render();
                }
            }
        }
    }

    fn device_name(&self, dev: &str) -> String {
        self.connect.c.as_ref().and_then(|c| c.devices().into_iter().find(|d| d.id == dev).map(|d| d.name)).unwrap_or_else(|| tr("Telefono").into())
    }

    fn refresh_devices(&mut self) {
        if matches!(self.dialog, Some(Dialog::Devices)) {
            self.show_dialog();
        }
    }

    /// Telefono collegato che sta suonando da sé (l'uscita attiva non è questo PC).
    fn phone_playing(&self) -> Option<String> {
        let c = self.connect.c.as_ref()?;
        self.connect.routes.iter().find(|(d, r)| !r.on && r.playing && c.is_connected(d)).map(|(d, _)| d.clone())
    }

    /// Finestra "Dove ascolti" dal mini player e dal player.
    pub fn open_devices(&mut self) {
        self.cast_prepare();
        self.open_dialog(Dialog::Devices);
    }

    /// Prima riga Chromecast nella finestra (dopo il PC, i telefoni e l'eventuale avviso).
    fn cast_first_block(&self) -> usize {
        match &self.connect.c {
            Some(c) => 1 + c.devices().len().max(1),
            None => 1,
        }
    }

    pub(crate) fn devices_blocks(&self, blocks: &mut Vec<B>, acts: &mut Vec<Act>) {
        let c = self.connect.c.clone();
        let away = self.phone_playing();
        let casting = self.cast.session.is_some();
        let s = self.player.status();
        let here = match self.now.current_track() {
            _ if casting => tr("Clic per far suonare la musica qui").to_string(),
            Some(t) if away.is_none() && s.state == PlayState::Playing => tf!("In riproduzione: {}", t.title),
            _ if away.is_none() => tr("Stai ascoltando qui").to_string(),
            _ => tr("Tocca per far suonare la musica qui").to_string(),
        };
        let title = match &c {
            Some(c) => tf!("Questo PC ({})", c.name()),
            None => tr("Questo PC").to_string(),
        };
        blocks.push(B { kind: K::Browse, title, subtitle: here, icon: Ic::Computer, current: away.is_none() && !casting, ..Default::default() });
        acts.push(Act::Key("dev-pc"));
        let Some(c) = c else {
            self.cast_blocks(blocks, acts);
            return;
        };
        for d in c.devices() {
            let r = self.connect.routes.get(&d.id).cloned().unwrap_or_default();
            let sub = if !c.is_connected(&d.id) {
                tr("Non collegato: apri Hybris sul telefono nella stessa Wi-Fi").to_string()
            } else if r.on {
                tr("Usa questo PC per l'audio").to_string()
            } else if r.playing {
                if r.title.is_empty() { tr("In riproduzione").to_string() } else { tf!("In riproduzione: {}", r.title) }
            } else {
                tr("Collegato · tocca per far suonare la musica lì").to_string()
            };
            blocks.push(B { kind: K::Browse, title: d.name.clone(), subtitle: sub, icon: Ic::Phone, current: away.as_deref() == Some(d.id.as_str()), ..Default::default() });
            acts.push(Act::Key("dev-phone"));
        }
        if c.devices().is_empty() {
            blocks.push(B { kind: K::Text, subtitle: tr("Nessun telefono abbinato. Abbinane uno da Impostazioni › Connect.").into(), ..Default::default() });
            acts.push(Act::None);
        }
        self.cast_blocks(blocks, acts);
        blocks.push(B { kind: K::Browse, title: tr("Impostazioni Connect").into(), subtitle: tr("Abbina o rimuovi telefoni").into(), icon: Ic::Devices, ..Default::default() });
        acts.push(Act::Key("dev-settings"));
    }

    pub fn device_key(&mut self, k: &str, block: usize) {
        match k {
            "dev-pc" => {
                self.close_dialog();
                if self.cast.session.is_some() {
                    self.cast_stop(false);
                    self.toast(tr("Ora ascolti sul PC"));
                    return;
                }
                match self.phone_playing() {
                    Some(dev) => {
                        let name = self.device_name(&dev);
                        if self.connect.c.as_ref().is_some_and(|c| c.send_to(&dev, &ServerMsg::Take {})) {
                            self.toast(tf!("La musica di \"{name}\" passa a questo PC…"; name = name));
                        }
                    }
                    None => self.toast(tr("Stai già ascoltando su questo PC")),
                }
            }
            "dev-cast" | "dev-cast-add" | "dev-cast-clear" => {
                let first = self.cast_first_block();
                self.cast_key(k, block.saturating_sub(first));
            }
            "dev-phone" => {
                // Righe dei telefoni nello stesso ordine di `devices_blocks`, dopo "Questo PC".
                let Some(dev) = block.checked_sub(1).and_then(|i| self.connect.c.as_ref()?.devices().get(i).map(|d| d.id.clone())) else { return };
                let connected = self.connect.c.as_ref().is_some_and(|c| c.is_connected(&dev));
                self.close_dialog();
                if !connected {
                    self.toast(tr("Telefono non collegato: apri Hybris sul telefono nella stessa Wi-Fi"));
                } else if self.phone_playing().as_deref() == Some(dev.as_str()) {
                    self.toast(tr("La musica suona già lì"));
                } else {
                    self.cast_stop(false);
                    self.handoff_to_phone(&dev);
                }
            }
            _ => {
                self.close_dialog();
                self.ui.set_show_full(false);
                self.ui.invoke_player_opened(false);
                self.set_tab(3);
                self.open_target(super::pages::Target::Settings(SettingsPage::Connect));
            }
        }
    }

    /// Passa al telefono la coda del PC dal brano e dal punto in cui è, poi ferma il PC.
    fn handoff_to_phone(&mut self, dev: &str) {
        let Some(c) = self.connect.c.clone() else { return };
        let q = &self.now.queue;
        let Some(cur) = q.current.filter(|&i| i < q.items.len()) else {
            self.toast(tr("Niente in riproduzione da passare al telefono"));
            return;
        };
        let skip_mine = crate::personal::is_personal(&q.items[cur].track.id);
        let from = cur.saturating_sub(HANDOFF_BEFORE);
        let to = (from + proto::MAX_PLAY).min(q.items.len());
        // I tuoi file non passano (il telefono può non averli): si parte dal primo brano di
        // YouTube da quello in ascolto in poi.
        let window: Vec<(usize, WTrack)> = (from..to).filter(|&i| !crate::personal::is_personal(&q.items[i].track.id)).map(|i| (i, w_track(&q.items[i].track))).collect();
        let Some(start) = window.iter().position(|(i, _)| *i >= cur) else {
            self.toast(tr("Niente da passare al telefono: da qui in poi ci sono solo tuoi file"));
            return;
        };
        let start_abs = window[start].0;
        let tracks: Vec<WTrack> = window.into_iter().map(|(_, w)| w).collect();
        let s = self.player.status();
        let pos = if start_abs == cur && s.video_id == q.items[cur].track.id { s.position_ms } else { 0 };
        let src = proto::clean(&q.source, 100);
        let title = q.items[cur].track.title.clone();
        let playing = s.state == PlayState::Playing || s.state == PlayState::Loading;
        let msg = ServerMsg::Handoff { tracks, start: start as u32, pos, src, play: playing };
        if !c.send_to(dev, &msg) {
            self.toast(tr("Telefono non collegato"));
            return;
        }
        if skip_mine {
            self.toast(tr("I tuoi file restano sul PC: il telefono parte dal prossimo brano di YouTube"));
        }
        if playing {
            self.player.send(Cmd::Toggle);
        }
        let name = self.device_name(dev);
        self.connect.routes.insert(dev.to_string(), Route { on: false, playing, title });
        self.toast(tf!("Ora suona su \"{name}\""; name = name));
    }

    fn remote_command(&mut self, cmd: Command) {
        match cmd {
            Command::Toggle => self.player.send(Cmd::Toggle),
            Command::Next => self.skip(Cmd::Next),
            Command::Prev => self.skip(Cmd::Prev),
            Command::Seek(ms) => self.player.send(Cmd::Seek(ms)),
            Command::Volume(v) => {
                self.player.send(Cmd::Volume(v));
                self.settings.volume = v;
                self.np().set_volume(v);
                self.connect.volume_dirty = Some(Instant::now());
            }
            Command::Shuffle(on) => {
                let cur = self.player.queue().shuffle;
                if on && cur == ShuffleMode::Off {
                    self.player.send(Cmd::Shuffle(true));
                } else if !on && cur != ShuffleMode::Off {
                    self.player.send(Cmd::Shuffle(false));
                }
            }
            Command::Repeat(m) => self.player.send(Cmd::Repeat(match m.as_str() {
                "all" => Repeat::All,
                "one" => Repeat::One,
                _ => Repeat::Off,
            })),
            Command::Jump(i, id) => {
                // L'ID deve coincidere: la coda può essere cambiata mentre il telefono toccava.
                let q = self.player.queue();
                let same = |t: &Track| t.id == id || (crate::personal::is_personal(&t.id) && proto::queue_placeholder(&t.id) == id);
                if q.items.get(i as usize).is_some_and(|x| same(&x.track)) {
                    self.skip(Cmd::Jump(i as usize));
                }
            }
            Command::Add { tracks, next } => {
                let list: Vec<Track> = tracks.iter().map(track_of).collect();
                self.player.send(Cmd::Enqueue(list, next));
            }
            Command::Pull => {}
            Command::Play { tracks, start, pos, src } => {
                let list: Vec<Track> = tracks.iter().map(track_of).collect();
                let start = (start as usize).min(list.len().saturating_sub(1));
                let source = if src.trim().is_empty() { tr("Dal telefono").to_string() } else { src };
                self.play_tracks(&list, start, &source, false, false);
                self.connect.pending_seek = (pos > 1500).then(|| (list[start].id.clone(), pos, Instant::now()));
            }
        }
    }

    fn remote_sync(&mut self, dev: &str, name: &str, phone: &Snapshot, bid: &str, v: u8) -> Result<(Snapshot, u64, String), String> {
        let Some(c) = self.connect.c.clone() else { return Err("off".into()) };
        let dir = c.dir();
        let pc = self.lib.sync_snapshot(v);
        let base = store::base_for(&dir, dev, bid);
        let merged = merge::merge3(base.as_ref(), &pc, phone);
        proto::check_snapshot(&merged, v).map_err(|e| {
            crate::diag::log(format!("Connect: unione con \"{name}\" oltre i limiti ({e})"));
            "limiti".to_string()
        })?;
        let changed = self.lib.apply_sync(&merged, v);
        let post = self.lib.sync_snapshot(v);
        let new_bid = hex(&random::<16>());
        store::save_base(&dir, dev, &new_bid, &post, bid);
        let g = self.lib.sync_gen();
        c.set_library_gen(g);
        crate::diag::log(format!(
            "Connect: sincronizzato \"{name}\" ({} playlist, {} preferiti{}{})",
            post.playlists.len(),
            post.favs.len(),
            if base.is_some() { "" } else { ", senza base" },
            if changed { ", libreria del PC cambiata" } else { "" }
        ));
        if changed {
            self.toast(tf!("Libreria sincronizzata con \"{name}\""; name = name));
            self.render();
        }
        Ok((post, g, new_bid))
    }

    /// Ogni 200 ms (dal timer del player).
    pub fn connect_tick(&mut self) {
        // Volume cambiato (dall'app o da un telefono): si salva un secondo dopo l'ultimo ritocco.
        if let Some(at) = self.connect.volume_dirty {
            if at.elapsed() >= Duration::from_secs(1) {
                self.connect.volume_dirty = None;
                if let Err(e) = self.settings.save_to(&crate::settings::Settings::path()) {
                    crate::diag::log(format!("UI: volume non salvato: {e}"));
                }
            }
        }
        let phones = self.connect.c.as_ref().map_or(0, |c| c.connected());
        let connected = self.cast.session.is_some() || phones > 0;
        if self.np().get_connected() != connected {
            self.np().set_connected(connected);
        }
        let Some(c) = self.connect.c.clone() else { return };
        c.set_library_gen(self.lib.sync_gen());
        if matches!(self.dialog, Some(Dialog::Pair)) {
            match c.pairing() {
                Some(p) if p.left_secs != self.connect.shown_left => {
                    self.connect.shown_left = p.left_secs;
                    self.show_dialog();
                }
                Some(_) => {}
                None => {
                    self.close_dialog();
                    self.toast(tr("PIN scaduto: riprova da Impostazioni › Connect"));
                    if self.connect_page_open() {
                        self.render();
                    }
                }
            }
        }
        let s = self.player.status();
        if let Some((id, pos, at)) = self.connect.pending_seek.clone() {
            if at.elapsed() > Duration::from_secs(20) {
                self.connect.pending_seek = None;
            } else if s.video_id == id && s.state == PlayState::Playing && s.duration_ms > 0 {
                self.connect.pending_seek = None;
                self.player.send(Cmd::Seek(pos.min(s.duration_ms.saturating_sub(1000))));
            }
        }
        if phones == 0 {
            return;
        }
        let q = &self.now.queue;
        let cur = q.current_track();
        let (from, to) = match q.current {
            Some(i) => {
                let from = i.saturating_sub(QUEUE_BEFORE);
                (from, (from + QUEUE_WINDOW).min(q.items.len()))
            }
            None => (0, QUEUE_WINDOW.min(q.items.len())),
        };
        let st = State {
            id: cur.filter(|t| !crate::personal::is_personal(&t.id)).map(|t| t.id.clone()).unwrap_or_default(),
            title: cur.map(|t| proto::clean(&t.title, 300)).unwrap_or_default(),
            artists: cur.map(|t| proto::clean(&t.artists, 300)).unwrap_or_default(),
            thumb: cur.map(|t| proto::safe_url(&t.high_thumb())).unwrap_or_default(),
            dur: s.duration_ms,
            pos: s.position_ms.min(s.duration_ms.max(s.position_ms)),
            playing: s.state == PlayState::Playing,
            loading: s.state == PlayState::Loading,
            vol: self.settings.volume.clamp(0.0, 1.0),
            shuffle: q.shuffle != ShuffleMode::Off,
            repeat: match q.repeat {
                Repeat::Off => "off",
                Repeat::All => "all",
                Repeat::One => "one",
            }
            .into(),
            src: proto::clean(&q.source, 100),
            queue: q.items[from..to].iter().map(|x| queue_track(&x.track)).collect(),
            qoff: from as u32,
            qlen: q.items.len() as u32,
            cur: q.current.map(|i| i as i64).unwrap_or(-1),
        };
        c.push_state(&st);
    }

    pub fn connect_key(&mut self, k: &str, j: usize) {
        let Some(c) = self.connect.c.clone() else {
            self.toast(tr("Connect non è disponibile su questo PC (vedi il registro)"));
            return;
        };
        match k {
            "connect-on" => {
                c.set_enabled(true);
                self.toast(tr("Connect acceso"));
            }
            "connect-off" => {
                c.set_enabled(false);
                self.toast(tr("Connect spento: porta chiusa"));
            }
            "connect-pair" => {
                if c.start_pairing().is_some() {
                    self.connect.shown_left = 0;
                    self.open_dialog(Dialog::Pair);
                } else {
                    self.toast(tr("Accendi Connect per abbinare un telefono"));
                }
            }
            "connect-remove" => {
                if let Some(d) = c.devices().get(j) {
                    c.unpair(&d.id);
                    self.toast(tf!("\"{}\" rimosso: dovrà riabbinarsi", d.name));
                }
            }
            _ => {}
        }
        self.render();
    }

    pub fn cancel_pairing_if_open(&mut self) {
        if let Some(c) = &self.connect.c {
            if c.pairing().is_some() {
                c.cancel_pairing();
            }
        }
    }

    /// Titolo e testo della finestra del PIN.
    pub fn pair_dialog_text(&self) -> (String, String) {
        let Some(c) = &self.connect.c else { return (tr("Connect non disponibile").into(), String::new()) };
        match c.pairing() {
            Some(p) => (
                format!("PIN  {}  {}", &p.pin[..3], &p.pin[3..]),
                tf!(
                    "Sul telefono apri Hybris, tocca l'icona dei dispositivi nel player e scegli \"{}\", poi scrivi questo PIN.\nScade tra {} s · tentativi rimasti: {}",
                    c.name(),
                    p.left_secs,
                    p.attempts_left
                ),
            ),
            None => (tr("PIN scaduto").into(), tr("Riprova da Impostazioni › Connect.").into()),
        }
    }

    pub fn connect_page_rows(&self) -> ConnectRows {
        if crate::diag::shots() {
            let enabled = self.connect.shot_enabled;
            return ConnectRows {
                available: true, enabled, port: crate::connect::server::PORT,
                name: "PC-Studio-Hybris".into(), connected: usize::from(enabled),
                fingerprint: "DEMO 1234 DEMO 5678 DEMO 1234 DEMO 5678".into(),
                address: Some("192.0.2.10".into()),
                devices: if enabled { vec![
                    ("Telefono di prova con un nome molto lungo per la verifica delle righe".into(), tr("Collegato ora").into()),
                    ("Pixel".into(), tf!("Visto il {}", "23/12/2026")),
                ] } else { vec![] },
            };
        }
        let Some(c) = &self.connect.c else {
            return ConnectRows { available: false, ..Default::default() };
        };
        let fp = hex(&c.fingerprint());
        ConnectRows {
            available: true,
            enabled: c.enabled(),
            port: c.port(),
            name: c.name(),
            connected: c.connected(),
            fingerprint: fp.as_bytes().chunks(4).take(8).map(|b| String::from_utf8_lossy(b).to_string()).collect::<Vec<_>>().join(" "),
            address: local_address(),
            devices: c.devices().into_iter().map(|d| (d.name.clone(), if c.is_connected(&d.id) { tr("Collegato ora").to_string() } else { tf!("Visto il {}", when(d.last_seen)) })).collect(),
        }
    }
}

#[derive(Default)]
pub(crate) struct ConnectRows {
    pub available: bool,
    pub enabled: bool,
    pub port: u16,
    pub name: String,
    pub connected: usize,
    pub fingerprint: String,
    pub devices: Vec<(String, String)>,
    /// Indirizzo del PC sulla rete di casa, da scrivere a mano sul telefono se la ricerca non va.
    pub address: Option<String>,
}

/// IP del PC sulla rete locale: la scheda che userebbe per uscire. Un socket UDP "collegato"
/// non manda nessun pacchetto; serve solo a farsi dire da Windows quale indirizzo userebbe.
fn local_address() -> Option<String> {
    let s = std::net::UdpSocket::bind("0.0.0.0:0").ok()?;
    s.connect("10.255.255.255:9").ok()?;
    let ip = s.local_addr().ok()?.ip();
    (crate::connect::server::allowed_ip(ip) && !ip.is_loopback() && !ip.is_unspecified()).then(|| ip.to_string())
}
