//! Operazioni complete (da eseguire fuori dal thread dell'interfaccia): collegare OneDrive,
//! caricare il file di questo PC, scaricare i backup di tutti i dispositivi.

use std::sync::atomic::AtomicBool;
use std::time::Duration;

use super::file::{self, Device};
use super::onedrive::{self, Loopback, OdErr, Pkce, Session};
use super::Http;
use crate::backup::BackupSnapshot;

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
    let lb = Loopback::open().map_err(|e| OdErr::Network(format!("porta locale: {e}")))?;
    let pkce = Pkce::new();
    let state = crate::connect::crypto::hex(&crate::connect::crypto::random::<16>());
    if !open(&onedrive::auth_url(client_id, &lb.redirect, &pkce.challenge, &state)) {
        return Err(OdErr::Service("browser non avviato".into()));
    }
    let code = lb.wait_code(&state, Duration::from_secs(300), cancel)?;
    let t = onedrive::exchange_code(http, client_id, &code, &pkce.verifier, &lb.redirect)?;
    // Prova subito che il permesso sulla cartella dell'app funziona.
    let mut s = Session { http, client_id: client_id.into(), tokens: t, rotated: false };
    s.list()?;
    Ok(s.tokens.refresh)
}

pub fn upload(http: &dyn Http, client_id: &str, refresh: &str, name: &str, reduced: &BackupSnapshot, device: &Device) -> Done<()> {
    let body = file::encode(reduced, device);
    with_session(http, client_id, refresh, |s| s.upload(name, &body))
}

/// Un backup scaricato (o l'errore di quel file, che non ferma gli altri).
pub struct Fetched {
    pub name: String,
    pub data: Result<(BackupSnapshot, Device), String>,
}

/// Scarica tutti i file di backup di Hybris nella cartella dell'app, il più recente per primo.
pub fn fetch_all(http: &dyn Http, client_id: &str, refresh: &str) -> Done<Vec<Fetched>> {
    with_session(http, client_id, refresh, |s| {
        let mut items: Vec<_> = s.list()?.into_iter().filter(|i| file::is_backup_name(&i.name) && i.size <= 32 * 1024 * 1024).collect();
        items.sort_by(|a, b| b.last_modified_date_time.cmp(&a.last_modified_date_time));
        let mut out = Vec::new();
        for i in items {
            let data = match s.download(&i.name) {
                Ok(b) => file::decode(&b),
                Err(e @ (OdErr::Network(_) | OdErr::Unlinked(_))) => return Err(e),
                Err(e) => Err(e.message()),
            };
            out.push(Fetched { name: i.name, data });
        }
        Ok(out)
    })
}
