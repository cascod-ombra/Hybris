//! Operazioni complete (da eseguire fuori dal thread dell'interfaccia): collegare OneDrive,
//! caricare il file di questo PC con la copia del giorno (e pulire quelle vecchie), elencare e
//! scaricare le copie di tutti i dispositivi.

use std::sync::atomic::AtomicBool;
use std::time::Duration;

use super::file::{self, Decoded, Device, Prefs, VERSIONS_DIR};
use super::onedrive::{self, Item, Loopback, OdErr, Pkce, Session};
use super::Http;
use crate::backup::BackupSnapshot;
use crate::timeutil::Date;
use crate::i18n::tr;

/// File più grandi di così non si scaricano (un backup vero resta molto sotto).
const MAX_FILE: u64 = 32 * 1024 * 1024;

/// Risultato con l'eventuale token di rinnovo nuovo (Microsoft può cambiarlo a ogni rinnovo: va
/// salvato anche se poi l'operazione fallisce).
pub struct Done<T> {
    pub result: Result<T, OdErr>,
    pub new_refresh: Option<String>,
}

fn with_session<T>(http: &dyn Http, client_id: &str, refresh: &str, f: impl FnOnce(&mut Session) -> Result<T, OdErr>) -> Done<T> {
    let mut s = match Session::resume(http, client_id, refresh) {
        Ok(s) => s,
        Err(e) => return Done { result: Err(e), new_refresh: None },
    };
    let result = f(&mut s);
    let new_refresh = s.rotated.then(|| s.tokens.refresh.clone());
    Done { result, new_refresh }
}

/// Login nel browser; restituisce il token di rinnovo. `open` apre l'indirizzo nel browser.
pub fn link(http: &dyn Http, client_id: &str, open: impl FnOnce(&str) -> bool, cancel: &AtomicBool) -> Result<String, OdErr> {
    let lb = Loopback::open().map_err(|e| OdErr::Network(tf!("porta locale: {e}"; e = e)))?;
    let pkce = Pkce::new();
    let state = crate::connect::crypto::hex(&crate::connect::crypto::random::<16>());
    if !open(&onedrive::auth_url(client_id, &lb.redirect, &pkce.challenge, &state)) {
        return Err(OdErr::Service(tr("browser non avviato").into()));
    }
    let code = lb.wait_code(&state, Duration::from_secs(300), cancel)?;
    let t = onedrive::exchange_code(http, client_id, &code, &pkce.verifier, &lb.redirect)?;
    // Prova subito che il permesso sulla cartella dell'app funziona.
    let mut s = Session { http, client_id: client_id.into(), tokens: t, rotated: false };
    s.list()?;
    Ok(s.tokens.refresh)
}

/// Dove e come salvare: questo dispositivo, il giorno della copia e se pulire le copie vecchie
/// (solo al primo salvataggio riuscito di un giorno).
#[derive(Clone, Debug)]
pub struct Target {
    pub platform: String,
    pub device_id: String,
    pub today: Date,
    pub prune: bool,
}

#[derive(Debug, Default, PartialEq)]
pub struct Uploaded {
    /// Copie giornaliere cancellate perché più vecchie di 30 giorni.
    pub pruned: Vec<String>,
    /// Pulizia non riuscita (il salvataggio resta riuscito; si riprova il giorno dopo).
    pub prune_error: Option<String>,
}

/// Ultima copia, copia del giorno e, se chiesto, pulizia delle copie vecchie di questo dispositivo.
pub fn upload(http: &dyn Http, client_id: &str, refresh: &str, t: &Target, reduced: &BackupSnapshot, device: &Device, prefs: &Prefs) -> Done<Uploaded> {
    let body = file::encode(reduced, device, prefs);
    with_session(http, client_id, refresh, |s| {
        s.upload(&file::file_name(&t.platform, &t.device_id), &body)?;
        s.upload_in(VERSIONS_DIR, &file::version_name(&t.platform, &t.device_id, t.today), &body)?;
        let mut up = Uploaded::default();
        if t.prune {
            match prune(s, t) {
                Ok(v) => up.pruned = v,
                Err((done, e)) => {
                    up.pruned = done;
                    up.prune_error = Some(format!("{e:?}"));
                }
            }
        }
        Ok(up)
    })
}

fn prune(s: &mut Session, t: &Target) -> Result<Vec<String>, (Vec<String>, OdErr)> {
    let names: Vec<String> = s.list_dir(VERSIONS_DIR).map_err(|e| (Vec::new(), e))?.into_iter().map(|i| i.name).collect();
    let mut done = Vec::new();
    for n in file::to_prune(&names, &t.platform, &t.device_id, t.today) {
        if let Err(e) = s.delete(&format!("{VERSIONS_DIR}/{n}")) {
            return Err((done, e));
        }
        done.push(n);
    }
    Ok(done)
}

/// Una copia su OneDrive: l'ultima di un dispositivo (`day` None) o quella di un giorno.
#[derive(Clone, Debug, PartialEq)]
pub struct CopyInfo {
    /// Percorso nella cartella dell'app (`nome` o `versions/nome`).
    pub path: String,
    pub platform: String,
    pub id: String,
    pub day: Option<Date>,
    /// Ultima modifica secondo OneDrive (ISO 8601, UTC).
    pub modified: String,
}

impl CopyInfo {
    pub fn is_latest(&self) -> bool {
        self.day.is_none()
    }
}

fn latest_copy(i: &Item) -> Option<CopyInfo> {
    if !file::is_backup_name(&i.name) || i.size > MAX_FILE || file::parse_version(&i.name).is_some() {
        return None;
    }
    let core = i.name.strip_prefix(file::PREFIX)?.strip_suffix(".json")?;
    let (platform, id) = core.split_once('-').unwrap_or((core, ""));
    Some(CopyInfo { path: i.name.clone(), platform: platform.into(), id: id.into(), day: None, modified: i.last_modified_date_time.clone() })
}

fn day_copy(i: &Item) -> Option<CopyInfo> {
    if i.size > MAX_FILE {
        return None;
    }
    let v = file::parse_version(&i.name)?;
    Some(CopyInfo { path: format!("{VERSIONS_DIR}/{}", i.name), platform: v.platform, id: v.id, day: Some(v.day), modified: i.last_modified_date_time.clone() })
}

/// Tutte le copie: prima l'ultima di ogni dispositivo (la più recente per prima), poi quelle
/// giornaliere dal giorno più recente.
pub fn copies(s: &mut Session, with_days: bool) -> Result<Vec<CopyInfo>, OdErr> {
    let mut latest: Vec<CopyInfo> = s.list()?.iter().filter_map(latest_copy).collect();
    latest.sort_by(|a, b| b.modified.cmp(&a.modified));
    if with_days {
        let mut days: Vec<CopyInfo> = s.list_dir(VERSIONS_DIR)?.iter().filter_map(day_copy).collect();
        days.sort_by(|a, b| b.day.cmp(&a.day).then_with(|| b.modified.cmp(&a.modified)));
        latest.extend(days);
    }
    Ok(latest)
}

/// La copia da proporre al primo collegamento: l'ultima copia più recente di un altro dispositivo.
pub fn first_restore_candidate<'a>(copies: &'a [CopyInfo], own_file: &str) -> Option<&'a CopyInfo> {
    copies.iter().filter(|c| c.is_latest() && c.path != own_file).max_by(|a, b| a.modified.cmp(&b.modified))
}

pub fn list_copies(http: &dyn Http, client_id: &str, refresh: &str) -> Done<Vec<CopyInfo>> {
    with_session(http, client_id, refresh, |s| copies(s, true))
}

/// Un backup scaricato (o l'errore di quel file, che non ferma gli altri).
pub struct Fetched {
    pub name: String,
    pub data: Result<Decoded, String>,
}

/// Scarica le copie indicate, nell'ordine dato. Rete assente o accesso revocato fermano tutto.
pub fn fetch(http: &dyn Http, client_id: &str, refresh: &str, paths: &[String]) -> Done<Vec<Fetched>> {
    with_session(http, client_id, refresh, |s| download_all(s, paths))
}

fn download_all(s: &mut Session, paths: &[String]) -> Result<Vec<Fetched>, OdErr> {
    let mut out = Vec::new();
    for p in paths {
        let data = match s.download(p) {
            Ok(b) => file::decode(&b),
            Err(e @ (OdErr::Network(_) | OdErr::Unlinked(_))) => return Err(e),
            Err(e) => Err(e.message()),
        };
        out.push(Fetched { name: p.clone(), data });
    }
    Ok(out)
}

/// L'ultima copia di tutti i dispositivi, la più recente per prima.
pub fn fetch_all(http: &dyn Http, client_id: &str, refresh: &str) -> Done<Vec<Fetched>> {
    with_session(http, client_id, refresh, |s| {
        let paths: Vec<String> = copies(s, false)?.into_iter().map(|c| c.path).collect();
        download_all(s, &paths)
    })
}
