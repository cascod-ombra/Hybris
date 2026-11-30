//! Stato su Discord (Rich Presence): "Sta ascoltando" con titolo, artista, copertina e barra del
//! tempo. Si parla direttamente con l'app Discord del PC sulla pipe locale `discord-ipc-N`: niente
//! librerie e niente server. Spento di base. Con Discord chiuso riprova da solo; quando la pipe si
//! chiude (Hybris o Discord chiusi) Discord toglie lo stato da sé.

use std::io::{self, Read, Write};
use std::sync::mpsc::{self, Receiver, RecvTimeoutError, Sender};
use std::time::{Duration, Instant};

use serde_json::{json, Value};

use crate::queue::Track;
use crate::i18n::tr;

/// Logo di Hybris per i brani senza copertina (e piccolo, sopra la copertina).
pub const LOGO_URL: &str = "https://raw.githubusercontent.com/cascod-ombra/Hybris/main/windows/assets/logo_chroma_256.png";

/// App "Hybris" sul Discord Developer Portal. Non è un segreto: lo vede chiunque guardi lo stato.
const APP_ID: &str = "1576932188623081492";

/// ID dell'applicazione Discord: quello di Hybris, o un altro dalla build (HYBRIS_DISCORD_APP_ID).
pub fn app_id() -> Option<&'static str> {
    valid_id(option_env!("HYBRIS_DISCORD_APP_ID").unwrap_or(APP_ID)).or(valid_id(APP_ID))
}

fn valid_id(s: &str) -> Option<&str> {
    let s = s.trim();
    ((17..=20).contains(&s.len()) && s.bytes().all(|b| b.is_ascii_digit())).then_some(s)
}

/// Ciò che si mostra su Discord.
#[derive(Clone, Debug, PartialEq)]
pub struct Presence {
    pub video_id: String,
    pub title: String,
    pub artist: String,
    pub cover: String,
    /// Inizio del brano in ms dal 1970 (adesso − posizione) e fine, se la durata è nota.
    pub start_ms: i64,
    pub end_ms: Option<i64>,
}

impl Presence {
    pub fn new(t: &Track, position_ms: u64, duration_ms: u64, now_ms: i64) -> Presence {
        let start_ms = now_ms - position_ms as i64;
        Presence {
            video_id: t.id.clone(),
            title: t.title.clone(),
            artist: t.artists.clone(),
            cover: cover_for(t),
            start_ms,
            end_ms: (duration_ms > 0).then(|| start_ms + duration_ms as i64),
        }
    }

    /// Già mostrato: stesso brano e stessi tempi a meno di 2 s (un seek sposta l'inizio).
    pub fn same_as(&self, o: &Presence) -> bool {
        self.video_id == o.video_id
            && self.title == o.title
            && self.artist == o.artist
            && self.cover == o.cover
            && (self.start_ms - o.start_ms).abs() <= 2_000
            && self.end_ms.is_some() == o.end_ms.is_some()
    }
}

/// Copertina per il riquadro quadrato di Discord: quella di YouTube Music (già quadrata). Per i video
/// la miniatura hqdefault è 4:3 con bande nere nell'immagine: meglio mqdefault, 16:9 senza bande,
/// che Discord ritaglia al centro.
fn cover_for(t: &Track) -> String {
    let video_frame = t.thumbnail.trim().is_empty() || t.thumbnail.contains("i.ytimg.com/");
    match (video_frame, is_video_id(&t.id)) {
        (false, _) => t.high_thumb(),
        (true, true) => format!("https://i.ytimg.com/vi/{}/mqdefault.jpg", t.id),
        (true, false) => String::new(),
    }
}

fn same(a: &Option<Presence>, b: &Option<Presence>) -> bool {
    match (a, b) {
        (None, None) => true,
        (Some(a), Some(b)) => a.same_as(b),
        _ => false,
    }
}

/// Testo per Discord: da 2 a 128 caratteri.
fn text(s: &str, fallback: &str) -> String {
    let s = s.trim();
    let s = if s.is_empty() { fallback } else { s };
    let mut out: String = if s.chars().count() > 128 { s.chars().take(127).chain(['…']).collect() } else { s.to_string() };
    if out.chars().count() < 2 {
        out.push('\u{3164}'); // carattere vuoto ma visibile per Discord
    }
    out
}

fn is_video_id(id: &str) -> bool {
    id.len() == 11 && id.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
}

/// L'attività "Sta ascoltando" (tipo 2) come la vuole SET_ACTIVITY.
pub fn activity_json(p: &Presence) -> Value {
    let title = text(&p.title, tr("Brano"));
    let cover_ok = p.cover.starts_with("https://") && p.cover.len() <= 256;
    let mut assets = json!({
        "large_image": if cover_ok { p.cover.as_str() } else { LOGO_URL },
        "large_text": title,
    });
    if cover_ok {
        assets["small_image"] = json!(LOGO_URL);
        assets["small_text"] = json!("Hybris");
    }
    let mut timestamps = json!({ "start": p.start_ms });
    if let Some(end) = p.end_ms {
        timestamps["end"] = json!(end);
    }
    let mut a = json!({
        "type": 2,
        // Nella lista amici: "Sta ascoltando <titolo>" invece del nome dell'app.
        "status_display_type": 2,
        "details": title,
        "state": text(&p.artist, "Artista sconosciuto"),
        "timestamps": timestamps,
        "assets": assets,
    });
    if is_video_id(&p.video_id) {
        a["buttons"] = json!([{ "label": "Ascolta su YouTube Music", "url": format!("https://music.youtube.com/watch?v={}", p.video_id) }]);
    }
    a
}

// --- Protocollo: [op u32 LE][lunghezza u32 LE][JSON] ---

const OP_HANDSHAKE: u32 = 0;
const OP_FRAME: u32 = 1;
const OP_CLOSE: u32 = 2;

fn write_frame(w: &mut impl Write, op: u32, v: &Value) -> io::Result<()> {
    let body = serde_json::to_vec(v)?;
    let mut buf = Vec::with_capacity(8 + body.len());
    buf.extend_from_slice(&op.to_le_bytes());
    buf.extend_from_slice(&(body.len() as u32).to_le_bytes());
    buf.extend_from_slice(&body);
    w.write_all(&buf)?;
    w.flush()
}

fn read_frame(r: &mut impl Read) -> io::Result<(u32, Value)> {
    let mut head = [0u8; 8];
    r.read_exact(&mut head)?;
    let op = u32::from_le_bytes(head[..4].try_into().unwrap());
    let len = u32::from_le_bytes(head[4..].try_into().unwrap()) as usize;
    if len > 1 << 20 {
        return Err(io::Error::new(io::ErrorKind::InvalidData, tr("messaggio di Discord troppo grande")));
    }
    let mut body = vec![0u8; len];
    r.read_exact(&mut body)?;
    let v = serde_json::from_slice(&body).map_err(|e| io::Error::new(io::ErrorKind::InvalidData, e))?;
    Ok((op, v))
}

pub trait Conn: Read + Write + Send {}
impl<T: Read + Write + Send> Conn for T {}

/// Saluto: Discord risponde READY, o chiude (ID dell'app non valido → InvalidInput).
fn handshake(c: &mut dyn Conn, id: &str) -> io::Result<()> {
    write_frame(&mut ConnIo(c), OP_HANDSHAKE, &json!({ "v": 1, "client_id": id }))?;
    let (op, v) = read_frame(&mut ConnIo(c))?;
    if op == OP_FRAME && v["evt"] == "READY" {
        return Ok(());
    }
    let why = v["message"].as_str().unwrap_or(tr("risposta inattesa")).to_string();
    let kind = if op == OP_CLOSE { io::ErrorKind::InvalidInput } else { io::ErrorKind::InvalidData };
    Err(io::Error::new(kind, tf!("Discord ha rifiutato il collegamento: {why}"; why = why)))
}

/// Imposta (o toglie, con None) l'attività. Un ERROR di Discord torna come testo, non come guasto
/// della pipe: rimandare lo stesso dato darebbe lo stesso errore.
fn set_activity(c: &mut dyn Conn, p: Option<&Presence>, nonce: u64) -> io::Result<Option<String>> {
    let activity = p.map_or(Value::Null, activity_json);
    let n = nonce.to_string();
    let msg = json!({ "cmd": "SET_ACTIVITY", "args": { "pid": std::process::id(), "activity": activity }, "nonce": n });
    write_frame(&mut ConnIo(c), OP_FRAME, &msg)?;
    loop {
        let (op, v) = read_frame(&mut ConnIo(c))?;
        if op == OP_CLOSE {
            return Err(io::Error::new(io::ErrorKind::ConnectionAborted, tr("Discord ha chiuso il collegamento")));
        }
        if v["nonce"] == n.as_str() {
            return Ok((v["evt"] == "ERROR").then(|| v["data"]["message"].as_str().unwrap_or("errore").to_string()));
        }
    }
}

/// `&mut dyn Conn` come Read + Write (i metodi generici vogliono un tipo con dimensione).
struct ConnIo<'a>(&'a mut dyn Conn);
impl Read for ConnIo<'_> {
    fn read(&mut self, b: &mut [u8]) -> io::Result<usize> {
        self.0.read(b)
    }
}
impl Write for ConnIo<'_> {
    fn write(&mut self, b: &[u8]) -> io::Result<usize> {
        self.0.write(b)
    }
    fn flush(&mut self) -> io::Result<()> {
        self.0.flush()
    }
}

/// Pipe dell'app Discord (la prima libera tra discord-ipc-0 e -9).
fn connect_pipe() -> io::Result<Box<dyn Conn>> {
    let mut last = io::Error::new(io::ErrorKind::NotFound, tr("Discord non è aperto"));
    for i in 0..10 {
        match std::fs::OpenOptions::new().read(true).write(true).open(format!(r"\\.\pipe\discord-ipc-{i}")) {
            Ok(f) => return Ok(Box::new(f)),
            Err(e) => last = e,
        }
    }
    Err(last)
}

// --- Quando mandare: raffiche raccolte e pause brevi ignorate ---

#[derive(Clone, Copy)]
struct Timing {
    /// Tra due invii (Discord accetta circa 5 aggiornamenti ogni 20 s).
    gap: Duration,
    /// Una pausa toglie lo stato solo dopo questo tempo: pausa e ripresa al volo non lampeggiano.
    pause_grace: Duration,
    /// Discord chiuso: si riprova dopo.
    retry: Duration,
    /// ID rifiutato da Discord: si riprova molto più tardi.
    bad_id_retry: Duration,
}

const TIMING: Timing = Timing {
    gap: Duration::from_secs(3),
    pause_grace: Duration::from_secs(5),
    retry: Duration::from_secs(15),
    bad_id_retry: Duration::from_secs(600),
};

struct Pacer {
    t: Timing,
    /// Quello che Discord mostra adesso.
    shown: Option<Presence>,
    want: Option<Presence>,
    want_since: Instant,
    last_send: Option<Instant>,
}

impl Pacer {
    fn new(t: Timing, now: Instant) -> Pacer {
        Pacer { t, shown: None, want: None, want_since: now, last_send: None }
    }

    fn set(&mut self, p: Option<Presence>, now: Instant) {
        if !same(&p, &self.want) {
            self.want = p;
            self.want_since = now;
        }
    }

    /// Quando mandare il prossimo aggiornamento (None = niente da fare).
    fn due(&self) -> Option<Instant> {
        if same(&self.want, &self.shown) {
            return None;
        }
        let after_gap = self.last_send.map(|l| l + self.t.gap);
        let at = if self.want.is_none() { self.want_since + self.t.pause_grace } else { self.want_since };
        Some(after_gap.map_or(at, |g| g.max(at)))
    }

    fn sent(&mut self, now: Instant) {
        self.shown = self.want.clone();
        self.last_send = Some(now);
    }
}

enum Msg {
    Set(Option<Presence>),
    Stop,
}

fn run(rx: Receiver<Msg>, id: String, t: Timing, mut connect: impl FnMut() -> io::Result<Box<dyn Conn>>, log: impl Fn(String)) {
    let mut pacer = Pacer::new(t, Instant::now());
    let mut conn: Option<Box<dyn Conn>> = None;
    let mut next_connect = Instant::now();
    let mut nonce = 0u64;
    let mut last_err = String::new();
    loop {
        let now = Instant::now();
        let mut at = pacer.due();
        if conn.is_none() {
            // Senza collegamento non c'è niente da togliere: Discord lo ha già fatto.
            if pacer.want.is_none() {
                pacer.shown = None;
                at = None;
            } else {
                at = at.map(|a| a.max(next_connect));
            }
        }
        let wait = at.map_or(Duration::from_secs(3600), |a| a.saturating_duration_since(now));
        match rx.recv_timeout(wait) {
            Ok(Msg::Set(p)) => {
                pacer.set(p, Instant::now());
                continue;
            }
            Ok(Msg::Stop) | Err(RecvTimeoutError::Disconnected) => return,
            Err(RecvTimeoutError::Timeout) => {}
        }
        let now = Instant::now();
        if pacer.due().is_none_or(|d| d > now) {
            continue;
        }
        if conn.is_none() {
            if pacer.want.is_none() || now < next_connect {
                continue;
            }
            let c = connect().and_then(|mut c| handshake(c.as_mut(), &id).map(|_| c));
            match c {
                Ok(c) => {
                    conn = Some(c);
                    log("Discord collegato".into());
                    last_err.clear();
                }
                Err(e) => {
                    next_connect = now + if e.kind() == io::ErrorKind::InvalidInput { t.bad_id_retry } else { t.retry };
                    let msg = format!("Discord: {e}");
                    if msg != last_err {
                        log(msg.clone());
                        last_err = msg;
                    }
                    continue;
                }
            }
        }
        nonce += 1;
        let c = conn.as_mut().unwrap();
        match set_activity(c.as_mut(), pacer.want.as_ref(), nonce) {
            Ok(err) => {
                if let Some(e) = err {
                    log(format!("Discord non accetta lo stato: {e}"));
                }
                pacer.sent(now);
            }
            Err(e) => {
                log(format!("Discord scollegato: {e}"));
                conn = None;
                pacer.shown = None;
                next_connect = now + Duration::from_secs(2).min(t.retry);
            }
        }
    }
}

/// Lo stato su Discord acceso: un thread tiene il collegamento. Lasciarlo cadere lo spegne.
pub struct Discord {
    tx: Sender<Msg>,
    last: Option<Option<Presence>>,
}

impl Discord {
    pub fn start(id: &str) -> Discord {
        Discord::spawn(id, TIMING, connect_pipe, |m| crate::diag::log(m))
    }

    fn spawn(id: &str, t: Timing, connect: impl FnMut() -> io::Result<Box<dyn Conn>> + Send + 'static, log: impl Fn(String) + Send + 'static) -> Discord {
        let (tx, rx) = mpsc::channel();
        let id = id.to_string();
        let _ = std::thread::Builder::new().name("discord".into()).spawn(move || run(rx, id, t, connect, log));
        Discord { tx, last: None }
    }

    /// Stato attuale (None = niente in riproduzione): parte solo se è cambiato.
    pub fn update(&mut self, p: Option<Presence>) {
        if self.last.as_ref().is_some_and(|l| same(l, &p)) {
            return;
        }
        self.last = Some(p.clone());
        let _ = self.tx.send(Msg::Set(p));
    }
}

impl Drop for Discord {
    fn drop(&mut self) {
        let _ = self.tx.send(Msg::Stop);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use std::collections::VecDeque;
    use std::sync::{Arc, Mutex};

    fn track(id: &str, title: &str, artists: &str) -> Track {
        Track { id: id.into(), title: title.into(), artists: artists.into(), duration: "3:00".into(), ..Default::default() }
    }

    #[test]
    fn app_id_must_be_a_discord_snowflake() {
        assert_eq!(valid_id(" 1234567890123456789 "), Some("1234567890123456789"));
        assert_eq!(valid_id(""), None);
        assert_eq!(valid_id("12345"), None);
        assert_eq!(valid_id("12345678901234567x9"), None);
    }

    #[test]
    fn activity_shows_title_artist_cover_and_time() {
        let p = Presence::new(&track("jXKYTBJG2ok", "Victory Lap", "SHIVA e Sfera Ebbasta"), 30_000, 180_000, 1_000_000);
        let a = activity_json(&p);
        assert_eq!(a["type"], 2);
        assert_eq!(a["details"], "Victory Lap");
        assert_eq!(a["state"], "SHIVA e Sfera Ebbasta");
        assert_eq!(a["timestamps"]["start"], 970_000);
        assert_eq!(a["timestamps"]["end"], 1_150_000);
        assert_eq!(a["assets"]["large_image"], "https://i.ytimg.com/vi/jXKYTBJG2ok/mqdefault.jpg");
        assert_eq!(a["assets"]["small_image"], LOGO_URL);
        assert_eq!(a["buttons"][0]["url"], "https://music.youtube.com/watch?v=jXKYTBJG2ok");
        assert!(a["buttons"][0]["label"].as_str().unwrap().chars().count() <= 32);
    }

    #[test]
    fn square_music_covers_are_kept_and_video_frames_lose_the_black_bars() {
        let mut t = track("BKi8sIU-q9Q", "Ringo Starr", "Pinguini Tattici Nucleari");
        t.thumbnail = "https://yt3.googleusercontent.com/abc=w226-h226-l90-rj".into();
        assert_eq!(cover_for(&t), t.high_thumb());
        assert!(cover_for(&t).contains("w544-h544"));
        t.thumbnail = "https://i.ytimg.com/vi/BKi8sIU-q9Q/hqdefault.jpg?sqp=x".into();
        assert_eq!(cover_for(&t), "https://i.ytimg.com/vi/BKi8sIU-q9Q/mqdefault.jpg");
        t.id = "brano-locale".into();
        assert_eq!(cover_for(&t), "", "senza video: il logo di Hybris");
    }

    #[test]
    fn odd_texts_and_missing_data_stay_valid_for_discord() {
        let long = "a".repeat(300);
        let mut p = Presence::new(&track("x", &long, " "), 0, 0, 5_000);
        p.cover = "http://insicuro/x.jpg".into();
        let a = activity_json(&p);
        assert_eq!(a["details"].as_str().unwrap().chars().count(), 128);
        assert!(a["details"].as_str().unwrap().ends_with('…'));
        assert_eq!(a["state"], "Artista sconosciuto");
        assert!(a["timestamps"].get("end").is_none(), "durata sconosciuta: niente fine");
        assert_eq!(a["assets"]["large_image"], LOGO_URL);
        assert!(a["assets"].get("small_image").is_none());
        assert!(a.get("buttons").is_none(), "id non valido: niente pulsante");
        let one = activity_json(&Presence::new(&track("jXKYTBJG2ok", "X", "Y"), 0, 1, 0));
        assert_eq!(one["details"].as_str().unwrap().chars().count(), 2);
        assert_eq!(one["state"].as_str().unwrap().chars().count(), 2);
    }

    #[test]
    fn same_track_with_drift_is_not_resent_but_a_seek_is() {
        let t = track("jXKYTBJG2ok", "A", "B");
        let a = Presence::new(&t, 10_000, 180_000, 100_000);
        assert!(a.same_as(&Presence::new(&t, 11_200, 180_000, 101_000)));
        assert!(!a.same_as(&Presence::new(&t, 60_000, 180_000, 101_000)));
        assert!(!a.same_as(&Presence::new(&track("Q1U3KSpMNSc", "A", "B"), 10_000, 180_000, 100_000)));
    }

    #[test]
    fn frames_round_trip() {
        let mut buf = Vec::new();
        write_frame(&mut buf, OP_FRAME, &json!({ "a": "è" })).unwrap();
        assert_eq!(&buf[..4], &1u32.to_le_bytes());
        let (op, v) = read_frame(&mut buf.as_slice()).unwrap();
        assert_eq!((op, v), (OP_FRAME, json!({ "a": "è" })));
        let mut huge = Vec::new();
        huge.extend_from_slice(&1u32.to_le_bytes());
        huge.extend_from_slice(&(10u32 << 20).to_le_bytes());
        assert!(read_frame(&mut huge.as_slice()).is_err());
    }

    fn fast() -> Timing {
        Timing { gap: Duration::from_millis(60), pause_grace: Duration::from_millis(150), retry: Duration::from_millis(80), bad_id_retry: Duration::from_secs(60) }
    }

    #[test]
    fn pacer_waits_out_short_pauses_and_bursts() {
        let t0 = Instant::now();
        let mut p = Pacer::new(fast(), t0);
        let pr = Presence::new(&track("jXKYTBJG2ok", "A", "B"), 0, 1000, 0);
        p.set(Some(pr.clone()), t0);
        assert_eq!(p.due(), Some(t0));
        p.sent(t0);
        assert_eq!(p.due(), None);
        // Pausa: si toglie solo dopo la grazia.
        let t1 = t0 + Duration::from_millis(10);
        p.set(None, t1);
        assert_eq!(p.due(), Some(t1 + fast().pause_grace));
        // Ripresa al volo: niente da mandare.
        p.set(Some(pr.clone()), t1 + Duration::from_millis(20));
        assert_eq!(p.due(), None);
        // Brano nuovo subito dopo un invio: aspetta la distanza minima.
        let other = Presence::new(&track("Q1U3KSpMNSc", "C", "D"), 0, 1000, 0);
        p.set(Some(other), t1);
        assert_eq!(p.due(), Some(t0 + fast().gap));
    }

    /// Finto Discord: risponde READY al saluto e alle richieste con lo stesso nonce.
    struct Fake {
        input: VecDeque<u8>,
        log: Arc<Mutex<Vec<Value>>>,
        reject: bool,
        broken: bool,
    }

    impl Read for Fake {
        fn read(&mut self, b: &mut [u8]) -> io::Result<usize> {
            if self.input.is_empty() {
                return Err(io::Error::new(io::ErrorKind::BrokenPipe, "chiuso"));
            }
            let n = b.len().min(self.input.len());
            for x in b.iter_mut().take(n) {
                *x = self.input.pop_front().unwrap();
            }
            Ok(n)
        }
    }

    impl Write for Fake {
        fn write(&mut self, b: &[u8]) -> io::Result<usize> {
            if self.broken {
                return Err(io::Error::new(io::ErrorKind::BrokenPipe, "chiuso"));
            }
            let (op, v) = read_frame(&mut &b[..]).unwrap();
            self.log.lock().unwrap().push(v.clone());
            let mut out = Vec::new();
            if op == OP_HANDSHAKE {
                if self.reject {
                    write_frame(&mut out, OP_CLOSE, &json!({ "code": 4000, "message": "Invalid Client ID" })).unwrap();
                } else {
                    write_frame(&mut out, OP_FRAME, &json!({ "cmd": "DISPATCH", "evt": "READY", "nonce": null })).unwrap();
                }
            } else {
                write_frame(&mut out, OP_FRAME, &json!({ "cmd": "SET_ACTIVITY", "evt": null, "nonce": v["nonce"] })).unwrap();
            }
            self.input.extend(out);
            Ok(b.len())
        }
        fn flush(&mut self) -> io::Result<()> {
            Ok(())
        }
    }

    fn wait_for(log: &Arc<Mutex<Vec<Value>>>, n: usize) -> Vec<Value> {
        let t = Instant::now();
        while log.lock().unwrap().len() < n && t.elapsed() < Duration::from_secs(3) {
            std::thread::sleep(Duration::from_millis(5));
        }
        log.lock().unwrap().clone()
    }

    #[test]
    fn talks_to_discord_and_reconnects_after_it_restarts() {
        let log = Arc::new(Mutex::new(Vec::new()));
        let attempts = Arc::new(Mutex::new(0));
        let (l, a) = (log.clone(), attempts.clone());
        // Primo tentativo: Discord chiuso. Poi aperto.
        let connect = move || -> io::Result<Box<dyn Conn>> {
            let mut n = a.lock().unwrap();
            *n += 1;
            if *n == 1 {
                return Err(io::Error::new(io::ErrorKind::NotFound, "Discord non è aperto"));
            }
            Ok(Box::new(Fake { input: VecDeque::new(), log: l.clone(), reject: false, broken: false }))
        };
        let mut d = Discord::spawn("1234567890123456789", fast(), connect, |_| {});
        let t = track("jXKYTBJG2ok", "Victory Lap", "SHIVA");
        d.update(Some(Presence::new(&t, 0, 180_000, 1_000)));
        d.update(Some(Presence::new(&t, 500, 180_000, 1_500))); // stesso stato: non riparte
        let got = wait_for(&log, 2);
        assert_eq!(got[0]["client_id"], "1234567890123456789");
        assert_eq!(got[1]["cmd"], "SET_ACTIVITY");
        assert_eq!(got[1]["args"]["activity"]["details"], "Victory Lap");
        assert_eq!(*attempts.lock().unwrap(), 2, "dopo il primo errore riprova");
        // Pausa lunga: lo stato si toglie (activity null).
        d.update(None);
        let got = wait_for(&log, 3);
        assert!(got[2]["args"]["activity"].is_null());
        std::thread::sleep(Duration::from_millis(100));
        assert_eq!(log.lock().unwrap().len(), 3, "niente invii doppi");
    }

    #[test]
    fn a_rejected_app_id_is_not_retried_in_a_loop() {
        let log = Arc::new(Mutex::new(Vec::new()));
        let l = log.clone();
        let connect = move || -> io::Result<Box<dyn Conn>> { Ok(Box::new(Fake { input: VecDeque::new(), log: l.clone(), reject: true, broken: false })) };
        let mut d = Discord::spawn("1234567890123456789", fast(), connect, |_| {});
        d.update(Some(Presence::new(&track("jXKYTBJG2ok", "A", "B"), 0, 1000, 0)));
        std::thread::sleep(Duration::from_millis(400));
        assert_eq!(log.lock().unwrap().len(), 1, "un solo saluto, poi attesa lunga");
    }
}
