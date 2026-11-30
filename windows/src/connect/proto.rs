//! Messaggi di Connect (JSON in frame di testo WebSocket, dentro TLS). La lettura è rigida:
//! campi sconosciuti, tipi sbagliati, stringhe troppo lunghe o con caratteri di controllo, ID
//! fuori formato e liste troppo grandi fanno rifiutare il messaggio (e chiudere la connessione).
//! Stesso formato di ConnectProtocol.kt su Android.

use std::collections::HashSet;

use serde::{Deserialize, Serialize};
use crate::i18n::tr;

pub const PROTO: u8 = 1;
/// Versione più alta che il PC capisce. La 2 aggiunge i brani dei tuoi file (`local-…`) in
/// playlist e preferiti sincronizzati. Il telefono la usa solo se il PC la annuncia (mDNS "pv"),
/// il PC risponde con quella del telefono: un telefono vecchio resta alla 1, senza quei brani.
pub const PROTO_MAX: u8 = 2;
/// Prima dell'autenticazione si accettano solo messaggi piccoli (auth e abbinamento).
pub const MAX_PREAUTH: usize = 4 * 1024;
/// Dopo: fino a 8 MB (la libreria intera per la sincronizzazione).
pub const MAX_MESSAGE: usize = 8 * 1024 * 1024;

const MAX_TEXT: usize = 300;
const MAX_URL: usize = 600;
pub const MAX_PLAY: usize = 5_000;
const MAX_TRACKS: usize = 30_000;
const MAX_PLAYLISTS: usize = 1_000;
const MAX_IDS_PER_PLAYLIST: usize = 20_000;
const MAX_IDS_TOTAL: usize = 200_000;
const MAX_POS_MS: u64 = 24 * 3600 * 1000;
/// 1 gennaio 2100: date oltre sono spazzatura.
const MAX_TIME_MS: i64 = 4_102_444_800_000;

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct WTrack {
    pub id: String,
    #[serde(default)]
    pub title: String,
    #[serde(default)]
    pub artists: String,
    /// Durata in secondi (0 se ignota).
    #[serde(default)]
    pub dur: u32,
    #[serde(default)]
    pub thumb: String,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct SPlaylist {
    pub uid: String,
    pub name: String,
    pub src: String,
    #[serde(default)]
    pub url: String,
    pub ids: Vec<String>,
    /// Ultima modifica (ms da epoca).
    pub upd: i64,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(deny_unknown_fields)]
pub struct Snapshot {
    pub tracks: Vec<WTrack>,
    pub playlists: Vec<SPlaylist>,
    pub favs: Vec<String>,
}

#[derive(Debug, PartialEq, Deserialize)]
#[serde(tag = "t", rename_all = "lowercase", deny_unknown_fields)]
pub enum ClientMsg {
    Auth { v: u8, dev: String, tok: String },
    Pair1 { v: u8, dev: String, name: String, a: String },
    Pair3 { c: String },
    Toggle {},
    Next {},
    Prev {},
    Seek { ms: u64 },
    Vol { v: f32 },
    Shuffle { on: bool },
    Repeat { m: String },
    Jump { i: u32, id: String },
    Play { tracks: Vec<WTrack>, start: u32, pos: u64, src: String },
    /// `bid`: ID dell'ultima unione che il telefono ha applicato davvero ("" alla prima volta).
    /// Il PC usa la base salvata solo se coincide: se il telefono non ha applicato l'ultima
    /// unione (app chiusa a metà) si unisce senza base, cioè senza cancellare niente.
    Sync { snap: Snapshot, bid: String },
    Ping {},
    /// Dove suona il telefono: `on` = usa questo PC come uscita; altrimenti suona da sé
    /// (`playing` e `title` dicono cosa, per la finestra dei dispositivi del PC).
    Route { on: bool, playing: bool, title: String },
    /// Il telefono riprende lui la musica del PC: il PC risponde con `Handoff` e si ferma.
    Pull {},
    /// Brani in coda sul PC (`next` = subito dopo il corrente), mentre il telefono usa il PC.
    Add { tracks: Vec<WTrack>, next: bool },
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct State {
    pub id: String,
    pub title: String,
    pub artists: String,
    pub thumb: String,
    pub dur: u64,
    pub pos: u64,
    pub playing: bool,
    pub loading: bool,
    pub vol: f32,
    pub shuffle: bool,
    pub repeat: String,
    pub src: String,
    /// Finestra della coda attorno al brano corrente (le code possono avere migliaia di brani).
    pub queue: Vec<WTrack>,
    /// Posizione di `queue[0]` nella coda intera, e lunghezza della coda intera.
    pub qoff: u32,
    pub qlen: u32,
    /// Indice del brano corrente nella coda intera, −1 se non c'è.
    pub cur: i64,
}

#[derive(Debug, Serialize)]
#[serde(tag = "t", rename_all = "lowercase")]
pub enum ServerMsg {
    Pair2 { pc: String, name: String, b: String, c: String },
    Pair4 { tok: String, name: String },
    Hello { v: u8, pc: String, name: String, r#gen: u64 },
    State { st: State },
    Synced { snap: Snapshot, r#gen: u64, bid: String },
    Changed { r#gen: u64 },
    Err { e: String },
    Pong,
    /// Il PC passa la sua coda al telefono, che la suona da sé dal brano `start` a `pos` ms.
    Handoff { tracks: Vec<WTrack>, start: u32, pos: u64, src: String, play: bool },
    /// Il PC chiede al telefono di usarlo come uscita: il telefono gli passa la sua musica.
    Take {},
}

impl ServerMsg {
    pub fn json(&self) -> String {
        serde_json::to_string(self).unwrap_or_else(|_| r#"{"t":"err","e":"internal"}"#.into())
    }
}

pub fn is_hex(s: &str, len: usize) -> bool {
    s.len() == len && s.bytes().all(|c| c.is_ascii_digit() || (b'a'..=b'f').contains(&c))
}

/// ID di YouTube: 11 caratteri [A-Za-z0-9_-].
pub fn is_video_id(s: &str) -> bool {
    s.len() == 11 && s.bytes().all(|c| c.is_ascii_alphanumeric() || c == b'_' || c == b'-')
}

/// ID di un tuo file: "local-" e 16 cifre esadecimali minuscole (personal.rs).
pub fn is_local_id(s: &str) -> bool {
    crate::personal::is_personal(s)
}

/// ID che la sincronizzazione porta con la versione `v` del protocollo.
pub fn is_sync_id(s: &str, v: u8) -> bool {
    is_video_id(s) || (v >= 2 && is_local_id(s))
}

/// Al posto dell'ID di un tuo file nella coda mandata ai telefoni (lo stato va a tutti, anche a
/// quelli alla versione 1, che accettano solo ID di YouTube): 11 caratteri validi, diversi per
/// ogni file, che `Jump` riconosce.
pub fn queue_placeholder(local_id: &str) -> String {
    format!("-{}", &local_id[6..16])
}

fn clean_text(s: &str, max: usize) -> bool {
    s.chars().count() <= max && !s.chars().any(|c| c.is_control())
}

fn clean_url(s: &str) -> bool {
    s.is_empty() || (s.len() <= MAX_URL && s.starts_with("https://") && !s.chars().any(|c| c.is_control() || c.is_whitespace()))
}

/// Testo pulito per l'invio: senza caratteri di controllo e al massimo `max` caratteri.
pub fn clean(s: &str, max: usize) -> String {
    s.chars().filter(|c| !c.is_control()).take(max).collect()
}

/// Link accettato dall'altra parte (https, senza spazi), altrimenti vuoto.
pub fn safe_url(s: &str) -> String {
    if clean_url(s) { s.to_string() } else { String::new() }
}

pub const LIMIT_TRACKS: usize = MAX_TRACKS;
pub const LIMIT_PLAYLISTS: usize = MAX_PLAYLISTS;
pub const LIMIT_IDS_PER_PLAYLIST: usize = MAX_IDS_PER_PLAYLIST;
pub const LIMIT_IDS_TOTAL: usize = MAX_IDS_TOTAL;
pub const LIMIT_TIME_MS: i64 = MAX_TIME_MS;

fn check_track(t: &WTrack) -> Result<(), &'static str> {
    check_track_v(t, 1)
}

fn check_track_v(t: &WTrack, v: u8) -> Result<(), &'static str> {
    if !is_sync_id(&t.id, v) {
        return Err(tr("id brano"));
    }
    if !clean_text(&t.title, MAX_TEXT) || !clean_text(&t.artists, MAX_TEXT) {
        return Err(tr("testo brano"));
    }
    if t.dur > 24 * 3600 {
        return Err("durata");
    }
    if !clean_url(&t.thumb) {
        return Err("copertina");
    }
    Ok(())
}

pub fn check_snapshot(s: &Snapshot, v: u8) -> Result<(), &'static str> {
    if s.tracks.len() > MAX_TRACKS || s.favs.len() > MAX_TRACKS || s.playlists.len() > MAX_PLAYLISTS {
        return Err(tr("troppi elementi"));
    }
    s.tracks.iter().try_for_each(|t| check_track_v(t, v))?;
    if !s.favs.iter().all(|id| is_sync_id(id, v)) {
        return Err(tr("id preferito"));
    }
    let mut uids = HashSet::new();
    let mut total = 0usize;
    for p in &s.playlists {
        if !is_hex(&p.uid, 32) || !uids.insert(p.uid.as_str()) {
            return Err(tr("uid playlist"));
        }
        let name_len = p.name.trim().chars().count();
        if name_len == 0 || !clean_text(&p.name, 200) {
            return Err(tr("nome playlist"));
        }
        if !matches!(p.src.as_str(), "local" | "youtube" | "spotify") || !clean_url(&p.url) {
            return Err(tr("origine playlist"));
        }
        if !(0..=MAX_TIME_MS).contains(&p.upd) {
            return Err(tr("data playlist"));
        }
        total += p.ids.len();
        if p.ids.len() > MAX_IDS_PER_PLAYLIST || total > MAX_IDS_TOTAL || !p.ids.iter().all(|id| is_sync_id(id, v)) {
            return Err(tr("brani playlist"));
        }
    }
    Ok(())
}

/// Controlli di contenuto dopo la lettura del JSON.
pub fn check(m: &ClientMsg, proto: u8) -> Result<(), &'static str> {
    match m {
        ClientMsg::Auth { v, dev, tok } => {
            ((PROTO..=PROTO_MAX).contains(v) && is_hex(dev, 32) && is_hex(tok, 64)).then_some(()).ok_or("auth")
        }
        ClientMsg::Pair1 { v, dev, name, a } => {
            let n = name.trim().chars().count();
            ((PROTO..=PROTO_MAX).contains(v) && is_hex(dev, 32) && (1..=60).contains(&n) && clean_text(name, 60) && is_hex(a, 512)).then_some(()).ok_or("pair1")
        }
        ClientMsg::Pair3 { c } => is_hex(c, 64).then_some(()).ok_or("pair3"),
        ClientMsg::Seek { ms } => (*ms <= MAX_POS_MS).then_some(()).ok_or("seek"),
        ClientMsg::Vol { v } => (v.is_finite() && (0.0..=1.0).contains(v)).then_some(()).ok_or("volume"),
        ClientMsg::Repeat { m } => matches!(m.as_str(), "off" | "all" | "one").then_some(()).ok_or("repeat"),
        ClientMsg::Jump { i, id } => (*i < MAX_PLAY as u32 && is_video_id(id)).then_some(()).ok_or("jump"),
        ClientMsg::Play { tracks, start, pos, src } => {
            if tracks.is_empty() || tracks.len() > MAX_PLAY || *start as usize >= tracks.len() || *pos > MAX_POS_MS || !clean_text(src, 100) {
                return Err("play");
            }
            tracks.iter().try_for_each(check_track)
        }
        ClientMsg::Sync { snap, bid } => {
            if !(bid.is_empty() || is_hex(bid, 32)) {
                return Err("bid");
            }
            check_snapshot(snap, proto)
        }
        ClientMsg::Route { title, .. } => clean_text(title, MAX_TEXT).then_some(()).ok_or("route"),
        ClientMsg::Add { tracks, .. } => {
            if tracks.is_empty() || tracks.len() > MAX_PLAY {
                return Err("add");
            }
            tracks.iter().try_for_each(check_track)
        }
        ClientMsg::Toggle {} | ClientMsg::Next {} | ClientMsg::Prev {} | ClientMsg::Shuffle { .. } | ClientMsg::Ping {} | ClientMsg::Pull {} => Ok(()),
    }
}

/// Lettura rigida: JSON valido, forma esatta, contenuti nei limiti. `proto` è la versione
/// scelta dal telefono all'accesso (prima dell'accesso: [`PROTO`]).
pub fn parse(text: &str, proto: u8) -> Result<ClientMsg, &'static str> {
    let m: ClientMsg = serde_json::from_str(text).map_err(|_| "json")?;
    check(&m, proto)?;
    Ok(m)
}

#[cfg(test)]
mod tests {
    use super::*;

    /// Messaggi letti come dopo un accesso alla versione 1.
    fn parse(t: &str) -> Result<ClientMsg, &'static str> {
        super::parse(t, PROTO)
    }

    const DEV: &str = "0123456789abcdef0123456789abcdef";

    #[test]
    fn accepts_well_formed_messages() {
        let tok = "a".repeat(64);
        assert!(matches!(parse(&format!(r#"{{"t":"auth","v":1,"dev":"{DEV}","tok":"{tok}"}}"#)), Ok(ClientMsg::Auth { .. })));
        assert_eq!(parse(r#"{"t":"toggle"}"#), Ok(ClientMsg::Toggle {}));
        assert_eq!(parse(r#"{"t":"seek","ms":61000}"#), Ok(ClientMsg::Seek { ms: 61000 }));
        assert_eq!(parse(r#"{"t":"vol","v":0.5}"#), Ok(ClientMsg::Vol { v: 0.5 }));
        let play = r#"{"t":"play","tracks":[{"id":"dQw4w9WgXcQ","title":"Never","artists":"Rick","dur":213,"thumb":"https://i.ytimg.com/x.jpg"}],"start":0,"pos":1000,"src":"Preferiti"}"#;
        assert!(matches!(parse(play), Ok(ClientMsg::Play { .. })));
        assert_eq!(parse(r#"{"t":"route","on":true,"playing":false,"title":""}"#), Ok(ClientMsg::Route { on: true, playing: false, title: String::new() }));
        assert_eq!(parse(r#"{"t":"pull"}"#), Ok(ClientMsg::Pull {}));
        assert!(matches!(parse(r#"{"t":"add","tracks":[{"id":"dQw4w9WgXcQ"}],"next":true}"#), Ok(ClientMsg::Add { next: true, .. })));
        assert!(parse(r#"{"t":"add","tracks":[],"next":true}"#).is_err());
        assert!(parse(r#"{"t":"add","tracks":[{"id":"bad"}],"next":false}"#).is_err());
        assert!(parse("{\"t\":\"route\",\"on\":false,\"playing\":true,\"title\":\"a\"}").is_err());
        let h = ServerMsg::Handoff { tracks: vec![WTrack { id: "dQw4w9WgXcQ".into(), ..Default::default() }], start: 0, pos: 5, src: "x".into(), play: true }.json();
        assert!(h.starts_with(r#"{"t":"handoff","tracks":"#), "{h}");
        assert_eq!(ServerMsg::Take {}.json(), r#"{"t":"take"}"#);
    }

    #[test]
    fn rejects_malformed_and_hostile_messages() {
        let bad = [
            "",
            "null",
            "[]",
            "{}",
            r#"{"t":"nope"}"#,
            r#"{"t":"toggle","x":1}"#,                       // campo in più
            r#"{"t":"seek","ms":-1}"#,                       // negativo
            r#"{"t":"seek","ms":"10"}"#,                     // tipo sbagliato
            r#"{"t":"seek","ms":999999999999}"#,             // oltre 24 h
            r#"{"t":"vol","v":1.5}"#,
            r#"{"t":"vol","v":-0.1}"#,
            r#"{"t":"repeat","m":"sempre"}"#,
            r#"{"t":"jump","i":0,"id":"../../etc"}"#,
            r#"{"t":"auth","v":1,"dev":"XYZ","tok":"00"}"#,
            r#"{"t":"auth","v":3,"dev":"0123456789abcdef0123456789abcdef","tok":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa"}"#,
            r#"{"t":"pair1","v":1,"dev":"0123456789abcdef0123456789abcdef","name":"","a":"00"}"#,
            r#"{"t":"play","tracks":[],"start":0,"pos":0,"src":""}"#,
            r#"{"t":"play","tracks":[{"id":"dQw4w9WgXcQ"}],"start":5,"pos":0,"src":""}"#,
            r#"{"t":"play","tracks":[{"id":"dQw4w9WgXcQ","thumb":"javascript:alert(1)"}],"start":0,"pos":0,"src":""}"#,
            r#"{"t":"play","tracks":[{"id":"dQw4w9WgXcQ","title":"a\u0000b"}],"start":0,"pos":0,"src":""}"#,
            r#"{"t":"toggle"} {"t":"next"}"#,                // due messaggi in uno
        ];
        for b in bad {
            assert!(parse(b).is_err(), "accettato: {b}");
        }
        let long = format!(r#"{{"t":"play","tracks":[{{"id":"dQw4w9WgXcQ","title":"{}"}}],"start":0,"pos":0,"src":""}}"#, "x".repeat(301));
        assert!(parse(&long).is_err());
    }

    #[test]
    fn snapshot_limits() {
        let mut s = Snapshot::default();
        assert!(check_snapshot(&s, 1).is_ok());
        s.playlists.push(SPlaylist { uid: "a".repeat(32), name: "Corsa".into(), src: "local".into(), url: String::new(), ids: vec!["dQw4w9WgXcQ".into()], upd: 1 });
        assert!(check_snapshot(&s, 1).is_ok());
        s.playlists.push(s.playlists[0].clone());
        assert_eq!(check_snapshot(&s, 1), Err("uid playlist"), "uid ripetuto");
        s.playlists.pop();
        s.playlists[0].name = "  ".into();
        assert!(check_snapshot(&s, 1).is_err());
        s.playlists[0].name = "Ok".into();
        s.playlists[0].src = "ftp".into();
        assert!(check_snapshot(&s, 1).is_err());
        s.playlists[0].src = "youtube".into();
        s.playlists[0].url = "http://insicuro".into();
        assert!(check_snapshot(&s, 1).is_err());
        s.playlists[0].url = String::new();
        s.playlists[0].upd = -5;
        assert!(check_snapshot(&s, 1).is_err());
        s.playlists[0].upd = 1;
        s.favs = vec!["corto".into()];
        assert!(check_snapshot(&s, 1).is_err());
    }

    #[test]
    fn local_ids_only_from_version_2() {
        let mut s = Snapshot::default();
        s.favs = vec!["local-4f92bbe82ecdce41".into()];
        s.tracks.push(WTrack { id: "local-4f92bbe82ecdce41".into(), title: "Onda".into(), ..Default::default() });
        s.playlists.push(SPlaylist { uid: "a".repeat(32), name: "Mia".into(), src: "local".into(), url: String::new(), ids: vec!["local-4f92bbe82ecdce41".into(), "dQw4w9WgXcQ".into()], upd: 1 });
        assert!(check_snapshot(&s, 2).is_ok());
        assert!(check_snapshot(&s, 1).is_err(), "un telefono alla versione 1 non li riceve mai");
        s.favs = vec!["local-../../x".into()];
        assert!(check_snapshot(&s, 2).is_err());
        // Riproduzione e coda restano solo ID di YouTube, a ogni versione.
        assert!(super::parse(r#"{"t":"add","tracks":[{"id":"local-4f92bbe82ecdce41"}],"next":true}"#, 2).is_err());
        let tok = "a".repeat(64);
        assert!(parse(&format!(r#"{{"t":"auth","v":2,"dev":"{DEV}","tok":"{tok}"}}"#)).is_ok());
        let p = queue_placeholder("local-4f92bbe82ecdce41");
        assert!(is_video_id(&p) && !is_local_id(&p));
        assert_eq!(p, "-4f92bbe82e");
    }
}
