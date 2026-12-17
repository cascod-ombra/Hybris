//! Scelta del flusso audio (YouTubeAudioExtractor.kt + PlayerClientRotation.kt): prova i client
//! della catena a rotazione, penalizza quelli che falliscono e riferisce l'esito alla
//! configurazione in prova.

use std::collections::HashMap;
use std::sync::Mutex;
use std::time::{Duration, Instant};

use crate::config::{ClientConfig, Role};
use crate::diag;
use crate::innertube::{AudioFormat, InnerTube, ItError};

#[derive(Clone, Copy, Debug, PartialEq, Eq, Hash)]
pub enum AudioQuality {
    High,
    DataSaver,
}

/// Rotazione dei client: il preferito (l'ultimo che ha funzionato), poi i disponibili, poi i
/// penalizzati in ordine di scadenza.
#[derive(Default)]
pub struct Rotation {
    preferred: Option<String>,
    penalties: HashMap<String, Instant>,
    /// Ultimo rinnovo della sessione (visitorData) di ogni client.
    renewals: HashMap<String, Instant>,
}

/// Un secondo rifiuto entro questo tempo dal rinnovo della sessione incolpa il client.
const RENEW_WINDOW: Duration = Duration::from_secs(10 * 60);

/// Rifiuti (403) tollerati di fila per un brano: sessione vecchia, client bocciato, riserva.
pub const MAX_REJECTIONS: u32 = 4;

/// Cosa fare quando il server audio rifiuta un URL appena dato.
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub enum RejectAction {
    /// YouTube limita alcune sessioni a caso (12/2026: 3 su 8 ricevevano solo il primo MB, sempre le
    /// stesse): se ne chiede una nuova, una volta sola.
    RenewVisitor,
    /// URL nato prima del rinnovo: porta ancora la sessione vecchia, basta chiederne un altro.
    StaleUrl,
    /// Rifiutato anche con la sessione nuova: client in castigo.
    Penalize,
}

impl Rotation {
    pub fn order(&self, chain: &[ClientConfig], now: Instant) -> Vec<ClientConfig> {
        let penalized = |c: &ClientConfig| self.penalties.get(&c.client_name).is_some_and(|until| *until > now);
        let mut out: Vec<ClientConfig> = Vec::with_capacity(chain.len());
        if let Some(p) = &self.preferred {
            if let Some(c) = chain.iter().find(|c| &c.client_name == p && !penalized(c)) {
                out.push(c.clone());
            }
        }
        for c in chain {
            if !penalized(c) && !out.iter().any(|o| o.client_name == c.client_name) {
                out.push(c.clone());
            }
        }
        let mut late: Vec<&ClientConfig> = chain.iter().filter(|c| penalized(c)).collect();
        late.sort_by_key(|c| self.penalties[&c.client_name]);
        out.extend(late.into_iter().cloned());
        out
    }

    pub fn success(&mut self, name: &str) {
        self.preferred = Some(name.to_string());
        self.penalties.remove(name);
    }

    pub fn is_penalized(&self, name: &str, now: Instant) -> bool {
        self.penalties.get(name).is_some_and(|until| *until > now)
    }

    /// Vero (e segna il rinnovo) se la sessione del client si può rinnovare adesso: una volta ogni
    /// [`RENEW_WINDOW`], così un brano che dà sempre errore non tempesta YouTube.
    pub fn may_renew(&mut self, name: &str, now: Instant) -> bool {
        if self.renewals.get(name).is_some_and(|at| now.saturating_duration_since(*at) <= RENEW_WINDOW) {
            return false;
        }
        self.renewals.insert(name.to_string(), now);
        true
    }

    pub fn stream_rejected(&mut self, name: &str, resolved_at: Instant, now: Instant) -> RejectAction {
        if self.renewals.get(name).is_some_and(|at| resolved_at < *at) {
            return RejectAction::StaleUrl;
        }
        if self.may_renew(name, now) {
            return RejectAction::RenewVisitor;
        }
        self.penalize(name, Duration::from_secs(60 * 60), now);
        RejectAction::Penalize
    }

    pub fn penalize(&mut self, name: &str, for_: Duration, now: Instant) {
        self.penalties.insert(name.to_string(), now + for_);
        if self.preferred.as_deref() == Some(name) {
            self.preferred = None;
        }
    }
}

/// Migliore formato: traccia audio predefinita, niente DRC (se c'è altro), Opus prima di AAC;
/// HIGH = bitrate massimo, DATA_SAVER = il più vicino a 70 kbps (Opus) o 64 kbps (AAC).
pub fn pick_best(formats: &[AudioFormat], q: AudioQuality) -> Option<AudioFormat> {
    let default: Vec<&AudioFormat> = formats.iter().filter(|f| f.is_default_track).collect();
    let pool = if default.is_empty() { formats.iter().collect() } else { default };
    let no_drc: Vec<&AudioFormat> = pool.iter().copied().filter(|f| !f.is_drc).collect();
    let pool = if no_drc.is_empty() { pool } else { no_drc };
    let opus: Vec<&AudioFormat> = pool.iter().copied().filter(|f| f.is_opus()).collect();
    let (pool, target) = if opus.is_empty() { (pool, 64) } else { (opus, 70) };
    match q {
        AudioQuality::High => pool.into_iter().max_by_key(|f| f.kbps()).cloned(),
        AudioQuality::DataSaver => pool.into_iter().min_by_key(|f| (f.kbps() - target).abs()).cloned(),
    }
}

/// ID di un video YouTube: 11 caratteri base64url.
pub fn is_video_id(id: &str) -> bool {
    id.len() == 11 && id.bytes().all(|b| b.is_ascii_alphanumeric() || b == b'-' || b == b'_')
}

/// Solo per le prove: HYBRIS_TEST_AAC=1 scarta Opus per provare AAC a 44,1 kHz.
fn test_filter(f: Vec<AudioFormat>) -> Vec<AudioFormat> {
    if std::env::var_os("HYBRIS_TEST_AAC").is_some() { f.into_iter().filter(|x| !x.is_opus()).collect() } else { f }
}

/// Client che ha prodotto un URL googlevideo (parametro `c=`).
pub fn client_of_url(url: &str) -> Option<String> {
    url::Url::parse(url).ok()?.query_pairs().find(|(k, _)| k == "c").map(|(_, v)| v.into_owned())
}

#[derive(Clone, Debug)]
pub struct Resolved {
    pub format: AudioFormat,
    pub client: String,
    pub expires_at: Instant,
    /// Quando YouTube ha dato l'URL (anche se poi arriva dalla cache): serve per capire se un
    /// 403 a metà brano è un rifiuto vero (URL fresco) o una semplice scadenza.
    pub resolved_at: Instant,
    pub length_seconds: u64,
}

#[derive(Debug)]
pub enum ResolveError {
    /// Tutti i client dicono che il brano non si può riprodurre (motivo di YouTube).
    Unplayable(String),
    /// Nessun client ha dato l'audio (blocchi, configurazione superata): conta per il rollback.
    Failed(String),
    /// Rete assente, 429 o errore del server: interrompe la catena e non giudica la configurazione.
    Network(String),
}

impl std::fmt::Display for ResolveError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            ResolveError::Unplayable(r) => write!(f, "non riproducibile: {r}"),
            ResolveError::Failed(r) => write!(f, "nessun client ha funzionato: {r}"),
            ResolveError::Network(r) => write!(f, "{r}"),
        }
    }
}

/// Cache degli URL (scadono dopo ~6 ore; ne teniamo 5,8 come su Android).
const URL_CACHE_TTL: Duration = Duration::from_secs(5 * 3600 + 48 * 60);

/// Ultima riserva dopo tutti i client della catena (su Android è NewPipe).
pub trait LastResort: Send + Sync {
    fn name(&self) -> &str;
    fn extract(&self, it: &InnerTube, video_id: &str, q: AudioQuality) -> Result<Resolved, ResolveError>;
}

/// Dopo la catena: solo un `Failed` passa all'ultima riserva. Se tutti i client dicono che il
/// brano non si può riprodurre, l'ultima riserva direbbe lo stesso; un errore di rete o un 429
/// fermano tutto (come su Android).
pub fn after_chain(
    chain: Result<Resolved, ResolveError>,
    last_resort: Option<&dyn Fn() -> Result<Resolved, ResolveError>>,
) -> Result<Resolved, ResolveError> {
    match (chain, last_resort) {
        (Err(ResolveError::Failed(why)), Some(lr)) => match lr() {
            Err(ResolveError::Failed(e)) => Err(ResolveError::Failed(format!("{why}; ultima riserva: {e}"))),
            other => other,
        },
        (other, _) => other,
    }
}

pub struct Extractor {
    pub it: InnerTube,
    rotation: Mutex<Rotation>,
    cache: Mutex<HashMap<(String, AudioQuality), Resolved>>,
    /// Videoclip sostituiti dal brano di YouTube Music (vedi songswap.rs).
    swap: crate::songswap::SongSwap,
    last_resort: Option<Box<dyn LastResort>>,
}

impl Extractor {
    pub fn new(it: InnerTube) -> Self {
        Extractor {
            it,
            rotation: Mutex::new(Rotation::default()),
            cache: Mutex::new(HashMap::new()),
            swap: Default::default(),
            // Nessuna ultima riserva per ora: il client IOS (percorso rustypipe) è stato tolto il
            // 27/11/2026 perché googlevideo rifiuta il suo audio senza PO token. L'aggancio resta
            // per una futura ultima riserva vera (l'equivalente di NewPipe).
            last_resort: None,
        }
    }

    /// Solo per le prove da riga di comando: fa partire la rotazione da un client preciso.
    pub fn prefer(&self, name: &str) {
        self.rotation.lock().unwrap().success(name);
    }

    /// URL già pronto in cache (per sapere se una risoluzione andrà in rete).
    pub fn is_cached(&self, video_id: &str, q: AudioQuality) -> bool {
        self.cache.lock().unwrap().get(&(video_id.to_string(), q)).is_some_and(|r| r.expires_at > Instant::now())
    }

    /// Dimentica gli URL del brano (scaduti o rifiutati): la prossima risoluzione va in rete.
    pub fn invalidate(&self, video_id: &str) {
        self.cache.lock().unwrap().retain(|(id, _), _| id != video_id);
    }

    /// Scambio videoclip → brano già deciso: Some(Some(brano)), Some(None) se resta il video,
    /// None se non si sa ancora.
    pub fn swap_known(&self, video_id: &str) -> Option<Option<crate::queue::Track>> {
        self.swap.known(video_id)
    }

    /// Controlla adesso se `video_id` è un videoclip da sostituire (senza rete: None).
    pub fn check_swap(&self, video_id: &str) -> Option<crate::queue::Track> {
        self.swap.lookup(&self.it, video_id)
    }

    /// ID da cui arriva l'audio di `video_id`: il brano che lo sostituisce o lui stesso.
    pub fn audio_source(&self, video_id: &str) -> String {
        match self.swap.known(video_id) {
            Some(Some(t)) => t.id,
            _ => video_id.to_string(),
        }
    }

    pub fn resolve(&self, video_id: &str, q: AudioQuality) -> Result<Resolved, ResolveError> {
        if let Some(r) = self.cache.lock().unwrap().get(&(video_id.to_string(), q)) {
            if r.expires_at > Instant::now() {
                return Ok(r.clone());
            }
        }
        let t0 = Instant::now();
        diag::log(format!("Risolvo {video_id} ({q:?})"));
        // Videoclip → brano: la prima volta il tipo si controlla mentre si risolve il video, così
        // i brani normali (la maggior parte) non aspettano niente in più.
        let result = match self.swap.known(video_id) {
            Some(Some(song)) => self.resolve_source(&song.id, q),
            Some(None) => self.resolve_source(video_id, q),
            None => std::thread::scope(|s| {
                let check = s.spawn(|| self.swap.lookup(&self.it, video_id));
                let original = self.resolve_source(video_id, q);
                match check.join().ok().flatten().map(|t| t.id) {
                    Some(song) => match self.resolve_source(&song, q) {
                        Ok(r) => Ok(r),
                        Err(e) => {
                            diag::log(format!("Il brano {song} al posto di {video_id} non va ({e}): tengo il video"));
                            original
                        }
                    },
                    None => original,
                }
            }),
        };
        match &result {
            Ok(r) => {
                diag::log(format!("Risolto {video_id} da {} in {} ms", r.client, t0.elapsed().as_millis()));
                crate::loudness::remember(video_id, r.format.loudness_db);
                self.cache.lock().unwrap().insert((video_id.to_string(), q), r.clone());
            }
            Err(e) => diag::log(format!("Risoluzione di {video_id} non riuscita: {e}")),
        }
        result
    }

    /// Catena dei client e ultima riserva per un ID preciso (il video o il brano che lo sostituisce).
    fn resolve_source(&self, video_id: &str, q: AudioQuality) -> Result<Resolved, ResolveError> {
        let chain = {
            let cfg = self.it.config.current();
            let published = cfg.published_names();
            let result = self.resolve_with_chain(video_id, q, &cfg.player_chain());
            // La configurazione si giudica solo sui client che nomina lei: se l'audio arriva da un
            // client integrato di riserva, per lei è comunque un fallimento (come su Android).
            match &result {
                Ok(r) if published.contains(&r.client) => self.it.config.report_success(Role::Player),
                Err(ResolveError::Unplayable(_) | ResolveError::Network(_)) => {}
                _ => self.it.config.report_failure(Role::Player, video_id),
            }
            result
        };
        // Dopo la catena, l'ultima riserva (Android: NewPipe). Il fallimento della catena è già
        // stato contato: un successo qui non conferma la configurazione.
        let lr = self.last_resort.as_deref().map(|lr| {
            move || {
                diag::log(format!("Nessun client della catena ha dato l'audio per {video_id}: provo l'ultima riserva {}", lr.name()));
                let r = lr.extract(&self.it, video_id, q);
                match &r {
                    Ok(x) => diag::log(format!("Audio per {video_id} dall'ultima riserva ({})", x.client)),
                    Err(e) => diag::log(format!("Ultima riserva senza audio per {video_id}: {e}")),
                }
                r
            }
        });
        match &lr {
            Some(f) => after_chain(chain, Some(f as &dyn Fn() -> Result<Resolved, ResolveError>)),
            None => after_chain(chain, None),
        }
    }

    fn resolve_with_chain(&self, video_id: &str, q: AudioQuality, chain: &[ClientConfig]) -> Result<Resolved, ResolveError> {
        let order = self.rotation.lock().unwrap().order(chain, Instant::now());
        let mut unplayable: Option<String> = None;
        let mut all_unplayable = true;
        let mut last_error = String::new();
        // Alta qualità: un client che offre solo AAC (es. IOS_PRODUCER, max 129 kbps) resta di
        // riserva finché un altro client della catena non dà Opus 251 (la qualità più alta senza
        // Premium). Costa una richiesta in più solo quando il preferito è un client solo-AAC.
        let mut aac_fallback: Option<(String, Resolved)> = None;
        for c in &order {
            let name = &c.client_name;
            // I client in castigo stanno in fondo: se c'è già un AAC di riserva si suona quello,
            // invece di tornare all'Opus di un client che il server ha appena rifiutato.
            if aac_fallback.is_some() && self.rotation.lock().unwrap().is_penalized(name, Instant::now()) {
                break;
            }
            let mut asked_at = Instant::now();
            let mut answer = self.it.player(video_id, c);
            // LOGIN_REQUIRED: di solito la sessione (visitorData) non vale più. Se ne chiede una nuova
            // e si riprova subito lo stesso client, prima di passare oltre.
            if matches!(&answer, Ok(p) if p.status == "LOGIN_REQUIRED") && self.rotation.lock().unwrap().may_renew(name, Instant::now()) {
                diag::log(format!("Player {name}: LOGIN_REQUIRED, rinnovo la sessione e riprovo"));
                self.it.invalidate_visitor(name);
                asked_at = Instant::now();
                answer = self.it.player(video_id, c);
            }
            match answer {
                Err(e) if e.is_4xx() => {
                    diag::log(format!("Player {name}: {e}, penalizzato 30 min"));
                    self.rotation.lock().unwrap().penalize(name, Duration::from_secs(30 * 60), Instant::now());
                    all_unplayable = false;
                    last_error = e.to_string();
                }
                Err(e @ (ItError::BotCheck | ItError::Http(_) | ItError::Network(_) | ItError::Parse)) => {
                    // Su Android questi errori interrompono la catena e arrivano a chi chiama.
                    // Se però c'è già un AAC di riserva, meglio suonare quello che niente.
                    if let Some((name, r)) = aac_fallback {
                        diag::log(format!("Ricerca di Opus interrotta ({e}): uso l'AAC di {name}"));
                        self.rotation.lock().unwrap().success(&name);
                        return Ok(r);
                    }
                    return Err(ResolveError::Network(e.to_string()));
                }
                Ok(p) => match p.status.as_str() {
                    "OK" => match pick_best(&test_filter(p.formats), q) {
                        None => {
                            diag::log(format!("Player {name}: nessun formato audio diretto, penalizzato 30 min"));
                            self.rotation.lock().unwrap().penalize(name, Duration::from_secs(30 * 60), Instant::now());
                            all_unplayable = false;
                            last_error = format!("{name} senza formati");
                        }
                        Some(format) => {
                            let ttl = if p.expires_in_seconds > 0 {
                                Duration::from_secs(p.expires_in_seconds).min(URL_CACHE_TTL)
                            } else {
                                URL_CACHE_TTL
                            };
                            let resolved = Resolved {
                                format,
                                client: name.clone(),
                                expires_at: Instant::now() + ttl,
                                resolved_at: asked_at,
                                length_seconds: p.length_seconds,
                            };
                            if q == AudioQuality::High && !resolved.format.is_opus() && !std::env::var_os("HYBRIS_TEST_AAC").is_some() {
                                diag::log(format!("Player {name}: solo AAC ({} kbps), cerco Opus negli altri client", resolved.format.kbps()));
                                all_unplayable = false;
                                aac_fallback.get_or_insert((name.clone(), resolved));
                                continue;
                            }
                            self.rotation.lock().unwrap().success(name);
                            return Ok(resolved);
                        }
                    },
                    "LOGIN_REQUIRED" => {
                        diag::log(format!("Player {name}: LOGIN_REQUIRED anche con la sessione nuova, penalizzato 5 min"));
                        self.rotation.lock().unwrap().penalize(name, Duration::from_secs(5 * 60), Instant::now());
                        all_unplayable = false;
                        last_error = format!("{name} LOGIN_REQUIRED");
                    }
                    other => {
                        diag::log(format!("Player {name}: {other} {}", p.reason.clone().unwrap_or_default()));
                        unplayable.get_or_insert(p.reason.unwrap_or_else(|| other.to_string()));
                    }
                },
            }
        }
        if let Some((name, r)) = aac_fallback {
            self.rotation.lock().unwrap().success(&name);
            return Ok(r);
        }
        match unplayable {
            Some(r) if all_unplayable => Err(ResolveError::Unplayable(r)),
            _ => Err(ResolveError::Failed(if last_error.is_empty() { "catena vuota".into() } else { last_error })),
        }
    }

    /// 403 su un URL appena dato: prima si rinnova la sessione del client; se il server rifiuta anche
    /// la nuova, il client resta fuori un'ora. In ogni caso la cache del brano si svuota.
    pub fn on_stream_rejected(&self, video_id: &str, url: &str, resolved_at: Instant) {
        if let Some(c) = client_of_url(url) {
            let name = self
                .it
                .config
                .current()
                .player_chain()
                .into_iter()
                .find(|x| x.client_name.eq_ignore_ascii_case(&c) || x.client_name.replace('_', "").eq_ignore_ascii_case(&c))
                .map(|x| x.client_name)
                .unwrap_or(c.to_uppercase());
            let action = self.rotation.lock().unwrap().stream_rejected(&name, resolved_at, Instant::now());
            match action {
                RejectAction::RenewVisitor => {
                    self.it.invalidate_visitor(&name);
                    diag::log(format!("Flusso rifiutato (403) da {name}: rinnovo la sessione"));
                }
                RejectAction::StaleUrl => diag::log(format!("URL di {name} vecchio rifiutato (403): ne chiedo uno nuovo")),
                RejectAction::Penalize => diag::log(format!("Flusso rifiutato (403) da {name} anche con la sessione nuova: penalizzato 60 min")),
            }
        }
        self.cache.lock().unwrap().retain(|(id, _), _| id != video_id);
    }
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::config::defaults;

    fn fmt(itag: i64, mime: &str, kbps: i64, default: bool, drc: bool) -> AudioFormat {
        AudioFormat {
            itag,
            url: format!("https://x/{itag}"),
            mime_type: mime.into(),
            bitrate: kbps * 1000,
            average_bitrate: 0,
            content_length: 0,
            is_default_track: default,
            is_drc: drc,
            loudness_db: None,
        }
    }

    #[test]
    fn pick_best_prefers_opus_default_no_drc() {
        let f = vec![
            fmt(140, "audio/mp4", 130, true, false),
            fmt(251, "audio/webm", 140, true, false),
            fmt(250, "audio/webm", 70, true, false),
            fmt(249, "audio/webm", 50, true, false),
            fmt(252, "audio/webm", 160, true, true),
            fmt(253, "audio/webm", 200, false, false),
        ];
        assert_eq!(pick_best(&f, AudioQuality::High).unwrap().itag, 251);
        assert_eq!(pick_best(&f, AudioQuality::DataSaver).unwrap().itag, 250);
        let aac = vec![fmt(139, "audio/mp4", 48, true, false), fmt(140, "audio/mp4", 130, true, false)];
        assert_eq!(pick_best(&aac, AudioQuality::DataSaver).unwrap().itag, 139);
        let only_drc = vec![fmt(1, "audio/webm", 100, true, true)];
        assert_eq!(pick_best(&only_drc, AudioQuality::High).unwrap().itag, 1);
        assert!(pick_best(&[], AudioQuality::High).is_none());
    }

    #[test]
    fn rotation_order() {
        // Il secondo è un client di prova con l'Opus, al posto che fu di ANDROID_VR.
        let mut chain = defaults::players();
        chain.insert(1, ClientConfig { client_name: "OPUS_TWO".into(), ..defaults::player() });
        let names = |v: Vec<ClientConfig>| v.into_iter().map(|c| c.client_name).collect::<Vec<_>>();
        let now = Instant::now();
        let mut r = Rotation::default();
        assert_eq!(names(r.order(&chain, now)), ["VISIONOS", "OPUS_TWO", "IOS_PRODUCER"]);
        r.success("OPUS_TWO");
        assert_eq!(names(r.order(&chain, now)), ["OPUS_TWO", "VISIONOS", "IOS_PRODUCER"]);
        r.penalize("OPUS_TWO", Duration::from_secs(60), now);
        r.penalize("VISIONOS", Duration::from_secs(30), now);
        assert_eq!(names(r.order(&chain, now)), ["IOS_PRODUCER", "VISIONOS", "OPUS_TWO"]);
        // Scaduta la penalità torna disponibile.
        assert_eq!(names(r.order(&chain, now + Duration::from_secs(31))), ["VISIONOS", "IOS_PRODUCER", "OPUS_TWO"]);
    }

    #[test]
    fn rejection_renews_session_then_penalizes() {
        let mut r = Rotation::default();
        let t0 = Instant::now();
        let s = Duration::from_secs;
        assert_eq!(r.stream_rejected("VISIONOS", t0, t0 + s(1)), RejectAction::RenewVisitor);
        assert!(!r.is_penalized("VISIONOS", t0 + s(1)));
        // URL chiesto prima del rinnovo (cache, brano successivo): non incolpa il client.
        assert_eq!(r.stream_rejected("VISIONOS", t0, t0 + s(2)), RejectAction::StaleUrl);
        assert!(!r.is_penalized("VISIONOS", t0 + s(2)));
        // Rifiutato anche con la sessione nuova.
        assert_eq!(r.stream_rejected("VISIONOS", t0 + s(2), t0 + s(3)), RejectAction::Penalize);
        assert!(r.is_penalized("VISIONOS", t0 + s(3)));
        // Gli altri client non c'entrano; passata la finestra si ricomincia dal rinnovo.
        assert!(!r.is_penalized("IOS_PRODUCER", t0 + s(3)));
        assert_eq!(r.stream_rejected("VISIONOS", t0 + s(700), t0 + s(701)), RejectAction::RenewVisitor);
    }

    #[test]
    fn session_renewed_at_most_once_per_window() {
        let mut r = Rotation::default();
        let t0 = Instant::now();
        let n = (0..60).filter(|i| r.may_renew("VISIONOS", t0 + Duration::from_secs(*i))).count();
        assert_eq!(n, 1);
        assert!(r.may_renew("VISIONOS", t0 + Duration::from_secs(601)));
    }

    fn resolved(client: &str) -> Resolved {
        Resolved { format: fmt(251, "audio/webm", 130, true, false), client: client.into(), expires_at: Instant::now(), resolved_at: Instant::now(), length_seconds: 1 }
    }

    #[test]
    fn last_resort_only_after_failed_chain() {
        use std::cell::Cell;
        let calls = Cell::new(0);
        let ok = || {
            calls.set(calls.get() + 1);
            Ok(resolved("RISERVA"))
        };
        // Catena riuscita, brano non riproducibile, rete assente: l'ultima riserva non si chiama.
        assert_eq!(after_chain(Ok(resolved("VISIONOS")), Some(&ok)).unwrap().client, "VISIONOS");
        assert!(matches!(after_chain(Err(ResolveError::Unplayable("x".into())), Some(&ok)), Err(ResolveError::Unplayable(_))));
        assert!(matches!(after_chain(Err(ResolveError::Network("x".into())), Some(&ok)), Err(ResolveError::Network(_))));
        assert_eq!(calls.get(), 0);
        // Catena fallita: tocca all'ultima riserva.
        assert_eq!(after_chain(Err(ResolveError::Failed("x".into())), Some(&ok)).unwrap().client, "RISERVA");
        assert_eq!(calls.get(), 1);
        // Senza ultima riserva il fallimento resta; se fallisce anche lei, i due motivi insieme.
        assert!(matches!(after_chain(Err(ResolveError::Failed("x".into())), None), Err(ResolveError::Failed(_))));
        let fail = || Err(ResolveError::Failed("403".into()));
        match after_chain(Err(ResolveError::Failed("catena".into())), Some(&fail)) {
            Err(ResolveError::Failed(m)) => assert_eq!(m, "catena; ultima riserva: 403"),
            _ => panic!(),
        }
        let gone = || Err(ResolveError::Unplayable("rimosso".into()));
        assert!(matches!(after_chain(Err(ResolveError::Failed("c".into())), Some(&gone)), Err(ResolveError::Unplayable(_))));
    }

    #[test]
    fn client_from_url() {
        assert_eq!(client_of_url("https://rr1.googlevideo.com/videoplayback?c=VISIONOS&x=1").as_deref(), Some("VISIONOS"));
        assert_eq!(client_of_url("https://rr1.googlevideo.com/videoplayback?x=1"), None);
        assert_eq!(client_of_url("bad"), None);
    }
}
