//! Server di Connect: WebSocket dentro TLS (WSS) sulla rete locale.
//!
//! Regole di sicurezza:
//! - solo indirizzi privati, di loopback o link-local; niente richieste dei browser (Origin);
//! - prima dell'autenticazione: messaggi da 4 KB al massimo, 5 secondi per presentarsi, al
//!   massimo 4 connessioni in attesa; il primo messaggio deve essere `auth` o `pair1`;
//! - abbinamento con PIN (SPAKE2, spake2.rs): il PIN vale 60 secondi e 3 tentativi in tutto,
//!   poi va rifatto dal PC; un solo abbinamento alla volta;
//! - token da 256 bit; sul PC resta solo la sua impronta SHA-256;
//! - 5 errori dallo stesso indirizzo in 10 minuti (token sbagliato, PIN sbagliato, messaggio
//!   malformato) bloccano quell'indirizzo per 10 minuti;
//! - JSON letto in modo rigido (proto.rs); un messaggio sbagliato chiude la connessione;
//! - con Connect spento la porta è chiusa e il PC non si annuncia.

use std::collections::HashMap;
use std::io::{self, Read, Write};
use std::net::{IpAddr, SocketAddr, TcpListener, TcpStream};
use std::path::{Path, PathBuf};
use std::sync::atomic::{AtomicBool, AtomicU16, AtomicU64, AtomicUsize, Ordering};
use std::sync::{Arc, Mutex, mpsc};
use std::time::{Duration, Instant};

use num_bigint::BigUint;
use tungstenite::protocol::WebSocketConfig;
use tungstenite::{HandshakeError, Message, WebSocket};

use super::crypto::{ct_eq, hex, random, unhex};
use super::mdns::Advertiser;
use super::proto::{self, ClientMsg, ServerMsg, Snapshot, State, WTrack};
use super::spake2;
use super::store::{self, Identity, Store};
use crate::i18n::tr;

pub const PORT: u16 = 47123;
pub const PATH: &str = "/hybris";
pub const PIN_TTL: Duration = Duration::from_secs(60);
pub const PIN_TRIES: u8 = 3;
const AUTH_DEADLINE: Duration = Duration::from_secs(5);
const PAIR3_DEADLINE: Duration = Duration::from_secs(15);
const IDLE: Duration = Duration::from_secs(45);
const TICK: Duration = Duration::from_millis(200);
const SYNC_WAIT: Duration = Duration::from_secs(30);
const MAX_SESSIONS: usize = 8;
const MAX_PENDING: usize = 4;
const BAN_FAILS: usize = 5;
const BAN_WINDOW: Duration = Duration::from_secs(600);
const BAN_TIME: Duration = Duration::from_secs(600);
/// Messaggi al secondo oltre i quali la connessione si chiude (un telefono ne manda pochi).
const MAX_RATE: u32 = 60;
/// Spostamento della posizione oltre il quale si rimanda lo stato anche se non è cambiato altro.
const POS_DRIFT_MS: i64 = 1500;

#[derive(Debug, Clone, PartialEq)]
pub enum Command {
    Toggle,
    Next,
    Prev,
    Seek(u64),
    Volume(f32),
    Shuffle(bool),
    Repeat(String),
    Jump(u32, String),
    Play { tracks: Vec<WTrack>, start: u32, pos: u64, src: String },
    Add { tracks: Vec<WTrack>, next: bool },
    /// Il telefono riprende la musica: il PC gliela passa (`Connect::send_to`) e si ferma.
    Pull,
}

pub enum Request {
    Command { dev: String, cmd: Command },
    /// Libreria del telefono da unire a quella del PC; la risposta è il risultato e la nuova
    /// generazione della libreria.
    Sync { dev: String, name: String, snap: Snapshot, bid: String, v: u8, reply: mpsc::Sender<Result<(Snapshot, u64, String), String>> },
    Paired { dev: String, name: String },
    /// Dove suona il telefono (vedi `ClientMsg::Route`).
    Route { dev: String, on: bool, playing: bool, title: String },
    /// Telefoni collegati, abbinamento o accensione cambiati: ridisegnare la pagina.
    Status,
}

pub type Handler = Box<dyn Fn(Request) + Send + Sync>;

#[derive(Clone, Debug, PartialEq)]
pub struct PairingInfo {
    pub pin: String,
    pub left_secs: u64,
    pub attempts_left: u8,
}

struct Pairing {
    pin: String,
    w: BigUint,
    until: Instant,
    attempts: u8,
    busy: bool,
}

#[derive(Default)]
struct Pushed {
    version: u64,
    json: String,
    last: Option<(State, Instant)>,
}

#[derive(Default)]
struct Bans {
    fails: HashMap<IpAddr, Vec<Instant>>,
    until: HashMap<IpAddr, Instant>,
}

type Advert = (String, u16, Option<String>);

fn advertiser_loop(rx: mpsc::Receiver<Option<Advert>>) {
    let mut cur: Option<Advert> = None;
    let mut adv: Option<Advertiser> = None;
    while let Ok(mut want) = rx.recv() {
        while let Ok(w) = rx.try_recv() {
            want = w;
        }
        if want == cur {
            continue;
        }
        adv = None; // toglie l'annuncio vecchio prima di farne un altro
        if let Some((id, port, name)) = &want {
            match Advertiser::start(id, *port, name.as_deref()) {
                Ok(a) => adv = Some(a),
                Err(e) => crate::diag::log(format!("Connect: annuncio mDNS non riuscito ({e})")),
            }
        }
        cur = want;
    }
    drop(adv);
}

struct Shared {
    dir: PathBuf,
    name: String,
    fingerprint: [u8; 32],
    tls: Arc<rustls::ServerConfig>,
    store: Mutex<Store>,
    pairing: Mutex<Option<Pairing>>,
    pushed: Mutex<Pushed>,
    library_gen: AtomicU64,
    /// Telefono → numero della sua connessione attiva (una sola per telefono).
    live: Mutex<HashMap<String, u64>>,
    serial: AtomicU64,
    pending: AtomicUsize,
    bans: Mutex<Bans>,
    enabled: AtomicBool,
    port: AtomicU16,
    wanted_port: u16,
    /// Annuncio voluto (ID, porta, nome durante l'abbinamento); lo applica un thread suo, così
    /// avviarlo o toglierlo non blocca mai l'interfaccia.
    adv_tx: Mutex<mpsc::Sender<Option<Advert>>>,
    advertise: bool,
    handler: Handler,
    /// Messaggi del PC in attesa per un telefono (li manda la sua connessione al giro dopo).
    outbox: Mutex<HashMap<String, Vec<String>>>,
}

#[derive(Clone)]
pub struct Connect {
    sh: Arc<Shared>,
}

/// Lo stream TCP con le letture a tempo: su Windows un timeout arriva come TimedOut, ma rustls e
/// tungstenite riprendono solo dopo WouldBlock.
struct Sock(TcpStream);

impl Read for Sock {
    fn read(&mut self, b: &mut [u8]) -> io::Result<usize> {
        match self.0.read(b) {
            Err(e) if e.kind() == io::ErrorKind::TimedOut => Err(io::ErrorKind::WouldBlock.into()),
            r => r,
        }
    }
}

impl Write for Sock {
    fn write(&mut self, b: &[u8]) -> io::Result<usize> {
        self.0.write(b)
    }
    fn flush(&mut self) -> io::Result<()> {
        self.0.flush()
    }
}

type Tls = rustls::StreamOwned<rustls::ServerConnection, Sock>;
type Ws = WebSocket<Tls>;

pub fn allowed_ip(ip: IpAddr) -> bool {
    match ip {
        IpAddr::V4(v) => v.is_private() || v.is_loopback() || v.is_link_local(),
        IpAddr::V6(v) => {
            if let Some(v4) = v.to_ipv4_mapped() {
                return allowed_ip(IpAddr::V4(v4));
            }
            let s = v.segments()[0];
            v.is_loopback() || (s & 0xffc0) == 0xfe80 || (s & 0xfe00) == 0xfc00
        }
    }
}

fn tls_config(id: &Identity) -> Result<rustls::ServerConfig, String> {
    use rustls::pki_types::{CertificateDer, PrivateKeyDer, PrivatePkcs8KeyDer};
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let mut cfg = rustls::ServerConfig::builder_with_provider(provider)
        .with_protocol_versions(&[&rustls::version::TLS13, &rustls::version::TLS12])
        .map_err(|e| e.to_string())?
        .with_no_client_auth()
        .with_single_cert(vec![CertificateDer::from(id.cert_der.clone())], PrivateKeyDer::Pkcs8(PrivatePkcs8KeyDer::from(id.key_der.clone())))
        .map_err(|e| e.to_string())?;
    // Niente ripresa di sessione: ogni connessione rifà l'handshake completo.
    cfg.session_storage = Arc::new(rustls::server::NoServerSessionStorage {});
    cfg.send_tls13_tickets = 0;
    Ok(cfg)
}

fn ws_limits(max: usize) -> WebSocketConfig {
    let mut c = WebSocketConfig::default();
    c.max_message_size = Some(max);
    c.max_frame_size = Some(max);
    c
}

/// PIN da 6 cifre uniforme (senza lo sbilanciamento del modulo).
fn new_pin() -> String {
    loop {
        let r = u32::from_be_bytes(random::<4>());
        if r < 4_294_000_000 {
            return format!("{:06}", r % 1_000_000);
        }
    }
}

fn now_ms() -> i64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}

pub(crate) fn pc_name() -> String {
    let n: String = std::env::var("COMPUTERNAME").unwrap_or_default().chars().filter(|c| !c.is_control()).take(40).collect();
    if n.trim().is_empty() { "PC".into() } else { n }
}

impl Connect {
    pub fn start(dir: &Path, enabled_default: Option<bool>, handler: Handler) -> Result<Connect, String> {
        Self::start_on(dir, PORT, enabled_default, true, handler)
    }

    /// `advertise` falso solo nei test (niente annunci mDNS veri).
    pub fn start_on(dir: &Path, port: u16, enabled_default: Option<bool>, advertise: bool, handler: Handler) -> Result<Connect, String> {
        let id = store::identity(dir)?;
        let tls = Arc::new(tls_config(&id)?);
        let mut st = Store::load(dir);
        if let Some(e) = enabled_default {
            st.enabled = e;
        }
        let enabled = st.enabled;
        let (adv_tx, adv_rx) = mpsc::channel();
        if advertise {
            std::thread::Builder::new().name("connect-mdns".into()).spawn(move || advertiser_loop(adv_rx)).map_err(|e| e.to_string())?;
        }
        let sh = Arc::new(Shared {
            dir: dir.to_path_buf(),
            name: pc_name(),
            fingerprint: id.fingerprint,
            tls,
            store: Mutex::new(st),
            pairing: Mutex::new(None),
            pushed: Mutex::new(Pushed::default()),
            library_gen: AtomicU64::new(0),
            live: Mutex::new(HashMap::new()),
            serial: AtomicU64::new(0),
            pending: AtomicUsize::new(0),
            bans: Mutex::new(Bans::default()),
            enabled: AtomicBool::new(enabled),
            port: AtomicU16::new(0),
            wanted_port: port,
            adv_tx: Mutex::new(adv_tx),
            advertise,
            handler,
            outbox: Mutex::new(HashMap::new()),
        });
        let s2 = sh.clone();
        std::thread::Builder::new().name("connect".into()).spawn(move || listen_loop(s2)).map_err(|e| e.to_string())?;
        Ok(Connect { sh })
    }

    /// Porta in ascolto (0 se Connect è spento o la porta non si è aperta).
    pub fn port(&self) -> u16 {
        self.sh.port.load(Ordering::SeqCst)
    }

    pub fn name(&self) -> String {
        self.sh.name.clone()
    }

    pub fn fingerprint(&self) -> [u8; 32] {
        self.sh.fingerprint
    }

    pub fn pc_id(&self) -> String {
        self.sh.store.lock().unwrap().pc_id.clone()
    }

    pub fn enabled(&self) -> bool {
        self.sh.enabled.load(Ordering::SeqCst)
    }

    pub fn set_enabled(&self, on: bool) {
        self.sh.enabled.store(on, Ordering::SeqCst);
        {
            let mut st = self.sh.store.lock().unwrap();
            st.enabled = on;
            st.save(&self.sh.dir);
        }
        if !on {
            *self.sh.pairing.lock().unwrap() = None;
        }
        // La porta si apre o chiude nel giro successivo del thread di ascolto.
    }

    pub fn devices(&self) -> Vec<store::Device> {
        self.sh.store.lock().unwrap().devices.clone()
    }

    pub fn is_connected(&self, dev: &str) -> bool {
        self.sh.live.lock().unwrap().contains_key(dev)
    }

    pub fn connected(&self) -> usize {
        self.sh.live.lock().unwrap().len()
    }

    /// Toglie un telefono: il suo token non vale più e la connessione aperta si chiude.
    pub fn unpair(&self, dev: &str) {
        {
            let mut st = self.sh.store.lock().unwrap();
            st.devices.retain(|d| d.id != dev);
            st.save(&self.sh.dir);
        }
        store::drop_base(&self.sh.dir, dev);
        self.sh.live.lock().unwrap().remove(dev);
        readvertise(&self.sh);
    }

    pub fn start_pairing(&self) -> Option<PairingInfo> {
        if !self.enabled() {
            return None;
        }
        let pin = new_pin();
        let w = spake2::password_scalar(&pin);
        *self.sh.pairing.lock().unwrap() = Some(Pairing { pin, w, until: Instant::now() + PIN_TTL, attempts: 0, busy: false });
        readvertise(&self.sh);
        self.pairing()
    }

    pub fn cancel_pairing(&self) {
        *self.sh.pairing.lock().unwrap() = None;
        readvertise(&self.sh);
    }

    pub fn pairing(&self) -> Option<PairingInfo> {
        let p = self.sh.pairing.lock().unwrap();
        let p = p.as_ref()?;
        let left = p.until.checked_duration_since(Instant::now())?;
        Some(PairingInfo { pin: p.pin.clone(), left_secs: left.as_secs() + u64::from(left.subsec_nanos() > 0), attempts_left: PIN_TRIES.saturating_sub(p.attempts) })
    }

    /// Stato del player da mandare ai telefoni. Si rimanda solo se è cambiato qualcosa oltre
    /// allo scorrere normale della posizione (il telefono la fa avanzare da sé).
    /// Manda un messaggio a un telefono collegato; false se non lo è.
    pub fn send_to(&self, dev: &str, m: &ServerMsg) -> bool {
        if !self.is_connected(dev) {
            return false;
        }
        self.sh.outbox.lock().unwrap().entry(dev.to_string()).or_default().push(m.json());
        true
    }

    pub fn push_state(&self, st: &State) {
        let mut p = self.sh.pushed.lock().unwrap();
        let now = Instant::now();
        let same = p.last.as_ref().is_some_and(|(old, at)| {
            let mut a = old.clone();
            let mut b = st.clone();
            let expected = if old.playing && !old.loading { old.pos as i64 + now.duration_since(*at).as_millis() as i64 } else { old.pos as i64 };
            a.pos = 0;
            b.pos = 0;
            a == b && (st.pos as i64 - expected).abs() <= POS_DRIFT_MS
        });
        if same {
            return;
        }
        p.version += 1;
        p.json = ServerMsg::State { st: st.clone() }.json();
        p.last = Some((st.clone(), now));
    }

    /// La libreria del PC è cambiata: i telefoni collegati chiedono una nuova sincronizzazione.
    pub fn set_library_gen(&self, value: u64) {
        self.sh.library_gen.store(value, Ordering::SeqCst);
    }

    pub fn library_gen(&self) -> u64 {
        self.sh.library_gen.load(Ordering::SeqCst)
    }

    pub fn dir(&self) -> PathBuf {
        self.sh.dir.clone()
    }
}

fn readvertise(sh: &Arc<Shared>) {
    let port = sh.port.load(Ordering::SeqCst);
    let (pc_id, any) = {
        let st = sh.store.lock().unwrap();
        (st.pc_id.clone(), !st.devices.is_empty())
    };
    let pairing = sh.pairing.lock().unwrap().as_ref().is_some_and(|p| p.until > Instant::now());
    if sh.advertise {
        let want = (sh.enabled.load(Ordering::SeqCst) && port != 0 && (any || pairing)).then(|| (pc_id, port, pairing.then(|| sh.name.clone())));
        let _ = sh.adv_tx.lock().unwrap().send(want);
    }
    (sh.handler)(Request::Status);
}

fn bind(port: u16) -> Option<TcpListener> {
    let l = TcpListener::bind(("0.0.0.0", port)).or_else(|e| {
        crate::diag::log(format!("Connect: porta {port} occupata ({e}), ne uso un'altra"));
        TcpListener::bind(("0.0.0.0", 0))
    });
    match l {
        Ok(l) => {
            let _ = l.set_nonblocking(true);
            Some(l)
        }
        Err(e) => {
            crate::diag::log(format!("Connect: impossibile aprire una porta ({e})"));
            None
        }
    }
}

fn listen_loop(sh: Arc<Shared>) {
    let mut listener: Option<TcpListener> = None;
    let mut retry_at = Instant::now();
    loop {
        // Fine dell'abbinamento per tempo scaduto: il nome del PC sparisce dall'annuncio.
        let expired = {
            let mut p = sh.pairing.lock().unwrap();
            let gone = p.as_ref().is_some_and(|x| x.until <= Instant::now() && !x.busy);
            if gone {
                *p = None;
            }
            gone
        };
        if expired {
            readvertise(&sh);
        }
        let want = sh.enabled.load(Ordering::SeqCst);
        if want && listener.is_none() && Instant::now() >= retry_at {
            listener = bind(sh.wanted_port);
            let port = listener.as_ref().and_then(|l| l.local_addr().ok()).map(|a| a.port()).unwrap_or(0);
            sh.port.store(port, Ordering::SeqCst);
            if listener.is_none() {
                retry_at = Instant::now() + Duration::from_secs(10);
            } else {
                crate::diag::log(format!("Connect: in ascolto sulla porta {port}"));
            }
            readvertise(&sh);
        }
        if !want && listener.is_some() {
            listener = None;
            sh.port.store(0, Ordering::SeqCst);
            sh.live.lock().unwrap().clear();
            readvertise(&sh);
        }
        match &listener {
            Some(l) => match l.accept() {
                Ok((s, peer)) => {
                    let sh = sh.clone();
                    let _ = std::thread::Builder::new().name("connect-conn".into()).spawn(move || serve(sh, s, peer));
                }
                Err(e) if e.kind() == io::ErrorKind::WouldBlock => std::thread::sleep(Duration::from_millis(100)),
                Err(_) => std::thread::sleep(Duration::from_millis(200)),
            },
            None => std::thread::sleep(TICK),
        }
    }
}

impl Shared {
    fn banned(&self, ip: IpAddr) -> bool {
        let mut b = self.bans.lock().unwrap();
        match b.until.get(&ip) {
            Some(t) if *t > Instant::now() => true,
            Some(_) => {
                b.until.remove(&ip);
                false
            }
            None => false,
        }
    }

    fn fail(&self, ip: IpAddr, why: &str) {
        crate::diag::log(format!("Connect: rifiutato {ip} ({why})"));
        let mut b = self.bans.lock().unwrap();
        let now = Instant::now();
        let list = b.fails.entry(ip).or_default();
        list.retain(|t| now.duration_since(*t) < BAN_WINDOW);
        list.push(now);
        if list.len() >= BAN_FAILS {
            list.clear();
            b.until.insert(ip, now + BAN_TIME);
            crate::diag::log(format!("Connect: {ip} bloccato per 10 minuti"));
        }
    }
}

struct PendingSlot<'a>(&'a AtomicUsize);

impl Drop for PendingSlot<'_> {
    fn drop(&mut self) {
        self.0.fetch_sub(1, Ordering::SeqCst);
    }
}

enum Read1 {
    Text(String),
    Closed,
    Timeout,
    Bad(&'static str),
}

/// Un messaggio di testo entro `deadline` (i ping/pong passano senza contare).
fn read_text(ws: &mut Ws, deadline: Instant) -> Read1 {
    loop {
        match ws.read() {
            Ok(Message::Text(t)) => return Read1::Text(t.as_str().to_string()),
            Ok(Message::Ping(_)) | Ok(Message::Pong(_)) => {}
            Ok(Message::Close(_)) => return Read1::Closed,
            Ok(_) => return Read1::Bad(tr("messaggio binario")),
            Err(tungstenite::Error::Io(e)) if e.kind() == io::ErrorKind::WouldBlock => {
                let _ = ws.flush();
                if Instant::now() >= deadline {
                    return Read1::Timeout;
                }
            }
            Err(tungstenite::Error::Capacity(_)) => return Read1::Bad(tr("messaggio troppo grande")),
            Err(tungstenite::Error::Protocol(_)) => return Read1::Bad(tr("WebSocket non valido")),
            Err(tungstenite::Error::Utf8(_)) => return Read1::Bad(tr("testo non UTF-8")),
            Err(_) => return Read1::Closed,
        }
    }
}

fn send(ws: &mut Ws, m: &ServerMsg) -> bool {
    send_raw(ws, m.json())
}

fn send_raw(ws: &mut Ws, json: String) -> bool {
    match ws.send(Message::text(json)) {
        Ok(()) => true,
        Err(tungstenite::Error::Io(e)) if e.kind() == io::ErrorKind::WouldBlock => {
            // Scrittura rimasta nel buffer: si finisce di mandarla.
            let until = Instant::now() + Duration::from_secs(10);
            loop {
                match ws.flush() {
                    Ok(()) => return true,
                    Err(tungstenite::Error::Io(e)) if e.kind() == io::ErrorKind::WouldBlock && Instant::now() < until => continue,
                    Err(_) => return false,
                }
            }
        }
        Err(_) => false,
    }
}

fn send_err(ws: &mut Ws, e: &str) {
    send(ws, &ServerMsg::Err { e: e.into() });
}

fn close(mut ws: Ws) {
    let _ = ws.close(None);
    let _ = ws.flush();
}

fn handshake(tls: Tls, deadline: Instant) -> Option<Ws> {
    let check = |req: &tungstenite::handshake::server::Request, resp: tungstenite::handshake::server::Response| {
        let reject = |code: u16| {
            let mut r = tungstenite::handshake::server::ErrorResponse::new(None);
            *r.status_mut() = tungstenite::http::StatusCode::from_u16(code).unwrap_or(tungstenite::http::StatusCode::FORBIDDEN);
            Err(r)
        };
        // Un browser manda sempre Origin: le pagine web non devono poter parlare con Connect.
        if req.headers().contains_key("origin") {
            return reject(403);
        }
        if req.uri().path() != PATH {
            return reject(404);
        }
        Ok(resp)
    };
    let mut res = tungstenite::accept_hdr_with_config(tls, check, Some(ws_limits(proto::MAX_PREAUTH)));
    loop {
        match res {
            Ok(ws) => return Some(ws),
            Err(HandshakeError::Interrupted(mid)) => {
                if Instant::now() >= deadline {
                    return None;
                }
                res = mid.handshake();
            }
            Err(HandshakeError::Failure(_)) => return None,
        }
    }
}

fn serve(sh: Arc<Shared>, tcp: TcpStream, peer: SocketAddr) {
    let ip = peer.ip();
    if !sh.enabled.load(Ordering::SeqCst) || !allowed_ip(ip) || sh.banned(ip) {
        return;
    }
    if sh.pending.fetch_add(1, Ordering::SeqCst) >= MAX_PENDING {
        sh.pending.fetch_sub(1, Ordering::SeqCst);
        return;
    }
    let slot = PendingSlot(&sh.pending);
    let _ = tcp.set_nonblocking(false);
    let _ = tcp.set_nodelay(true);
    let _ = tcp.set_read_timeout(Some(TICK));
    let _ = tcp.set_write_timeout(Some(Duration::from_secs(10)));
    let Ok(conn) = rustls::ServerConnection::new(sh.tls.clone()) else { return };
    let deadline = Instant::now() + AUTH_DEADLINE;
    let Some(mut ws) = handshake(rustls::StreamOwned::new(conn, Sock(tcp)), deadline) else { return };
    let first = match read_text(&mut ws, deadline) {
        Read1::Text(t) => t,
        Read1::Bad(why) => return sh.fail(ip, why),
        Read1::Closed | Read1::Timeout => return,
    };
    if sh.banned(ip) {
        return close(ws);
    }
    match proto::parse(&first, proto::PROTO) {
        Ok(ClientMsg::Auth { v, dev, tok }) => {
            let tok = unhex(&tok).unwrap_or_default();
            let ok = sh.store.lock().unwrap().check_token(&dev, &tok);
            // Il blocco conta prima della risposta: la connessione dopo lo trova già attivo.
            if !ok || sh.banned(ip) {
                sh.fail(ip, tr("token sbagliato"));
                send(&mut ws, &ServerMsg::Err { e: "auth".into() });
                return close(ws);
            }
            drop(slot);
            session(&sh, ws, ip, dev, v);
        }
        Ok(ClientMsg::Pair1 { dev, name, a, .. }) => {
            pair(&sh, &mut ws, ip, &dev, &name, &a);
            close(ws);
        }
        Ok(_) => {
            sh.fail(ip, tr("primo messaggio non valido"));
            close(ws);
        }
        Err(why) => {
            sh.fail(ip, why);
            send(&mut ws, &ServerMsg::Err { e: why.into() });
            close(ws);
        }
    }
}

fn pair(sh: &Arc<Shared>, ws: &mut Ws, ip: IpAddr, dev: &str, name: &str, a: &str) {
    let Some(t) = unhex(a).and_then(|b| spake2::parse_element(&b)) else {
        sh.fail(ip, tr("elemento SPAKE2 non valido"));
        return send_err(ws, "pair1");
    };
    let w = {
        let mut p = sh.pairing.lock().unwrap();
        match p.as_mut() {
            Some(pp) if pp.until > Instant::now() && pp.attempts < PIN_TRIES && !pp.busy => {
                pp.attempts += 1;
                pp.busy = true;
                pp.w.clone()
            }
            _ => {
                drop(p);
                sh.fail(ip, tr("abbinamento non aperto"));
                return send_err(ws, "nopair");
            }
        }
    };
    let g = spake2::group();
    let y = spake2::random_scalar();
    let s = spake2::blind(&y, &w, &g.n);
    let k = spake2::shared(&t, &g.m, &w, &y);
    let pc_id = sh.store.lock().unwrap().pc_id.clone();
    let key = spake2::transcript_key(dev, &pc_id, &t, &s, &k, &w, &sh.fingerprint);
    let mut ok = send(ws, &ServerMsg::Pair2 { pc: pc_id, name: sh.name.clone(), b: hex(&spake2::to_fixed(&s)), c: hex(&spake2::confirm_server(&key)) });
    if ok {
        ok = match read_text(ws, Instant::now() + PAIR3_DEADLINE) {
            Read1::Text(txt) => match proto::parse(&txt, proto::PROTO) {
                Ok(ClientMsg::Pair3 { c }) => unhex(&c).is_some_and(|c| ct_eq(&c, &spake2::confirm_client(&key))),
                _ => false,
            },
            _ => false,
        };
    }
    if ok {
        let token = random::<32>();
        let stored = {
            let mut st = sh.store.lock().unwrap();
            let done = st.pair(dev, name, &token, now_ms());
            if done {
                st.save(&sh.dir);
            }
            done
        };
        if !stored {
            if let Some(p) = sh.pairing.lock().unwrap().as_mut() {
                p.busy = false;
            }
            send(ws, &ServerMsg::Err { e: "full".into() });
            return;
        }
        store::drop_base(&sh.dir, dev);
        sh.live.lock().unwrap().remove(dev); // un'eventuale connessione con il token vecchio si chiude
        *sh.pairing.lock().unwrap() = None;
        let pad = spake2::token_pad(&key);
        let masked: Vec<u8> = token.iter().zip(pad.iter()).map(|(a, b)| a ^ b).collect();
        crate::diag::log(format!("Connect: abbinato \"{}\"", name.trim()));
        (sh.handler)(Request::Paired { dev: dev.into(), name: name.trim().into() });
        readvertise(sh);
        send(ws, &ServerMsg::Pair4 { tok: hex(&masked), name: sh.name.clone() });
    } else {
        let over = {
            let mut p = sh.pairing.lock().unwrap();
            let over = p.as_ref().is_some_and(|pp| pp.attempts >= PIN_TRIES);
            if over {
                *p = None;
            } else if let Some(pp) = p.as_mut() {
                pp.busy = false;
            }
            over
        };
        sh.fail(ip, tr("PIN sbagliato"));
        send(ws, &ServerMsg::Err { e: "pin".into() });
        if over {
            crate::diag::log("Connect: 3 tentativi sbagliati, abbinamento annullato");
            readvertise(sh);
        } else {
            (sh.handler)(Request::Status);
        }
    }
}

fn to_command(m: ClientMsg) -> Option<Command> {
    Some(match m {
        ClientMsg::Toggle {} => Command::Toggle,
        ClientMsg::Next {} => Command::Next,
        ClientMsg::Prev {} => Command::Prev,
        ClientMsg::Seek { ms } => Command::Seek(ms),
        ClientMsg::Vol { v } => Command::Volume(v),
        ClientMsg::Shuffle { on } => Command::Shuffle(on),
        ClientMsg::Repeat { m } => Command::Repeat(m),
        ClientMsg::Jump { i, id } => Command::Jump(i, id),
        ClientMsg::Play { tracks, start, pos, src } => Command::Play { tracks, start, pos, src },
        ClientMsg::Add { tracks, next } => Command::Add { tracks, next },
        ClientMsg::Pull {} => Command::Pull,
        _ => return None,
    })
}

/// `v`: versione del protocollo scelta dal telefono (1 o 2), rimandata nel saluto.
fn session(sh: &Arc<Shared>, mut ws: Ws, ip: IpAddr, dev: String, v: u8) {
    let serial = sh.serial.fetch_add(1, Ordering::SeqCst) + 1;
    {
        let mut live = sh.live.lock().unwrap();
        if live.len() >= MAX_SESSIONS && !live.contains_key(&dev) {
            drop(live);
            send(&mut ws, &ServerMsg::Err { e: "busy".into() });
            return close(ws);
        }
        live.insert(dev.clone(), serial); // la connessione vecchia dello stesso telefono si chiude
    }
    let name = {
        let mut st = sh.store.lock().unwrap();
        let now = now_ms();
        let pc = st.pc_id.clone();
        let name = st.devices.iter_mut().find(|d| d.id == dev).map(|d| {
            d.last_seen = now;
            d.name.clone()
        });
        st.save(&sh.dir);
        (name.unwrap_or_default(), pc)
    };
    let (dev_name, pc_id) = name;
    crate::diag::log(format!("Connect: collegato \"{dev_name}\" da {ip}"));
    (sh.handler)(Request::Status);
    ws.set_config(|c| {
        c.max_message_size = Some(proto::MAX_MESSAGE);
        c.max_frame_size = Some(proto::MAX_MESSAGE);
    });
    let mut sent_gen = sh.library_gen.load(Ordering::SeqCst);
    let mut alive = send(&mut ws, &ServerMsg::Hello { v, pc: pc_id, name: sh.name.clone(), r#gen: sent_gen });
    let mut sent_state = 0u64;
    let mut last_rx = Instant::now();
    let (mut window, mut count) = (Instant::now(), 0u32);
    while alive {
        let still = sh.enabled.load(Ordering::SeqCst)
            && sh.live.lock().unwrap().get(&dev) == Some(&serial)
            && sh.store.lock().unwrap().device(&dev).is_some();
        if !still {
            break;
        }
        let pending_state = {
            let p = sh.pushed.lock().unwrap();
            (p.version != sent_state && !p.json.is_empty()).then(|| (p.version, p.json.clone()))
        };
        if let Some((v, json)) = pending_state {
            if !send_raw(&mut ws, json) {
                break;
            }
            sent_state = v;
        }
        let out = sh.outbox.lock().unwrap().remove(&dev).unwrap_or_default();
        if !out.into_iter().all(|json| send_raw(&mut ws, json)) {
            break;
        }
        let g = sh.library_gen.load(Ordering::SeqCst);
        if g != sent_gen {
            if !send(&mut ws, &ServerMsg::Changed { r#gen: g }) {
                break;
            }
            sent_gen = g;
        }
        let text = match read_text(&mut ws, Instant::now()) {
            Read1::Text(t) => t,
            Read1::Timeout => {
                if last_rx.elapsed() > IDLE {
                    break;
                }
                continue;
            }
            Read1::Closed => break,
            Read1::Bad(why) => {
                sh.fail(ip, why);
                break;
            }
        };
        last_rx = Instant::now();
        if window.elapsed() >= Duration::from_secs(1) {
            (window, count) = (Instant::now(), 0);
        }
        count += 1;
        if count > MAX_RATE {
            sh.fail(ip, tr("troppi messaggi"));
            break;
        }
        let msg = match proto::parse(&text, v) {
            Ok(m) => m,
            Err(why) => {
                sh.fail(ip, why);
                send(&mut ws, &ServerMsg::Err { e: why.into() });
                break;
            }
        };
        alive = match msg {
            ClientMsg::Ping {} => send(&mut ws, &ServerMsg::Pong),
            ClientMsg::Sync { snap, bid } => {
                let (tx, rx) = mpsc::channel();
                (sh.handler)(Request::Sync { dev: dev.clone(), name: dev_name.clone(), snap, bid, v, reply: tx });
                match rx.recv_timeout(SYNC_WAIT) {
                    Ok(Ok((snap, lgen, bid))) => {
                        // Gli altri telefoni collegati vedono il cambio e si risincronizzano.
                        sh.library_gen.fetch_max(lgen, Ordering::SeqCst);
                        sent_gen = lgen;
                        send(&mut ws, &ServerMsg::Synced { snap, r#gen: lgen, bid })
                    }
                    Ok(Err(e)) => send(&mut ws, &ServerMsg::Err { e }),
                    Err(_) => send(&mut ws, &ServerMsg::Err { e: "sync".into() }),
                }
            }
            ClientMsg::Route { on, playing, title } => {
                (sh.handler)(Request::Route { dev: dev.clone(), on, playing, title });
                true
            }
            ClientMsg::Auth { .. } | ClientMsg::Pair1 { .. } | ClientMsg::Pair3 { .. } => {
                sh.fail(ip, tr("messaggio fuori posto"));
                false
            }
            other => {
                if let Some(cmd) = to_command(other) {
                    (sh.handler)(Request::Command { dev: dev.clone(), cmd });
                }
                true
            }
        };
    }
    {
        let mut live = sh.live.lock().unwrap();
        if live.get(&dev) == Some(&serial) {
            live.remove(&dev);
        }
    }
    sh.outbox.lock().unwrap().remove(&dev);
    close(ws);
    crate::diag::log(format!("Connect: scollegato \"{dev_name}\""));
    (sh.handler)(Request::Status);
}
