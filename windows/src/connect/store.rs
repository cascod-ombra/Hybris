//! Dati di Connect su disco (%APPDATA%\Hybris):
//! - connect.json: ID casuale del PC, Connect acceso/spento, telefoni abbinati con l'impronta
//!   SHA-256 del loro token (il token vero resta solo sul telefono);
//! - connect_cert.der e connect_key.bin: certificato TLS autofirmato del PC e la sua chiave
//!   privata cifrata con DPAPI (leggibile solo dall'utente di Windows che l'ha creata);
//! - connect_base\<telefono>.json: risultato dell'ultima sincronizzazione con quel telefono.

use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

use super::crypto::{hex, random, sha256};
use super::proto::Snapshot;
use crate::i18n::tr;

pub const MAX_DEVICES: usize = 8;

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Device {
    pub id: String,
    pub name: String,
    /// SHA-256 del token, in esadecimale.
    pub token_hash: String,
    pub paired_at: i64,
    pub last_seen: i64,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase", default)]
pub struct Store {
    pub pc_id: String,
    pub enabled: bool,
    pub devices: Vec<Device>,
}

impl Default for Store {
    fn default() -> Self {
        Store { pc_id: hex(&random::<16>()), enabled: true, devices: Vec::new() }
    }
}

fn write_atomic(path: &Path, data: &[u8]) -> std::io::Result<()> {
    if let Some(d) = path.parent() {
        std::fs::create_dir_all(d)?;
    }
    let tmp = path.with_extension("tmp");
    std::fs::write(&tmp, data)?;
    std::fs::rename(&tmp, path)
}

impl Store {
    pub fn path(dir: &Path) -> PathBuf {
        dir.join("connect.json")
    }

    pub fn load(dir: &Path) -> Store {
        let path = Self::path(dir);
        let s: Option<Store> = std::fs::read_to_string(&path).ok().and_then(|t| serde_json::from_str(&t).ok());
        match s {
            Some(mut s) if super::proto::is_hex(&s.pc_id, 32) => {
                s.devices.retain(|d| super::proto::is_hex(&d.id, 32) && super::proto::is_hex(&d.token_hash, 64));
                s
            }
            _ => {
                let s = Store::default();
                s.save(dir);
                s
            }
        }
    }

    pub fn save(&self, dir: &Path) {
        if let Ok(t) = serde_json::to_vec_pretty(self) {
            if let Err(e) = write_atomic(&Self::path(dir), &t) {
                crate::diag::log(format!("Connect: impostazioni non salvate ({e})"));
            }
        }
    }

    pub fn device(&self, id: &str) -> Option<&Device> {
        self.devices.iter().find(|d| d.id == id)
    }

    /// Nuovo abbinamento (sostituisce quello vecchio dello stesso telefono). false se pieno.
    pub fn pair(&mut self, id: &str, name: &str, token: &[u8; 32], now: i64) -> bool {
        self.devices.retain(|d| d.id != id);
        if self.devices.len() >= MAX_DEVICES {
            return false;
        }
        self.devices.push(Device { id: id.into(), name: name.trim().into(), token_hash: hex(&sha256(&[token])), paired_at: now, last_seen: now });
        true
    }

    /// Token giusto per quel telefono (confronto a tempo costante sull'impronta).
    pub fn check_token(&self, id: &str, token: &[u8]) -> bool {
        let Some(d) = self.device(id) else {
            // Stesso lavoro anche se il telefono non esiste: niente indizi dai tempi.
            let _ = super::crypto::ct_eq(&sha256(&[token]), &[0u8; 32]);
            return false;
        };
        let Some(want) = super::crypto::unhex(&d.token_hash) else { return false };
        super::crypto::ct_eq(&sha256(&[token]), &want)
    }
}

pub fn base_path(dir: &Path, dev: &str) -> PathBuf {
    dir.join("connect_base").join(format!("{}.json", dev.chars().filter(|c| c.is_ascii_hexdigit()).collect::<String>()))
}

/// Risultato dell'ultima unione con un telefono e il suo ID, più quella prima: se il telefono
/// non ha fatto in tempo ad applicare l'ultima (libreria cambiata nel frattempo, app chiusa) si
/// riparte da quella che ha davvero, senza perdere né resuscitare niente.
#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
pub struct Base {
    pub bid: String,
    pub snap: Snapshot,
    #[serde(default)]
    pub prev_bid: String,
    #[serde(default)]
    pub prev: Option<Snapshot>,
}

pub fn load_base(dir: &Path, dev: &str) -> Option<Base> {
    std::fs::read_to_string(base_path(dir, dev)).ok().and_then(|t| serde_json::from_str(&t).ok())
}

/// Nuova base; quella usata per questa unione diventa la precedente.
pub fn save_base(dir: &Path, dev: &str, bid: &str, snap: &Snapshot, used_bid: &str) {
    let old = load_base(dir, dev);
    let (prev_bid, prev) = match old {
        Some(o) if !used_bid.is_empty() && o.bid == used_bid => (o.bid, Some(o.snap)),
        Some(o) if !used_bid.is_empty() && o.prev_bid == used_bid => (o.prev_bid, o.prev),
        _ => (String::new(), None),
    };
    let b = Base { bid: bid.to_string(), snap: snap.clone(), prev_bid, prev };
    if let Ok(t) = serde_json::to_vec(&b) {
        let _ = write_atomic(&base_path(dir, dev), &t);
    }
}

/// La base da usare per l'unione: solo quella che il telefono dice di aver applicato.
pub fn base_for(dir: &Path, dev: &str, bid: &str) -> Option<Snapshot> {
    if bid.is_empty() {
        return None;
    }
    let b = load_base(dir, dev)?;
    let eq = |x: &str| super::crypto::ct_eq(x.as_bytes(), bid.as_bytes());
    if eq(&b.bid) {
        Some(b.snap)
    } else if eq(&b.prev_bid) {
        b.prev
    } else {
        None
    }
}

pub fn drop_base(dir: &Path, dev: &str) {
    let _ = std::fs::remove_file(base_path(dir, dev));
}

/// Certificato e chiave del PC: letti da disco o creati la prima volta.
pub struct Identity {
    pub cert_der: Vec<u8>,
    pub key_der: Vec<u8>,
    pub fingerprint: [u8; 32],
}

pub fn identity(dir: &Path) -> Result<Identity, String> {
    let cert_path = dir.join("connect_cert.der");
    let key_path = dir.join("connect_key.bin");
    if let (Ok(cert_der), Ok(enc)) = (std::fs::read(&cert_path), std::fs::read(&key_path)) {
        if let Some(key_der) = super::crypto::unprotect(&enc) {
            let fingerprint = sha256(&[&cert_der]);
            return Ok(Identity { cert_der, key_der, fingerprint });
        }
        crate::diag::log("Connect: chiave del certificato illeggibile, ne creo una nuova (i telefoni vanno riabbinati)");
    }
    let key = rcgen::KeyPair::generate().map_err(|e| format!("chiave: {e}"))?;
    let mut params = rcgen::CertificateParams::new(vec!["hybris.local".to_string()]).map_err(|e| format!("certificato: {e}"))?;
    params.distinguished_name.push(rcgen::DnType::CommonName, tr("Hybris PC"));
    let cert = params.self_signed(&key).map_err(|e| format!("certificato: {e}"))?;
    let cert_der = cert.der().to_vec();
    let key_der = key.serialize_der();
    let enc = super::crypto::protect(&key_der).ok_or(tr("DPAPI non disponibile"))?;
    write_atomic(&cert_path, &cert_der).map_err(|e| e.to_string())?;
    write_atomic(&key_path, &enc).map_err(|e| e.to_string())?;
    let fingerprint = sha256(&[&cert_der]);
    Ok(Identity { cert_der, key_der, fingerprint })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn pairing_store_and_tokens() {
        let mut s = Store::default();
        assert!(super::super::proto::is_hex(&s.pc_id, 32));
        let tok = [7u8; 32];
        let dev = "0123456789abcdef0123456789abcdef";
        assert!(s.pair(dev, " Pixel ", &tok, 1));
        assert_eq!(s.devices[0].name, "Pixel");
        assert!(s.check_token(dev, &tok));
        assert!(!s.check_token(dev, &[8u8; 32]), "token sbagliato");
        assert!(!s.check_token("ffffffffffffffffffffffffffffffff", &tok), "telefono sconosciuto");
        assert!(s.pair(dev, "Pixel", &[9u8; 32], 2));
        assert_eq!(s.devices.len(), 1, "riabbinare sostituisce");
        assert!(!s.check_token(dev, &tok), "il token vecchio non vale più");
        for i in 1..MAX_DEVICES {
            assert!(s.pair(&format!("{i:032x}"), "x", &tok, 3));
        }
        assert!(!s.pair(&format!("{:032x}", 99), "x", &tok, 4), "massimo {MAX_DEVICES} telefoni");
    }

    #[test]
    fn base_keeps_the_one_the_phone_really_has() {
        let dir = std::env::temp_dir().join(format!("hybris-connect-base-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let dev = "0123456789abcdef0123456789abcdef";
        let snap = |n: &str| Snapshot { favs: vec![n.to_string()], ..Default::default() };
        let (b1, b2, b3) = ("1".repeat(32), "2".repeat(32), "3".repeat(32));
        assert_eq!(base_for(&dir, dev, ""), None, "prima volta: senza base");
        save_base(&dir, dev, &b1, &snap("a"), "");
        assert_eq!(base_for(&dir, dev, &b1), Some(snap("a")));
        // Il telefono applica b1 e chiede di nuovo: nasce b2, b1 resta come precedente.
        save_base(&dir, dev, &b2, &snap("b"), &b1);
        assert_eq!(base_for(&dir, dev, &b2), Some(snap("b")));
        assert_eq!(base_for(&dir, dev, &b1), Some(snap("a")), "il telefono non ha applicato b2");
        // Riparte da b1: nasce b3 con b1 ancora come precedente.
        save_base(&dir, dev, &b3, &snap("c"), &b1);
        assert_eq!(base_for(&dir, dev, &b1), Some(snap("a")));
        assert_eq!(base_for(&dir, dev, &b2), None, "b2 non l'ha mai avuta nessuno");
        assert_eq!(base_for(&dir, dev, &"f".repeat(32)), None, "ID inventato: senza base");
        let _ = std::fs::remove_dir_all(&dir);
    }

    #[test]
    fn identity_is_created_once_and_reused() {
        let dir = std::env::temp_dir().join(format!("hybris-connect-id-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&dir);
        let a = identity(&dir).unwrap();
        let b = identity(&dir).unwrap();
        assert_eq!(a.fingerprint, b.fingerprint);
        assert_eq!(a.key_der, b.key_der);
        let raw = std::fs::read(dir.join("connect_key.bin")).unwrap();
        assert_ne!(raw, a.key_der, "la chiave su disco è cifrata");
        let _ = std::fs::remove_dir_all(&dir);
    }
}
