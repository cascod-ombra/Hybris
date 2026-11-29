//! Configurazione InnerTube firmata: stesse regole dell'app Android (InnerTubeConfig.kt).
//!
//! - Da remoto arrivano solo stringhe e numeri validati, mai codice.
//! - config.json è una busta `{"payload": base64(JSON), "signature": base64(DER)}` firmata con
//!   ECDSA P-256 + SHA-256; nell'app c'è solo la chiave pubblica.
//! - Una configurazione nuova è "in prova" finché player e music non funzionano almeno una
//!   volta; se in prova fallisce su 3 brani diversi (o 3 richieste music) si torna alla
//!   precedente e quella nuova non viene più accettata.

use std::collections::HashSet;
use std::path::PathBuf;
use std::sync::{Arc, Mutex, RwLock};

use base64::Engine;
use base64::engine::general_purpose::STANDARD as B64;
use regex_lite::Regex;
use serde::{Deserialize, Serialize};
use serde_json::{Map, Value};
use std::sync::LazyLock;

use crate::diag;

pub const CONFIG_URL: &str = "https://hybris-config.pages.dev/config.json";
pub const CONFIG_PUBLIC_KEY: &str = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEBwQvj48IpIRTKJdjPaXxIno+MUvjTth38PMWrGWnBEHT/AV2IWtLiGX+tflIh9zdF7451XQazeSrVIPjmPdNkQ==";

/// Parametri testuali di un client InnerTube.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct ClientConfig {
    pub client_name: String,
    pub client_version: String,
    #[serde(default)]
    pub api_key: String,
    pub user_agent: String,
    pub base_url: String,
    #[serde(default)]
    pub client_id: String,
    #[serde(default)]
    pub context: Map<String, Value>,
}

#[derive(Clone, Debug, PartialEq)]
pub struct InnerTubeConfig {
    pub player: ClientConfig,
    pub music: ClientConfig,
    pub players: Vec<ClientConfig>,
}

impl InnerTubeConfig {
    /// Client da provare per l'audio: quelli pubblicati e, in coda, quelli integrati che il file
    /// non nomina. Un solo client per nome.
    pub fn player_chain(&self) -> Vec<ClientConfig> {
        let published = if self.players.is_empty() { vec![self.player.clone()] } else { self.players.clone() };
        let mut seen = HashSet::new();
        let chain = published
            .into_iter()
            .chain(defaults::players())
            .filter(|c| seen.insert(c.client_name.clone()))
            .collect::<Vec<_>>();
        opus_first(chain)
    }

    /// Nomi dei client che la configurazione nomina (solo su questi la si giudica).
    pub fn published_names(&self) -> HashSet<String> {
        if self.players.is_empty() {
            [self.player.client_name.clone()].into()
        } else {
            self.players.iter().map(|c| c.client_name.clone()).collect()
        }
    }
}

/// Client che danno solo AAC: misurato il 2026-11-28, IOS_PRODUCER non offre l'Opus 251 (VISIONOS e
/// ANDROID_VR sì). Si mettono in coda qualunque ordine pubblichi il file remoto.
pub const AAC_ONLY: &[&str] = &["IOS_PRODUCER"];

/// Stesso ordine, con i client [`AAC_ONLY`] in fondo (ordinamento stabile).
pub fn opus_first(mut chain: Vec<ClientConfig>) -> Vec<ClientConfig> {
    chain.sort_by_key(|c| AAC_ONLY.contains(&c.client_name.as_str()));
    chain
}

pub mod defaults {
    use super::*;

    fn ctx(pairs: &[(&str, Value)]) -> Map<String, Value> {
        pairs.iter().map(|(k, v)| (k.to_string(), v.clone())).collect()
    }
    fn s(v: &str) -> Value {
        Value::String(v.into())
    }

    /// visionOS restituisce URL audio diretti, senza firma cifrata né parametro "n".
    pub fn player() -> ClientConfig {
        ClientConfig {
            client_name: "VISIONOS".into(),
            client_version: "1.04".into(),
            api_key: String::new(),
            user_agent: "com.google.visionos.youtube/1.04(RealityDevice17,1; U; CPU visionOS 26_6_0 like Mac OS X; IT)".into(),
            base_url: "https://youtubei.googleapis.com/youtubei/v1/".into(),
            client_id: "101".into(),
            context: ctx(&[
                ("clientScreen", s("WATCH")), ("platform", s("MOBILE")), ("deviceMake", s("Apple")),
                ("deviceModel", s("RealityDevice17,1")), ("osName", s("visionOS")), ("osVersion", s("26.6.0.23O770")),
            ]),
        }
    }

    fn ios_producer() -> ClientConfig {
        let ua = "com.google.ios.youtubeproducer/0.147.945 (iPhone16,2; U; CPU iOS 18_3_2 like Mac OS X;)";
        ClientConfig {
            client_name: "IOS_PRODUCER".into(),
            client_version: "0.147.945".into(),
            api_key: String::new(),
            user_agent: ua.into(),
            base_url: "https://www.youtube.com/youtubei/v1/".into(),
            client_id: "92".into(),
            context: ctx(&[
                ("deviceMake", s("Apple")), ("deviceModel", s("iPhone16,2")), ("userAgent", s(ua)),
                ("osName", s("iPhone")), ("osVersion", s("18.3.2.22D82")),
            ]),
        }
    }

    fn android_vr() -> ClientConfig {
        let ua = "com.google.android.apps.youtube.vr.oculus/1.65.10 (Linux; U; Android 12L; eureka-user Build/SQ3A.220605.009.A1) gzip";
        ClientConfig {
            client_name: "ANDROID_VR".into(),
            client_version: "1.65.10".into(),
            api_key: String::new(),
            user_agent: ua.into(),
            base_url: "https://www.youtube.com/youtubei/v1/".into(),
            client_id: "28".into(),
            context: ctx(&[
                ("deviceMake", s("Oculus")), ("deviceModel", s("Quest 3")), ("androidSdkVersion", Value::from(32)),
                ("userAgent", s(ua)), ("osName", s("Android")), ("osVersion", s("12L")),
            ]),
        }
    }

    /// Catena integrata, usata quando il file remoto non c'è o non nomina un client.
    pub fn players() -> Vec<ClientConfig> {
        vec![player(), android_vr(), ios_producer()]
    }

    pub fn music() -> ClientConfig {
        ClientConfig {
            client_name: "WEB_REMIX".into(),
            client_version: "1.20260804.16.00".into(),
            api_key: String::new(),
            user_agent: "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0".into(),
            base_url: "https://music.youtube.com/youtubei/v1/".into(),
            client_id: String::new(),
            context: Map::new(),
        }
    }

    pub fn config() -> InnerTubeConfig {
        InnerTubeConfig { player: player(), music: music(), players: vec![] }
    }
}

// ------------------------------------------------------------------ Validazione

pub const ALLOWED_HOSTS: [&str; 5] =
    ["youtubei.googleapis.com", "www.youtube.com", "m.youtube.com", "music.youtube.com", "youtube.com"];
pub const MAX_PLAYERS: usize = 6;
const MAX_CONTEXT_FIELDS: usize = 16;
const MAX_CONFIG_CHARS: usize = 32_768;
const MAX_ENVELOPE_CHARS: usize = 65_536;
const RESERVED_CONTEXT_KEYS: [&str; 5] = ["clientName", "clientVersion", "hl", "gl", "visitorData"];

fn re(p: &str) -> Regex {
    Regex::new(p).expect("regex")
}
static CLIENT_NAME: LazyLock<Regex> = LazyLock::new(|| re(r"^[A-Z][A-Z0-9_]{1,39}$"));
static CLIENT_VERSION: LazyLock<Regex> = LazyLock::new(|| re(r"^[0-9]{1,4}(\.[0-9]{1,10}){1,4}$"));
static API_KEY: LazyLock<Regex> = LazyLock::new(|| re(r"^([A-Za-z0-9_-]{20,64})?$"));
static USER_AGENT: LazyLock<Regex> = LazyLock::new(|| re(r"^[A-Za-z0-9 ._,;:/()+-]{8,256}$"));
static BASE_PATH: LazyLock<Regex> = LazyLock::new(|| re(r"^/youtubei/v1/?$"));
static CLIENT_ID: LazyLock<Regex> = LazyLock::new(|| re(r"^([0-9]{1,4})?$"));
static CONTEXT_KEY: LazyLock<Regex> = LazyLock::new(|| re(r"^[a-zA-Z][a-zA-Z0-9]{1,39}$"));
static CONTEXT_VALUE: LazyLock<Regex> = LazyLock::new(|| re(r"^[A-Za-z0-9 ._,;:/()+-]{0,256}$"));
static CONTEXT_INT: LazyLock<Regex> = LazyLock::new(|| re(r"^[0-9]{1,10}$"));

/// Elenco degli errori; vuoto se il client è valido.
pub fn errors(c: &ClientConfig) -> Vec<String> {
    let mut e = Vec::new();
    if !CLIENT_NAME.is_match(&c.client_name) { e.push("clientName non valido".into()); }
    if !CLIENT_VERSION.is_match(&c.client_version) { e.push("clientVersion non valida".into()); }
    if !API_KEY.is_match(&c.api_key) { e.push("apiKey non valida".into()); }
    if !USER_AGENT.is_match(&c.user_agent) { e.push("userAgent non valido".into()); }
    if !CLIENT_ID.is_match(&c.client_id) { e.push("clientId non valido".into()); }
    if c.context.len() > MAX_CONTEXT_FIELDS { e.push("troppi campi nel contesto".into()); }
    for (k, v) in &c.context {
        if !CONTEXT_KEY.is_match(k) || RESERVED_CONTEXT_KEYS.contains(&k.as_str()) {
            e.push(format!("campo del contesto {k} non ammesso"));
        } else if !context_value_ok(v) {
            e.push(format!("valore del campo {k} non ammesso"));
        }
    }
    match url::Url::parse(&c.base_url) {
        Err(_) => e.push("baseUrl non valido".into()),
        Ok(u) => {
            let host = u.host_str().unwrap_or("").to_lowercase();
            if u.scheme() != "https" {
                e.push("baseUrl non HTTPS".into());
            } else if !ALLOWED_HOSTS.contains(&host.as_str()) {
                e.push(format!("host {host} non ammesso"));
            } else if u.port().is_some_and(|p| p != 443) {
                e.push("porta non ammessa".into());
            } else if !u.username().is_empty() || u.password().is_some() || u.query().is_some() || u.fragment().is_some() {
                e.push("baseUrl con parti non ammesse".into());
            } else if !BASE_PATH.is_match(u.path()) {
                e.push("percorso baseUrl non ammesso".into());
            }
        }
    }
    e
}

/// Solo testo "sicuro" o interi da 0 a un miliardo: niente booleani, null o decimali.
fn context_value_ok(v: &Value) -> bool {
    match v {
        Value::String(s) => CONTEXT_VALUE.is_match(s),
        Value::Number(n) => CONTEXT_INT.is_match(&n.to_string()) && n.as_u64().is_some_and(|x| x <= 1_000_000_000),
        _ => false,
    }
}

pub fn is_valid(c: &ClientConfig) -> bool {
    errors(c).is_empty()
}

fn normalized(mut c: ClientConfig) -> ClientConfig {
    if !c.base_url.ends_with('/') {
        c.base_url.push('/');
    }
    c
}

#[derive(Deserialize)]
#[serde(rename_all = "camelCase")]
struct RemoteFile {
    #[serde(default)]
    issued_at: i64,
    player: Option<ClientConfig>,
    music: Option<ClientConfig>,
    players: Option<Vec<ClientConfig>>,
}

fn has_nested_context(f: &RemoteFile) -> bool {
    let nested = |c: &ClientConfig| c.context.values().any(|v| v.is_array() || v.is_object());
    f.player.iter().chain(f.music.iter()).chain(f.players.iter().flatten()).any(nested)
}

fn decode(text: &str) -> Option<RemoteFile> {
    if text.chars().count() > MAX_CONFIG_CHARS {
        return None;
    }
    let f: RemoteFile = serde_json::from_str(text).ok()?;
    // Su Android il contesto accetta solo valori semplici: un oggetto o una lista rendono il file illeggibile.
    if has_nested_context(&f) { None } else { Some(f) }
}

/// Interpreta config.json: accetta solo i client validi, gli altri restano quelli integrati.
/// None se il file non è JSON o se nessun client è valido.
pub fn parse(text: &str) -> Option<InnerTubeConfig> {
    let f = decode(text)?;
    let players: Vec<ClientConfig> =
        f.players.unwrap_or_default().into_iter().take(MAX_PLAYERS).filter(is_valid).map(normalized).collect();
    let player = f.player.filter(is_valid).map(normalized).or_else(|| players.first().cloned());
    let music = f.music.filter(is_valid).map(normalized);
    if player.is_none() && music.is_none() {
        return None;
    }
    Some(InnerTubeConfig {
        player: player.unwrap_or_else(defaults::player),
        music: music.unwrap_or_else(defaults::music),
        players,
    })
}

/// Configurazione con la data di emissione (secondi) presa dal contenuto firmato.
#[derive(Clone, Debug)]
pub struct SignedConfig {
    pub issued_at: i64,
    pub config: InnerTubeConfig,
}

/// Come [parse] ma con `issuedAt` obbligatorio e positivo (rifiuta file vecchi riproposti).
pub fn parse_payload(text: &str) -> Option<SignedConfig> {
    let issued_at = decode(text)?.issued_at;
    if issued_at <= 0 {
        return None;
    }
    Some(SignedConfig { issued_at, config: parse(text)? })
}

// ------------------------------------------------------------------ Firma

pub mod signature {
    use super::*;
    use p256::ecdsa::signature::Verifier;
    use p256::ecdsa::{Signature, VerifyingKey};
    use p256::pkcs8::DecodePublicKey;

    /// Chiave pubblica X.509 in base64; None se manca o non è una chiave EC P-256.
    pub fn decode_public_key(b64: &str) -> Option<VerifyingKey> {
        let der = B64.decode(b64.trim()).ok()?;
        VerifyingKey::from_public_key_der(&der).ok()
    }

    #[derive(Deserialize)]
    struct Envelope {
        payload: String,
        signature: String,
    }

    /// Testo del payload se la firma è valida, altrimenti None.
    pub fn open(text: &str, key: &VerifyingKey) -> Option<String> {
        if text.chars().count() > MAX_ENVELOPE_CHARS {
            return None;
        }
        let env: Envelope = serde_json::from_str(text).ok()?;
        let payload = B64.decode(env.payload).ok()?;
        let sig_der = B64.decode(env.signature).ok()?;
        let sig = Signature::from_der(&sig_der).ok()?;
        // Java accetta anche le firme con S "alto": (r, s) e (r, n-s) sono equivalenti.
        let ok = key.verify(&payload, &sig).is_ok()
            || key.verify(&payload, &sig.normalize_s()).is_ok();
        if ok { String::from_utf8(payload).ok() } else { None }
    }
}

// ------------------------------------------------------------------ Stato e rollback

#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum Role {
    Player,
    Music,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct ConfigState {
    pub active: Option<String>,
    pub active_issued_at: i64,
    pub fallback: Option<String>,
    pub fallback_issued_at: i64,
    pub player_confirmed: bool,
    pub music_confirmed: bool,
    pub player_failures: Vec<String>,
    pub music_failures: u32,
    pub rejected: Vec<i64>,
}

impl Default for ConfigState {
    fn default() -> Self {
        ConfigState {
            active: None,
            active_issued_at: 0,
            fallback: None,
            fallback_issued_at: 0,
            player_confirmed: true,
            music_confirmed: true,
            player_failures: vec![],
            music_failures: 0,
            rejected: vec![],
        }
    }
}

impl ConfigState {
    pub fn on_trial(&self) -> bool {
        self.active.is_some() && !(self.player_confirmed && self.music_confirmed)
    }
}

/// Regole pure per accettare, confermare o scartare una configurazione.
pub mod health {
    use super::*;
    pub const FAILURES_FOR_ROLLBACK: usize = 3;
    const MAX_REJECTED: usize = 20;

    /// Accettata solo se più recente dell'attiva e di quelle scartate.
    pub fn accept(s: &ConfigState, issued_at: i64, payload: &str) -> Option<ConfigState> {
        let floor = s.active_issued_at.max(s.rejected.iter().copied().max().unwrap_or(0));
        if issued_at <= floor {
            return None;
        }
        // Se l'attiva era ancora in prova non è mai stata confermata: il ritorno resta alla precedente.
        let keep_old = s.on_trial();
        Some(ConfigState {
            active: Some(payload.to_string()),
            active_issued_at: issued_at,
            fallback: if keep_old { s.fallback.clone() } else { s.active.clone() },
            fallback_issued_at: if keep_old { s.fallback_issued_at } else { s.active_issued_at },
            player_confirmed: false,
            music_confirmed: false,
            player_failures: vec![],
            music_failures: 0,
            rejected: s.rejected.clone(),
        })
    }

    /// None se non cambia nulla.
    pub fn success(s: &ConfigState, role: Role) -> Option<ConfigState> {
        match role {
            Role::Player if !s.player_confirmed => {
                Some(ConfigState { player_confirmed: true, player_failures: vec![], ..s.clone() })
            }
            Role::Music if !s.music_confirmed => Some(ConfigState { music_confirmed: true, music_failures: 0, ..s.clone() }),
            _ => None,
        }
    }

    /// Conta un fallimento "di configurazione" (mai gli errori di rete). Restituisce il nuovo
    /// stato (None se invariato) e true se ha fatto tornare alla configurazione precedente.
    pub fn failure(s: &ConfigState, role: Role, key: &str) -> (Option<ConfigState>, bool) {
        if s.active.is_none() {
            return (None, false);
        }
        let next = match role {
            Role::Player => {
                if s.player_confirmed || s.player_failures.iter().any(|k| k == key) {
                    return (None, false);
                }
                let mut n = s.clone();
                n.player_failures.push(key.to_string());
                n
            }
            Role::Music => {
                if s.music_confirmed {
                    return (None, false);
                }
                ConfigState { music_failures: s.music_failures + 1, ..s.clone() }
            }
        };
        if next.player_failures.len() < FAILURES_FOR_ROLLBACK && (next.music_failures as usize) < FAILURES_FOR_ROLLBACK {
            return (Some(next), false);
        }
        let mut rejected = s.rejected.clone();
        rejected.push(s.active_issued_at);
        let skip = rejected.len().saturating_sub(MAX_REJECTED);
        (
            Some(ConfigState {
                active: s.fallback.clone(),
                active_issued_at: s.fallback_issued_at,
                rejected: rejected.split_off(skip),
                ..ConfigState::default()
            }),
            true,
        )
    }
}

// ------------------------------------------------------------------ Repository

#[derive(Serialize, Deserialize, Default)]
#[serde(rename_all = "camelCase")]
struct SavedFile {
    state: ConfigState,
    fetched_at_ms: u64,
}

/// Configurazione attiva: integrata → salvata (se valida) → aggiornata da remoto.
pub struct ConfigRepository {
    path: PathBuf,
    key: Option<p256::ecdsa::VerifyingKey>,
    state: Mutex<ConfigState>,
    current: RwLock<Arc<InnerTubeConfig>>,
}

fn config_of(payload: Option<&str>) -> InnerTubeConfig {
    payload.and_then(parse_payload).map(|s| s.config).unwrap_or_else(defaults::config)
}

impl ConfigRepository {
    pub fn new(path: PathBuf, public_key_b64: &str) -> Self {
        ConfigRepository {
            path,
            key: signature::decode_public_key(public_key_b64),
            state: Mutex::new(ConfigState::default()),
            current: RwLock::new(Arc::new(defaults::config())),
        }
    }

    pub fn current(&self) -> Arc<InnerTubeConfig> {
        self.current.read().unwrap().clone()
    }

    pub fn state(&self) -> ConfigState {
        self.state.lock().unwrap().clone()
    }

    /// Carica lo stato salvato; ogni payload viene rivalidato prima dell'uso.
    pub fn load_saved(&self) {
        let Ok(text) = std::fs::read_to_string(&self.path) else { return };
        let Ok(saved) = serde_json::from_str::<SavedFile>(&text) else {
            diag::log("Config InnerTube: file salvato illeggibile, uso i parametri integrati");
            return;
        };
        *self.current.write().unwrap() = Arc::new(config_of(saved.state.active.as_deref()));
        *self.state.lock().unwrap() = saved.state;
    }

    fn save(&self, s: ConfigState) {
        *self.current.write().unwrap() = Arc::new(config_of(s.active.as_deref()));
        let fetched_at_ms =
            std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis() as u64).unwrap_or(0);
        let body = serde_json::to_string(&SavedFile { state: s.clone(), fetched_at_ms }).unwrap_or_default();
        // Scrittura atomica: file temporaneo e poi rinomina.
        let tmp = self.path.with_extension("tmp");
        if std::fs::write(&tmp, body).is_ok() {
            let _ = std::fs::rename(&tmp, &self.path);
        }
        *self.state.lock().unwrap() = s;
    }

    /// Scarica config.json (solo HTTPS) e lo usa solo se firmato, valido e più recente.
    pub fn refresh(&self, http: &ureq::Agent, url: &str) -> bool {
        if url.is_empty() {
            diag::log("Config InnerTube: nessun URL remoto, uso i parametri integrati");
            return false;
        }
        if !url.starts_with("https://") {
            diag::log("Config InnerTube: URL remoto non HTTPS, ignorato");
            return false;
        }
        if self.key.is_none() {
            diag::log("Config InnerTube: chiave pubblica assente o non valida, file remoto ignorato");
            return false;
        }
        let text = match http.get(url).call() {
            Ok(mut r) if r.status().is_success() => match r.body_mut().with_config().limit(MAX_ENVELOPE_CHARS as u64 * 4).read_to_string() {
                Ok(t) => t,
                Err(e) => {
                    diag::log(format!("Config InnerTube non letta ({e}), uso i parametri attuali"));
                    return false;
                }
            },
            Ok(r) => {
                diag::log(format!("Config InnerTube: HTTP {}, uso i parametri attuali", r.status().as_u16()));
                return false;
            }
            Err(e) => {
                diag::log(format!("Config InnerTube non scaricata ({e}), uso i parametri attuali"));
                return false;
            }
        };
        self.apply(&text)
    }

    /// Applica una busta già scaricata (usata anche dai test).
    pub fn apply(&self, text: &str) -> bool {
        let Some(key) = self.key.as_ref() else { return false };
        let Some(payload) = signature::open(text, key) else {
            diag::log("Config InnerTube: firma mancante o non valida, file ignorato");
            return false;
        };
        let Some(signed) = parse_payload(&payload) else {
            diag::log("Config InnerTube: firma valida ma contenuto non valido, file ignorato");
            return false;
        };
        let state = self.state();
        if signed.issued_at == state.active_issued_at {
            return false;
        }
        let Some(next) = health::accept(&state, signed.issued_at, &payload) else {
            diag::log(format!("Config InnerTube: file del {} più vecchio o già scartato, ignorato", signed.issued_at));
            return false;
        };
        self.save(next);
        let chain: Vec<String> =
            signed.config.player_chain().iter().map(|c| format!("{} {}", c.client_name, c.client_version)).collect();
        diag::log(format!(
            "Config InnerTube aggiornata ({}, in prova): player {}, music {}",
            signed.issued_at,
            chain.join(" > "),
            signed.config.music.client_version
        ));
        true
    }

    pub fn report_success(&self, role: Role) {
        let state = self.state();
        if !state.on_trial() {
            return;
        }
        if let Some(next) = health::success(&state, role) {
            let confirmed = !next.on_trial();
            let at = next.active_issued_at;
            self.save(next);
            if confirmed {
                diag::log(format!("Config InnerTube {at} confermata: funziona"));
            }
        }
    }

    pub fn report_failure(&self, role: Role, key: &str) {
        let state = self.state();
        if !state.on_trial() {
            return;
        }
        let (next, rolled_back) = health::failure(&state, role, key);
        if let Some(next) = next {
            let target = if next.active.is_none() {
                "parametri integrati".to_string()
            } else {
                format!("configurazione {}", next.active_issued_at)
            };
            self.save(next);
            if rolled_back {
                diag::log(format!(
                    "Config InnerTube {} scartata dopo {} errori: torno a {target}",
                    state.active_issued_at,
                    health::FAILURES_FOR_ROLLBACK
                ));
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn valid_client() -> ClientConfig {
        defaults::player()
    }

    #[test]
    fn defaults_are_valid() {
        for c in defaults::players().iter().chain([defaults::music()].iter()) {
            assert!(errors(c).is_empty(), "{} {:?}", c.client_name, errors(c));
        }
    }

    #[test]
    fn rejects_bad_hosts_and_urls() {
        for url in [
            "http://www.youtube.com/youtubei/v1/",
            "https://evil.com/youtubei/v1/",
            "https://www.youtube.com:8443/youtubei/v1/",
            "https://user@www.youtube.com/youtubei/v1/",
            "https://www.youtube.com/youtubei/v1/?x=1",
            "https://www.youtube.com/youtubei/v1/#f",
            "https://www.youtube.com/other/",
            "not a url",
        ] {
            let c = ClientConfig { base_url: url.into(), ..valid_client() };
            assert!(!is_valid(&c), "{url} should be rejected");
        }
        let ok = ClientConfig { base_url: "https://www.youtube.com:443/youtubei/v1".into(), ..valid_client() };
        assert!(is_valid(&ok));
    }

    #[test]
    fn rejects_bad_context() {
        let mut c = valid_client();
        c.context.insert("hl".into(), Value::String("en".into()));
        assert!(!is_valid(&c), "reserved key");
        let mut c = valid_client();
        c.context.insert("flag".into(), Value::Bool(true));
        assert!(!is_valid(&c), "boolean");
        let mut c = valid_client();
        c.context.insert("num".into(), serde_json::json!(1.5));
        assert!(!is_valid(&c), "decimal");
        let mut c = valid_client();
        c.context.insert("num".into(), serde_json::json!(-1));
        assert!(!is_valid(&c), "negative");
        let mut c = valid_client();
        c.context.insert("num".into(), serde_json::json!(2_000_000_000u64));
        assert!(!is_valid(&c), "too large");
        let mut c = valid_client();
        c.context.insert("txt".into(), Value::String("<script>".into()));
        assert!(!is_valid(&c), "unsafe chars");
    }

    #[test]
    fn parse_keeps_valid_clients_and_falls_back() {
        let text = serde_json::json!({
            "issuedAt": 5,
            "players": [
                {"clientName": "BAD name", "clientVersion": "1.0", "userAgent": "agent/1.0", "baseUrl": "https://www.youtube.com/youtubei/v1"},
                {"clientName": "IOS", "clientVersion": "20.10.4", "userAgent": "com.google.ios.youtube/20.10.4", "baseUrl": "https://www.youtube.com/youtubei/v1"}
            ]
        })
        .to_string();
        let c = parse(&text).unwrap();
        assert_eq!(c.players.len(), 1);
        assert_eq!(c.player.client_name, "IOS");
        assert!(c.player.base_url.ends_with('/'));
        assert_eq!(c.music, defaults::music());
        let chain: Vec<_> = c.player_chain().into_iter().map(|c| c.client_name).collect();
        assert_eq!(chain, ["IOS", "VISIONOS", "ANDROID_VR", "IOS_PRODUCER"]);
        assert!(parse("{}").is_none());
        assert!(parse("not json").is_none());
        assert!(parse_payload(&serde_json::json!({"player": defaults::player()}).to_string()).is_none(), "no issuedAt");
        let nested = serde_json::json!({"issuedAt": 1, "player": {"clientName": "IOS", "clientVersion": "1.0", "userAgent": "agent/1.0",
            "baseUrl": "https://www.youtube.com/youtubei/v1/", "context": {"x": [1]}}}).to_string();
        assert!(parse(&nested).is_none(), "nested context makes the file unreadable");
        let big = format!("{{\"issuedAt\":1,\"pad\":\"{}\"}}", "a".repeat(MAX_CONFIG_CHARS));
        assert!(parse(&big).is_none());
    }

    #[test]
    fn duplicate_names_appear_once_and_limit_six() {
        let mut list = vec![];
        for _ in 0..10 {
            list.push(defaults::player());
        }
        let text = serde_json::json!({"issuedAt": 1, "players": list}).to_string();
        let c = parse(&text).unwrap();
        assert_eq!(c.players.len(), MAX_PLAYERS);
        let chain: Vec<_> = c.player_chain().into_iter().map(|c| c.client_name).collect();
        assert_eq!(chain, ["VISIONOS", "ANDROID_VR", "IOS_PRODUCER"]);
    }

    fn signed_state(issued: i64) -> ConfigState {
        health::accept(&ConfigState::default(), issued, "p1").unwrap()
    }

    #[test]
    fn accept_only_newer() {
        let s = signed_state(10);
        assert!(s.on_trial());
        assert_eq!(s.fallback, None);
        assert!(health::accept(&s, 10, "x").is_none());
        assert!(health::accept(&s, 9, "x").is_none());
        let mut s2 = ConfigState { rejected: vec![50], ..ConfigState::default() };
        assert!(health::accept(&s2, 40, "x").is_none(), "older than a rejected one");
        s2 = health::accept(&s2, 60, "x").unwrap();
        assert_eq!(s2.active_issued_at, 60);
    }

    #[test]
    fn confirm_then_new_keeps_confirmed_as_fallback() {
        let s = signed_state(10);
        let s = health::success(&s, Role::Player).unwrap();
        assert!(s.on_trial());
        let s = health::success(&s, Role::Music).unwrap();
        assert!(!s.on_trial());
        assert!(health::success(&s, Role::Music).is_none());
        let s = health::accept(&s, 20, "p2").unwrap();
        assert_eq!(s.fallback.as_deref(), Some("p1"));
        assert_eq!(s.fallback_issued_at, 10);
        // Una terza mentre la seconda è in prova: il ritorno resta alla prima confermata.
        let s = health::accept(&s, 30, "p3").unwrap();
        assert_eq!(s.fallback.as_deref(), Some("p1"));
    }

    #[test]
    fn rollback_after_three_distinct_tracks() {
        let s = signed_state(10);
        let (s, rb) = health::failure(&s, Role::Player, "a");
        let s = s.unwrap();
        assert!(!rb);
        let (same, _) = health::failure(&s, Role::Player, "a");
        assert!(same.is_none(), "same track counts once");
        let (s, _) = health::failure(&s, Role::Player, "b");
        let (s, rb) = health::failure(&s.unwrap(), Role::Player, "c");
        assert!(rb);
        let s = s.unwrap();
        assert_eq!(s.active, None);
        assert_eq!(s.rejected, vec![10]);
        assert!(health::accept(&s, 10, "p1").is_none(), "rejected one never comes back");
    }

    #[test]
    fn music_failures_and_confirmed_ignored() {
        let s = signed_state(10);
        let mut cur = s.clone();
        for i in 0..2 {
            let (n, rb) = health::failure(&cur, Role::Music, "search");
            assert!(!rb, "{i}");
            cur = n.unwrap();
        }
        let (n, rb) = health::failure(&cur, Role::Music, "search");
        assert!(rb);
        assert_eq!(n.unwrap().active, None);
        let confirmed = health::success(&s, Role::Player).unwrap();
        assert!(health::failure(&confirmed, Role::Player, "z").0.is_none());
        assert!(health::failure(&ConfigState::default(), Role::Player, "z").0.is_none());
    }

    #[test]
    fn rejected_list_is_capped() {
        let mut s = ConfigState { rejected: (1..=20).collect(), ..ConfigState::default() };
        s = health::accept(&s, 100, "p").unwrap();
        for k in ["a", "b", "c"] {
            s = health::failure(&s, Role::Player, k).0.unwrap();
        }
        assert_eq!(s.rejected.len(), 20);
        assert_eq!(*s.rejected.last().unwrap(), 100);
        assert_eq!(s.rejected[0], 2);
    }

    #[test]
    fn signature_rejects_tampering() {
        let key = signature::decode_public_key(CONFIG_PUBLIC_KEY).expect("embedded key");
        assert!(signature::decode_public_key("").is_none());
        assert!(signature::decode_public_key("AAAA").is_none());
        let env = serde_json::json!({"payload": B64.encode(b"{}"), "signature": B64.encode([0x30, 0x06, 0x02, 0x01, 0x01, 0x02, 0x01, 0x01])}).to_string();
        assert!(signature::open(&env, &key).is_none());
        assert!(signature::open("garbage", &key).is_none());
    }
}
