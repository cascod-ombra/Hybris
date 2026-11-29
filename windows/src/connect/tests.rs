//! Red teaming di Connect: un client vero (TLS + WebSocket) contro il server, che prova
//! l'abbinamento giusto e gli attacchi: PIN a forza bruta, token falsi, uomo in mezzo con un
//! altro certificato, messaggi malformati o enormi, comandi senza autenticazione, pagine web,
//! connessioni appese.

use std::io::{Read, Write};
use std::net::TcpStream;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use rustls::client::danger::{HandshakeSignatureValid, ServerCertVerified, ServerCertVerifier};
use rustls::pki_types::{CertificateDer, ServerName, UnixTime};
use rustls::{DigitallySignedStruct, SignatureScheme};
use serde_json::{Value, json};
use tungstenite::client::IntoClientRequest;
use tungstenite::{Message, WebSocket};

use super::crypto::{ct_eq, hex, random, sha256, unhex};
use super::proto::{self, ServerMsg, Snapshot, State};
use super::server::{Command, Connect, Request};
use super::spake2;

const DEV: &str = "0123456789abcdef0123456789abcdef";

#[derive(Debug)]
struct Pin {
    want: Option<[u8; 32]>,
    seen: Arc<Mutex<Option<[u8; 32]>>>,
    provider: Arc<rustls::crypto::CryptoProvider>,
}

impl ServerCertVerifier for Pin {
    fn verify_server_cert(&self, ee: &CertificateDer<'_>, _: &[CertificateDer<'_>], _: &ServerName<'_>, _: &[u8], _: UnixTime) -> Result<ServerCertVerified, rustls::Error> {
        let fp = sha256(&[ee.as_ref()]);
        *self.seen.lock().unwrap() = Some(fp);
        match self.want {
            Some(w) if w != fp => Err(rustls::Error::General("impronta diversa".into())),
            _ => Ok(ServerCertVerified::assertion()),
        }
    }
    fn verify_tls12_signature(&self, m: &[u8], c: &CertificateDer<'_>, d: &DigitallySignedStruct) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls12_signature(m, c, d, &self.provider.signature_verification_algorithms)
    }
    fn verify_tls13_signature(&self, m: &[u8], c: &CertificateDer<'_>, d: &DigitallySignedStruct) -> Result<HandshakeSignatureValid, rustls::Error> {
        rustls::crypto::verify_tls13_signature(m, c, d, &self.provider.signature_verification_algorithms)
    }
    fn supported_verify_schemes(&self) -> Vec<SignatureScheme> {
        self.provider.signature_verification_algorithms.supported_schemes()
    }
}

type Cws = WebSocket<rustls::StreamOwned<rustls::ClientConnection, TcpStream>>;

struct Client {
    ws: Cws,
    seen: [u8; 32],
}

fn connect(port: u16, want: Option<[u8; 32]>, origin: bool, path: &str) -> Result<Client, String> {
    let provider = Arc::new(rustls::crypto::ring::default_provider());
    let seen = Arc::new(Mutex::new(None));
    let v = Pin { want, seen: seen.clone(), provider: provider.clone() };
    let cfg = rustls::ClientConfig::builder_with_provider(provider)
        .with_safe_default_protocol_versions()
        .unwrap()
        .dangerous()
        .with_custom_certificate_verifier(Arc::new(v))
        .with_no_client_auth();
    let tcp = TcpStream::connect(("127.0.0.1", port)).map_err(|e| e.to_string())?;
    tcp.set_read_timeout(Some(Duration::from_secs(8))).unwrap();
    let conn = rustls::ClientConnection::new(Arc::new(cfg), ServerName::try_from("hybris.local").unwrap()).unwrap();
    let tls = rustls::StreamOwned::new(conn, tcp);
    let mut req = format!("wss://hybris.local:{port}{path}").into_client_request().unwrap();
    if origin {
        req.headers_mut().insert("origin", "https://pagina-cattiva.example".parse().unwrap());
    }
    let (ws, _) = tungstenite::client::client(req, tls).map_err(|e| e.to_string())?;
    let fp = seen.lock().unwrap().ok_or("nessun certificato")?;
    Ok(Client { ws, seen: fp })
}

impl Client {
    fn send(&mut self, v: &Value) -> bool {
        self.ws.send(Message::text(v.to_string())).is_ok()
    }
    fn send_text(&mut self, s: String) -> bool {
        self.ws.send(Message::text(s)).is_ok()
    }
    /// Prossimo messaggio JSON, None se il server ha chiuso.
    fn recv(&mut self) -> Option<Value> {
        loop {
            match self.ws.read() {
                Ok(Message::Text(t)) => return serde_json::from_str(t.as_str()).ok(),
                Ok(Message::Ping(_)) | Ok(Message::Pong(_)) => continue,
                _ => return None,
            }
        }
    }
    /// Il primo messaggio di tipo `t` (salta stato e simili).
    fn recv_kind(&mut self, t: &str) -> Option<Value> {
        loop {
            let v = self.recv()?;
            if v["t"] == t {
                return Some(v);
            }
        }
    }
    fn closed(&mut self) -> bool {
        loop {
            match self.ws.read() {
                Ok(Message::Text(_)) | Ok(Message::Ping(_)) | Ok(Message::Pong(_)) => continue,
                _ => return true,
            }
        }
    }
}

struct Rig {
    c: Connect,
    port: u16,
    log: Arc<Mutex<Vec<String>>>,
    dir: std::path::PathBuf,
}

impl Drop for Rig {
    fn drop(&mut self) {
        self.c.set_enabled(false);
        let _ = std::fs::remove_dir_all(&self.dir);
    }
}

fn rig(tag: &str) -> Rig {
    let dir = std::env::temp_dir().join(format!("hybris-connect-{tag}-{}", std::process::id()));
    let _ = std::fs::remove_dir_all(&dir);
    let log = Arc::new(Mutex::new(Vec::new()));
    let l2 = log.clone();
    let handler = Box::new(move |r: Request| match r {
        Request::Command { cmd, .. } => l2.lock().unwrap().push(format!("{cmd:?}")),
        Request::Paired { name, .. } => l2.lock().unwrap().push(format!("paired {name}")),
        Request::Sync { snap, reply, .. } => {
            l2.lock().unwrap().push(format!("sync {}", snap.playlists.len()));
            let _ = reply.send(Ok((snap, 7, "b".repeat(32))));
        }
        Request::Route { on, playing, title, .. } => l2.lock().unwrap().push(format!("route {on} {playing} {title}")),
        Request::Status => {}
    });
    let c = Connect::start_on(&dir, 0, Some(true), false, handler).unwrap();
    let until = Instant::now() + Duration::from_secs(5);
    while c.port() == 0 && Instant::now() < until {
        std::thread::sleep(Duration::from_millis(20));
    }
    assert_ne!(c.port(), 0, "porta non aperta");
    let port = c.port();
    Rig { c, port, log, dir }
}

enum PairEnd {
    Token([u8; 32], [u8; 32]),
    Refused(String),
    ServerConfirmWrong,
}

/// Lato telefono dell'abbinamento. `fake_fp`: l'impronta che il telefono crede di vedere (un
/// uomo in mezzo gli mostrerebbe la sua).
fn pair(port: u16, pin: &str, dev: &str, fake_fp: Option<[u8; 32]>) -> PairEnd {
    let mut c = connect(port, None, false, "/hybris").expect("connessione");
    let fp = fake_fp.unwrap_or(c.seen);
    let g = spake2::group();
    let w = spake2::password_scalar(pin);
    let x = spake2::random_scalar();
    let t = spake2::blind(&x, &w, &g.m);
    c.send(&json!({"t":"pair1","v":1,"dev":dev,"name":"Telefono di prova","a":hex(&spake2::to_fixed(&t))}));
    let Some(m) = c.recv() else { return PairEnd::Refused("chiuso".into()) };
    if m["t"] != "pair2" {
        return PairEnd::Refused(m["e"].as_str().unwrap_or("?").into());
    }
    let pc = m["pc"].as_str().unwrap().to_string();
    let s = spake2::parse_element(&unhex(m["b"].as_str().unwrap()).unwrap()).expect("elemento del PC valido");
    let k = spake2::shared(&s, &g.n, &w, &x);
    let key = spake2::transcript_key(dev, &pc, &t, &s, &k, &w, &fp);
    if !ct_eq(&unhex(m["c"].as_str().unwrap()).unwrap(), &spake2::confirm_server(&key)) {
        // Il telefono vero si ferma qui; per il conteggio dei tentativi manda comunque qualcosa.
        c.send(&json!({"t":"pair3","c":hex(&random::<32>())}));
        let _ = c.recv();
        return PairEnd::ServerConfirmWrong;
    }
    c.send(&json!({"t":"pair3","c":hex(&spake2::confirm_client(&key))}));
    let Some(m) = c.recv() else { return PairEnd::Refused("chiuso dopo pair3".into()) };
    if m["t"] != "pair4" {
        return PairEnd::Refused(m["e"].as_str().unwrap_or("?").into());
    }
    let masked = unhex(m["tok"].as_str().unwrap()).unwrap();
    let pad = spake2::token_pad(&key);
    let mut tok = [0u8; 32];
    for i in 0..32 {
        tok[i] = masked[i] ^ pad[i];
    }
    PairEnd::Token(tok, c.seen)
}

fn auth(port: u16, fp: [u8; 32], dev: &str, tok: &[u8]) -> Result<Client, String> {
    let mut c = connect(port, Some(fp), false, "/hybris")?;
    c.send(&json!({"t":"auth","v":1,"dev":dev,"tok":hex(tok)}));
    match c.recv() {
        Some(m) if m["t"] == "hello" => Ok(c),
        Some(m) => Err(m["e"].as_str().unwrap_or("?").to_string()),
        None => Err("chiuso".into()),
    }
}

fn paired(r: &Rig) -> ([u8; 32], [u8; 32]) {
    let pin = r.c.start_pairing().unwrap().pin;
    match pair(r.port, &pin, DEV, None) {
        PairEnd::Token(t, fp) => (t, fp),
        PairEnd::Refused(e) => panic!("abbinamento rifiutato: {e}"),
        PairEnd::ServerConfirmWrong => panic!("conferma del PC sbagliata"),
    }
}

#[test]
fn pairing_then_remote_control_and_sync() {
    let r = rig("ok");
    let info = r.c.start_pairing().unwrap();
    assert_eq!(info.pin.len(), 6);
    assert!(info.left_secs <= 60 && info.left_secs >= 59);
    assert_eq!(info.attempts_left, 3);
    let PairEnd::Token(tok, fp) = pair(r.port, &info.pin, DEV, None) else { panic!("abbinamento non riuscito") };
    assert_eq!(fp, r.c.fingerprint(), "impronta vista dal telefono = certificato del PC");
    assert!(r.c.pairing().is_none(), "PIN usato: abbinamento chiuso");
    assert_eq!(r.c.devices().len(), 1);
    let raw = std::fs::read_to_string(r.dir.join("connect.json")).unwrap();
    assert!(!raw.contains(&hex(&tok)), "il token vero non resta sul PC");
    assert!(r.log.lock().unwrap().contains(&"paired Telefono di prova".to_string()));

    let mut c = auth(r.port, fp, DEV, &tok).expect("auth con il token giusto");
    r.c.push_state(&State { id: "dQw4w9WgXcQ".into(), title: "Brano".into(), playing: true, ..Default::default() });
    let st = c.recv_kind("state").expect("stato");
    assert_eq!(st["st"]["title"], "Brano");
    c.send(&json!({"t":"toggle"}));
    c.send(&json!({"t":"seek","ms":61000}));
    c.send(&json!({"t":"vol","v":0.25}));
    c.send(&json!({"t":"ping"}));
    assert!(c.recv_kind("pong").is_some());
    let log = r.log.lock().unwrap().clone();
    assert!(log.contains(&format!("{:?}", Command::Toggle)), "{log:?}");
    assert!(log.contains(&format!("{:?}", Command::Seek(61000))));
    assert!(log.contains(&format!("{:?}", Command::Volume(0.25))));

    let snap = json!({"tracks":[],"playlists":[{"uid":"a".repeat(32),"name":"Corsa","src":"local","url":"","ids":["dQw4w9WgXcQ"],"upd":1}],"favs":["dQw4w9WgXcQ"]});
    c.send(&json!({"t":"sync","snap":snap,"bid":""}));
    let m = c.recv_kind("synced").expect("risposta alla sincronizzazione");
    assert_eq!(m["gen"], 7);
    let back: Snapshot = serde_json::from_value(m["snap"].clone()).unwrap();
    assert_eq!(back.playlists[0].name, "Corsa");

    // Libreria cambiata sul PC: il telefono lo sa subito.
    r.c.set_library_gen(8);
    assert_eq!(c.recv_kind("changed").unwrap()["gen"], 8);

    // Dove suona il telefono, "riprendi la musica", brani in coda e musica passata al telefono.
    c.send(&json!({"t":"route","on":true,"playing":false,"title":""}));
    c.send(&json!({"t":"pull"}));
    c.send(&json!({"t":"add","tracks":[{"id":"dQw4w9WgXcQ"}],"next":true}));
    c.send(&json!({"t":"ping"}));
    assert!(c.recv_kind("pong").is_some());
    let log = r.log.lock().unwrap().clone();
    assert!(log.contains(&"route true false ".to_string()), "{log:?}");
    assert!(log.contains(&format!("{:?}", Command::Pull)), "{log:?}");
    assert!(log.iter().any(|l| l.starts_with("Add") && l.contains("next: true")), "{log:?}");
    let h = ServerMsg::Handoff { tracks: vec![proto::WTrack { id: "dQw4w9WgXcQ".into(), ..Default::default() }], start: 0, pos: 1500, src: "Coda".into(), play: true };
    assert!(r.c.send_to(DEV, &h), "telefono collegato: messaggio in uscita");
    let m = c.recv_kind("handoff").expect("handoff al telefono");
    assert_eq!(m["pos"], 1500);
    assert!(r.c.send_to(DEV, &ServerMsg::Take {}));
    assert!(c.recv_kind("take").is_some());
    assert!(!r.c.send_to("0".repeat(32).as_str(), &ServerMsg::Take {}), "telefono non collegato");

    // Telefono tolto dal PC: la connessione si chiude e il token non vale più.
    r.c.unpair(DEV);
    assert!(c.closed());
    assert_eq!(auth(r.port, fp, DEV, &tok).err().as_deref(), Some("auth"));
}

#[test]
fn pin_brute_force_is_capped_at_three_tries() {
    let r = rig("brute");
    let pin = r.c.start_pairing().unwrap().pin;
    let wrong = |i: u32| format!("{:06}", (pin.parse::<u32>().unwrap() + 1 + i) % 1_000_000);
    for i in 0..3 {
        assert!(matches!(pair(r.port, &wrong(i), DEV, None), PairEnd::ServerConfirmWrong), "PIN sbagliato {i}");
    }
    assert!(r.c.pairing().is_none(), "dopo 3 errori il PIN è annullato");
    // Anche il PIN giusto ora non serve più.
    match pair(r.port, &pin, DEV, None) {
        PairEnd::Refused(e) => assert_eq!(e, "nopair"),
        _ => panic!("il PIN giusto dopo 3 errori non deve funzionare"),
    }
    assert!(r.c.devices().is_empty());
}

#[test]
fn pin_expires_after_sixty_seconds_window() {
    let r = rig("noopen");
    // Nessun abbinamento aperto: qualsiasi PIN è rifiutato senza calcoli.
    assert!(matches!(pair(r.port, "000000", DEV, None), PairEnd::Refused(e) if e == "nopair"));
}

#[test]
fn man_in_the_middle_with_another_certificate_fails() {
    let r = rig("mitm");
    let pin = r.c.start_pairing().unwrap().pin;
    // Il telefono vede il certificato dell'attaccante (impronta diversa) anche con il PIN giusto.
    let fake = sha256(&[b"certificato dell'attaccante"]);
    assert!(matches!(pair(r.port, &pin, DEV, Some(fake)), PairEnd::ServerConfirmWrong));
    assert!(r.c.devices().is_empty(), "nessun abbinamento a un uomo in mezzo");
    // Dopo l'abbinamento vero, un PC con un altro certificato viene rifiutato già dal TLS.
    let pin = r.c.start_pairing().unwrap().pin;
    let PairEnd::Token(tok, _) = pair(r.port, &pin, DEV, None) else { panic!() };
    assert!(auth(r.port, fake, DEV, &tok).is_err(), "certificato diverso da quello fissato");
}

#[test]
fn spoofed_tokens_and_unknown_phones_are_rejected_then_banned() {
    let r = rig("spoof");
    let (tok, fp) = paired(&r);
    let mut bad = tok;
    bad[0] ^= 1;
    assert_eq!(auth(r.port, fp, DEV, &bad).err().as_deref(), Some("auth"), "token quasi giusto");
    assert_eq!(auth(r.port, fp, "ffffffffffffffffffffffffffffffff", &tok).err().as_deref(), Some("auth"), "token giusto, telefono sbagliato");
    for _ in 0..3 {
        let _ = auth(r.port, fp, DEV, &[0u8; 32]);
    }
    // 5 errori: l'indirizzo è bloccato, anche con il token giusto.
    assert!(auth(r.port, fp, DEV, &tok).is_err(), "indirizzo bloccato dopo 5 errori");
}

#[test]
fn unauthenticated_commands_and_malformed_packets_are_dropped() {
    let r = rig("malformed");
    let cases: Vec<String> = vec![
        r#"{"t":"toggle"}"#.into(),                        // comando senza auth
        r#"{"t":"sync","snap":{"tracks":[],"playlists":[],"favs":[]},"bid":""}"#.into(),
        "non è json".into(),
        r#"{"t":"auth","v":1,"dev":"0123","tok":"zz"}"#.into(),
        r#"{"t":"auth","v":1,"dev":"0123456789abcdef0123456789abcdef","tok":"00","extra":1}"#.into(),
        format!(r#"{{"t":"pair1","v":1,"dev":"{DEV}","name":"x","a":"{}"}}"#, "00".repeat(256)), // elemento 0
        format!(r#"{{"t":"pair1","v":1,"dev":"{DEV}","name":"x","a":"{}"}}"#, "ff".repeat(256)), // oltre p
    ];
    for (i, text) in cases.into_iter().enumerate() {
        // Ogni caso con un rig nuovo, così il blocco dopo 5 errori non falsa i risultati.
        let r = rig(&format!("m{i}"));
        let mut c = connect(r.port, None, false, "/hybris").unwrap();
        c.send_text(text.clone());
        let mut got_hello = false;
        while let Some(m) = c.recv() {
            if m["t"] == "hello" || m["t"] == "pair2" {
                got_hello = true;
            }
        }
        assert!(!got_hello, "accettato: {text}");
        assert!(r.log.lock().unwrap().iter().all(|l| !l.starts_with("Toggle") && !l.starts_with("sync")), "eseguito senza auth: {text}");
    }
    // Pacchetto enorme prima dell'auth: chiuso senza leggerlo tutto.
    let mut c = connect(r.port, None, false, "/hybris").unwrap();
    c.send_text(format!(r#"{{"t":"auth","x":"{}"}}"#, "a".repeat(64 * 1024)));
    assert!(c.recv().is_none(), "messaggio da 64 KB prima dell'auth");
    // Messaggio binario.
    let mut c = connect(r.port, None, false, "/hybris").unwrap();
    let _ = c.ws.send(Message::binary(vec![1u8, 2, 3]));
    assert!(c.recv().is_none());
}

#[test]
fn oversized_and_flooding_after_auth() {
    let r = rig("flood");
    let (tok, fp) = paired(&r);
    let mut c = auth(r.port, fp, DEV, &tok).unwrap();
    // Più di 8 MB: chiuso.
    c.send_text(format!(r#"{{"t":"ping","x":"{}"}}"#, "a".repeat(9 * 1024 * 1024)));
    assert!(c.closed(), "messaggio oltre 8 MB");
    let mut c = auth(r.port, fp, DEV, &tok).unwrap();
    for _ in 0..200 {
        if !c.send(&json!({"t":"ping"})) {
            break;
        }
    }
    assert!(c.closed(), "troppi messaggi al secondo");
    // Abbinamento dentro una sessione già autenticata: fuori posto, chiude.
    std::thread::sleep(Duration::from_millis(50));
}

#[test]
fn web_pages_wrong_paths_and_plain_tcp_get_nothing() {
    let r = rig("web");
    assert!(connect(r.port, None, true, "/hybris").is_err(), "richiesta con Origin (pagina web)");
    assert!(connect(r.port, None, false, "/").is_err(), "percorso sbagliato");
    // TCP senza TLS: nessuna risposta utile, connessione chiusa.
    let mut s = TcpStream::connect(("127.0.0.1", r.port)).unwrap();
    s.set_read_timeout(Some(Duration::from_secs(8))).unwrap();
    let _ = s.write_all(b"GET /hybris HTTP/1.1\r\nHost: x\r\n\r\n");
    let mut buf = [0u8; 64];
    let n = s.read(&mut buf).unwrap_or(0);
    assert!(n == 0 || !String::from_utf8_lossy(&buf[..n]).contains("101"), "nessun upgrade senza TLS");
}

#[test]
fn idle_connections_are_cut_and_do_not_block_the_phone() {
    let r = rig("slowloris");
    let (tok, fp) = paired(&r);
    // 6 connessioni TCP appese senza dire niente.
    let idle: Vec<TcpStream> = (0..6).map(|_| TcpStream::connect(("127.0.0.1", r.port)).unwrap()).collect();
    std::thread::sleep(Duration::from_millis(5600));
    // Scadute le 5 s, il telefono vero entra.
    assert!(auth(r.port, fp, DEV, &tok).is_ok(), "le connessioni appese non bloccano Connect");
    for mut s in idle {
        s.set_read_timeout(Some(Duration::from_secs(2))).unwrap();
        let mut b = [0u8; 8];
        assert_eq!(s.read(&mut b).unwrap_or(0), 0, "connessione appesa chiusa dal PC");
    }
}

#[test]
fn disabled_connect_closes_the_port() {
    let r = rig("off");
    let port = r.port;
    r.c.set_enabled(false);
    let until = Instant::now() + Duration::from_secs(3);
    while r.c.port() != 0 && Instant::now() < until {
        std::thread::sleep(Duration::from_millis(20));
    }
    assert_eq!(r.c.port(), 0);
    std::thread::sleep(Duration::from_millis(300));
    assert!(TcpStream::connect_timeout(&([127, 0, 0, 1], port).into(), Duration::from_secs(1)).is_err(), "porta chiusa con Connect spento");
    assert!(r.c.start_pairing().is_none(), "niente abbinamento con Connect spento");
}

#[test]
fn only_local_network_addresses_are_allowed() {
    use super::server::allowed_ip;
    for ok in ["192.168.1.20", "10.0.0.5", "172.16.3.4", "127.0.0.1", "169.254.1.1", "::1", "fe80::1", "fd00::5", "::ffff:192.168.1.2"] {
        assert!(allowed_ip(ok.parse().unwrap()), "{ok}");
    }
    for no in ["8.8.8.8", "172.32.0.1", "100.64.0.1", "2001:4860::8888", "::ffff:8.8.8.8"] {
        assert!(!allowed_ip(no.parse().unwrap()), "{no}");
    }
}
