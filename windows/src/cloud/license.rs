//! Licenza del backup OneDrive: License API di Lemon Squeezy (pubblica, senza chiave segreta).
//!
//! - activate: chiave + nome dell'istanza → id dell'istanza (occupa uno dei 2 posti della chiave).
//! - validate: chiave + id dell'istanza → ancora valida? (controllo periodico).
//! - deactivate: chiave + id dell'istanza → libera il posto.
//!
//! Ogni risposta riporta negozio, prodotto e variante: una chiave di un altro prodotto (anche dello
//! stesso negozio) non vale e, se si era attivata, si disattiva subito per non sprecare un posto.
//! Un errore di rete o del servizio (429, 5xx, risposta illeggibile) non è mai "chiave non valida".
//! La chiave non finisce mai nel registro.

use serde::Deserialize;

use super::{Http, Ids, Method};
use crate::i18n::tr;

pub const API: &str = "https://api.lemonsqueezy.com/v1/licenses";

#[derive(Clone, Debug, PartialEq)]
pub enum LicErr {
    /// Rete assente o servizio irraggiungibile.
    Network(String),
    /// Il servizio ha risposto in modo inatteso (429, 5xx, JSON non valido): riprovare più tardi.
    Service(String),
    /// Chiave inesistente, disattivata, scaduta o istanza non più valida.
    Invalid(String),
    /// Chiave vera ma di un altro negozio, prodotto o variante.
    WrongProduct,
    /// Tutti i posti della chiave sono già occupati.
    Limit,
    /// Questa build non ha gli identificativi di Lemon Squeezy.
    NotConfigured,
}

impl LicErr {
    /// Frase da mostrare all'utente.
    pub fn message(&self) -> String {
        match self {
            LicErr::Network(_) => tr("Nessuna connessione: il codice non è stato controllato. Riprova quando sei online.").into(),
            LicErr::Service(_) => tr("Il servizio delle licenze non risponde come dovrebbe. Riprova tra qualche minuto.").into(),
            LicErr::Invalid(_) => tr("Codice non valido: controlla di averlo copiato tutto, senza spazi.").into(),
            LicErr::WrongProduct => tr("Questo codice non è del backup OneDrive di Hybris.").into(),
            LicErr::Limit => tr("Il codice è già attivo su due dispositivi. Disattivalo su uno dei due (Impostazioni › Backup › Backup OneDrive) e riprova.").into(),
            LicErr::NotConfigured => tr("Questa versione di Hybris non ha il backup OneDrive (manca la configurazione della build).").into(),
        }
    }

    /// true se è un problema passeggero: lo stato salvato resta com'è.
    pub fn transient(&self) -> bool {
        matches!(self, LicErr::Network(_) | LicErr::Service(_))
    }
}

#[derive(Debug, Default, Deserialize)]
struct Meta {
    #[serde(default)]
    store_id: u64,
    #[serde(default)]
    product_id: u64,
    #[serde(default)]
    variant_id: u64,
}

#[derive(Debug, Default, Deserialize)]
struct Key {
    #[serde(default)]
    status: String,
}

#[derive(Debug, Default, Deserialize)]
struct Instance {
    #[serde(default)]
    id: String,
}

#[derive(Debug, Default, Deserialize)]
struct Answer {
    #[serde(default)]
    activated: Option<bool>,
    #[serde(default)]
    valid: Option<bool>,
    #[serde(default)]
    deactivated: Option<bool>,
    #[serde(default)]
    error: Option<String>,
    #[serde(default)]
    license_key: Option<Key>,
    #[serde(default)]
    instance: Option<Instance>,
    #[serde(default)]
    meta: Option<Meta>,
}

/// Licenza attivata su questo dispositivo.
#[derive(Clone, Debug, PartialEq)]
pub struct Activation {
    pub instance_id: String,
}

fn call(http: &dyn Http, op: &str, form: &[(&str, &str)]) -> Result<Answer, LicErr> {
    let r = http.send(&format!("{API}/{op}"), Method::PostForm(form), None).map_err(|e| LicErr::Network(e.0))?;
    if r.status == 429 || r.status >= 500 {
        return Err(LicErr::Service(format!("HTTP {}", r.status)));
    }
    serde_json::from_slice::<Answer>(&r.body).map_err(|_| LicErr::Service(tf!("risposta non leggibile (HTTP {})", r.status)))
}

fn product_matches(ids: &Ids, meta: Option<&Meta>) -> bool {
    let Some(m) = meta else { return false };
    m.store_id == ids.ls_store_id && m.product_id == ids.ls_product_id && (ids.ls_variant_id == 0 || m.variant_id == ids.ls_variant_id)
}

fn refused(a: &Answer) -> LicErr {
    let e = a.error.clone().unwrap_or_default();
    if e.to_lowercase().contains("activation limit") {
        LicErr::Limit
    } else {
        LicErr::Invalid(e)
    }
}

fn key_usable(a: &Answer) -> bool {
    // "inactive" = chiave mai attivata prima: ok. "disabled" ed "expired" no.
    !matches!(a.license_key.as_ref().map(|k| k.status.as_str()), Some("disabled") | Some("expired"))
}

/// Attiva la chiave su questo dispositivo.
pub fn activate(http: &dyn Http, ids: &Ids, key: &str, instance_name: &str) -> Result<Activation, LicErr> {
    if !ids.license_ready() {
        return Err(LicErr::NotConfigured);
    }
    let key = key.trim();
    if key.is_empty() || key.len() > 200 || key.chars().any(char::is_whitespace) {
        return Err(LicErr::Invalid("formato".into()));
    }
    let a = call(http, "activate", &[("license_key", key), ("instance_name", instance_name)])?;
    if a.activated != Some(true) {
        return Err(refused(&a));
    }
    let id = a.instance.as_ref().map(|i| i.id.clone()).unwrap_or_default();
    if !product_matches(ids, a.meta.as_ref()) {
        // Posto occupato per sbaglio: si libera subito (se non riesce, resta al cliente farlo).
        if !id.is_empty() {
            let _ = call(http, "deactivate", &[("license_key", key), ("instance_id", &id)]);
        }
        return Err(LicErr::WrongProduct);
    }
    if !key_usable(&a) {
        return Err(LicErr::Invalid("stato".into()));
    }
    if id.is_empty() {
        return Err(LicErr::Service(tr("istanza mancante").into()));
    }
    Ok(Activation { instance_id: id })
}

/// Controlla che la licenza di questo dispositivo valga ancora.
pub fn validate(http: &dyn Http, ids: &Ids, key: &str, instance_id: &str) -> Result<(), LicErr> {
    if !ids.license_ready() {
        return Err(LicErr::NotConfigured);
    }
    let a = call(http, "validate", &[("license_key", key), ("instance_id", instance_id)])?;
    if a.valid != Some(true) {
        return Err(LicErr::Invalid(a.error.unwrap_or_default()));
    }
    if !product_matches(ids, a.meta.as_ref()) {
        return Err(LicErr::WrongProduct);
    }
    if !key_usable(&a) {
        return Err(LicErr::Invalid("stato".into()));
    }
    // L'istanza deve essere proprio questa (la risposta la riporta).
    match a.instance.as_ref().map(|i| i.id.as_str()) {
        Some(id) if id == instance_id => Ok(()),
        _ => Err(LicErr::Invalid("istanza".into())),
    }
}

/// Libera il posto di questo dispositivo.
pub fn deactivate(http: &dyn Http, ids: &Ids, key: &str, instance_id: &str) -> Result<(), LicErr> {
    if !ids.license_ready() {
        return Err(LicErr::NotConfigured);
    }
    let a = call(http, "deactivate", &[("license_key", key), ("instance_id", instance_id)])?;
    if a.deactivated == Some(true) {
        return Ok(());
    }
    // Istanza già sparita (disattivata dal pannello o da un altro tentativo): il posto è libero.
    let e = a.error.clone().unwrap_or_default().to_lowercase();
    if e.contains("not found") {
        return Ok(());
    }
    Err(refused(&a))
}
