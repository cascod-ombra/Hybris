//! Riproduzione: download a blocchi con Range (googlevideo rallenta le richieste senza Range),
//! decodifica Opus (libopus) o AAC (symphonia) in f32 e uscita WASAPI condivisa alla frequenza
//! del brano: niente ricampionamento nostro, se serve converte il mixer di Windows (come il
//! mixer di Android).
//!
//! Il thread di controllo tiene la coda (queue.rs) e il cancello del brano successivo (gate.rs).
//! Ogni brano è una sessione con le sue bandierine: cambiare brano ferma la vecchia sessione
//! senza aspettarla (prima il thread di controllo restava fermo finché il brano precedente non
//! finiva di risolversi). Dopo un calo di rete o un URL scaduto a metà brano si rinnova l'URL e
//! si riprende dallo stesso byte; se non si può, si riparte dallo stesso punto (come
//! handlePlayerError e YtDataSource su Android).

use std::io::{Read, Seek, SeekFrom};
use std::sync::atomic::{AtomicBool, AtomicU32, AtomicU64, Ordering};
use std::sync::mpsc::{Receiver, RecvTimeoutError, Sender, channel};
use std::sync::{Arc, Condvar, Mutex};
use std::thread;
use std::time::{Duration, Instant};

use cpal::traits::{DeviceTrait, HostTrait, StreamTrait};
use symphonia::core::codecs::CodecParameters;
use symphonia::core::codecs::audio::AudioDecoderOptions;
use symphonia::core::codecs::registry::CodecRegistry;
use symphonia::core::errors::Error as SymError;
use symphonia::core::formats::probe::Hint;
use symphonia::core::formats::{FormatOptions, SeekMode, SeekTo, TrackType};
use symphonia::core::io::{MediaSource, MediaSourceStream, MediaSourceStreamOptions};
use symphonia::core::meta::MetadataOptions;
use symphonia::core::units::Time;

use crate::diag;
use crate::extractor::{AudioQuality, Extractor, ResolveError};
use crate::gate::{NextTrackGate, prefetch_due};
use crate::queue::{Added, Previous, Queue, QueueItem, Track};
use crate::settings::Settings;
use crate::i18n::tr;

const CHUNK: u64 = 1024 * 1024;
/// Rinnovi dell'URL di fila senza scaricare niente (MAX_URL_REFRESHES su Android).
const MAX_URL_REFRESHES: u32 = 2;
/// Un 403 su un URL più giovane di così è un rifiuto (client penalizzato); più vecchio è una
/// scadenza (FRESH_URL_MS).
const FRESH_URL: Duration = Duration::from_secs(30 * 60);
/// Tentativi sullo stesso brano dopo un errore recuperabile, con attese 1, 2, 4, 8 s.
const MAX_RECOVERY_ATTEMPTS: u32 = 4;
/// Brani di fila non riprodotti prima di fermarsi.
const MAX_CONSECUTIVE_ERRORS: u32 = 3;
/// Cambi di brano più vicini di così: la risoluzione aspetta un attimo (clic ripetuti su Avanti).
const QUICK_SWITCH: Duration = Duration::from_millis(500);
/// Anticipo iniziale del crossfade: il brano successivo impiega un attimo ad aprirsi. Poi si impara
/// quanto ci mette davvero (dsp::learn_lead).
const CROSSFADE_LEAD_MS: u64 = crate::dsp::LEAD_MIN_MS;
/// Il brano successivo si prepara con questo margine in più prima dell'inizio del crossfade.
const CROSSFADE_PREP_MS: u64 = 3_000;
/// Quanto prima del solito si ascolta il finale per anticipare il passaggio.
const QUIET_WINDOW_MS: u64 = 15_000;
/// La coda deve restare quieta (o muta) così a lungo: un attimo di pausa non basta.
const QUIET_HOLD_MS: u64 = 1_500;
const SILENT_HOLD_MS: u64 = 700;
const SILENT_FADE_MS: u32 = 1_500;
const NET_NOTE: &str = "Connessione persa: riprendo appena torna la rete";

// ------------------------------------------------------------------ Sessione

/// Come è finita una sessione.
#[derive(Debug)]
enum Outcome {
    Ended,
    /// Il brano non si può riprodurre: si passa al successivo.
    Unplayable(String),
    /// Si riprova dallo stesso punto (con attese crescenti).
    Recoverable(String),
    /// Senza rete: si aspetta che torni, senza limite (come su Android).
    Offline(String),
    /// Niente uscita audio: inutile andare avanti.
    Fatal(String),
}

/// Bandierine di una sessione (un brano). Il controllo tiene solo l'ultima; le vecchie, fermate,
/// finiscono da sole.
struct SessionCtl {
    generation: u64,
    video_id: String,
    start_ms: u64,
    stop: AtomicBool,
    paused: AtomicBool,
    seek: Mutex<Option<u64>>,
    frames: AtomicU64,
    rate: AtomicU32,
    /// Ritardo tra la consegna dei campioni alla scheda audio e il suono (microsecondi, misurato).
    latency_us: AtomicU32,
    flush: AtomicBool,
    /// L'uscita audio è sparita (dispositivo scollegato o flusso invalidato): si riparte dalla posizione.
    output_lost: AtomicBool,
    note: Mutex<String>,
    outcome: Mutex<Option<Outcome>>,
    /// Frame davvero consegnati alla scheda da quando è aperta l'uscita (per le dissolvenze).
    played: AtomicU64,
    /// Crossfade: entrata in dissolvenza (ms, 0 = no) e uscita da `fade_out_at` frame suonati.
    fade_in_ms: AtomicU32,
    fade_out_at: AtomicU64,
    fade_out_ms: AtomicU32,
    /// Uscita in dissolvenza finita: la sessione è muta e si può fermare.
    faded: AtomicBool,
    /// Il finale del brano (dsp::LevelMeter): da quanti ms è molto sotto la media o muto.
    quiet_ms: AtomicU64,
    silent_ms: AtomicU64,
    /// Brano entrato col crossfade: il suo silenzio iniziale si salta (al massimo 2 s).
    trim_lead: AtomicBool,
}

impl SessionCtl {
    fn new(generation: u64, video_id: String, start_ms: u64, paused: bool) -> SessionCtl {
        SessionCtl {
            generation,
            video_id,
            start_ms,
            stop: AtomicBool::new(false),
            paused: AtomicBool::new(paused),
            seek: Mutex::new(None),
            frames: AtomicU64::new(0),
            latency_us: AtomicU32::new(0),
            rate: AtomicU32::new(0),
            flush: AtomicBool::new(false),
            output_lost: AtomicBool::new(false),
            note: Mutex::new(String::new()),
            outcome: Mutex::new(None),
            played: AtomicU64::new(0),
            fade_in_ms: AtomicU32::new(0),
            fade_out_at: AtomicU64::new(u64::MAX),
            fade_out_ms: AtomicU32::new(0),
            faded: AtomicBool::new(false),
            quiet_ms: AtomicU64::new(0),
            silent_ms: AtomicU64::new(0),
            trim_lead: AtomicBool::new(false),
        }
    }

    /// Bassi del bass swap (dB) al frame `p`: tagliati in entrata, tolti in uscita, 0 fuori dal crossfade.
    /// `gone`: frame dal quale il brano che esce si è spento (i bassi passano subito a questo).
    fn bass_db(&self, p: u64, rate: u32, gone: Option<u64>) -> f32 {
        let per_ms = rate as u64 / 1000;
        let fi = self.fade_in_ms.load(Ordering::Relaxed) as u64 * per_ms;
        let mut db = 0.0;
        if fi > 0 && p < fi {
            let t = p as f32 / fi as f32;
            let s = gone.map_or(t, |g| crate::dsp::forced_swap(t, p.saturating_sub(g) as f32 / rate as f32));
            db += crate::dsp::bass_in_at(t, s);
        }
        let at = self.fade_out_at.load(Ordering::Relaxed);
        if p >= at {
            let len = (self.fade_out_ms.load(Ordering::Relaxed) as u64 * per_ms).max(1);
            db += crate::dsp::bass_out((p - at) as f32 / len as f32);
        }
        db.max(crate::dsp::SWAP_CUT_DB)
    }

    /// Guadagno della dissolvenza per il frame numero `p` (contato da `played`).
    /// `gone`: come in `bass_db`; da lì chi entra sale al pieno in poco (niente buco a metà).
    fn fade_gain(&self, p: u64, rate: u32, gone: Option<u64>) -> f32 {
        let per_ms = rate as u64 / 1000;
        let mut g = 1.0;
        let fi = self.fade_in_ms.load(Ordering::Relaxed) as u64 * per_ms;
        if fi > 0 && p < fi {
            let t = p as f32 / fi as f32;
            let t = gone.map_or(t, |g| crate::dsp::forced_rise(t, p.saturating_sub(g) as f32 / rate as f32));
            g *= crate::dsp::fade_in(t);
        }
        let at = self.fade_out_at.load(Ordering::Relaxed);
        if p >= at {
            let len = (self.fade_out_ms.load(Ordering::Relaxed) as u64 * per_ms).max(1);
            g *= crate::dsp::fade_out((p - at) as f32 / len as f32);
        }
        g
    }

    fn stopped(&self) -> bool {
        self.stop.load(Ordering::Relaxed)
    }

    fn position_ms(&self) -> u64 {
        match self.rate.load(Ordering::Relaxed) {
            0 => self.start_ms,
            r => self.frames.load(Ordering::Relaxed) * 1000 / r as u64,
        }
    }

    /// Posizione di quello che si sente adesso: i campioni consegnati meno il ritardo dell'uscita
    /// (in pausa la scheda ha già suonato tutto quello che aveva).
    fn heard_ms(&self) -> u64 {
        let p = self.position_ms();
        if self.paused.load(Ordering::Relaxed) || self.rate.load(Ordering::Relaxed) == 0 {
            return p;
        }
        p.saturating_sub(self.latency_us.load(Ordering::Relaxed) as u64 / 1000)
    }

    fn set_note(&self, n: &str) {
        let mut note = self.note.lock().unwrap();
        if *note != n {
            *note = n.to_string();
        }
    }

    /// Attesa interrotta dallo stop; false se la sessione è stata fermata.
    fn sleep(&self, d: Duration) -> bool {
        let end = Instant::now() + d;
        while !self.stopped() {
            let now = Instant::now();
            if now >= end {
                return true;
            }
            thread::sleep((end - now).min(Duration::from_millis(20)));
        }
        false
    }
}

// ------------------------------------------------------------------ Flusso HTTP

#[derive(Clone, Debug)]
enum DlError {
    /// Il primo blocco ha risposto 403/404/410: URL rifiutato.
    Rejected(String),
    Unplayable(String),
    Recoverable(String),
}

impl DlError {
    fn msg(&self) -> &str {
        match self {
            DlError::Rejected(m) | DlError::Unplayable(m) | DlError::Recoverable(m) => m,
        }
    }
}

#[derive(Default)]
struct DlState {
    /// Byte arrivati finora (riservati subito della misura del brano, se si conosce).
    data: Vec<u8>,
    /// Download finito: i byte non cambiano più e si possono scrivere su disco senza copiarli.
    frozen: Option<Arc<Vec<u8>>>,
    /// Brano salvato nella cache su disco: si legge dal file e i byte in memoria si liberano.
    disk: Option<std::fs::File>,
    total: u64,
    done: bool,
    error: Option<DlError>,
}

/// Oltre questa misura non si riserva in anticipo (un contentLength sbagliato non blocca la RAM).
const MAX_RESERVE: u64 = 128 * 1024 * 1024;

impl DlState {
    fn new(total: u64) -> DlState {
        DlState { data: Vec::with_capacity(total.min(MAX_RESERVE) as usize), total, ..Default::default() }
    }

    /// Byte che si possono già leggere.
    fn have(&self) -> u64 {
        if self.disk.is_some() {
            self.total
        } else if let Some(f) = &self.frozen {
            f.len() as u64
        } else {
            self.data.len() as u64
        }
    }

    /// Copia in `out` i byte da `pos` (già controllato: `pos < have()`).
    fn read_at(&self, pos: u64, out: &mut [u8]) -> std::io::Result<usize> {
        if let Some(f) = &self.disk {
            use std::os::windows::fs::FileExt;
            let n = ((self.total - pos) as usize).min(out.len());
            return f.seek_read(&mut out[..n], pos);
        }
        let src: &[u8] = self.frozen.as_deref().map(Vec::as_slice).unwrap_or(&self.data);
        let p = pos as usize;
        let n = (src.len() - p).min(out.len());
        out[..n].copy_from_slice(&src[p..p + n]);
        Ok(n)
    }

    /// Fine del download: i byte diventano condivisibili (per la cache) senza copia.
    fn freeze(&mut self) {
        let mut data = std::mem::take(&mut self.data);
        if data.capacity() > data.len() + 1024 * 1024 {
            data.shrink_to_fit();
        }
        self.frozen = Some(Arc::new(data));
    }
}

struct DlShared {
    st: Mutex<DlState>,
    cv: Condvar,
    cancel: AtomicBool,
    ctl: Arc<SessionCtl>,
}

impl DlShared {
    fn cancelled(&self) -> bool {
        self.cancel.load(Ordering::Relaxed) || self.ctl.stopped()
    }

    fn pause(&self, d: Duration) -> bool {
        self.ctl.sleep(d) && !self.cancelled()
    }
}

/// Esito del rinnovo dell'URL a metà brano.
enum Fresh {
    Url(String, Instant),
    Stop,
    Fail(DlError),
}

type Refresh = Box<dyn FnMut(&str, Instant) -> Fresh + Send>;

/// Sorgente leggibile e riposizionabile: i byte arrivano in sottofondo, la lettura aspetta.
struct HttpStream {
    sh: Arc<DlShared>,
    pos: u64,
}

fn parse_total(content_range: &str) -> Option<u64> {
    content_range.rsplit('/').next()?.trim().parse().ok()
}

impl HttpStream {
    /// Avvia il download; `known_len` è contentLength del formato (0 se ignoto).
    /// `save`: qualità e formato con cui mettere il brano in cache quando il download finisce.
    fn open(http: ureq::Agent, url: String, known_len: u64, resolved_at: Instant, ctl: Arc<SessionCtl>, refresh: Refresh, save: Option<(AudioQuality, bool, String)>) -> Self {
        let sh = Arc::new(DlShared {
            st: Mutex::new(DlState::new(known_len)),
            cv: Condvar::new(),
            cancel: AtomicBool::new(false),
            ctl,
        });
        let bg = sh.clone();
        thread::Builder::new()
            .name("hybris-download".into())
            .spawn(move || {
                download(http, url, resolved_at, bg.clone(), refresh);
                if let Some((q, opus, src)) = save {
                    save_complete(&bg, q, opus, &src);
                }
            })
            .expect("thread download");
        HttpStream { sh, pos: 0 }
    }

    /// Aspetta il primo blocco.
    fn wait_first(&self) -> Result<(), DlError> {
        let mut st = self.sh.st.lock().unwrap();
        while st.have() == 0 && !st.done && st.error.is_none() && !self.sh.cancelled() {
            st = self.sh.cv.wait_timeout(st, Duration::from_millis(100)).unwrap().0;
        }
        match &st.error {
            Some(e) if st.have() == 0 => Err(e.clone()),
            _ if st.have() == 0 && !st.done => Err(DlError::Recoverable("fermato".into())),
            _ => Ok(()),
        }
    }
}

impl Drop for HttpStream {
    fn drop(&mut self) {
        self.sh.cancel.store(true, Ordering::Relaxed);
    }
}

fn download(http: ureq::Agent, mut url: String, mut resolved_at: Instant, sh: Arc<DlShared>, mut refresh: Refresh) {
    let ctl = sh.ctl.clone();
    let id = ctl.video_id.clone();
    let mut start = 0u64;
    let mut net_failures = 0u32;
    let mut refreshes = 0u32;
    let mut other_failures = 0u32;
    let mut buf = vec![0u8; 64 * 1024];
    loop {
        if sh.cancelled() {
            return;
        }
        let total = sh.st.lock().unwrap().total;
        if total > 0 && start >= total {
            break;
        }
        let end = if total > 0 { (start + CHUNK - 1).min(total - 1) } else { start + CHUNK - 1 };
        let req_url = hooks::request_url(&url, start);
        let mut resp = match http.get(&req_url).header("Range", &format!("bytes={start}-{end}", start = start, end = end)).call() {
            Ok(r) => r,
            Err(e) => {
                // Rete assente o caduta: si aspetta senza limite, ripartendo dallo stesso byte.
                net_failures += 1;
                if net_failures == 1 {
                    diag::log(format!("Download di {id}: connessione persa a {start} byte ({e}), riprendo appena torna la rete"));
                }
                ctl.set_note(tr(NET_NOTE));
                if !sh.pause(Duration::from_millis(250 << net_failures.min(5)).min(Duration::from_secs(5))) {
                    return;
                }
                continue;
            }
        };
        if net_failures > 0 {
            diag::log(format!("Download di {id}: rete tornata dopo {net_failures} tentativi, riprendo da {start} byte"));
            net_failures = 0;
            ctl.set_note("");
        }
        let code = resp.status().as_u16();
        if matches!(code, 403 | 404 | 410) {
            if start == 0 {
                // Primo blocco: decide la sessione (client penalizzato e un altro tentativo).
                fail(&sh, DlError::Rejected(format!("HTTP {code}")));
                return;
            }
            refreshes += 1;
            if refreshes > MAX_URL_REFRESHES {
                fail(&sh, DlError::Recoverable(tf!("HTTP {code} anche dopo {MAX_URL_REFRESHES} URL nuovi"; code = code, MAX_URL_REFRESHES = MAX_URL_REFRESHES)));
                return;
            }
            diag::log(format!(
                "Download di {id}: HTTP {code} a {start} byte con un URL di {} s, chiedo un URL nuovo",
                resolved_at.elapsed().as_secs()
            ));
            let age_from = if hooks::expire_as_old() {
                resolved_at.checked_sub(FRESH_URL + Duration::from_secs(60)).unwrap_or(resolved_at)
            } else {
                resolved_at
            };
            match refresh(&url, age_from) {
                Fresh::Url(u, at) => {
                    diag::log(format!("Download di {id}: URL nuovo, riprendo da {start} byte"));
                    url = u;
                    resolved_at = at;
                    ctl.set_note("");
                    continue;
                }
                Fresh::Stop => return,
                Fresh::Fail(e) => {
                    fail(&sh, e);
                    return;
                }
            }
        }
        if code == 429 || code >= 500 {
            other_failures += 1;
            if other_failures > 5 {
                fail(&sh, DlError::Recoverable(format!("HTTP {code}")));
                return;
            }
            if !sh.pause(Duration::from_secs(1 << other_failures.min(3))) {
                return;
            }
            continue;
        }
        if code != 206 && code != 200 {
            fail(&sh, DlError::Recoverable(format!("HTTP {code}")));
            return;
        }
        if total == 0 {
            let t = resp.headers().get("content-range").and_then(|v| v.to_str().ok()).and_then(parse_total);
            if let Some(t) = t {
                let mut st = sh.st.lock().unwrap();
                st.total = t;
                let more = (t.min(MAX_RESERVE) as usize).saturating_sub(st.data.len());
                st.data.reserve_exact(more);
            }
        }
        let mut reader = resp.body_mut().as_reader();
        let mut got = 0u64;
        let mut read_error = None;
        loop {
            if sh.cancelled() {
                return;
            }
            match reader.read(&mut buf) {
                Ok(0) => break,
                Ok(n) => {
                    got += n as u64;
                    sh.st.lock().unwrap().data.extend_from_slice(&buf[..n]);
                    sh.cv.notify_all();
                }
                Err(e) => {
                    read_error = Some(e);
                    break;
                }
            }
        }
        if let Some(e) = &read_error {
            diag::log(format!("Download di {id} interrotto a {} byte: {e}, riprendo da lì", start + got));
        }
        start += got;
        if got == 0 {
            if read_error.is_some() {
                net_failures += 1;
                ctl.set_note(tr(NET_NOTE));
                if !sh.pause(Duration::from_millis(250 << net_failures.min(5)).min(Duration::from_secs(5))) {
                    return;
                }
                continue;
            }
            other_failures += 1;
            if other_failures > 5 {
                fail(&sh, DlError::Recoverable(tr("download: nessun dato").into()));
                return;
            }
            continue;
        }
        other_failures = 0;
        refreshes = 0;
        if code == 200 && read_error.is_none() {
            // Il server ha ignorato il Range e mandato tutto.
            break;
        }
    }
    let mut st = sh.st.lock().unwrap();
    st.done = true;
    if st.total == 0 {
        st.total = st.data.len() as u64;
    }
    st.freeze();
    drop(st);
    sh.cv.notify_all();
}

/// Download finito senza errori e con tutti i byte: il brano va nella cache su disco.
fn save_complete(sh: &DlShared, q: AudioQuality, opus: bool, src: &str) {
    if sh.cancel.load(Ordering::Relaxed) {
        return;
    }
    // Stessi byte di chi suona (Arc), senza una seconda copia del brano in memoria.
    let (data, total) = {
        let st = sh.st.lock().unwrap();
        match &st.frozen {
            Some(d) if !st.done || st.error.is_some() || d.is_empty() || d.len() as u64 != st.total => return,
            Some(d) => (d.clone(), st.total),
            None => return,
        }
    };
    let Some(path) = crate::store::put_cache(&sh.ctl.video_id, src, q, opus, &data) else { return };
    drop(data);
    // Da qui si legge dal file: i byte in memoria si liberano (il file resta aperto, quindi
    // anche se la cache lo togliesse si continuerebbe a leggerlo fino alla fine del brano).
    match std::fs::File::open(&path) {
        Ok(f) if f.metadata().map(|m| m.len()).ok() == Some(total) => {
            let mut st = sh.st.lock().unwrap();
            st.disk = Some(f);
            st.frozen = None;
        }
        Ok(_) => diag::log(format!("Cache audio: {} su disco con una misura diversa, resta in memoria", sh.ctl.video_id)),
        Err(e) => diag::log(format!("Cache audio: {} non riaperto ({e}), resta in memoria", sh.ctl.video_id)),
    }
}

fn fail(sh: &DlShared, e: DlError) {
    if !matches!(e, DlError::Rejected(_)) {
        diag::log(format!("Download di {} fermo: {} (suono quello già scaricato, poi riprovo)", sh.ctl.video_id, e.msg()));
    }
    let mut st = sh.st.lock().unwrap();
    st.error = Some(e);
    st.done = true;
    drop(st);
    sh.cv.notify_all();
}

impl Read for HttpStream {
    fn read(&mut self, out: &mut [u8]) -> std::io::Result<usize> {
        let mut st = self.sh.st.lock().unwrap();
        loop {
            if self.pos < st.have() {
                let n = st.read_at(self.pos, out)?;
                self.pos += n as u64;
                return Ok(n);
            }
            if let Some(e) = &st.error {
                return Err(std::io::Error::other(e.msg().to_string()));
            }
            if self.sh.cancelled() {
                return Err(std::io::Error::other("fermato"));
            }
            if st.done {
                return Ok(0);
            }
            st = self.sh.cv.wait_timeout(st, Duration::from_millis(200)).unwrap().0;
        }
    }
}

impl Seek for HttpStream {
    fn seek(&mut self, to: SeekFrom) -> std::io::Result<u64> {
        let total = self.sh.st.lock().unwrap().total as i64;
        let p = match to {
            SeekFrom::Start(p) => p as i64,
            SeekFrom::Current(d) => self.pos as i64 + d,
            SeekFrom::End(d) => total + d,
        };
        if p < 0 {
            return Err(std::io::Error::new(std::io::ErrorKind::InvalidInput, tr("posizione negativa")));
        }
        self.pos = p as u64;
        Ok(self.pos)
    }
}

impl MediaSource for HttpStream {
    fn is_seekable(&self) -> bool {
        true
    }
    fn byte_len(&self) -> Option<u64> {
        let t = self.sh.st.lock().unwrap().total;
        (t > 0).then_some(t)
    }
}

/// C'è rete? Basta raggiungere YouTube sulla porta 443 (come il controllo di connettività su
/// Android): distingue "offline" (si aspetta senza limite) da un errore del server.
fn online() -> bool {
    use std::net::{TcpStream, ToSocketAddrs};
    let Ok(mut addrs) = ("www.youtube.com", 443).to_socket_addrs() else { return false };
    addrs.next().is_some_and(|a| TcpStream::connect_timeout(&a, Duration::from_secs(3)).is_ok())
}

/// Ganci per le prove (variabili d'ambiente), ognuno scatta una volta sola per processo.
mod hooks {
    use std::sync::Mutex;
    use std::sync::atomic::{AtomicBool, Ordering};
    use std::time::{Duration, Instant};

    static FIRED_403: AtomicBool = AtomicBool::new(false);
    static FIRED_EXPIRE: AtomicBool = AtomicBool::new(false);
    static FIRED_OUTPUT: AtomicBool = AtomicBool::new(false);
    static NETDROP_UNTIL: Mutex<Option<Instant>> = Mutex::new(None);
    /// Indirizzo che non risponde (porta chiusa in locale): la richiesta fallisce come senza rete.
    const DEAD: &str = "https://127.0.0.1:9/videoplayback";

    /// HYBRIS_TEST_DEVICE=nome: le prove suonano su questa uscita (es. un cavo virtuale, muto per le
    /// casse) invece che sulla predefinita.
    pub fn test_device() -> Option<cpal::Device> {
        use cpal::traits::{DeviceTrait, HostTrait};
        let want = std::env::var("HYBRIS_TEST_DEVICE").ok()?.to_lowercase();
        cpal::default_host().output_devices().ok()?.find(|d| d.description().is_ok_and(|n| n.name().to_lowercase().contains(&want)))
    }

    /// HYBRIS_TEST_OUTPUT_FAIL: la prima apertura del dispositivo predefinito fallisce (prova del ripiego per id).
    pub fn output_fail() -> bool {
        let on = std::env::var_os("HYBRIS_TEST_OUTPUT_FAIL").is_some() && !FIRED_OUTPUT.swap(true, Ordering::SeqCst);
        if on {
            crate::diag::log("Prova: uscita predefinita rifiutata (HYBRIS_TEST_OUTPUT_FAIL)");
        }
        on
    }

    /// HYBRIS_TEST_403: il primo URL ha un altro IP e googlevideo lo rifiuta al primo blocco.
    pub fn first_url(url: &str) -> String {
        if std::env::var_os("HYBRIS_TEST_403").is_some() && !FIRED_403.swap(true, Ordering::SeqCst) {
            crate::diag::log("Prova: URL rovinato al primo blocco (HYBRIS_TEST_403)");
            spoil_ip(url)
        } else {
            url.to_string()
        }
    }

    /// HYBRIS_TEST_EXPIRE=old: l'URL rovinato conta come vecchio di oltre 30 min (scaduto, non rifiutato).
    pub fn expire_as_old() -> bool {
        std::env::var("HYBRIS_TEST_EXPIRE").is_ok_and(|v| v == "old")
    }

    /// Dopo il primo blocco: HYBRIS_TEST_EXPIRE rovina l'URL (un 403 vero a metà brano),
    /// HYBRIS_TEST_NETDROP=secondi manda le richieste nel vuoto per quei secondi.
    pub fn request_url(url: &str, start: u64) -> String {
        if start == 0 {
            return url.to_string();
        }
        if std::env::var_os("HYBRIS_TEST_EXPIRE").is_some() && !FIRED_EXPIRE.swap(true, Ordering::SeqCst) {
            crate::diag::log(format!("Prova: URL rovinato a {start} byte (HYBRIS_TEST_EXPIRE)"));
            return spoil_ip(url);
        }
        if let Some(secs) = std::env::var("HYBRIS_TEST_NETDROP").ok().and_then(|s| s.parse::<u64>().ok()) {
            let mut until = NETDROP_UNTIL.lock().unwrap();
            let now = Instant::now();
            match *until {
                None => {
                    crate::diag::log(format!("Prova: rete finta assente per {secs} s da {start} byte (HYBRIS_TEST_NETDROP)"));
                    *until = Some(now + Duration::from_secs(secs));
                    return DEAD.into();
                }
                Some(t) if now < t => return DEAD.into(),
                _ => {}
            }
        }
        url.to_string()
    }

    /// Un URL con un altro IP, che googlevideo rifiuta con 403.
    pub fn spoil_ip(u: &str) -> String {
        let Ok(mut url) = url::Url::parse(u) else { return u.to_string() };
        let pairs: Vec<(String, String)> = url
            .query_pairs()
            .map(|(k, v)| {
                let ip = k == "ip";
                (k.into_owned(), if ip { "203.0.113.7".into() } else { v.into_owned() })
            })
            .collect();
        url.query_pairs_mut().clear().extend_pairs(pairs);
        url.to_string()
    }
}

// ------------------------------------------------------------------ Player

#[derive(Clone, Debug, Default, PartialEq)]
pub enum PlayState {
    #[default]
    Idle,
    Loading,
    Playing,
    Paused,
    Ended,
    Error(String),
}

#[derive(Clone, Debug, Default)]
pub struct Status {
    pub state: PlayState,
    pub video_id: String,
    pub position_ms: u64,
    pub duration_ms: u64,
    pub codec: String,
    pub kbps: i64,
    pub client: String,
    pub rate: u32,
    pub downloaded: (u64, u64),
    /// Avviso breve (rete persa, nuovo tentativo, brano saltato).
    pub note: String,
    /// Numero dell'ascolto: cambia a ogni brano che parte da capo (non nei nuovi tentativi).
    pub play: u64,
}

/// Ripeti: spento, tutta la coda, il brano.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub enum Repeat {
    #[default]
    Off,
    All,
    One,
}

impl Repeat {
    /// Spento → tutto → brano → spento, come su Android.
    pub fn next(self) -> Repeat {
        match self {
            Repeat::Off => Repeat::All,
            Repeat::All => Repeat::One,
            Repeat::One => Repeat::Off,
        }
    }
}

/// Spento → casuale → intelligente (con consigli) → spento.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub enum ShuffleMode {
    #[default]
    Off,
    On,
    Smart,
}

/// Copia della coda per l'interfaccia; `version` cambia a ogni modifica.
#[derive(Clone, Debug, Default)]
pub struct QueueView {
    pub version: u64,
    pub items: Vec<QueueItem>,
    pub current: Option<usize>,
    pub shuffle: ShuffleMode,
    pub repeat: Repeat,
    /// Da dove arriva la coda ("Preferiti", nome della playlist, "Coda"...).
    pub source: String,
    /// Coda filtrata per tag: lo shuffle intelligente non aggiunge consigli.
    pub no_rec: bool,
}

impl QueueView {
    pub fn has_next(&self) -> bool {
        self.repeat != Repeat::Off && !self.items.is_empty() || self.current.is_some_and(|c| c + 1 < self.items.len())
    }

    pub fn current_track(&self) -> Option<&Track> {
        self.current.and_then(|c| self.items.get(c)).map(|q| &q.track)
    }
}

pub enum Cmd {
    /// Nuova coda che parte dal brano `usize` (tocco su un risultato).
    SetQueue(Vec<Track>, usize),
    /// Nuova coda con la sua provenienza; `shuffle` = casuale normale da subito.
    Play { tracks: Vec<Track>, start: usize, source: String, shuffle: bool, no_rec: bool },
    /// "Aggiungi alla coda".
    Add(Track),
    /// Più brani in coda (`next` = subito dopo il corrente, "Riproduci dopo").
    Enqueue(Vec<Track>, bool),
    /// Sposta il brano della coda da una posizione all'altra.
    Move(usize, usize),
    Repeat(Repeat),
    /// Casuale normale acceso o spento (l'intelligente si applica con `Smart`).
    Shuffle(bool),
    /// Shuffle intelligente calcolato fuori: (corrente, lunghezza della coda fotografata, prossimi).
    Smart(String, usize, Vec<(Option<usize>, Track)>),
    Next,
    Prev,
    Jump(usize),
    /// Toglie il brano `usize` se ha ancora quell'ID e non è quello in riproduzione.
    Remove(usize, String),
    Toggle,
    Seek(u64),
    Stop,
    Volume(f32),
    Quality(AudioQuality),
    /// Videoclip sostituito dal brano: (ID in coda, copertina, durata del brano).
    Look(String, String, String),
    /// Normalizzazione ed equalizzatore: valgono subito, anche sul brano in corso.
    Fx(crate::dsp::FxSettings),
    /// Crossfade tra un brano e il successivo, in secondi (0 = spento).
    Crossfade(u32),
    /// Velocità di riproduzione (speed.rs), tono invariato.
    Speed(f32),
}

/// Comandi che decidono cosa si ascolta adesso (non volume, coda, qualità, salti nel brano).
/// `ended`: coda finita, quando un brano accodato parte da solo.
fn starts_playback(c: &Cmd, populated: &AtomicBool, ended: bool) -> bool {
    // Si conta all'invio, anche se il controller non ha ancora pubblicato la coda.
    // Una volta popolata resta tale: Stop ferma la sessione e Remove non toglie il corrente.
    match c {
        Cmd::SetQueue(ts, _) | Cmd::Play { tracks: ts, .. } => {
            if !ts.is_empty() {
                populated.store(true, Ordering::Relaxed);
            }
            true
        }
        Cmd::Add(_) => !populated.swap(true, Ordering::Relaxed),
        Cmd::Enqueue(ts, _) => !ts.is_empty() && (!populated.swap(true, Ordering::Relaxed) || ended),
        _ => matches!(c, Cmd::Jump(_) | Cmd::Next | Cmd::Prev | Cmd::Toggle | Cmd::Stop),
    }
}

struct Shared {
    volume: AtomicU32,
    /// Chromecast: suona il dispositivo, il PC resta muto (il volume scelto non cambia).
    cast_mute: AtomicBool,
    fx: Mutex<crate::dsp::FxSettings>,
    /// Cresce a ogni cambio di `fx`: il decoder rilegge le impostazioni solo allora.
    fx_ver: AtomicU64,
    crossfade_ms: AtomicU32,
    /// Velocità di riproduzione (f32 in bit, 1.0 = normale).
    speed: AtomicU32,
    /// Durante il crossfade: di quanti dB il brano che esce è sotto la sua media (f32 in bit).
    out_drop_db: AtomicU32,
    /// Sessione corrente: solo lei può scrivere lo stato.
    generation: AtomicU64,
    /// Cresce a ogni comando che avvia, cambia o riprende l'ascolto (`starts_playback`).
    starts: AtomicU64,
    status: Mutex<Status>,
    session: Mutex<Option<Arc<SessionCtl>>>,
    queue: Mutex<QueueView>,
    quality: Mutex<AudioQuality>,
    /// Avvisi per chi ascolta ("Dopo questo: ..."), letti e svuotati dall'interfaccia.
    messages: Mutex<Vec<String>>,
}

pub struct Player {
    tx: Option<Sender<Cmd>>,
    populated: AtomicBool,
    shared: Arc<Shared>,
}

impl Player {
    pub fn new(ex: Arc<Extractor>, quality: AudioQuality) -> Self {
        let shared = Arc::new(Shared {
            volume: AtomicU32::new(1.0f32.to_bits()),
            cast_mute: AtomicBool::new(false),
            fx: Mutex::new(crate::dsp::FxSettings::default()),
            fx_ver: AtomicU64::new(1),
            crossfade_ms: AtomicU32::new(0),
            speed: AtomicU32::new(1.0f32.to_bits()),
            out_drop_db: AtomicU32::new(0),
            generation: AtomicU64::new(0),
            starts: AtomicU64::new(0),
            status: Mutex::new(Status::default()),
            session: Mutex::new(None),
            queue: Mutex::new(QueueView::default()),
            quality: Mutex::new(quality),
            messages: Mutex::new(Vec::new()),
        });
        let populated = AtomicBool::new(false);
        if diag::shots() && std::env::var_os("HYBRIS_SHOTS_PLAY").is_none() {
            return Player { tx: None, shared, populated };
        }
        let (tx, rx) = channel();
        let sh = shared.clone();
        thread::Builder::new().name("hybris-player".into()).spawn(move || control(ex, sh, quality, rx)).expect("thread player");
        Player { tx: Some(tx), shared, populated }
    }

    pub fn send(&self, c: Cmd) {
        let Some(tx) = &self.tx else { return };
        let ended = self.shared.status.lock().unwrap().state == PlayState::Ended;
        if starts_playback(&c, &self.populated, ended) {
            self.shared.starts.fetch_add(1, Ordering::Relaxed);
        }
        let _ = tx.send(c);
    }

    /// Quanti comandi di ascolto sono passati: chi aspetta la rete per far partire qualcosa lo
    /// confronta per sapere se nel frattempo è stato avviato altro.
    pub fn starts(&self) -> u64 {
        self.shared.starts.load(Ordering::Relaxed)
    }

    pub fn status(&self) -> Status {
        let mut s = self.shared.status.lock().unwrap().clone();
        let session = self.shared.session.lock().unwrap().clone();
        if let Some(c) = session {
            if s.state != PlayState::Idle {
                s.position_ms = c.heard_ms();
            }
            if s.note.is_empty() {
                s.note = c.note.lock().unwrap().clone();
            }
        }
        s
    }

    /// Posizione di quello che si sente ora (leggera: per i testi sincronizzati).
    pub fn heard_ms(&self) -> Option<u64> {
        self.shared.session.lock().unwrap().as_ref().map(|c| c.heard_ms())
    }

    pub fn queue(&self) -> QueueView {
        self.shared.queue.lock().unwrap().clone()
    }

    pub fn queue_version(&self) -> u64 {
        self.shared.queue.lock().unwrap().version
    }

    /// Chromecast: il PC continua a guidare la coda ma non si sente.
    pub fn set_cast_mute(&self, on: bool) {
        self.shared.cast_mute.store(on, Ordering::Relaxed);
    }

    /// Velocità di riproduzione in uso (1.0 = normale).
    pub fn speed(&self) -> f32 {
        f32::from_bits(self.shared.speed.load(Ordering::Relaxed))
    }

    pub fn take_messages(&self) -> Vec<String> {
        std::mem::take(&mut *self.shared.messages.lock().unwrap())
    }
}

fn set_status(sh: &Shared, ctl: &SessionCtl, f: impl FnOnce(&mut Status)) {
    let mut st = sh.status.lock().unwrap();
    if sh.generation.load(Ordering::SeqCst) == ctl.generation {
        f(&mut st);
    }
}

pub(crate) fn stream_agent() -> ureq::Agent {
    ureq::Agent::config_builder()
        .timeout_connect(Some(Duration::from_secs(15)))
        .timeout_recv_body(Some(Duration::from_secs(30)))
        .http_status_as_error(false)
        .tls_config(
            ureq::tls::TlsConfig::builder()
                .provider(ureq::tls::TlsProvider::NativeTls)
                .root_certs(ureq::tls::RootCerts::PlatformVerifier)
                .build(),
        )
        .build()
        .new_agent()
}

struct Control {
    ex: Arc<Extractor>,
    sh: Arc<Shared>,
    http: ureq::Agent,
    queue: Queue,
    gate: Arc<Mutex<NextTrackGate>>,
    quality: AudioQuality,
    session: Option<Arc<SessionCtl>>,
    /// Brano precedente che sta sfumando durante un crossfade (suona sotto quello nuovo).
    fading: Option<Arc<SessionCtl>>,
    generation: u64,
    last_start: Option<Instant>,
    /// Brani di fila non riprodotti.
    errors: u32,
    /// Tentativi sul brano corrente.
    attempts: u32,
    /// Nuovo tentativo programmato: quando, da dove, in pausa o no.
    retry: Option<(Instant, u64, bool)>,
    /// Brano successivo già aperto nel cancello per questa sessione.
    prefetched: Option<String>,
    /// Anticipo del crossfade, imparato dal tempo che il brano nuovo ha impiegato a suonare.
    cf_lead_ms: u64,
    /// Crossfade appena partito: quando, quanto restava al vecchio e la dissolvenza voluta.
    cf_started: Option<(Instant, u64, u32)>,
    repeat: Repeat,
    smart: bool,
    source: String,
    no_rec: bool,
    rng: fastrand::Rng,
    play_seq: u64,
}

fn control(ex: Arc<Extractor>, sh: Arc<Shared>, quality: AudioQuality, rx: Receiver<Cmd>) {
    let mut c = Control {
        ex,
        sh,
        http: stream_agent(),
        queue: Queue::default(),
        gate: Arc::new(Mutex::new(NextTrackGate::default())),
        quality,
        session: None,
        fading: None,
        cf_lead_ms: CROSSFADE_LEAD_MS,
        cf_started: None,
        generation: 0,
        last_start: None,
        errors: 0,
        attempts: 0,
        retry: None,
        prefetched: None,
        repeat: Repeat::Off,
        smart: false,
        source: String::new(),
        no_rec: false,
        rng: fastrand::Rng::new(),
        play_seq: 0,
    };
    loop {
        match rx.recv_timeout(Duration::from_millis(250)) {
            Ok(cmd) => c.handle(cmd),
            Err(RecvTimeoutError::Timeout) => {}
            Err(RecvTimeoutError::Disconnected) => break,
        }
        c.tick();
    }
    c.stop_session();
}

impl Control {
    fn publish_queue(&self) {
        let mut v = self.sh.queue.lock().unwrap();
        v.version += 1;
        v.items = self.queue.items().to_vec();
        v.current = self.queue.current_index();
        v.shuffle = match (self.queue.is_shuffled(), self.smart) {
            (false, _) => ShuffleMode::Off,
            (true, false) => ShuffleMode::On,
            (true, true) => ShuffleMode::Smart,
        };
        v.repeat = self.repeat;
        v.source = self.source.clone();
        v.no_rec = self.no_rec;
    }

    fn message(&self, m: impl Into<String>) {
        self.sh.messages.lock().unwrap().push(m.into());
    }

    fn state(&self) -> PlayState {
        self.sh.status.lock().unwrap().state.clone()
    }

    fn position(&self) -> u64 {
        self.session.as_ref().map(|s| s.position_ms()).unwrap_or(0)
    }

    fn paused(&self) -> bool {
        self.session.as_ref().is_some_and(|s| s.paused.load(Ordering::Relaxed))
    }

    fn set_own_status(&self, f: impl FnOnce(&mut Status)) {
        f(&mut self.sh.status.lock().unwrap());
    }

    /// Ferma la sessione senza aspettarla: finisce da sola (download e lettura guardano `stop`).
    fn stop_session(&mut self) {
        if let Some(s) = self.session.take() {
            s.stop.store(true, Ordering::Relaxed);
        }
        self.stop_fading();
        self.retry = None;
    }

    fn stop_fading(&mut self) {
        self.cf_started = None;
        if let Some(s) = self.fading.take() {
            s.stop.store(true, Ordering::Relaxed);
        }
    }

    /// Crossfade: negli ultimi secondi del brano parte il successivo, in dissolvenza, mentre questo
    /// continua a suonare. Lo si abbassa quando il nuovo comincia davvero a suonare (tick).
    fn crossfade_next(&mut self, fade_ms: u32, old_left_ms: u64) {
        let Some(old) = self.session.take() else { return };
        if self.queue.advance().is_none() && !(self.repeat == Repeat::All && self.queue.wrap_to_start().is_some()) {
            self.session = Some(old);
            return;
        }
        self.errors = 0;
        self.attempts = 0;
        self.start(0, false);
        if let Some(new) = &self.session {
            new.fade_in_ms.store(fade_ms, Ordering::Relaxed);
            new.trim_lead.store(true, Ordering::Relaxed);
            diag::log(format!("Crossfade di {fade_ms} ms: {} → {}", old.video_id, new.video_id));
        }
        self.sh.out_drop_db.store(0, Ordering::Relaxed);
        old.fade_out_ms.store(fade_ms, Ordering::Relaxed);
        self.fading = Some(old);
        self.cf_started = Some((Instant::now(), old_left_ms, fade_ms));
    }

    /// Un cambio di brano voluto da chi ascolta: gli errori di prima non contano più.
    fn fresh_start(&mut self) {
        self.errors = 0;
        self.attempts = 0;
        self.start(0, false);
    }

    /// Avvia il brano corrente della coda da `start_ms`.
    fn start(&mut self, start_ms: u64, paused: bool) {
        let Some(track) = self.queue.current().cloned() else { return };
        self.stop_session();
        self.generation += 1;
        self.sh.generation.store(self.generation, Ordering::SeqCst);
        self.gate.lock().unwrap().on_current(Some(&track.id));
        self.prefetched = None;
        if start_ms == 0 {
            self.play_seq += 1;
        }
        *self.sh.status.lock().unwrap() = Status {
            state: PlayState::Loading,
            video_id: track.id.clone(),
            position_ms: start_ms,
            play: self.play_seq,
            ..Default::default()
        };
        let ctl = Arc::new(SessionCtl::new(self.generation, track.id.clone(), start_ms, paused));
        *self.sh.session.lock().unwrap() = Some(ctl.clone());
        self.session = Some(ctl.clone());
        let quick = self.last_start.is_some_and(|t| t.elapsed() < QUICK_SWITCH);
        self.last_start = Some(Instant::now());
        let (ex, sh, gate, http, q) = (self.ex.clone(), self.sh.clone(), self.gate.clone(), self.http.clone(), self.quality);
        thread::Builder::new()
            .name("hybris-decoder".into())
            .spawn(move || {
                // Clic ripetuti: aspetta un attimo, così si risolve solo l'ultimo brano scelto.
                if quick && !ctl.sleep(Duration::from_millis(300)) {
                    return;
                }
                let _com = ComMta::init();
                let out = play_track(&ex, &sh, &ctl, &gate, http, q);
                if let Some(o) = out {
                    if !ctl.stopped() {
                        *ctl.outcome.lock().unwrap() = Some(o);
                    }
                }
            })
            .expect("thread decoder");
        if start_ms > 0 {
            diag::log(format!("Avvio {} da {start_ms} ms", track.id));
        }
        self.publish_queue();
    }

    fn handle(&mut self, cmd: Cmd) {
        match cmd {
            Cmd::SetQueue(tracks, i) => {
                self.smart = false;
                self.source = "Hybris".into();
                self.no_rec = false;
                if self.queue.set(tracks, i).is_some() {
                    self.fresh_start();
                }
            }
            Cmd::Play { tracks, start, source, shuffle, no_rec } => {
                if tracks.is_empty() {
                    return;
                }
                self.smart = false;
                self.source = source;
                self.no_rec = no_rec;
                let start = if shuffle { self.rng.usize(..tracks.len()) } else { start };
                if self.queue.set(tracks, start).is_some() {
                    if shuffle {
                        self.queue.shuffle_all(&mut self.rng);
                    }
                    self.fresh_start();
                }
            }
            Cmd::Enqueue(tracks, next) => self.enqueue(tracks, next),
            Cmd::Move(from, to) => {
                if self.queue.move_item(from, to) {
                    self.publish_queue();
                }
            }
            Cmd::Repeat(r) => {
                self.repeat = r;
                self.publish_queue();
            }
            Cmd::Shuffle(on) => {
                if on && self.queue.current().is_some() {
                    if self.queue.is_shuffled() {
                        self.queue.unshuffle();
                    }
                    self.smart = false;
                    self.queue.shuffle_all(&mut self.rng);
                } else if !on && self.queue.is_shuffled() {
                    let had_smart = self.smart;
                    self.queue.unshuffle();
                    self.smart = false;
                    if had_smart {
                        self.message(tr("Shuffle disattivato, consigli rimossi"));
                    }
                }
                self.publish_queue();
            }
            Cmd::Smart(current, len, upcoming) => {
                if self.queue.apply_smart(&current, len, upcoming) {
                    self.smart = true;
                } else {
                    self.message(tr("La coda è cambiata, riprova lo shuffle intelligente"));
                }
                self.publish_queue();
            }
            Cmd::Add(t) => {
                let id = t.id.clone();
                match self.queue.add(t) {
                    Added::Started => self.fresh_start(),
                    Added::Queued { ahead } => {
                        diag::log(format!("{id} in coda (dopo {ahead} aggiunti a mano)"));
                        self.publish_queue();
                    }
                }
            }
            Cmd::Next => {
                if self.queue.advance().is_some() || (self.repeat == Repeat::All && self.queue.wrap_to_start().is_some()) {
                    self.fresh_start();
                }
            }
            Cmd::Prev => match self.queue.previous(self.position()) {
                Previous::Restart => {
                    if matches!(self.state(), PlayState::Playing | PlayState::Paused) {
                        self.seek(0);
                    } else {
                        self.fresh_start();
                    }
                }
                Previous::Moved => self.fresh_start(),
                Previous::Nothing => {}
            },
            Cmd::Jump(i) => {
                if self.queue.jump(i).is_some() {
                    self.fresh_start();
                }
            }
            Cmd::Remove(i, id) => {
                if self.queue.remove(i, &id) {
                    self.publish_queue();
                }
            }
            Cmd::Toggle => self.toggle(),
            Cmd::Seek(ms) => self.seek(ms),
            Cmd::Stop => {
                self.stop_session();
                self.gate.lock().unwrap().on_current(None);
                self.generation += 1;
                self.sh.generation.store(self.generation, Ordering::SeqCst);
                *self.sh.session.lock().unwrap() = None;
                *self.sh.status.lock().unwrap() = Status::default();
            }
            Cmd::Volume(v) => self.sh.volume.store(crate::dsp::volume_gain(v).to_bits(), Ordering::Relaxed),
            Cmd::Fx(fx) => {
                *self.sh.fx.lock().unwrap() = fx;
                self.sh.fx_ver.fetch_add(1, Ordering::Release);
            }
            Cmd::Crossfade(s) => self.sh.crossfade_ms.store(s.min(12) * 1000, Ordering::Relaxed),
            Cmd::Speed(x) => self.sh.speed.store(crate::speed::clamp(x).to_bits(), Ordering::Relaxed),
            Cmd::Quality(q) => self.set_quality(q),
            Cmd::Look(id, thumb, duration) => {
                if self.queue.set_look(&id, &thumb, &duration) {
                    self.publish_queue();
                }
            }
        }
    }

    /// "Aggiungi alla coda" (dopo gli altri aggiunti a mano) o "Riproduci dopo" (subito dopo il
    /// corrente), con l'avviso di Android. Coda vuota: parte subito, provenienza "Coda".
    fn enqueue(&mut self, tracks: Vec<Track>, next: bool) {
        if tracks.is_empty() {
            return;
        }
        let what = if tracks.len() == 1 { tracks[0].title.clone() } else { tf!("{} brani", tracks.len()) };
        if self.queue.current().is_none() {
            self.smart = false;
            self.source = tr("Coda").into();
            self.no_rec = false;
            self.queue.set(tracks, 0);
            self.fresh_start();
            return;
        }
        let mut ahead = 0;
        if next {
            for t in tracks.into_iter().rev() {
                self.queue.play_next(t);
            }
        } else {
            for (i, t) in tracks.into_iter().enumerate() {
                if let Added::Queued { ahead: a } = self.queue.add(t) {
                    if i == 0 {
                        ahead = a;
                    }
                }
            }
        }
        self.message(match ahead {
            0 => tf!("Dopo questo: {what}"; what = what),
            1 => tf!("In coda: {what}, dopo 1 brano che avevi messo in coda"; what = what),
            n => tf!("In coda: {what}, dopo {n} brani che avevi messo in coda"; what = what, n = n),
        });
        self.publish_queue();
        // A coda finita il brano aggiunto parte da solo, come con ExoPlayer.
        if matches!(self.state(), PlayState::Ended) && self.queue.advance().is_some() {
            self.fresh_start();
        }
    }

    fn toggle(&mut self) {
        match self.state() {
            PlayState::Playing | PlayState::Paused => {
                let Some(s) = &self.session else { return };
                let pause = !s.paused.load(Ordering::Relaxed);
                s.paused.store(pause, Ordering::Relaxed);
                // In pausa durante un crossfade il brano che sfumava finisce lì.
                if pause {
                    self.stop_fading();
                }
                self.set_own_status(|st| st.state = if pause { PlayState::Paused } else { PlayState::Playing });
            }
            PlayState::Loading => {
                // Si può mettere in pausa anche mentre carica: partirà in pausa.
                let paused = self.session.as_ref().is_some_and(|s| !s.paused.fetch_xor(true, Ordering::Relaxed));
                if paused {
                    self.stop_fading();
                }
            }
            PlayState::Ended => {
                // Coda finita: si ricomincia dal primo (seekToDefaultPosition(0) su Android).
                if self.queue.advance().is_some() || self.queue.wrap_to_start().is_some() {
                    self.fresh_start();
                }
            }
            PlayState::Idle | PlayState::Error(_) => {
                if self.queue.current().is_some() {
                    self.fresh_start();
                }
            }
        }
    }

    fn seek(&mut self, ms: u64) {
        match self.state() {
            PlayState::Playing | PlayState::Paused | PlayState::Loading if self.session.is_some() && self.retry.is_none() => {
                if let Some(s) = &self.session {
                    *s.seek.lock().unwrap() = Some(ms);
                }
            }
            _ => {
                if self.queue.current().is_some() {
                    let paused = self.paused();
                    self.start(ms, paused);
                }
            }
        }
    }

    fn set_quality(&mut self, q: AudioQuality) {
        *self.sh.quality.lock().unwrap() = q;
        if q == self.quality {
            return;
        }
        self.quality = q;
        let path = Settings::path();
        let mut s = Settings::load_from(&path);
        s.set_quality(q);
        if let Err(e) = s.save_to(&path) {
            diag::log(format!("Impostazioni non salvate: {e}"));
        }
        // Come su Android: la nuova qualità vale subito, il brano riparte dallo stesso punto.
        if matches!(self.state(), PlayState::Playing | PlayState::Paused | PlayState::Loading) && self.session.is_some() {
            let (pos, paused) = (self.position(), self.paused());
            diag::log(format!("Qualità {q:?}: ricarico il brano da {pos} ms"));
            self.start(pos, paused);
        } else {
            diag::log(format!("Qualità {q:?}"));
        }
    }

    fn tick(&mut self) {
        let outcome = self.session.as_ref().and_then(|s| s.outcome.lock().unwrap().take());
        if let Some(o) = outcome {
            self.on_outcome(o);
        }
        if let Some((at, pos, paused)) = self.retry {
            if Instant::now() >= at {
                self.retry = None;
                self.start(pos, paused);
            }
        }
        // Crossfade in corso: il vecchio comincia a sfumare quando il nuovo suona davvero, e si
        // ferma quando è muto o finito.
        if let Some(f) = self.fading.clone() {
            if f.faded.load(Ordering::Relaxed) || f.stopped() || f.outcome.lock().unwrap().is_some() {
                self.stop_fading();
            } else if f.fade_out_at.load(Ordering::Relaxed) == u64::MAX && self.session.as_ref().is_some_and(|s| s.played.load(Ordering::Relaxed) > 0) {
                f.fade_out_at.store(f.played.load(Ordering::Relaxed), Ordering::Relaxed);
                // Il nuovo suona solo adesso: se al vecchio resta poco la dissolvenza si accorcia
                // (entrata e uscita insieme) e l'anticipo dei prossimi crossfade cresce.
                if let Some((t0, left0, fade)) = self.cf_started.take() {
                    let el = t0.elapsed().as_millis() as u64;
                    self.cf_lead_ms = crate::dsp::learn_lead(el);
                    let len = crate::dsp::fit_fade(fade, left0.saturating_sub(el));
                    diag::log(format!("Crossfade: il brano nuovo suona dopo {el} ms, dissolvenza {len} ms (voluta {fade}), anticipo {} ms", self.cf_lead_ms));
                    if len < fade {
                        f.fade_out_ms.store(len, Ordering::Relaxed);
                        if let Some(n) = &self.session {
                            n.fade_in_ms.store(len, Ordering::Relaxed);
                        }
                    }
                }
            }
        }
        let Some(s) = self.session.clone() else { return };
        let st = self.sh.status.lock().unwrap().clone();
        if st.state != PlayState::Playing {
            return;
        }
        let pos = s.position_ms();
        let fade = self.sh.crossfade_ms.load(Ordering::Relaxed);
        // Negli ultimi secondi si ascolta il finale: se sfuma o tace, il passaggio parte lì e non a
        // un tempo fisso dalla fine del file (come Mixxx e i plugin di crossfade).
        let lead = self.cf_lead_ms;
        let left = st.duration_ms.saturating_sub(pos);
        let window = left <= fade as u64 + lead + QUIET_WINDOW_MS && left > lead + 500;
        let silent = window && s.silent_ms.load(Ordering::Relaxed) >= SILENT_HOLD_MS;
        let quiet = window && (silent || s.quiet_ms.load(Ordering::Relaxed) >= QUIET_HOLD_MS);
        // Con la velocità cambiata niente crossfade: i tempi della dissolvenza sono quelli reali.
        let normal_speed = f32::from_bits(self.sh.speed.load(Ordering::Relaxed)) == 1.0;
        if fade > 0
            && normal_speed
            && self.fading.is_none()
            && self.repeat != Repeat::One
            && !s.paused.load(Ordering::Relaxed)
            && crate::dsp::crossfade_fits(st.duration_ms, fade as u64)
            && (pos + fade as u64 + lead >= st.duration_ms || quiet)
            && (self.queue.peek_next().is_some() || self.repeat == Repeat::All)
        {
            // Sul silenzio non serve una lunga dissolvenza: il brano nuovo entra in 1,5 s.
            let len = if silent { fade.min(SILENT_FADE_MS) } else { fade };
            if quiet && pos + fade as u64 + lead < st.duration_ms {
                diag::log(format!("Finale {} a {} s dalla fine: crossfade anticipato", if silent { "muto" } else { "in dissolvenza" }, left / 1000));
            }
            self.crossfade_next(len, left);
            return;
        }
        // Suona da 5 s: i tentativi sul brano ripartono da zero.
        if pos >= s.start_ms + 5_000 && (self.attempts > 0 || self.errors > 0) {
            self.attempts = 0;
            self.errors = 0;
        }
        // Negli ultimi 15 s si apre il cancello del successivo e se ne risolve l'URL.
        let Some(next) = self.queue.peek_next().cloned() else { return };
        // Con il crossfade il successivo serve prima: si apre in tempo per l'anticipo e la dissolvenza.
        let early = if fade > 0 { (fade as u64 + lead + CROSSFADE_PREP_MS).saturating_sub(crate::gate::PREFETCH_WINDOW_MS) } else { 0 };
        if !prefetch_due(pos + early, st.duration_ms) || self.prefetched.as_deref() == Some(next.id.as_str()) {
            return;
        }
        self.gate.lock().unwrap().open_next(&next.id);
        self.prefetched = Some(next.id.clone());
        // Un tuo file è già su disco: niente URL da preparare.
        if crate::personal::is_personal(&next.id) {
            return;
        }
        let left = st.duration_ms.saturating_sub(pos);
        if self.ex.is_cached(&next.id, self.quality) {
            diag::log(format!("Successivo {}: URL già pronto (mancano {left} ms)", next.id));
            return;
        }
        let (ex, gate, q, dur) = (self.ex.clone(), self.gate.clone(), self.quality, st.duration_ms);
        thread::spawn(move || {
            if !gate.lock().unwrap().may_resolve(&next.id) {
                return;
            }
            diag::log(format!("Pre-fetch di {} a {pos} ms su {dur} ms (mancano {left} ms)", next.id));
            let t0 = Instant::now();
            match ex.resolve(&next.id, q) {
                Ok(r) => diag::log(format!("Pre-fetch di {} pronto in {} ms ({})", next.id, t0.elapsed().as_millis(), r.client)),
                Err(e) => diag::log(format!("Pre-fetch di {} non riuscito: {e}", next.id)),
            }
        });
    }

    fn on_outcome(&mut self, o: Outcome) {
        let id = self.session.as_ref().map(|s| s.video_id.clone()).unwrap_or_default();
        let (pos, paused) = (self.position(), self.paused());
        match o {
            Outcome::Ended => {
                self.errors = 0;
                self.attempts = 0;
                if self.repeat == Repeat::One {
                    self.start(0, false);
                } else if self.queue.advance().is_some() || (self.repeat == Repeat::All && self.queue.wrap_to_start().is_some()) {
                    self.start(0, false);
                } else if self.queue.restart(&mut self.rng).is_some() {
                    // Coda finita: si ricomincia da capo (rimescolata se era in casuale).
                    diag::log("Fine della coda: si ricomincia");
                    self.start(0, false);
                } else {
                    diag::log("Fine della coda");
                    self.set_own_status(|st| st.state = PlayState::Ended);
                }
            }
            Outcome::Unplayable(e) => self.skip(&id, e),
            Outcome::Recoverable(e) => {
                if self.attempts < MAX_RECOVERY_ATTEMPTS {
                    let wait = 1u64 << self.attempts;
                    self.attempts += 1;
                    diag::log(format!(
                        "{id}: {e} a {pos} ms, riprovo tra {wait} s ({}/{MAX_RECOVERY_ATTEMPTS})",
                        self.attempts
                    ));
                    self.retry = Some((Instant::now() + Duration::from_secs(wait), pos, paused));
                    let note = tf!("Errore: riprovo tra {wait} s"; wait = wait);
                    self.set_own_status(|st| {
                        st.state = PlayState::Loading;
                        st.note = note;
                    });
                } else {
                    self.skip(&id, tf!("{e} (dopo {MAX_RECOVERY_ATTEMPTS} tentativi)"; e = e, MAX_RECOVERY_ATTEMPTS = MAX_RECOVERY_ATTEMPTS));
                }
            }
            Outcome::Offline(e) => {
                diag::log(format!("{id}: senza rete ({e}), riprendo da {pos} ms quando torna"));
                self.retry = Some((Instant::now() + Duration::from_secs(3), pos, paused));
                self.set_own_status(|st| {
                    st.state = PlayState::Loading;
                    st.note = tr(NET_NOTE).into();
                });
            }
            Outcome::Fatal(e) => {
                diag::log(format!("{id}: {e}, mi fermo"));
                self.set_own_status(|st| st.state = PlayState::Error(e));
            }
        }
    }

    /// Il brano non va: si passa al successivo, ma dopo 3 di fila ci si ferma.
    fn skip(&mut self, id: &str, e: String) {
        self.errors += 1;
        self.attempts = 0;
        diag::log(format!("Salto {id}: {e} ({} di fila)", self.errors));
        if self.errors >= MAX_CONSECUTIVE_ERRORS {
            let msg = tf!("{e}. Mi fermo dopo {} brani non riprodotti di fila", self.errors; e = e);
            self.errors = 0;
            self.set_own_status(|st| st.state = PlayState::Error(msg));
        } else if self.queue.advance().is_some() {
            self.start(0, false);
            let note = tf!("Brano saltato: {e}"; e = e);
            self.set_own_status(|st| st.note = note);
        } else {
            self.set_own_status(|st| st.state = PlayState::Error(e));
        }
    }
}

/// Rinnovo dell'URL a metà brano: se l'URL era fresco è un rifiuto (client penalizzato un'ora),
/// se era vecchio è scaduto (si dimentica e basta). Va bene solo un URL dello stesso formato,
/// altrimenti i byte già scaricati non combaciano e il brano riparte dalla stessa posizione.
fn make_refresh(ex: Arc<Extractor>, ctl: Arc<SessionCtl>, q: AudioQuality, itag: i64, len: u64) -> Refresh {
    Box::new(move |old_url: &str, at: Instant| {
        let id = ctl.video_id.clone();
        if at.elapsed() < FRESH_URL {
            ex.on_stream_rejected(&id, old_url, at);
        } else {
            diag::log(format!("URL di {id} scaduto ({} min): ne chiedo un altro", at.elapsed().as_secs() / 60));
            ex.invalidate(&id);
        }
        let mut waits = 0u32;
        loop {
            if ctl.stopped() {
                return Fresh::Stop;
            }
            match ex.resolve(&id, q) {
                Ok(r) if r.format.itag == itag && (len == 0 || r.format.content_length == 0 || r.format.content_length == len) => {
                    return Fresh::Url(r.format.url, r.resolved_at);
                }
                Ok(r) => {
                    return Fresh::Fail(DlError::Recoverable(tf!(
                        "il nuovo URL ha un altro formato (itag {} invece di {itag})",
                        r.format.itag; itag = itag
                    )));
                }
                Err(ResolveError::Unplayable(e)) => return Fresh::Fail(DlError::Unplayable(e)),
                Err(ResolveError::Network(e)) => {
                    waits += 1;
                    if waits >= 6 && online() {
                        return Fresh::Fail(DlError::Recoverable(e));
                    }
                    ctl.set_note(tr(NET_NOTE));
                    if !ctl.sleep(Duration::from_secs(1 << waits.min(3))) {
                        return Fresh::Stop;
                    }
                }
                Err(e) => return Fresh::Fail(DlError::Recoverable(e.to_string())),
            }
        }
    })
}

/// Il file su disco con l'audio del video stesso va bene solo se il video non è un videoclip da
/// sostituire: altrimenti (file salvato prima dello scambio) si butta e si ascolta il brano. Il
/// controllo costa una richiesta di pochi KB, una volta per brano a sessione; senza rete si
/// suona il file. Un download offline buttato si rifà subito con l'audio del brano.
fn keep_local(ex: &Arc<Extractor>, id: &str, l: &crate::store::Local, q: AudioQuality) -> bool {
    if !l.is_original(id) {
        return true;
    }
    let song = match ex.swap_known(id) {
        Some(s) => s,
        None => ex.check_swap(id),
    };
    let Some(song) = song else { return true };
    let was_offline = crate::store::drop_original(id);
    diag::log(format!("{id}: il file su disco ha l'audio del videoclip, lo scarto per il brano {}{}", song.id, if was_offline { " (riscarico l'offline)" } else { "" }));
    if was_offline {
        let (ex, id) = (ex.clone(), id.to_string());
        let _ = thread::Builder::new().name("hybris-offline-swap".into()).spawn(move || {
            crate::store::set_downloading(&id, true);
            if let Err(e) = crate::store::download_offline(&ex, &stream_agent(), &id, q) {
                diag::log(format!("Download {id} non riuscito: {e}"));
            }
            crate::store::set_downloading(&id, false);
        });
    }
    false
}

/// Una sessione: risolve, scarica, decodifica e suona. None se è stata fermata.
fn play_track(
    ex: &Arc<Extractor>,
    sh: &Arc<Shared>,
    ctl: &Arc<SessionCtl>,
    gate: &Mutex<NextTrackGate>,
    http: ureq::Agent,
    q: AudioQuality,
) -> Option<Outcome> {
    let id = ctl.video_id.as_str();
    let personal = crate::personal::is_personal(id);
    if !personal && !crate::extractor::is_video_id(id) {
        return Some(Outcome::Unplayable(tr("ID del brano non valido").into()));
    }
    // Uno dei tuoi file: si legge dal suo percorso, con l'estensione come indizio del formato.
    let mine = if personal {
        let Some(p) = crate::personal::path_for(id) else {
            return Some(Outcome::Unplayable(tr("il file non è su questo PC (spostato, cancellato o solo sull'altro dispositivo)").into()));
        };
        match std::fs::File::open(&p) {
            Ok(f) => Some((p, f)),
            Err(e) => return Some(Outcome::Unplayable(tf!("file non leggibile: {e}"; e = e))),
        }
    } else {
        None
    };
    let mut ext: Option<String> = None;
    // Brano già su disco (offline o in cache): niente rete.
    let local = if personal { None } else { crate::store::find(id, q) }.filter(|l| keep_local(ex, id, l, q)).and_then(|l| match std::fs::File::open(&l.path) {
        Ok(f) => Some((l, f)),
        Err(e) => {
            diag::log(format!("{id}: file su disco non leggibile ({e}), lo prendo dalla rete"));
            None
        }
    });
    let (media, dl, opus, length_ms, kbps, client): (Box<dyn MediaSource>, Option<Arc<DlShared>>, bool, u64, i64, String) = if let Some((p, f)) = mine {
        let bytes = f.metadata().map(|m| m.len()).unwrap_or(0);
        let len_ms = sh.queue.lock().unwrap().current_track().filter(|t| t.id == id).map(|t| t.duration_sec() * 1000).unwrap_or(0);
        let kbps = if len_ms > 0 { (bytes * 8 / len_ms) as i64 } else { 0 };
        ext = p.extension().and_then(|e| e.to_str()).map(|e| e.to_ascii_lowercase());
        (Box::new(f), None, false, len_ms, kbps, tr("file personale").into())
    } else if let Some((l, f)) = local {
        let bytes = f.metadata().map(|m| m.len()).unwrap_or(0);
        let len_ms = sh.queue.lock().unwrap().current_track().filter(|t| t.id == id).map(|t| t.duration_sec() * 1000).unwrap_or(0);
        // Brano senza durata nei dati (es. da "Ascoltati di recente"): la dice l'intestazione WebM;
        // senza, la barra resterebbe vuota e non si potrebbe spostare la posizione.
        let len_ms = if len_ms == 0 && l.opus { webm_head_duration(&l.path).unwrap_or(0) } else { len_ms };
        let kbps = if len_ms > 0 { (bytes * 8 / len_ms) as i64 } else { 0 };
        (Box::new(f), None, l.opus, len_ms, kbps, if l.offline { tr("brano offline").into() } else { tr("cache su disco").into() })
    } else {
    // Un 403 sul primo blocco: si rinnova la sessione, poi si cambia client (vedi on_stream_rejected).
    let mut attempt = 0;
    let (resolved, src) = loop {
        if ctl.stopped() || !gate.lock().unwrap().may_resolve(id) {
            return None;
        }
        let r = match ex.resolve(id, q) {
            Ok(r) => r,
            Err(ResolveError::Unplayable(r)) => return Some(Outcome::Unplayable(tf!("brano non disponibile: {r}"; r = r))),
            Err(ResolveError::Network(e)) => return Some(if online() { Outcome::Recoverable(e) } else { Outcome::Offline(e) }),
            Err(e @ ResolveError::Failed(_)) => return Some(Outcome::Recoverable(e.to_string())),
        };
        if ctl.stopped() {
            return None;
        }
        let url = if attempt == 0 { hooks::first_url(&r.format.url) } else { r.format.url.clone() };
        let refresh = make_refresh(ex.clone(), ctl.clone(), q, r.format.itag, r.format.content_length);
        let src = HttpStream::open(http.clone(), url, r.format.content_length, r.resolved_at, ctl.clone(), refresh, Some((q, r.format.is_opus(), ex.audio_source(id))));
        match src.wait_first() {
            Ok(()) => break (r, src),
            Err(_) if ctl.stopped() => return None,
            Err(DlError::Rejected(e)) if attempt + 1 < crate::extractor::MAX_REJECTIONS => {
                diag::log(format!("URL audio rifiutato ({e}) per {id}, ne chiedo un altro"));
                ex.on_stream_rejected(id, &r.format.url, r.resolved_at);
                attempt += 1;
            }
            Err(DlError::Unplayable(e)) => return Some(Outcome::Unplayable(e)),
            Err(e) => return Some(Outcome::Recoverable(tf!("URL audio rifiutato: {}", e.msg()))),
        }
    };
    let dl = src.sh.clone();
    (Box::new(src), Some(dl), resolved.format.is_opus(), resolved.length_seconds * 1000, resolved.format.kbps(), resolved.client.clone())
    };
    let mut hint = Hint::new();
    hint.with_extension(ext.as_deref().unwrap_or(if opus { "webm" } else { "m4a" }));
    let mss = MediaSourceStream::new(media, MediaSourceStreamOptions::default());
    let probed = symphonia::default::get_probe().probe(&hint, mss, FormatOptions::default(), MetadataOptions::default());
    let mut format = match probed {
        Ok(f) => f,
        Err(_) if ctl.stopped() => return None,
        Err(e) => return Some(Outcome::Recoverable(tf!("contenitore non riconosciuto: {e}"; e = e))),
    };
    let Some(track) = format.default_track(TrackType::Audio) else { return Some(Outcome::Unplayable(tr("nessuna traccia audio").into())) };
    let track_id = track.id;
    let Some(CodecParameters::Audio(params)) = track.codec_params.clone() else {
        return Some(Outcome::Unplayable(tr("parametri audio mancanti").into()));
    };
    let mut registry = CodecRegistry::new();
    symphonia::default::register_enabled_codecs(&mut registry);
    registry.register_audio_decoder::<symphonia_adapter_libopus::OpusDecoder>();
    let mut decoder = match registry.make_audio_decoder(&params, &AudioDecoderOptions::default()) {
        Ok(d) => d,
        Err(e) => return Some(Outcome::Unplayable(format!("decoder: {e}"))),
    };
    let rate = params.sample_rate.unwrap_or(48_000);
    // Da disco la durata viene dal file (frame suonabili), se il contenitore la dice.
    let length_ms = match (dl.is_none(), track.num_frames) {
        (true, Some(n)) if n > 0 => n * 1000 / rate as u64,
        _ => length_ms,
    };
    let channels = params.channels.as_ref().map(|c| c.count()).unwrap_or(2).max(1) as u16;

    // Uscita audio: WASAPI a volte rifiuta l'attivazione subito dopo il brano precedente
    // (RPC_E_CHANGED_MODE, visto 1 volta su 2 al passaggio naturale): riprova prima di arrendersi.
    let mut attempt = 0;
    let (mut prod, stream) = loop {
        // Anello piccolo (~0,5 s): il buffer grande è quello dei byte scaricati.
        let (prod, cons) = rtrb::RingBuffer::<f32>::new((rate as usize * channels as usize) / 2);
        match open_output(sh, ctl, cons, rate, channels, attempt > 0) {
            Ok(s) => break (prod, s),
            Err(OutputError::NoDevice) => return Some(Outcome::Fatal(tr("nessuna uscita audio").into())),
            Err(OutputError::Failed(e)) => {
                attempt += 1;
                diag::log(format!("{id}: uscita audio {rate} Hz / {channels} canali, tentativo {attempt}: {e}"));
                if attempt >= OUTPUT_ATTEMPTS {
                    return Some(Outcome::Recoverable(tf!("uscita audio non disponibile: {e}"; e = e)));
                }
                if !ctl.sleep(Duration::from_millis(300)) {
                    return None;
                }
            }
        }
    };
    if attempt > 0 {
        diag::log(format!("{id}: uscita audio aperta per id al tentativo {}", attempt + 1));
    }
    // Ripartenza da una posizione (nuovo tentativo, cambio qualità): un seek come gli altri.
    ctl.frames.store(ctl.start_ms * rate as u64 / 1000, Ordering::Relaxed);
    ctl.rate.store(rate, Ordering::Relaxed);
    if ctl.start_ms > 0 {
        ctl.seek.lock().unwrap().get_or_insert(ctl.start_ms);
    }
    let codec = if personal { decoder.codec_info().short_name.to_uppercase() } else if opus { "Opus".into() } else { "AAC".into() };
    set_status(sh, ctl, |st| {
        st.state = if ctl.paused.load(Ordering::Relaxed) { PlayState::Paused } else { PlayState::Playing };
        st.duration_ms = length_ms;
        st.codec = codec.clone();
        st.kbps = kbps;
        st.client = client.clone();
        st.rate = rate;
        st.note.clear();
    });
    // Suono: normalizzazione col volume del brano (ricordato da quando è stato risolto) ed
    // equalizzatore. Un brano su disco mai risolto prima: lo si risolve in sottofondo e il volume
    // si applica appena arriva, in dissolvenza.
    let mut loud = crate::loudness::get(id);
    let mut chain = crate::dsp::Chain::new(rate, channels);
    let mut stretch = crate::speed::Stretcher::new(rate, channels);
    let mut stretched: Vec<f32> = Vec::new();
    let mut fx_seen = 0u64;
    if !personal && loud.is_none() && dl.is_none() && sh.fx.lock().unwrap().normalize && online() {
        let (ex, id) = (ex.clone(), id.to_string());
        thread::spawn(move || {
            if let Err(e) = ex.resolve(&id, q) {
                diag::log(format!("{id}: volume del brano non disponibile ({e})"));
            }
        });
    }
    diag::log(format!(
        "Riproduco {id}: {codec} {kbps} kbps da {client}, {rate} Hz, {channels} canali, volume {}",
        loud.map_or("sconosciuto".to_string(), |l| format!("{l:+.1} dB"))
    ));

    let mut samples: Vec<f32> = Vec::with_capacity(16 * 1024);
    let mut packets = 0u64;
    let mut decode_errors = 0;
    'outer: loop {
        if ctl.stopped() {
            return None;
        }
        let want = ctl.seek.lock().unwrap().take();
        if let Some(ms) = want {
            let to = SeekTo::Time { time: Time::from_millis(ms as i64), track_id: Some(track_id) };
            match format.seek(SeekMode::Accurate, to) {
                Ok(_) => {
                    decoder.reset();
                    ctl.flush.store(true, Ordering::Release);
                    while ctl.flush.load(Ordering::Acquire) && !ctl.stopped() {
                        thread::sleep(Duration::from_millis(2));
                    }
                    ctl.frames.store(ms * rate as u64 / 1000, Ordering::Relaxed);
                    stretch.reset();
                }
                Err(_) if ctl.stopped() => return None,
                Err(e) => diag::log(format!("Seek a {ms} ms non riuscito: {e}")),
            }
        }
        let packet = match format.next_packet() {
            Ok(Some(p)) => p,
            Ok(None) => break,
            Err(SymError::ResetRequired) => {
                decoder.reset();
                continue;
            }
            Err(e) => {
                if ctl.stopped() {
                    return None;
                }
                let Some(dl) = &dl else {
                    return Some(Outcome::Recoverable(tf!("lettura del file su disco: {e}"; e = e)));
                };
                let (got, total, err) = {
                    let s = dl.st.lock().unwrap();
                    (s.have(), s.total, s.error.clone())
                };
                return Some(match err {
                    Some(DlError::Unplayable(r)) => Outcome::Unplayable(r),
                    Some(d) => Outcome::Recoverable(tf!("download fermo a {got}/{total} byte: {}", d.msg(); got = got, total = total)),
                    None => Outcome::Recoverable(tf!("lettura interrotta a {got}/{total} byte: {e}"; got = got, total = total, e = e)),
                });
            }
        };
        if packet.track_id != track_id {
            continue;
        }
        match decoder.decode(&packet) {
            Ok(buf) => {
                if buf.spec().rate() != rate || buf.spec().channels().count() != channels as usize {
                    return Some(Outcome::Recoverable(tr("il formato audio è cambiato a metà brano").into()));
                }
                buf.copy_to_vec_interleaved(&mut samples);
            }
            Err(SymError::DecodeError(e)) => {
                decode_errors += 1;
                if decode_errors > 50 {
                    return Some(Outcome::Recoverable(tf!("troppi errori di decodifica: {e}"; e = e)));
                }
                continue;
            }
            Err(e) => return Some(Outcome::Recoverable(format!("decodifica: {e}"))),
        }
        packets += 1;
        let ver = sh.fx_ver.load(Ordering::Acquire);
        let arrived = loud.is_none() && packets % 25 == 0 && {
            loud = crate::loudness::get(id);
            loud.is_some()
        };
        if ver != fx_seen || arrived {
            fx_seen = ver;
            chain.configure(&sh.fx.lock().unwrap(), loud);
        }
        chain.process(&mut samples);
        // Velocità diversa da 1×: il tempo si allunga o accorcia qui, prima dell'anello.
        let sp = f32::from_bits(sh.speed.load(Ordering::Relaxed));
        let samples: &[f32] = if sp != 1.0 || stretch.active {
            stretched.clear();
            stretch.process(&samples, sp, &mut stretched);
            &stretched
        } else {
            &samples
        };
        let mut off = 0;
        while off < samples.len() {
            if ctl.stopped() || ctl.seek.lock().unwrap().is_some() {
                continue 'outer;
            }
            let free = prod.slots().min(samples.len() - off);
            if free == 0 {
                if ctl.output_lost.load(Ordering::Relaxed) {
                    return Some(Outcome::Recoverable(tr("uscita audio persa").into()));
                }
                thread::sleep(Duration::from_millis(10));
                continue;
            }
            if let Ok(c) = prod.write_chunk_uninit(free) {
                let n = c.fill_from_iter(samples[off..off + free].iter().copied());
                off += n;
            }
        }
        if let Some(dl) = &dl {
            let downloaded = {
                let s = dl.st.lock().unwrap();
                (s.have(), s.total)
            };
            set_status(sh, ctl, |st| st.downloaded = downloaded);
        }
    }
    // Fine brano: lascia suonare quello che resta nell'anello.
    while !ctl.stopped() && prod.slots() < prod.buffer().capacity() && !ctl.output_lost.load(Ordering::Relaxed) {
        thread::sleep(Duration::from_millis(20));
    }
    drop(stream);
    if ctl.stopped() { None } else { Some(Outcome::Ended) }
}


const OUTPUT_ATTEMPTS: u32 = 3;

enum OutputError {
    NoDevice,
    Failed(String),
}

/// Misura delle prove (HYBRIS_TEST_TAP): per ogni sessione somma dei quadrati e campioni consegnati
/// alla scheda, già con volume e dissolvenze. Spenta = nessun costo nel callback.
static TAP: Mutex<Vec<(u64, f64, u64)>> = Mutex::new(Vec::new());
static TAP_ON: AtomicBool = AtomicBool::new(false);

pub fn tap_enable() {
    TAP_ON.store(true, Ordering::Relaxed);
}

/// Potenza media dall'ultima lettura, per sessione in ordine di nascita (la somma è il mix:
/// le sessioni sono indipendenti).
pub fn tap_take() -> Option<Vec<f64>> {
    let mut v = std::mem::take(&mut *TAP.lock().unwrap());
    if v.is_empty() {
        return None;
    }
    v.sort_by_key(|t| t.0);
    Some(v.iter().filter(|t| t.2 > 0).map(|t| t.1 / t.2 as f64).collect())
}

/// Uscita delle prove (HYBRIS_TEST_DEVICE), anche per la misura in loopback della riga di comando.
pub fn test_device() -> Option<cpal::Device> {
    hooks::test_device()
}

/// Apre l'uscita WASAPI predefinita e la avvia. Il callback legge dall'anello, applica volume,
/// pausa e svuotamento dopo un seek, e conta i frame suonati (la posizione mostrata).
fn open_output(sh: &Arc<Shared>, ctl: &Arc<SessionCtl>, mut cons: rtrb::Consumer<f32>, rate: u32, channels: u16, by_id: bool) -> Result<cpal::Stream, OutputError> {
    let host = cpal::default_host();
    let default = hooks::test_device().or_else(|| host.default_output_device()).ok_or(OutputError::NoDevice)?;
    // Il dispositivo "predefinito" segue i cambi di uscita ma si attiva in modo asincrono su thread
    // di sistema, che le notifiche di cpal possono lasciare in COM STA (RPC_E_CHANGED_MODE per
    // il resto del processo). Per id lo stesso endpoint si attiva in modo sincrono qui.
    if !by_id && hooks::output_fail() {
        return Err(OutputError::Failed(tr("finto rifiuto di prova").into()));
    }
    let device = if by_id {
        let id = default.id().map_err(|e| OutputError::Failed(tf!("id del dispositivo: {e}"; e = e)))?;
        host.device_by_id(&id).ok_or_else(|| OutputError::Failed(tf!("dispositivo {id} non trovato"; id = id)))?
    } else {
        default
    };
    let cfg = cpal::StreamConfig { channels, sample_rate: rate, buffer_size: cpal::BufferSize::Default };
    let (shared_cb, ctl_cb, lost_cb) = (sh.clone(), ctl.clone(), ctl.clone());
    let ch = channels as u64;
    let mut meter = crate::dsp::LevelMeter::new(rate, channels as usize);
    let mut shelf = crate::dsp::Shelf::new(channels as usize);
    let mut lead_left = 2 * rate as u64;
    let mut gone: Option<u64> = None;
    // Frame del brano suonati, con la velocità: a 2× un frame in uscita ne vale due dell'originale.
    let mut media_acc = 0.0f64;
    let stream = device
        .build_output_stream::<f32, _, _>(
            cfg,
            move |out: &mut [f32], info: &cpal::OutputCallbackInfo| {
                // Ritardo fino al primo campione di questo blocco, più metà blocco (in media).
                let ts = info.timestamp();
                let lat = ts.playback.duration_since(ts.callback).as_micros() as u64 + (out.len() as u64 / ch) * 500_000 / rate.max(1) as u64;
                ctl_cb.latency_us.store(lat.min(2_000_000) as u32, Ordering::Relaxed);
                if ctl_cb.flush.load(Ordering::Acquire) {
                    let n = cons.slots();
                    if let Ok(c) = cons.read_chunk(n) {
                        c.commit_all();
                    }
                    ctl_cb.flush.store(false, Ordering::Release);
                }
                if ctl_cb.stopped() || ctl_cb.paused.load(Ordering::Relaxed) {
                    out.fill(0.0);
                    return;
                }
                // Silenzio iniziale del brano entrato col crossfade: si salta (al massimo 2 s).
                if ctl_cb.trim_lead.load(Ordering::Relaxed) {
                    let avail = cons.slots() - cons.slots() % ch as usize;
                    if let Ok(c) = cons.read_chunk(avail) {
                        let (a, b) = c.as_slices();
                        let (skip, loud) = crate::dsp::leading_silence(a.iter().chain(b.iter()), ch as usize, lead_left as usize);
                        c.commit(skip * ch as usize);
                        lead_left -= skip as u64;
                        if loud || lead_left == 0 {
                            ctl_cb.trim_lead.store(false, Ordering::Relaxed);
                        }
                    }
                }
                let vol = if shared_cb.cast_mute.load(Ordering::Relaxed) { 0.0 } else { f32::from_bits(shared_cb.volume.load(Ordering::Relaxed)) };
                let n = cons.slots().min(out.len());
                let n = n - n % ch as usize;
                let played = ctl_cb.played.load(Ordering::Relaxed);
                // Dissolvenza del crossfade: solo se c'è (il caso normale resta un prodotto).
                let fading = ctl_cb.fade_in_ms.load(Ordering::Relaxed) > 0 || ctl_cb.fade_out_at.load(Ordering::Relaxed) != u64::MAX;
                if let Ok(c) = cons.read_chunk(n) {
                    let (a, b) = c.as_slices();
                    // Il livello si misura sui campioni del brano, prima di volume e dissolvenze.
                    meter.feed(a, b);
                    ctl_cb.quiet_ms.store(meter.quiet_ms, Ordering::Relaxed);
                    ctl_cb.silent_ms.store(meter.silent_ms, Ordering::Relaxed);
                    if fading && played >= ctl_cb.fade_out_at.load(Ordering::Relaxed) {
                        // Chi esce dice a chi entra se si è già spento.
                        shared_cb.out_drop_db.store((meter.drop_db() as f32).to_bits(), Ordering::Relaxed);
                    } else if fading && gone.is_none() && f32::from_bits(shared_cb.out_drop_db.load(Ordering::Relaxed)) as f64 >= crate::dsp::GONE_DB {
                        gone = Some(played);
                    }
                    let bass = if fading { ctl_cb.bass_db(played, rate, gone) } else { 0.0 };
                    if bass.abs() >= 0.01 {
                        // Bass swap: i bassi di questo brano secondo il punto del crossfade.
                        shelf.tune(bass, rate);
                        for (i, (o, s)) in out.iter_mut().zip(a.iter().chain(b.iter())).enumerate() {
                            *o = shelf.run(i % ch as usize, *s) * vol * ctl_cb.fade_gain(played + i as u64 / ch, rate, gone);
                        }
                    } else if fading {
                        for (i, (o, s)) in out.iter_mut().zip(a.iter().chain(b.iter())).enumerate() {
                            *o = s * vol * ctl_cb.fade_gain(played + i as u64 / ch, rate, gone);
                        }
                    } else {
                        for (o, s) in out.iter_mut().zip(a.iter().chain(b.iter())) {
                            *o = s * vol;
                        }
                    }
                    c.commit_all();
                }
                if TAP_ON.load(Ordering::Relaxed) {
                    let sq: f64 = out[..n].iter().map(|x| (*x as f64) * (*x as f64)).sum();
                    let mut t = TAP.lock().unwrap();
                    match t.iter_mut().find(|e| e.0 == ctl_cb.generation) {
                        Some(e) => {
                            e.1 += sq;
                            e.2 += out.len() as u64;
                        }
                        None => t.push((ctl_cb.generation, sq, out.len() as u64)),
                    }
                }
                out[n..].fill(0.0);
                let sp = f32::from_bits(shared_cb.speed.load(Ordering::Relaxed)) as f64;
                media_acc += (n as u64 / ch) as f64 * sp;
                let whole = media_acc as u64;
                media_acc -= whole as f64;
                ctl_cb.frames.fetch_add(whole, Ordering::Relaxed);
                let now = played + n as u64 / ch;
                ctl_cb.played.store(now, Ordering::Relaxed);
                if fading && ctl_cb.fade_gain(now, rate, gone) <= 0.0001 && now > ctl_cb.fade_out_at.load(Ordering::Relaxed) {
                    ctl_cb.faded.store(true, Ordering::Relaxed);
                }
            },
            move |e: cpal::Error| {
                diag::log(format!("Errore uscita audio: {e}"));
                if matches!(e.kind(), cpal::ErrorKind::DeviceNotAvailable | cpal::ErrorKind::StreamInvalidated) {
                    lost_cb.output_lost.store(true, Ordering::Relaxed);
                }
            },
            None,
        )
        .map_err(|e| OutputError::Failed(e.to_string()))?;
    stream.play().map_err(|e| OutputError::Failed(format!("avvio: {e}")))?;
    Ok(stream)
}

/// COM in modalità MTA per il thread del decoder, consigliata per WASAPI da thread di lavoro:
/// cpal poi prova STA, riceve RPC_E_CHANGED_MODE e lo accetta.
struct ComMta(bool);

#[link(name = "ole32")]
unsafe extern "system" {
    fn CoInitializeEx(reserved: *const std::ffi::c_void, coinit: u32) -> i32;
    fn CoUninitialize();
}

impl ComMta {
    fn init() -> Self {
        // 0 = COINIT_MULTITHREADED; S_OK o S_FALSE (>= 0) vanno bilanciati con CoUninitialize.
        let hr = unsafe { CoInitializeEx(std::ptr::null(), 0) };
        if hr < 0 {
            diag::log(format!("COM MTA non inizializzato: {hr:#x}"));
        }
        ComMta(hr >= 0)
    }
}

impl Drop for ComMta {
    fn drop(&mut self) {
        if self.0 {
            unsafe { CoUninitialize() };
        }
    }
}

fn webm_head_duration(path: &std::path::Path) -> Option<u64> {
    let mut head = vec![0u8; 8192];
    let mut f = std::fs::File::open(path).ok()?;
    let n = f.read(&mut head).ok()?;
    webm_duration_ms(&head[..n])
}

/// Durata (ms) dal Segment Info di un file WebM/Matroska: Duration (0x4489, float in unità di
/// TimecodeScale, 0x2AD7B1, di norma 1 ms). Si cerca solo dentro l'elemento Info (0x1549A966).
fn webm_duration_ms(head: &[u8]) -> Option<u64> {
    let info = head.windows(4).position(|w| w == [0x15, 0x49, 0xA9, 0x66])?;
    let body = &head[info + 4..head.len().min(info + 4 + 512)];
    let mut scale = 1_000_000f64;
    if let Some(p) = body.windows(3).position(|w| w == [0x2A, 0xD7, 0xB1]) {
        let size = *body.get(p + 3)? as usize;
        if (0x81..=0x88).contains(&size) {
            let len = size - 0x80;
            let v = body.get(p + 4..p + 4 + len)?.iter().fold(0u64, |acc, b| acc << 8 | *b as u64);
            if v > 0 {
                scale = v as f64;
            }
        }
    }
    let p = body.windows(2).position(|w| w == [0x44, 0x89])?;
    let d = match *body.get(p + 2)? {
        0x84 => f32::from_be_bytes(body.get(p + 3..p + 7)?.try_into().ok()?) as f64,
        0x88 => f64::from_be_bytes(body.get(p + 3..p + 11)?.try_into().ok()?),
        _ => return None,
    };
    let ms = d * scale / 1_000_000.0;
    (ms.is_finite() && ms > 0.0 && ms < 24.0 * 3_600_000.0).then(|| ms.round() as u64)
}

#[cfg(test)]
mod cmd_tests {
    use super::*;

    #[test]
    fn additions_start_only_an_empty_queue_even_before_publication() {
        for first in [Cmd::Add(Track::default()), Cmd::Enqueue(vec![Track::default()], false), Cmd::Enqueue(vec![Track::default()], true), Cmd::SetQueue(vec![Track::default()], 0)] {
            let populated = AtomicBool::new(false);
            assert!(!starts_playback(&Cmd::Enqueue(vec![], true), &populated, false));
            assert!(starts_playback(&first, &populated, false));
            assert!(!starts_playback(&Cmd::Add(Track::default()), &populated, false));
            assert!(!starts_playback(&Cmd::Enqueue(vec![Track::default()], true), &populated, false));
            // A coda finita il brano accodato parte da solo.
            assert!(starts_playback(&Cmd::Enqueue(vec![Track::default()], false), &populated, true));
            assert!(!starts_playback(&Cmd::Enqueue(vec![], false), &populated, true));
        }
    }

    #[test]
    fn only_listening_commands_count_as_a_new_start() {
        let populated = AtomicBool::new(false);
        let play = Cmd::Play { tracks: Vec::new(), start: 0, source: String::new(), shuffle: false, no_rec: false };
        for c in [play, Cmd::SetQueue(Vec::new(), 0), Cmd::Jump(1), Cmd::Next, Cmd::Prev, Cmd::Toggle, Cmd::Stop] {
            assert!(starts_playback(&c, &populated, false));
        }
        for c in [Cmd::Volume(0.5), Cmd::Seek(10), Cmd::Shuffle(true), Cmd::Move(0, 1), Cmd::Speed(1.0), Cmd::Crossfade(0), Cmd::Enqueue(Vec::new(), true)] {
            assert!(!starts_playback(&c, &populated, false));
        }
    }
}

#[cfg(test)]
mod webm_tests {
    use super::webm_duration_ms;

    #[test]
    fn reads_duration_from_segment_info() {
        // Info con TimecodeScale 1 ms (3 byte) e Duration in float a 8 byte: 212 345 ms.
        let mut h = vec![0x1A, 0x45, 0xDF, 0xA3, 0x80, 0x15, 0x49, 0xA9, 0x66, 0x90];
        h.extend([0x2A, 0xD7, 0xB1, 0x83, 0x0F, 0x42, 0x40]);
        h.extend([0x44, 0x89, 0x88]);
        h.extend(212_345f64.to_be_bytes());
        assert_eq!(webm_duration_ms(&h), Some(212_345));
        // Float a 4 byte e scala di default.
        let mut h = vec![0x15, 0x49, 0xA9, 0x66, 0x88, 0x44, 0x89, 0x84];
        h.extend(1500f32.to_be_bytes());
        assert_eq!(webm_duration_ms(&h), Some(1500));
        // Niente Info, durata nulla o troncata: nessun valore.
        assert_eq!(webm_duration_ms(&[0x44, 0x89, 0x84, 0, 0, 0, 0]), None);
        let mut h = vec![0x15, 0x49, 0xA9, 0x66, 0x88, 0x44, 0x89, 0x84];
        h.extend(0f32.to_be_bytes());
        assert_eq!(webm_duration_ms(&h), None);
        assert_eq!(webm_duration_ms(&[0x15, 0x49, 0xA9, 0x66, 0x88, 0x44, 0x89, 0x88, 1, 2]), None);
    }
}

#[cfg(test)]
mod dl_tests {
    use super::*;

    #[test]
    fn bytes_read_the_same_from_memory_frozen_and_disk() {
        let bytes: Vec<u8> = (0..=255u8).cycle().take(5000).collect();
        let mut st = DlState::new(bytes.len() as u64);
        assert!(st.data.capacity() >= 5000, "riservato subito");
        st.data.extend_from_slice(&bytes[..3000]);
        let mut out = [0u8; 4096];
        assert_eq!(st.have(), 3000);
        assert_eq!(st.read_at(2990, &mut out).unwrap(), 10);
        assert_eq!(out[..10], bytes[2990..3000]);
        st.data.extend_from_slice(&bytes[3000..]);
        st.freeze();
        assert!(st.data.is_empty() && st.data.capacity() == 0, "i byte passano a frozen");
        assert_eq!(st.have(), 5000);
        assert_eq!(st.read_at(1000, &mut out).unwrap(), 4000);
        assert_eq!(out[..4000], bytes[1000..5000]);
        // Su disco: stessa lettura, e la memoria del brano si libera.
        let path = std::env::temp_dir().join(format!("hybris-dl-test-{}.bin", std::process::id()));
        std::fs::write(&path, &bytes).unwrap();
        st.disk = Some(std::fs::File::open(&path).unwrap());
        st.frozen = None;
        assert_eq!(st.have(), 5000);
        assert_eq!(st.read_at(4990, &mut out).unwrap(), 10);
        assert_eq!(out[..10], bytes[4990..5000]);
        assert_eq!(st.read_at(0, &mut out[..7]).unwrap(), 7);
        assert_eq!(out[..7], bytes[..7]);
        // Il file aperto si può togliere (pulizia della cache): la lettura continua.
        std::fs::remove_file(&path).unwrap();
        assert_eq!(st.read_at(100, &mut out[..5]).unwrap(), 5);
        assert_eq!(out[..5], bytes[100..105]);
    }

    #[test]
    fn wrong_length_does_not_reserve_too_much() {
        let st = DlState::new(u64::MAX);
        assert!(st.data.capacity() as u64 <= MAX_RESERVE);
        assert_eq!(DlState::new(0).data.capacity(), 0);
    }
}
