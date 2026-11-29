//! File del backup su OneDrive: lo stesso formato del backup manuale ("hybris-backup", versione 1,
//! che Windows e Android leggono già), ridotto a quello che serve per ripristinare playlist e
//! preferiti, più un oggetto `device` e `kind: "onedrive"` che i lettori vecchi ignorano.
//!
//! Dentro: le playlist (nome, origine, date, ordine dei brani) e i brani che stanno in una playlist
//! o tra i preferiti (id, titolo, artista, durata, copertine, cuore). Fuori: audio, testi, ascolti,
//! statistiche, tag, artisti seguiti, ultimo ascolto.
//!
//! Un file per dispositivo: `hybris-<piattaforma>-<id>.json`, così due dispositivi non si
//! sovrascrivono mai a vicenda.

use std::collections::HashSet;

use serde::{Deserialize, Serialize};

use crate::backup::{self, BackupSnapshot};

pub const KIND: &str = "onedrive";
pub const PREFIX: &str = "hybris-";
pub const PLATFORM: &str = "windows";

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Device {
    #[serde(default)]
    pub platform: String,
    #[serde(default)]
    pub id: String,
    #[serde(default)]
    pub name: String,
}

pub fn file_name(platform: &str, device_id: &str) -> String {
    let id: String = device_id.chars().filter(|c| c.is_ascii_hexdigit()).take(12).collect::<String>().to_lowercase();
    format!("{PREFIX}{platform}-{id}.json")
}

/// È un file di backup di Hybris (di qualsiasi dispositivo)?
pub fn is_backup_name(name: &str) -> bool {
    name.starts_with(PREFIX) && name.ends_with(".json") && super::onedrive::safe_name(name)
}

/// Solo playlist e preferiti, con i brani che servono.
pub fn reduce(full: &BackupSnapshot) -> BackupSnapshot {
    let mut keep: HashSet<&str> = full.playlists.iter().flat_map(|p| p.track_ids.iter().map(String::as_str)).collect();
    keep.extend(full.tracks.iter().filter(|t| t.favorite).map(|t| t.id.as_str()));
    let tracks = full
        .tracks
        .iter()
        .filter(|t| keep.contains(t.id.as_str()))
        .map(|t| {
            let mut t = t.clone();
            t.last_played_at = 0;
            t
        })
        .collect();
    BackupSnapshot {
        format: backup::FORMAT.into(),
        version: backup::VERSION,
        app_version: full.app_version.clone(),
        exported_at: full.exported_at,
        tracks,
        playlists: full.playlists.clone(),
        tags: Vec::new(),
        plays: Vec::new(),
        lyrics: Vec::new(),
        followed: Vec::new(),
    }
}

/// Impronta del contenuto (senza la data): se non cambia, non si ricarica il file.
pub fn content_hash(reduced: &BackupSnapshot) -> String {
    let mut s = reduced.clone();
    s.exported_at = 0;
    s.app_version.clear();
    let bytes = serde_json::to_vec(&s).unwrap_or_default();
    crate::connect::crypto::hex(&crate::connect::crypto::sha256(&[&bytes]))
}

/// Testo del file da caricare.
pub fn encode(reduced: &BackupSnapshot, device: &Device) -> Vec<u8> {
    let mut v = serde_json::to_value(reduced).unwrap_or_default();
    if let Some(o) = v.as_object_mut() {
        o.insert("kind".into(), KIND.into());
        o.insert("device".into(), serde_json::to_value(device).unwrap_or_default());
    }
    serde_json::to_vec_pretty(&v).unwrap_or_default()
}

/// Legge un file scaricato (anche un backup manuale caricato a mano nella cartella).
pub fn decode(bytes: &[u8]) -> Result<(BackupSnapshot, Device), String> {
    let text = std::str::from_utf8(bytes).map_err(|_| "Il file non è un backup di Hybris.".to_string())?;
    let snap = backup::parse(text)?;
    let device = serde_json::from_str::<serde_json::Value>(text.trim_start_matches('\u{feff}'))
        .ok()
        .and_then(|v| serde_json::from_value::<Device>(v.get("device")?.clone()).ok())
        .unwrap_or_default();
    Ok((snap, device))
}
