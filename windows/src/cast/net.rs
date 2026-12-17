//! Rete di Chromecast: il collegamento TLS col dispositivo e il piccolo server HTTP da cui il
//! dispositivo legge i brani.

use super::proto::{self, Message};
use std::collections::HashMap;
use std::io::{BufRead, BufReader, ErrorKind, Read, Write};
use std::net::{IpAddr, SocketAddr, TcpListener, TcpStream, ToSocketAddrs};
use std::path::PathBuf;
use std::sync::atomic::{AtomicBool, Ordering};
use std::sync::mpsc::{Receiver, Sender, TryRecvError};
use std::sync::{Arc, Mutex};
use std::thread;
use std::time::{Duration, Instant};

// ------------------------------------------------------------------ Collegamento col dispositivo

/// Il certificato del dispositivo è firmato da lui stesso: non si può verificare come un sito e si
/// accetta, come fanno tutti i mittenti Cast liberi. Il collegamento resta nella rete di casa.
#[derive(Debug)]
struct AnyDeviceCert(Arc<rustls::crypto::CryptoProvider>);

impl rustls::client::danger::ServerCertVerifier for AnyDeviceCert {
    fn verify_server_cert(
        &self,
        _end_entity: &rustls::pki_types::CertificateDer<'_>,
        _intermediates: &[rustls::pki_types::CertificateDer<'_>],
        _server_name: &rustls::pki_types::ServerName<'_>,
        _ocsp: &[u8],
        _now: rustls::pki_types::UnixTime,
    ) -> Result<rustls::client::danger::ServerCertVerified, rustls::Error> {
        Ok(rustls::client::danger::ServerCertVerified::assertion())
    }

    fn verify_tls12_signature(
        &self,
        _message: &[u8],
        _cert: &rustls::pki_types::CertificateDer<'_>,
        _dss: &rustls::DigitallySignedStruct,
    ) -> Result<rustls::client::danger::HandshakeSignatureValid, rustls::Error> {
        Ok(rustls::client::danger::HandshakeSignatureValid::assertion())
    }

    fn verify_tls13_signature(
        &self,
        _message: &[u8],
        _cert: &rustls::pki_types::CertificateDer<'_>,
        _dss: &rustls::DigitallySignedStruct,
    ) -> Result<rustls::client::danger::HandshakeSignatureValid, rustls::Error> {
        Ok(rustls::client::danger::HandshakeSignatureValid::assertion())
    }

    fn supported_verify_schemes(&self) -> Vec<rustls::SignatureScheme> {
        self.0.signature_verification_algorithms.supported_schemes()
    }
}

pub enum Event {
    Message(Message, serde_json::Value),
    Closed(String),
}

/// Socket TLS col dispositivo, letto e scritto da un thread suo. Si chiude quando cade l'ultimo
/// `Channel` o con `close`.
pub struct Channel {
    tx: Sender<Vec<u8>>,
    stop: Arc<AtomicBool>,
    /// Indirizzo di questo PC visto dal dispositivo: serve per l'URL dei brani.
    pub local_ip: IpAddr,
}

impl Channel {
    pub fn open(host: &str, port: u16, events: Sender<Event>) -> Result<Channel, String> {
        let addr = (host, port).to_socket_addrs().map_err(|e| e.to_string())?.next().ok_or("indirizzo non valido")?;
        let tcp = TcpStream::connect_timeout(&addr, Duration::from_secs(6)).map_err(|e| e.to_string())?;
        let local_ip = tcp.local_addr().map_err(|e| e.to_string())?.ip();
        let provider = Arc::new(rustls::crypto::ring::default_provider());
        let cfg = rustls::ClientConfig::builder_with_provider(provider.clone())
            .with_safe_default_protocol_versions()
            .map_err(|e| e.to_string())?
            .dangerous()
            .with_custom_certificate_verifier(Arc::new(AnyDeviceCert(provider)))
            .with_no_client_auth();
        let name = rustls::pki_types::ServerName::try_from(host.to_string()).map_err(|e| e.to_string())?;
        let conn = rustls::ClientConnection::new(Arc::new(cfg), name).map_err(|e| e.to_string())?;
        let mut tls = rustls::StreamOwned::new(conn, tcp);
        // Stretta di mano subito: se non è un dispositivo Cast lo si sa adesso, non al primo messaggio.
        tls.sock.set_read_timeout(Some(Duration::from_secs(6))).ok();
        while tls.conn.is_handshaking() {
            tls.conn.complete_io(&mut tls.sock).map_err(|e| e.to_string())?;
        }
        tls.sock.set_read_timeout(Some(Duration::from_millis(100))).ok();
        let (tx, rx) = std::sync::mpsc::channel::<Vec<u8>>();
        let stop = Arc::new(AtomicBool::new(false));
        let st = stop.clone();
        let own_tx = tx.clone();
        thread::Builder::new()
            .name("hybris-cast".into())
            .spawn(move || {
                let why = pump(&mut tls, rx, &own_tx, &events, &st);
                let _ = tls.sock.shutdown(std::net::Shutdown::Both);
                let _ = events.send(Event::Closed(why));
            })
            .map_err(|e| e.to_string())?;
        Ok(Channel { tx, stop, local_ip })
    }

    pub fn sender(&self) -> Sender<Vec<u8>> {
        self.tx.clone()
    }

    pub fn close(&self) {
        self.stop.store(true, Ordering::Relaxed);
    }
}

impl Drop for Channel {
    fn drop(&mut self) {
        self.close();
    }
}

fn pump(tls: &mut rustls::StreamOwned<rustls::ClientConnection, TcpStream>, rx: Receiver<Vec<u8>>, own: &Sender<Vec<u8>>, events: &Sender<Event>, stop: &AtomicBool) -> String {
    let mut buf: Vec<u8> = Vec::new();
    let mut tmp = [0u8; 16384];
    let mut last_ping = Instant::now();
    loop {
        if stop.load(Ordering::Relaxed) {
            // Ultimi messaggi in uscita (es. STOP) prima di chiudere.
            while let Ok(b) = rx.try_recv() {
                let _ = tls.write_all(&b);
            }
            let _ = tls.flush();
            return "chiuso".into();
        }
        loop {
            match rx.try_recv() {
                Ok(b) => {
                    if let Err(e) = tls.write_all(&b).and_then(|_| tls.flush()) {
                        return e.to_string();
                    }
                }
                Err(TryRecvError::Empty) => break,
                Err(TryRecvError::Disconnected) => return "chiuso".into(),
            }
        }
        if last_ping.elapsed() >= Duration::from_secs(5) {
            last_ping = Instant::now();
            let ping = Message { source: proto::SENDER.into(), destination: proto::RECEIVER.into(), namespace: proto::NS_HEARTBEAT.into(), payload: r#"{"type":"PING"}"#.into() };
            let _ = own.send(proto::frame(&ping));
        }
        match tls.read(&mut tmp) {
            Ok(0) => return "il dispositivo ha chiuso il collegamento".into(),
            Ok(n) => buf.extend_from_slice(&tmp[..n]),
            Err(e) if matches!(e.kind(), ErrorKind::WouldBlock | ErrorKind::TimedOut) => {}
            Err(e) => return e.to_string(),
        }
        while buf.len() >= 4 {
            let n = u32::from_be_bytes([buf[0], buf[1], buf[2], buf[3]]) as usize;
            if n == 0 || n > proto::MAX_MESSAGE {
                return format!("messaggio di {n} byte");
            }
            if buf.len() < 4 + n {
                break;
            }
            let body: Vec<u8> = buf.drain(..4 + n).skip(4).collect();
            let Some(m) = proto::decode(&body) else { continue };
            let Ok(json) = serde_json::from_str::<serde_json::Value>(&m.payload) else { continue };
            if m.namespace == proto::NS_HEARTBEAT && json["type"] == "PING" {
                let pong = Message { source: m.destination.clone(), destination: m.source.clone(), namespace: proto::NS_HEARTBEAT.into(), payload: r#"{"type":"PONG"}"#.into() };
                let _ = own.send(proto::frame(&pong));
                continue;
            }
            if events.send(Event::Message(m, json)).is_err() {
                return "chiuso".into();
            }
        }
    }
}

// ------------------------------------------------------------------ Server dei brani

/// Da dove leggere un brano: un file su questo PC o il flusso di YouTube (risolto a ogni richiesta).
#[derive(Clone)]
pub enum Source {
    File(PathBuf),
    Stream { url: String, len: u64 },
}

#[derive(Clone)]
struct Item {
    source: Source,
    mime: String,
}

/// Server HTTP minimo per il dispositivo Cast. Un indirizzo per brano con un segreto casuale
/// davanti: chi è sulla stessa rete non legge altro. Supporta "Range" per i salti.
pub struct Server {
    port: u16,
    secret: String,
    items: Arc<Mutex<HashMap<String, Item>>>,
    counter: Mutex<u64>,
    stop: Arc<AtomicBool>,
}

/// Porta fissa se è libera (comoda per le prove), altrimenti una qualsiasi.
pub const PREFERRED_PORT: u16 = 47819;
const MAX_ITEMS: usize = 64;
/// Blocchi chiesti a YouTube: richieste grandi vengono rallentate.
const CHUNK: u64 = 1 << 20;

impl Server {
    pub fn start() -> Result<Server, String> {
        let listener = TcpListener::bind(SocketAddr::from(([0, 0, 0, 0], PREFERRED_PORT)))
            .or_else(|_| TcpListener::bind(SocketAddr::from(([0, 0, 0, 0], 0))))
            .map_err(|e| e.to_string())?;
        let port = listener.local_addr().map_err(|e| e.to_string())?.port();
        let mut raw = [0u8; 12];
        getrandom::fill(&mut raw).map_err(|e| e.to_string())?;
        let secret: String = raw.iter().map(|b| format!("{b:02x}")).collect();
        let items: Arc<Mutex<HashMap<String, Item>>> = Arc::default();
        let stop = Arc::new(AtomicBool::new(false));
        let (it, st, sec) = (items.clone(), stop.clone(), secret.clone());
        listener.set_nonblocking(true).map_err(|e| e.to_string())?;
        thread::Builder::new()
            .name("hybris-cast-http".into())
            .spawn(move || {
                while !st.load(Ordering::Relaxed) {
                    match listener.accept() {
                        Ok((c, _)) => {
                            let (it, sec) = (it.clone(), sec.clone());
                            let _ = thread::Builder::new().name("hybris-cast-req".into()).spawn(move || {
                                let _ = c.set_nonblocking(false);
                                let _ = serve(c, &sec, &it);
                            });
                        }
                        Err(e) if e.kind() == ErrorKind::WouldBlock => thread::sleep(Duration::from_millis(50)),
                        Err(_) => thread::sleep(Duration::from_millis(200)),
                    }
                }
            })
            .map_err(|e| e.to_string())?;
        Ok(Server { port, secret, items, counter: Mutex::new(0), stop })
    }

    pub fn port(&self) -> u16 {
        self.port
    }

    /// Percorso con cui il dispositivo leggerà il brano.
    pub fn publish(&self, source: Source, mime: &str) -> String {
        let mut c = self.counter.lock().unwrap();
        *c += 1;
        let key = c.to_string();
        let mut items = self.items.lock().unwrap();
        items.insert(key.clone(), Item { source, mime: mime.to_string() });
        if items.len() > MAX_ITEMS {
            let old = (*c).saturating_sub(MAX_ITEMS as u64);
            items.retain(|k, _| k.parse::<u64>().is_ok_and(|n| n > old));
        }
        format!("/{}/{key}", self.secret)
    }
}

impl Drop for Server {
    fn drop(&mut self) {
        self.stop.store(true, Ordering::Relaxed);
    }
}

/// Primi byte di un file, per capire il formato.
pub fn file_mime(path: &std::path::Path) -> Option<&'static str> {
    let mut head = [0u8; 64];
    let mut f = std::fs::File::open(path).ok()?;
    let n = f.read(&mut head).ok()?;
    proto::sniff_mime(&head[..n])
}

fn status(out: &mut TcpStream, code: u16, text: &str) -> std::io::Result<()> {
    write!(out, "HTTP/1.1 {code} {text}\r\nContent-Length: 0\r\nConnection: close\r\n\r\n")
}

fn serve(c: TcpStream, secret: &str, items: &Mutex<HashMap<String, Item>>) -> std::io::Result<()> {
    c.set_read_timeout(Some(Duration::from_secs(20)))?;
    let mut out = c.try_clone()?;
    let mut reader = BufReader::new(c);
    let mut line = String::new();
    reader.by_ref().take(8192).read_line(&mut line)?;
    let parts: Vec<&str> = line.split_whitespace().collect();
    let mut range = None;
    loop {
        let mut h = String::new();
        if reader.by_ref().take(8192).read_line(&mut h)? == 0 || h.trim().is_empty() {
            break;
        }
        if let Some((k, v)) = h.split_once(':') {
            if k.trim().eq_ignore_ascii_case("range") {
                range = Some(v.trim().to_string());
            }
        }
    }
    if parts.len() < 2 || !matches!(parts[0], "GET" | "HEAD") {
        return status(&mut out, 405, "Method Not Allowed");
    }
    let head_only = parts[0] == "HEAD";
    let path: Vec<&str> = parts[1].split('?').next().unwrap_or("").trim_matches('/').split('/').collect();
    let item = match path.as_slice() {
        [s, k] if *s == secret => items.lock().unwrap().get(*k).cloned(),
        _ => None,
    };
    let Some(item) = item else { return status(&mut out, 404, "Not Found") };
    let range = proto::parse_range(range.as_deref());
    match item.source {
        Source::File(p) => {
            let mut f = match std::fs::File::open(&p) {
                Ok(f) => f,
                Err(_) => return status(&mut out, 404, "Not Found"),
            };
            let total = f.metadata()?.len();
            let (start, end) = match range {
                Some((s, e)) if s < total => (s, e.unwrap_or(total - 1).min(total - 1)),
                Some(_) => return status(&mut out, 416, "Range Not Satisfiable"),
                None => (0, total.saturating_sub(1)),
            };
            head(&mut out, range.is_some(), start, end, total, &item.mime)?;
            if head_only || total == 0 {
                return out.flush();
            }
            std::io::Seek::seek(&mut f, std::io::SeekFrom::Start(start))?;
            std::io::copy(&mut f.take(end - start + 1), &mut out)?;
            out.flush()
        }
        Source::Stream { url, len } => {
            if len == 0 {
                return status(&mut out, 502, "Bad Gateway");
            }
            let (start, end) = match range {
                Some((s, e)) if s < len => (s, e.unwrap_or(len - 1).min(len - 1)),
                Some(_) => return status(&mut out, 416, "Range Not Satisfiable"),
                None => (0, len - 1),
            };
            head(&mut out, range.is_some(), start, end, len, &item.mime)?;
            if head_only {
                return out.flush();
            }
            let http = crate::audio::stream_agent();
            let mut at = start;
            while at <= end {
                let to = (at + CHUNK - 1).min(end);
                let resp = http.get(&url).header("Range", &format!("bytes={at}-{to}")).call().map_err(std::io::Error::other)?;
                if !resp.status().is_success() {
                    return Err(std::io::Error::other(format!("YouTube ha risposto {}", resp.status())));
                }
                let n = std::io::copy(&mut resp.into_body().into_reader().take(to - at + 1), &mut out)?;
                if n == 0 {
                    break;
                }
                at += n;
            }
            out.flush()
        }
    }
}

/// Il server audio rifiuta l'URL? Si chiede solo l'ultimo KB: un client senza token a volte riceve
/// il primo MB e poi 403. Un errore di rete non conta come rifiuto.
pub fn stream_rejected(url: &str, len: u64) -> bool {
    let end = len.max(1) - 1;
    let r = crate::audio::stream_agent().get(url).header("Range", &format!("bytes={}-{end}", end.saturating_sub(1023))).call();
    r.is_ok_and(|r| r.status().as_u16() == 403)
}

fn head(out: &mut TcpStream, partial: bool, start: u64, end: u64, total: u64, mime: &str) -> std::io::Result<()> {
    let len = if total == 0 { 0 } else { end - start + 1 };
    let mut h = String::new();
    if partial {
        h.push_str("HTTP/1.1 206 Partial Content\r\n");
        h.push_str(&format!("Content-Range: bytes {start}-{end}/{total}\r\n"));
    } else {
        h.push_str("HTTP/1.1 200 OK\r\n");
    }
    h.push_str(&format!("Content-Type: {mime}\r\nContent-Length: {len}\r\nAccept-Ranges: bytes\r\nAccess-Control-Allow-Origin: *\r\nCache-Control: no-store\r\nConnection: close\r\n\r\n"));
    out.write_all(h.as_bytes())
}
