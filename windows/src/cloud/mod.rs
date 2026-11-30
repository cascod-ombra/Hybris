//! Backup su OneDrive (funzione a pagamento della build ufficiale).
//!
//! - Licenza: chiave Lemon Squeezy (License API pubblica, nessuna chiave segreta nell'app), due
//!   attivazioni per chiave (un telefono e un PC). Vedi license.rs.
//! - OneDrive: login Microsoft nel browser di sistema (OAuth 2 con PKCE, account personali), solo
//!   il permesso Files.ReadWrite.AppFolder: Hybris vede soltanto la sua cartella "App/Hybris".
//!   I file vanno dal PC a Microsoft Graph, senza server di Hybris in mezzo. Vedi onedrive.rs.
//! - File: un sottoinsieme del backup manuale (playlist, ordine dei brani, preferiti), un file per
//!   dispositivo. Il ripristino usa lo stesso piano del backup manuale: aggiunge e basta. Vedi file.rs.
//!
//! Gli identificativi (app Microsoft, negozio/prodotto/variante Lemon Squeezy) arrivano alla
//! compilazione da variabili d'ambiente: senza, la funzione si mostra "non configurata". Non sono
//! segreti (finiscono comunque nell'eseguibile), ma restano fuori dal codice sorgente. Il codice è
//! GPL come il resto: chi compila la sua versione può usare i suoi identificativi; la licenza
//! venduta riguarda solo la build ufficiale.

pub mod file;
pub mod license;
pub mod onedrive;
pub mod ops;
pub mod state;
#[cfg(test)]
mod tests;

use std::io::Read;
use std::time::Duration;

/// Identificativi della build (vuoti se non configurati).
#[derive(Clone, Debug, Default, PartialEq)]
pub struct Ids {
    pub ms_client_id: String,
    pub ls_store_id: u64,
    pub ls_product_id: u64,
    /// 0 = qualsiasi variante del prodotto.
    pub ls_variant_id: u64,
}

impl Ids {
    pub fn build() -> Ids {
        fn num(v: Option<&str>) -> u64 {
            v.and_then(|s| s.trim().parse().ok()).unwrap_or(0)
        }
        Ids {
            ms_client_id: option_env!("HYBRIS_MS_CLIENT_ID").unwrap_or("").trim().to_string(),
            ls_store_id: num(option_env!("HYBRIS_LS_STORE_ID")),
            ls_product_id: num(option_env!("HYBRIS_LS_PRODUCT_ID")),
            ls_variant_id: num(option_env!("HYBRIS_LS_VARIANT_ID")),
        }
    }

    pub fn license_ready(&self) -> bool {
        self.ls_store_id != 0 && self.ls_product_id != 0
    }

    pub fn onedrive_ready(&self) -> bool {
        !self.ms_client_id.is_empty()
    }
}

/// Risposta HTTP ridotta all'osso (stato e testo).
#[derive(Clone, Debug)]
pub struct Resp {
    pub status: u16,
    pub body: Vec<u8>,
}

impl Resp {
    pub fn ok(&self) -> bool {
        (200..300).contains(&self.status)
    }
}

/// Errore di trasporto (rete assente, DNS, timeout, TLS): mai "chiave non valida".
#[derive(Clone, Debug, PartialEq)]
pub struct NetErr(pub String);

#[derive(Clone, Copy)]
pub enum Method<'a> {
    Get,
    PostForm(&'a [(&'a str, &'a str)]),
    /// POST con corpo JSON (creazione della cartella delle copie giornaliere).
    PostJson(&'a [u8]),
    Put(&'a [u8]),
    Delete,
}

/// Trasporto HTTP, sostituibile nei test con risposte simulate.
pub trait Http: Send + Sync {
    fn send(&self, url: &str, method: Method<'_>, bearer: Option<&str>) -> Result<Resp, NetErr>;
}

/// Trasporto vero (ureq, TLS di Windows).
pub struct Real {
    agent: ureq::Agent,
}

/// Limite delle risposte lette (un backup di decine di migliaia di brani resta sotto).
const MAX_BODY: u64 = 32 * 1024 * 1024;

impl Real {
    pub fn new() -> Real {
        let agent = ureq::Agent::config_builder()
            .http_status_as_error(false)
            .tls_config(ureq::tls::TlsConfig::builder().provider(ureq::tls::TlsProvider::NativeTls).root_certs(ureq::tls::RootCerts::PlatformVerifier).build())
            .timeout_global(Some(Duration::from_secs(60)))
            .timeout_connect(Some(Duration::from_secs(15)))
            .user_agent(format!("Hybris/{}", crate::APP_VERSION))
            .build()
            .into();
        Real { agent }
    }
}

impl Http for Real {
    fn send(&self, url: &str, method: Method<'_>, bearer: Option<&str>) -> Result<Resp, NetErr> {
        let auth = bearer.map(|t| format!("Bearer {t}", t = t));
        let r = match method {
            Method::Get => {
                let mut q = self.agent.get(url).header("Accept", "application/json");
                if let Some(a) = &auth {
                    q = q.header("Authorization", a);
                }
                q.call()
            }
            Method::PostForm(form) => {
                let mut q = self.agent.post(url).header("Accept", "application/json");
                if let Some(a) = &auth {
                    q = q.header("Authorization", a);
                }
                q.send_form(form.iter().copied())
            }
            Method::PostJson(body) => {
                let mut q = self.agent.post(url).header("Accept", "application/json").header("Content-Type", "application/json");
                if let Some(a) = &auth {
                    q = q.header("Authorization", a);
                }
                q.send(body)
            }
            Method::Put(body) => {
                let mut q = self.agent.put(url).header("Content-Type", "application/json");
                if let Some(a) = &auth {
                    q = q.header("Authorization", a);
                }
                q.send(body)
            }
            Method::Delete => {
                let mut q = self.agent.delete(url).header("Accept", "application/json");
                if let Some(a) = &auth {
                    q = q.header("Authorization", a);
                }
                q.call()
            }
        };
        match r {
            Ok(mut r) => {
                let status = r.status().as_u16();
                let mut body = Vec::new();
                r.body_mut().as_reader().take(MAX_BODY).read_to_end(&mut body).map_err(|e| NetErr(e.to_string()))?;
                Ok(Resp { status, body })
            }
            Err(e) => Err(NetErr(e.to_string())),
        }
    }
}

pub fn now_ms() -> i64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}
