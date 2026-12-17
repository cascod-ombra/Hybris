//! Chromecast (gratis per tutti): la coda del PC suona su una TV, una cassa o un Chromecast in
//! rete. Il player del PC resta il "capo" (coda, statistiche, testi) ma suona muto; il
//! dispositivo legge lo stesso brano dal PC (`net::Server`). Stesso schema di Android
//! (`CastBridge.kt`); la logica di inseguimento sta in `gui/cast.rs`.

pub mod net;
pub mod proto;

use crate::extractor::Extractor;
use crate::extractor::AudioQuality;
use crate::queue::Track;
use net::{Channel, Event, Server, Source};
use serde_json::json;
use std::collections::BTreeMap;
use std::net::IpAddr;
use std::sync::atomic::{AtomicBool, AtomicI64, AtomicU64, Ordering};
use std::sync::mpsc::{RecvTimeoutError, Sender};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

#[derive(Clone, Debug, PartialEq)]
pub struct Device {
    /// Nome dell'istanza mDNS, o "ip:<indirizzo>" se aggiunto a mano.
    pub id: String,
    pub name: String,
    pub host: String,
    pub port: u16,
    pub manual: bool,
}

impl Device {
    pub fn manual(text: &str) -> Option<Device> {
        let (host, port) = proto::parse_address(text)?;
        let label = if port == proto::PORT { host.clone() } else { format!("{host}:{port}") };
        Some(Device { id: format!("ip:{label}"), name: label, host, port, manual: true })
    }
}

#[derive(Clone, Debug, Default, PartialEq)]
pub enum Phase {
    #[default]
    Connecting,
    On,
    /// Finito da solo (errore, TV spenta, app chiusa sulla TV): il motivo per chi ascolta.
    Failed(String),
}

/// Quello che il dispositivo ha detto per ultimo.
#[derive(Clone, Debug)]
pub struct Remote {
    pub phase: Phase,
    pub state: String,
    pub idle_reason: String,
    pub time_ms: u64,
    pub at: Instant,
    pub url: String,
    pub loaded_url: String,
}

struct Inner {
    remote: Mutex<Remote>,
    out: Mutex<Option<Sender<Vec<u8>>>>,
    transport: Mutex<Option<String>>,
    app_session: Mutex<Option<String>>,
    media_session: AtomicI64,
    server: Mutex<Option<Arc<Server>>>,
    local_ip: Mutex<Option<IpAddr>>,
    close: AtomicBool,
    req: AtomicI64,
    /// Cresce a ogni LOAD: un LOAD preparato in ritardo non scavalca uno più nuovo.
    load_gen: AtomicU64,
}

impl Inner {
    fn send(&self, dst: &str, ns: &str, payload: serde_json::Value) {
        if let Some(tx) = self.out.lock().unwrap().as_ref() {
            let m = proto::Message { source: proto::SENDER.into(), destination: dst.into(), namespace: ns.into(), payload: payload.to_string() };
            let _ = tx.send(proto::frame(&m));
        }
    }

    fn next_id(&self) -> i64 {
        self.req.fetch_add(1, Ordering::Relaxed) + 1
    }

    fn fail(&self, why: String) {
        let mut r = self.remote.lock().unwrap();
        if !matches!(r.phase, Phase::Failed(_)) {
            r.phase = Phase::Failed(why);
        }
    }
}

/// Trasmissione verso un dispositivo. Finisce con `stop` o quando cade l'oggetto.
pub struct Session {
    pub device: Device,
    inner: Arc<Inner>,
    ex: Arc<Extractor>,
    quality: AudioQuality,
}

impl Session {
    pub fn start(device: Device, ex: Arc<Extractor>, quality: AudioQuality) -> Session {
        let inner = Arc::new(Inner {
            remote: Mutex::new(Remote { phase: Phase::Connecting, state: String::new(), idle_reason: String::new(), time_ms: 0, at: Instant::now(), url: String::new(), loaded_url: String::new() }),
            out: Mutex::new(None),
            transport: Mutex::new(None),
            app_session: Mutex::new(None),
            media_session: AtomicI64::new(-1),
            server: Mutex::new(None),
            local_ip: Mutex::new(None),
            close: AtomicBool::new(false),
            req: AtomicI64::new(0),
            load_gen: AtomicU64::new(0),
        });
        let (i, d) = (inner.clone(), device.clone());
        let _ = thread::Builder::new().name("hybris-cast-session".into()).spawn(move || run(i, d));
        Session { device, inner, ex, quality }
    }

    pub fn remote(&self) -> Remote {
        self.inner.remote.lock().unwrap().clone()
    }

    /// Fa suonare `t` sul dispositivo da `start_ms`. La sorgente si prepara in sottofondo
    /// (per YouTube serve risolvere il flusso).
    pub fn load(&self, t: &Track, start_ms: u64, autoplay: bool, speed: f32) {
        let ticket = self.inner.load_gen.fetch_add(1, Ordering::Relaxed) + 1;
        self.inner.media_session.store(-1, Ordering::Relaxed);
        let (inner, ex, q, t) = (self.inner.clone(), self.ex.clone(), self.quality, t.clone());
        let _ = thread::Builder::new().name("hybris-cast-load".into()).spawn(move || {
            let src = source_for(&t.id, &ex, q);
            if inner.load_gen.load(Ordering::Relaxed) != ticket {
                return;
            }
            let (source, mime) = match src {
                Ok(s) => s,
                Err(e) => {
                    crate::diag::log(format!("Chromecast: {} non si può mandare: {e}", t.id));
                    inner.fail(tf!("brano non disponibile: {e}"; e = e));
                    return;
                }
            };
            let (Some(server), Some(ip), Some(transport)) = (inner.server.lock().unwrap().clone(), *inner.local_ip.lock().unwrap(), inner.transport.lock().unwrap().clone()) else { return };
            let host = match test_host() {
                Some(h) => h,
                None => match ip {
                    IpAddr::V4(v) => v.to_string(),
                    IpAddr::V6(v) => format!("[{v}]"),
                },
            };
            let url = format!("http://{host}:{}{}", server.port(), server.publish(source, mime));
            inner.remote.lock().unwrap().loaded_url = url.clone();
            let mut md = json!({ "metadataType": 3, "title": t.title, "artist": t.artists });
            if t.thumbnail.starts_with("http") {
                md["images"] = json!([{ "url": t.thumbnail }]);
            }
            let mut load = json!({
                "type": "LOAD", "requestId": inner.next_id(), "autoplay": autoplay, "currentTime": start_ms as f64 / 1000.0,
                "media": { "contentId": url, "contentType": mime, "streamType": "BUFFERED", "metadata": md }
            });
            if (speed - 1.0).abs() > 0.01 {
                load["playbackRate"] = json!(speed);
            }
            crate::diag::log(format!("Chromecast: LOAD {} ({mime}) da {:.1} s", t.id, start_ms as f64 / 1000.0));
            inner.send(&transport, proto::NS_MEDIA, load);
        });
    }

    /// PLAY, PAUSE, SEEK (con `currentTime`), SET_PLAYBACK_RATE: solo a brano caricato.
    pub fn media(&self, kind: &str, extra: serde_json::Value) {
        let s = self.inner.media_session.load(Ordering::Relaxed);
        let Some(t) = self.inner.transport.lock().unwrap().clone() else { return };
        if s < 0 {
            return;
        }
        let mut p = json!({ "type": kind, "requestId": self.inner.next_id(), "mediaSessionId": s });
        if let (Some(o), Some(e)) = (p.as_object_mut(), extra.as_object()) {
            o.extend(e.clone());
        }
        self.inner.send(&t, proto::NS_MEDIA, p);
    }

    /// Ferma l'app sulla TV e chiude il collegamento.
    pub fn stop(&self) {
        if let Some(s) = self.inner.app_session.lock().unwrap().clone() {
            self.inner.send(proto::RECEIVER, proto::NS_RECEIVER, json!({ "type": "STOP", "requestId": self.inner.next_id(), "sessionId": s }));
        }
        self.inner.close.store(true, Ordering::Relaxed);
    }
}

impl Drop for Session {
    fn drop(&mut self) {
        self.inner.close.store(true, Ordering::Relaxed);
    }
}

/// Prove con l'emulatore Google TV: la TV vede il PC come 10.0.2.2, non col suo indirizzo vero.
fn test_host() -> Option<String> {
    std::env::var("HYBRIS_CAST_HOST").ok().filter(|h| !h.trim().is_empty())
}

fn source_for(id: &str, ex: &Arc<Extractor>, q: AudioQuality) -> Result<(Source, &'static str), String> {
    if crate::personal::is_personal(id) {
        let p = crate::personal::path_for(id).ok_or_else(|| crate::i18n::tr("il file non è su questo PC").to_string())?;
        let mime = net::file_mime(&p).unwrap_or("audio/mpeg");
        return Ok((Source::File(p), mime));
    }
    if let Some(l) = crate::store::find(id, q) {
        let mime = net::file_mime(&l.path).unwrap_or(if l.opus { "audio/webm" } else { "audio/mp4" });
        return Ok((Source::File(l.path), mime));
    }
    // La TV non sa chiedere un altro URL: prima di mandarglielo si controlla che il server audio lo
    // accetti fino in fondo, e se lo rifiuta si rinnova la sessione o si cambia client.
    let mut attempt = 0;
    let r = loop {
        let r = ex.resolve(id, q).map_err(|e| e.to_string())?;
        attempt += 1;
        if attempt < crate::extractor::MAX_REJECTIONS && net::stream_rejected(&r.format.url, r.format.content_length) {
            ex.on_stream_rejected(id, &r.format.url, r.resolved_at);
            continue;
        }
        break r;
    };
    let mime = if r.format.is_opus() { "audio/webm" } else { "audio/mp4" };
    Ok((Source::Stream { url: r.format.url, len: r.format.content_length }, mime))
}

fn run(inner: Arc<Inner>, d: Device) {
    let (tx, rx) = std::sync::mpsc::channel::<Event>();
    let channel = match Channel::open(&d.host, d.port, tx) {
        Ok(c) => c,
        Err(e) => {
            crate::diag::log(format!("Chromecast: {}:{} non raggiungibile: {e}", d.host, d.port));
            inner.fail(crate::i18n::tr("non raggiungibile: è acceso e nella stessa rete?").into());
            return;
        }
    };
    *inner.local_ip.lock().unwrap() = Some(channel.local_ip);
    *inner.out.lock().unwrap() = Some(channel.sender());
    inner.send(proto::RECEIVER, proto::NS_CONNECTION, json!({ "type": "CONNECT" }));
    inner.send(proto::RECEIVER, proto::NS_RECEIVER, json!({ "type": "LAUNCH", "appId": proto::DEFAULT_RECEIVER, "requestId": inner.next_id() }));
    let started = Instant::now();
    let mut last_poll = Instant::now();
    loop {
        if inner.close.load(Ordering::Relaxed) {
            channel.close();
            return;
        }
        if inner.transport.lock().unwrap().is_none() && started.elapsed() > Duration::from_secs(20) {
            inner.fail(crate::i18n::tr("il dispositivo non risponde").into());
            channel.close();
            return;
        }
        // Stato del brano ogni 5 s: serve a tenere la barra del PC allineata a quello che si sente.
        if last_poll.elapsed() >= Duration::from_secs(5) {
            last_poll = Instant::now();
            let s = inner.media_session.load(Ordering::Relaxed);
            if let (Some(t), true) = (inner.transport.lock().unwrap().clone(), s >= 0) {
                inner.send(&t, proto::NS_MEDIA, json!({ "type": "GET_STATUS", "requestId": inner.next_id(), "mediaSessionId": s }));
            }
        }
        let ev = match rx.recv_timeout(Duration::from_millis(200)) {
            Ok(e) => e,
            Err(RecvTimeoutError::Timeout) => continue,
            Err(RecvTimeoutError::Disconnected) => return,
        };
        match ev {
            Event::Closed(why) => {
                if !inner.close.load(Ordering::Relaxed) {
                    crate::diag::log(format!("Chromecast: collegamento chiuso ({why})"));
                    inner.fail(crate::i18n::tr("collegamento perso").into());
                }
                return;
            }
            Event::Message(m, j) => on_message(&inner, &m, &j),
        }
    }
}

fn on_message(inner: &Inner, m: &proto::Message, j: &serde_json::Value) {
    let kind = j["type"].as_str().unwrap_or("");
    match (m.namespace.as_str(), kind) {
        (proto::NS_RECEIVER, "RECEIVER_STATUS") => {
            let apps = j["status"]["applications"].as_array().cloned().unwrap_or_default();
            let ours = apps.iter().find(|a| a["appId"] == proto::DEFAULT_RECEIVER);
            let Some(t) = ours.and_then(|a| a["transportId"].as_str()).map(str::to_string) else {
                if inner.transport.lock().unwrap().is_some() {
                    inner.fail(crate::i18n::tr("sulla TV è partita un'altra app").into());
                }
                return;
            };
            if inner.transport.lock().unwrap().as_deref() == Some(t.as_str()) {
                return;
            }
            *inner.app_session.lock().unwrap() = ours.and_then(|a| a["sessionId"].as_str()).map(str::to_string);
            *inner.transport.lock().unwrap() = Some(t.clone());
            inner.send(&t, proto::NS_CONNECTION, json!({ "type": "CONNECT" }));
            match Server::start() {
                Ok(s) => *inner.server.lock().unwrap() = Some(Arc::new(s)),
                Err(e) => {
                    crate::diag::log(format!("Chromecast: server dei brani non partito: {e}"));
                    inner.fail(crate::i18n::tr("il PC non riesce a offrire i brani in rete").into());
                    return;
                }
            }
            let mut r = inner.remote.lock().unwrap();
            if r.phase == Phase::Connecting {
                r.phase = Phase::On;
            }
        }
        (proto::NS_CONNECTION, "CLOSE") => {
            if inner.transport.lock().unwrap().as_deref() == Some(m.source.as_str()) {
                inner.fail(crate::i18n::tr("chiusa sulla TV").into());
            }
        }
        (proto::NS_MEDIA, "LOAD_FAILED") => inner.fail(crate::i18n::tr("il dispositivo non riesce a suonare questo brano").into()),
        (proto::NS_MEDIA, "MEDIA_STATUS") => {
            let Some(st) = j["status"].as_array().and_then(|a| a.first()) else { return };
            if let Some(s) = st["mediaSessionId"].as_i64() {
                inner.media_session.store(s, Ordering::Relaxed);
            }
            let mut r = inner.remote.lock().unwrap();
            if let Some(s) = st["playerState"].as_str() {
                r.state = s.to_string();
            }
            r.idle_reason = st["idleReason"].as_str().unwrap_or("").to_string();
            if let Some(u) = st["media"]["contentId"].as_str() {
                r.url = u.to_string();
            }
            if let Some(t) = st["currentTime"].as_f64() {
                r.time_ms = (t * 1000.0) as u64;
                r.at = Instant::now();
            }
        }
        _ => {}
    }
}

// ------------------------------------------------------------------ Ricerca in rete e indirizzi a mano

/// Cerca `_googlecast._tcp` mentre la finestra dei dispositivi è aperta.
pub struct Discovery {
    daemon: mdns_sd::ServiceDaemon,
    found: Arc<Mutex<BTreeMap<String, Device>>>,
    pub version: Arc<AtomicU64>,
}

impl Discovery {
    pub fn start() -> Option<Discovery> {
        let daemon = mdns_sd::ServiceDaemon::new().ok()?;
        let rx = daemon.browse("_googlecast._tcp.local.").ok()?;
        let found: Arc<Mutex<BTreeMap<String, Device>>> = Arc::default();
        let version = Arc::new(AtomicU64::new(0));
        let (f, v) = (found.clone(), version.clone());
        let _ = thread::Builder::new().name("hybris-cast-mdns".into()).spawn(move || {
            while let Ok(ev) = rx.recv() {
                match ev {
                    mdns_sd::ServiceEvent::ServiceResolved(s) => {
                        let Some(ip) = s.get_addresses_v4().into_iter().next() else { continue };
                        let full = s.get_fullname().to_string();
                        let name = s.get_property_val_str("fn").map(|n| n.trim().chars().take(60).collect::<String>()).filter(|n| !n.is_empty()).unwrap_or_else(|| full.split('-').next().unwrap_or("Chromecast").to_string());
                        f.lock().unwrap().insert(full.clone(), Device { id: full, name, host: ip.to_string(), port: s.get_port(), manual: false });
                        v.fetch_add(1, Ordering::Relaxed);
                    }
                    mdns_sd::ServiceEvent::ServiceRemoved(_, full) => {
                        if f.lock().unwrap().remove(&full).is_some() {
                            v.fetch_add(1, Ordering::Relaxed);
                        }
                    }
                    mdns_sd::ServiceEvent::SearchStopped(_) => break,
                    _ => {}
                }
            }
        });
        Some(Discovery { daemon, found, version })
    }

    pub fn devices(&self) -> Vec<Device> {
        let mut v: Vec<Device> = self.found.lock().unwrap().values().cloned().collect();
        v.sort_by_key(|d| d.name.to_lowercase());
        v
    }
}

impl Drop for Discovery {
    fn drop(&mut self) {
        let _ = self.daemon.shutdown();
    }
}

fn manual_path() -> std::path::PathBuf {
    crate::settings::Settings::path().with_file_name("cast_devices.txt")
}

pub fn load_manual() -> Vec<Device> {
    std::fs::read_to_string(manual_path()).unwrap_or_default().lines().filter_map(Device::manual).collect()
}

pub fn save_manual(list: &[Device]) {
    let text: String = list.iter().map(|d| format!("{}\n", d.name)).collect();
    if let Err(e) = std::fs::write(manual_path(), text) {
        crate::diag::log(format!("Chromecast: dispositivi a mano non salvati: {e}"));
    }
}
