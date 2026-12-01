//! Stato del backup OneDrive su questo PC: %APPDATA%\Hybris\cloud.json.
//!
//! La chiave di licenza e il token di rinnovo di Microsoft si salvano cifrati con DPAPI (legati
//! all'utente di Windows): copiare il file su un altro PC o utente non li rende leggibili.

use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

use crate::connect::crypto::{hex, protect, random, unhex, unprotect};

/// Ogni quanto si ricontrolla la licenza.
pub const VALIDATE_EVERY_MS: i64 = 7 * 24 * 3600 * 1000;
/// Senza un controllo riuscito per così tanto (es. sempre offline per Lemon Squeezy), il
/// salvataggio automatico si ferma finché la licenza non si ricontrolla.
pub const GRACE_MS: i64 = 45 * 24 * 3600 * 1000;
/// Senza un controllo riuscito per così tanto la licenza è scaduta: funzioni sospese come senza
/// licenza finché un controllo non riesce. Il codice resta salvato e si ricontrolla da solo.
pub const EXPIRE_MS: i64 = 90 * 24 * 3600 * 1000;

fn yes() -> bool {
    true
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct CloudState {
    /// Identificativo di questo PC per il nome del file (casuale, non dice niente del PC).
    pub device_id: String,
    /// Chiave di licenza cifrata (hex di DPAPI).
    pub license_enc: String,
    pub instance_id: String,
    pub activated_at: i64,
    /// Ultimo controllo riuscito della licenza.
    pub validated_at: i64,
    /// Token di rinnovo Microsoft cifrato (hex di DPAPI).
    pub refresh_enc: String,
    pub linked_at: i64,
    pub last_backup_at: i64,
    pub last_hash: String,
    /// Ultimo errore (frase già pronta), vuoto se l'ultima operazione è riuscita.
    pub last_error: String,
    pub last_error_at: i64,
    #[serde(default = "yes")]
    pub auto: bool,
    /// Ultimo giorno (locale, "AAAA-MM-GG") con una copia giornaliera salvata: il primo
    /// salvataggio di un giorno nuovo pulisce le copie vecchie.
    pub version_day: String,
    /// Ripristino al primo collegamento già proposto su questo dispositivo (una volta sola).
    pub restore_offered: bool,
    /// PC segnato Pro dalla versione personale ([owner_build]): cifrato con DPAPI e legato a
    /// `device_id`, quindi copiato su un altro PC o utente non vale. Lo legge ogni versione.
    #[serde(skip_serializing_if = "String::is_empty")]
    pub owner_enc: String,
}

/// Versione personale (quella mandata su Telegram): compilata con HYBRIS_OWNER_PRO=1, mai
/// l'EXE pubblico. Segna il PC Pro una volta per sempre, anche dopo gli aggiornamenti dall'app.
/// Per ora tutte le funzioni Pro sono sbloccate per tutti, senza codice (come ProOffer.FREE
/// su Android). Più avanti Pro costerà 4 € una volta sola.
pub const PRO_FREE: bool = true;

pub fn owner_build() -> bool {
    option_env!("HYBRIS_OWNER_PRO") == Some("1")
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum Lic {
    None,
    Active,
    /// Attiva, ma senza un controllo riuscito da troppo tempo.
    Stale,
    /// Senza un controllo riuscito da più di [EXPIRE_MS]: il codice resta, le funzioni no.
    Expired,
}

impl Lic {
    /// Funzioni a pagamento disponibili (backup, ripristino, colori riservati).
    pub fn usable(self) -> bool {
        matches!(self, Lic::Active | Lic::Stale)
    }
}

fn seal(s: &str) -> String {
    protect(s.as_bytes()).map(|b| hex(&b)).unwrap_or_default()
}

fn open(h: &str) -> Option<String> {
    if h.is_empty() {
        return None;
    }
    String::from_utf8(unprotect(&unhex(h)?)?).ok().filter(|s| !s.is_empty())
}

impl CloudState {
    pub fn path(dir: &Path) -> PathBuf {
        dir.join("cloud.json")
    }

    pub fn load(dir: &Path) -> CloudState {
        let mut s: CloudState = std::fs::read_to_string(Self::path(dir)).ok().and_then(|t| serde_json::from_str(&t).ok()).unwrap_or(CloudState { auto: true, ..Default::default() });
        if s.device_id.len() != 32 || !s.device_id.chars().all(|c| c.is_ascii_hexdigit()) {
            s.device_id = hex(&random::<16>());
            s.save(dir);
        }
        s
    }

    pub fn save(&self, dir: &Path) {
        let Ok(t) = serde_json::to_vec_pretty(self) else { return };
        let path = Self::path(dir);
        let tmp = path.with_extension("tmp");
        let r = std::fs::create_dir_all(dir).and_then(|_| std::fs::write(&tmp, &t)).and_then(|_| std::fs::rename(&tmp, &path));
        if let Err(e) = r {
            crate::diag::log(format!("OneDrive: stato non salvato ({e})"));
        }
    }

    pub fn license_key(&self) -> Option<String> {
        open(&self.license_enc)
    }

    fn owner_mark(&self) -> String {
        format!("hybris-owner-pro:{}", self.device_id)
    }

    /// Pro senza licenza: segnato dalla versione personale su questo PC.
    pub fn owner(&self) -> bool {
        open(&self.owner_enc).is_some_and(|m| m == self.owner_mark())
    }

    /// Chiamata dalla versione personale all'avvio: true se ha appena segnato il PC.
    pub fn mark_owner(&mut self) -> bool {
        if self.owner() {
            return false;
        }
        self.owner_enc = seal(&self.owner_mark());
        !self.owner_enc.is_empty()
    }

    pub fn refresh_token(&self) -> Option<String> {
        open(&self.refresh_enc)
    }

    pub fn set_license(&mut self, key: &str, instance_id: &str, now: i64) -> bool {
        let enc = seal(key);
        if enc.is_empty() {
            return false;
        }
        self.license_enc = enc;
        self.instance_id = instance_id.into();
        self.activated_at = now;
        self.validated_at = now;
        true
    }

    pub fn clear_license(&mut self) {
        self.license_enc.clear();
        self.instance_id.clear();
        self.activated_at = 0;
        self.validated_at = 0;
    }

    pub fn set_refresh(&mut self, token: &str) -> bool {
        let enc = seal(token);
        if enc.is_empty() {
            return false;
        }
        self.refresh_enc = enc;
        true
    }

    pub fn unlink(&mut self) {
        self.refresh_enc.clear();
        self.linked_at = 0;
        self.last_hash.clear();
    }

    pub fn lic(&self, now: i64) -> Lic {
        if self.owner() || PRO_FREE {
            Lic::Active
        } else {
            self.code_lic(now)
        }
    }

    /// Stato del solo codice di licenza, senza versione personale né Pro gratis.
    pub fn code_lic(&self, now: i64) -> Lic {
        if self.instance_id.is_empty() || self.license_key().is_none() {
            Lic::None
        } else if now - self.validated_at > EXPIRE_MS {
            Lic::Expired
        } else if now - self.validated_at > GRACE_MS {
            Lic::Stale
        } else {
            Lic::Active
        }
    }

    pub fn validation_due(&self, now: i64) -> bool {
        !self.instance_id.is_empty() && now - self.validated_at > VALIDATE_EVERY_MS
    }

    pub fn linked(&self) -> bool {
        self.refresh_token().is_some()
    }

    pub fn file_name(&self) -> String {
        super::file::file_name(super::file::PLATFORM, &self.device_id)
    }

    pub fn set_error(&mut self, msg: &str, now: i64) {
        self.last_error = msg.into();
        self.last_error_at = now;
    }
}
