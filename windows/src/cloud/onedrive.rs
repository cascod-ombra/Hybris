//! OneDrive personale: login Microsoft (OAuth 2, codice + PKCE, client pubblico senza segreto) e
//! file nella cartella dell'app (`/me/drive/special/approot`, permesso Files.ReadWrite.AppFolder).
//!
//! Il login si apre nel browser di sistema; la risposta torna a un indirizzo locale
//! `http://localhost:<porta>/` aperto solo per quel momento su 127.0.0.1 (redirect "loopback",
//! RFC 8252: Microsoft accetta qualsiasi porta per localhost). Il token d'accesso resta in memoria,
//! quello di rinnovo si salva cifrato con DPAPI (state.rs).

use std::io::{Read, Write};
use std::net::{TcpListener, TcpStream};
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

use base64::Engine;
use base64::engine::general_purpose::URL_SAFE_NO_PAD as B64URL;
use serde::Deserialize;

use super::{Http, Method};
use crate::i18n::tr;

pub const AUTHORITY: &str = "https://login.microsoftonline.com/consumers/oauth2/v2.0";
pub const SCOPE: &str = "Files.ReadWrite.AppFolder offline_access";
pub const APPROOT: &str = "https://graph.microsoft.com/v1.0/me/drive/special/approot";

#[derive(Clone, Debug, PartialEq)]
pub enum OdErr {
    Network(String),
    /// Accesso revocato o scaduto: serve collegare di nuovo OneDrive.
    Unlinked(String),
    /// Login annullato nel browser o finestra chiusa.
    Cancelled,
    /// Spazio OneDrive pieno.
    Full,
    /// Altra risposta inattesa (stato HTTP e codice d'errore di Graph).
    Service(String),
}

impl OdErr {
    pub fn message(&self) -> String {
        match self {
            OdErr::Network(_) => tr("Nessuna connessione con OneDrive. Riprova quando sei online.").into(),
            OdErr::Unlinked(_) => tr("OneDrive non è più collegato (accesso scaduto o revocato): collegalo di nuovo.").into(),
            OdErr::Cancelled => tr("Accesso a OneDrive annullato.").into(),
            OdErr::Full => tr("Lo spazio di OneDrive è pieno.").into(),
            OdErr::Service(e) => tf!("OneDrive ha risposto con un errore ({e}). Riprova più tardi."; e = e),
        }
    }
}

/// Verificatore e sfida PKCE (S256).
pub struct Pkce {
    pub verifier: String,
    pub challenge: String,
}

impl Pkce {
    pub fn new() -> Pkce {
        Self::from_bytes(&crate::connect::crypto::random::<32>())
    }
    pub fn from_bytes(b: &[u8]) -> Pkce {
        let verifier = B64URL.encode(b);
        let challenge = B64URL.encode(crate::connect::crypto::sha256(&[verifier.as_bytes()]));
        Pkce { verifier, challenge }
    }
}

pub fn auth_url(client_id: &str, redirect: &str, challenge: &str, state: &str) -> String {
    let mut u = url::Url::parse(&format!("{AUTHORITY}/authorize")).expect("url");
    u.query_pairs_mut()
        .append_pair("client_id", client_id)
        .append_pair("response_type", "code")
        .append_pair("redirect_uri", redirect)
        .append_pair("response_mode", "query")
        .append_pair("scope", SCOPE)
        .append_pair("code_challenge", challenge)
        .append_pair("code_challenge_method", "S256")
        .append_pair("state", state)
        .append_pair("prompt", "select_account");
    u.to_string()
}

#[derive(Clone, Debug)]
pub struct Tokens {
    pub access: String,
    pub refresh: String,
    pub expires_at: Instant,
}

#[derive(Deserialize)]
struct TokenAnswer {
    #[serde(default)]
    access_token: String,
    #[serde(default)]
    refresh_token: String,
    #[serde(default)]
    expires_in: u64,
    #[serde(default)]
    error: String,
}

fn token_call(http: &dyn Http, form: &[(&str, &str)], old_refresh: &str) -> Result<Tokens, OdErr> {
    let r = http.send(&format!("{AUTHORITY}/token"), Method::PostForm(form), None).map_err(|e| OdErr::Network(e.0))?;
    if r.status >= 500 || r.status == 429 {
        return Err(OdErr::Service(format!("HTTP {}", r.status)));
    }
    let a: TokenAnswer = serde_json::from_slice(&r.body).map_err(|_| OdErr::Service(format!("HTTP {}", r.status)))?;
    if !r.ok() || a.access_token.is_empty() {
        // invalid_grant: rinnovo revocato/scaduto; gli altri errori di login portano allo stesso punto.
        return Err(OdErr::Unlinked(if a.error.is_empty() { format!("HTTP {}", r.status) } else { a.error }));
    }
    let refresh = if a.refresh_token.is_empty() { old_refresh.to_string() } else { a.refresh_token };
    if refresh.is_empty() {
        return Err(OdErr::Service(tr("token di rinnovo mancante").into()));
    }
    Ok(Tokens { access: a.access_token, refresh, expires_at: Instant::now() + Duration::from_secs(a.expires_in.clamp(60, 24 * 3600).saturating_sub(60)) })
}

pub fn exchange_code(http: &dyn Http, client_id: &str, code: &str, verifier: &str, redirect: &str) -> Result<Tokens, OdErr> {
    token_call(
        http,
        &[("client_id", client_id), ("grant_type", "authorization_code"), ("code", code), ("redirect_uri", redirect), ("code_verifier", verifier), ("scope", SCOPE)],
        "",
    )
}

pub fn refresh(http: &dyn Http, client_id: &str, refresh_token: &str) -> Result<Tokens, OdErr> {
    token_call(http, &[("client_id", client_id), ("grant_type", "refresh_token"), ("refresh_token", refresh_token), ("scope", SCOPE)], refresh_token)
}

// ------------------------------------------------------------------ login nel browser

/// Porta locale in ascolto per la risposta del login.
pub struct Loopback {
    listeners: Vec<TcpListener>,
    pub redirect: String,
}

impl Loopback {
    /// Ascolta su 127.0.0.1 e, se c'è, anche su [::1] alla stessa porta: il browser può
    /// risolvere "localhost" in IPv6.
    pub fn open() -> std::io::Result<Loopback> {
        let v4 = TcpListener::bind(("127.0.0.1", 0))?;
        let port = v4.local_addr()?.port();
        v4.set_nonblocking(true)?;
        let mut listeners = vec![v4];
        if let Ok(v6) = TcpListener::bind(("::1", port)) {
            if v6.set_nonblocking(true).is_ok() {
                listeners.push(v6);
            }
        }
        Ok(Loopback { listeners, redirect: format!("http://localhost:{port}/") })
    }

    /// Aspetta il ritorno dal browser (al massimo `timeout`) e restituisce il codice.
    pub fn wait_code(&self, state: &str, timeout: Duration, cancel: &AtomicBool) -> Result<String, OdErr> {
        let end = Instant::now() + timeout;
        while Instant::now() < end {
            if cancel.load(Ordering::Relaxed) {
                return Err(OdErr::Cancelled);
            }
            let mut idle = true;
            for l in &self.listeners {
                match l.accept() {
                    Ok((s, _)) => {
                        idle = false;
                        if let Some(r) = handle(s, state) {
                            return r;
                        }
                    }
                    Err(e) if e.kind() == std::io::ErrorKind::WouldBlock => {}
                    Err(e) => return Err(OdErr::Network(e.to_string())),
                }
            }
            if idle {
                std::thread::sleep(Duration::from_millis(150));
            }
        }
        Err(OdErr::Cancelled)
    }
}

const PAGE_OK: &str = "<!doctype html><meta charset=utf-8><title>Hybris</title><body style=\"font-family:sans-serif;padding:40px\"><h2>OneDrive collegato</h2><p>Puoi chiudere questa scheda e tornare a Hybris.</p>";
const PAGE_KO: &str = "<!doctype html><meta charset=utf-8><title>Hybris</title><body style=\"font-family:sans-serif;padding:40px\"><h2>Accesso non completato</h2><p>Torna a Hybris e riprova.</p>";

/// Una richiesta al server locale. None = non era la risposta del login (es. favicon): si aspetta ancora.
fn handle(mut s: TcpStream, state: &str) -> Option<Result<String, OdErr>> {
    let _ = s.set_nonblocking(false);
    let _ = s.set_read_timeout(Some(Duration::from_secs(5)));
    let mut buf = [0u8; 8192];
    let mut n = 0;
    while n < buf.len() {
        match s.read(&mut buf[n..]) {
            Ok(0) => break,
            Ok(k) => {
                n += k;
                if buf[..n].windows(4).any(|w| w == b"\r\n\r\n") {
                    break;
                }
            }
            Err(_) => break,
        }
    }
    let req = String::from_utf8_lossy(&buf[..n]);
    let target = req.lines().next().and_then(|l| l.split_whitespace().nth(1)).unwrap_or("");
    let result = parse_redirect(target, state);
    let page = match &result {
        Some(Ok(_)) => PAGE_OK,
        Some(Err(_)) => PAGE_KO,
        None => {
            let _ = s.write_all(b"HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n");
            return None;
        }
    };
    let _ = write!(s, "HTTP/1.1 200 OK\r\nContent-Type: text/html; charset=utf-8\r\nContent-Length: {}\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n{page}", page.len());
    result
}

/// Legge `/?code=…&state=…` (o `error=…`). Uno `state` diverso è un'altra richiesta: rifiutata.
pub fn parse_redirect(target: &str, state: &str) -> Option<Result<String, OdErr>> {
    let u = url::Url::parse(&format!("http://localhost{target}")).ok()?;
    if u.path() != "/" {
        return None;
    }
    let get = |k: &str| u.query_pairs().find(|(n, _)| n == k).map(|(_, v)| v.into_owned());
    if get("state").as_deref() != Some(state) {
        return if get("code").is_some() || get("error").is_some() { Some(Err(OdErr::Service(tr("state diverso").into()))) } else { None };
    }
    if let Some(e) = get("error") {
        return Some(Err(if e == "access_denied" { OdErr::Cancelled } else { OdErr::Service(e) }));
    }
    get("code").filter(|c| !c.is_empty()).map(Ok)
}

// ------------------------------------------------------------------ file nella cartella dell'app

#[derive(Clone, Debug, PartialEq, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Item {
    pub name: String,
    #[serde(default)]
    pub size: u64,
    #[serde(default)]
    pub last_modified_date_time: String,
}

#[derive(Deserialize)]
struct Children {
    #[serde(default)]
    value: Vec<Item>,
    #[serde(default, rename = "@odata.nextLink")]
    next: Option<String>,
}

/// Pagine di un elenco seguite al massimo (200 file l'una).
const MAX_PAGES: usize = 100;

/// Errore di Graph: 401 = token da rinnovare (lo gestisce `Session`).
fn graph_err(status: u16, body: &[u8]) -> OdErr {
    let code = serde_json::from_slice::<serde_json::Value>(body).ok().and_then(|v| v["error"]["code"].as_str().map(str::to_string)).unwrap_or_default();
    match status {
        401 => OdErr::Unlinked(code),
        403 if code == "accessDenied" => OdErr::Unlinked(code),
        507 => OdErr::Full,
        _ if code == "quotaLimitReached" || code == "insufficientStorage" => OdErr::Full,
        _ => OdErr::Service(if code.is_empty() { format!("HTTP {status}") } else { format!("HTTP {status} {code}") }),
    }
}

/// Nomi dei file di Hybris: solo lettere, cifre, '-' e '.', così stanno nel percorso senza codifica.
pub fn safe_name(name: &str) -> bool {
    !name.is_empty() && !name.starts_with('.') && name.len() <= 100 && name.chars().all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '.')
}

/// Accesso a OneDrive con rinnovo automatico del token.
pub struct Session<'a> {
    pub http: &'a dyn Http,
    pub client_id: String,
    pub tokens: Tokens,
    /// true se il token di rinnovo è cambiato e va salvato.
    pub rotated: bool,
}

impl<'a> Session<'a> {
    /// Da token di rinnovo salvato.
    pub fn resume(http: &'a dyn Http, client_id: &str, refresh_token: &str) -> Result<Session<'a>, OdErr> {
        let t = refresh(http, client_id, refresh_token)?;
        let rotated = t.refresh != refresh_token;
        Ok(Session { http, client_id: client_id.into(), tokens: t, rotated })
    }

    fn renew(&mut self) -> Result<(), OdErr> {
        let t = refresh(self.http, &self.client_id, &self.tokens.refresh)?;
        self.rotated |= t.refresh != self.tokens.refresh;
        self.tokens = t;
        Ok(())
    }

    /// Una chiamata a Graph; con 401 rinnova il token e riprova una volta.
    fn call(&mut self, url: &str, m: Method<'_>) -> Result<super::Resp, OdErr> {
        if Instant::now() >= self.tokens.expires_at {
            self.renew()?;
        }
        for attempt in 0..2 {
            let r = self.http.send(url, m, Some(&self.tokens.access)).map_err(|e| OdErr::Network(e.0))?;
            if r.status == 401 && attempt == 0 {
                self.renew()?;
                continue;
            }
            return Ok(r);
        }
        unreachable!()
    }

    /// `path` è il nome di un file nella cartella dell'app o `cartella/nome`.
    pub fn upload(&mut self, path: &str, body: &[u8]) -> Result<(), OdErr> {
        assert!(safe_path(path));
        let r = self.call(&format!("{APPROOT}:/{path}:/content", APPROOT = APPROOT, path = path), Method::Put(body))?;
        if r.ok() { Ok(()) } else { Err(graph_err(r.status, &r.body)) }
    }

    /// Carica `dir/name`; se la cartella non c'è ancora (404) la crea e riprova una volta.
    pub fn upload_in(&mut self, dir: &str, name: &str, body: &[u8]) -> Result<(), OdErr> {
        let path = format!("{dir}/{name}");
        assert!(safe_path(&path));
        let r = self.call(&format!("{APPROOT}:/{path}:/content", APPROOT = APPROOT, path = path), Method::Put(body))?;
        if r.ok() {
            return Ok(());
        }
        if r.status != 404 {
            return Err(graph_err(r.status, &r.body));
        }
        self.create_folder(dir)?;
        self.upload(&path, body)
    }

    /// Cartella nella cartella dell'app (409 = c'è già: va bene lo stesso).
    pub fn create_folder(&mut self, dir: &str) -> Result<(), OdErr> {
        assert!(safe_name(dir));
        let body = serde_json::json!({ "name": dir, "folder": {}, "@microsoft.graph.conflictBehavior": "fail" }).to_string();
        let r = self.call(&format!("{APPROOT}/children"), Method::PostJson(body.as_bytes()))?;
        if r.ok() || r.status == 409 { Ok(()) } else { Err(graph_err(r.status, &r.body)) }
    }

    /// File della cartella dell'app.
    pub fn list(&mut self) -> Result<Vec<Item>, OdErr> {
        self.list_pages(format!("{APPROOT}/children?$select=name,size,lastModifiedDateTime&$top=200"), false)
    }

    /// File di una sua sottocartella; se la cartella non esiste ancora, nessun file.
    pub fn list_dir(&mut self, dir: &str) -> Result<Vec<Item>, OdErr> {
        assert!(safe_name(dir));
        self.list_pages(format!("{APPROOT}:/{dir}:/children?$select=name,size,lastModifiedDateTime&$top=200", APPROOT = APPROOT, dir = dir), true)
    }

    fn list_pages(&mut self, first: String, missing_is_empty: bool) -> Result<Vec<Item>, OdErr> {
        let mut out = Vec::new();
        let mut url = first;
        for page in 0..MAX_PAGES {
            let r = self.call(&url, Method::Get)?;
            if page == 0 && missing_is_empty && r.status == 404 {
                return Ok(out);
            }
            if !r.ok() {
                return Err(graph_err(r.status, &r.body));
            }
            let c = serde_json::from_slice::<Children>(&r.body).map_err(|_| OdErr::Service(tr("elenco non leggibile").into()))?;
            out.extend(c.value);
            // Il link della pagina dopo deve restare su Graph: il token non va mandato altrove.
            match c.next.filter(|n| n.starts_with("https://graph.microsoft.com/")) {
                Some(n) => url = n,
                None => break,
            }
        }
        Ok(out)
    }

    pub fn download(&mut self, path: &str) -> Result<Vec<u8>, OdErr> {
        assert!(safe_path(path));
        let r = self.call(&format!("{APPROOT}:/{path}:/content", APPROOT = APPROOT, path = path), Method::Get)?;
        if r.ok() { Ok(r.body) } else { Err(graph_err(r.status, &r.body)) }
    }

    /// Cancella un file (già assente = fatto).
    pub fn delete(&mut self, path: &str) -> Result<(), OdErr> {
        assert!(safe_path(path));
        let r = self.call(&format!("{APPROOT}:/{path}:"), Method::Delete)?;
        if r.ok() || r.status == 404 { Ok(()) } else { Err(graph_err(r.status, &r.body)) }
    }
}

/// `nome` o `cartella/nome`, con nomi sicuri.
pub fn safe_path(path: &str) -> bool {
    match path.split_once('/') {
        Some((dir, name)) => safe_name(dir) && safe_name(name),
        None => safe_name(path),
    }
}
