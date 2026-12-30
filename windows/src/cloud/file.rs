//! File del backup in una cartella: lo stesso formato del backup manuale ("hybris-backup", versione 1,
//! che Windows e Android leggono già), più `kind: "onedrive"`, un oggetto `device` e uno
//! `settings` che i lettori vecchi ignorano. Formato completo in docs/folder-backup.md, uguale a
//! CloudFile.kt di Android.
//!
//! Dentro: le playlist (nome, origine, date, ordine dei brani), i brani che stanno in una playlist
//! o tra i preferiti (id, titolo, artista, durata, copertine, cuore, ultimo ascolto), gli ultimi
//! 10.000 ascolti, tema e qualità audio. Fuori: audio, testi, tag, artisti seguiti.
//!
//! Un file per dispositivo: `hybris-<piattaforma>-<id>.json` (l'ultima copia) e, nella cartella
//! `versions/`, `hybris-<piattaforma>-<id>-<AAAA-MM-GG>.json` (una copia al giorno, tenuta 30
//! giorni). Due dispositivi non si sovrascrivono né si cancellano mai a vicenda.

use std::collections::HashSet;

use serde::{Deserialize, Serialize};

use crate::backup::{self, BackupSnapshot};
use crate::timeutil::Date;
use crate::i18n::tr;

pub const KIND: &str = "onedrive";
pub const PREFIX: &str = "hybris-";
pub const PLATFORM: &str = "windows";
/// Cartella delle copie giornaliere dentro la cartella dell'app.
pub const VERSIONS_DIR: &str = "versions";
/// Giorni di copie giornaliere tenuti (oggi compreso).
pub const KEEP_DAYS: i64 = 30;
/// Ascolti più recenti salvati nel file.
pub const PLAYS_MAX: usize = 10_000;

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

/// Impostazioni comuni a Windows e Android (stesse chiavi e valori). Vuoto = non salvato.
#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct Prefs {
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub theme: String,
    #[serde(default, skip_serializing_if = "String::is_empty")]
    pub audio_quality: String,
    // Assente nei vecchi backup. Un elenco vuoto riattiva tutte le sezioni.
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub hidden_home_sections: Option<std::collections::BTreeSet<String>>,
}

impl Prefs {
    pub fn is_empty(&self) -> bool {
        self.theme.is_empty() && self.audio_quality.is_empty() && self.hidden_home_sections.is_none()
    }
}

/// Un file letto: il backup, il dispositivo che l'ha scritto e le impostazioni (se ci sono).
#[derive(Clone, Debug)]
pub struct Decoded {
    pub snap: BackupSnapshot,
    pub device: Device,
    pub prefs: Option<Prefs>,
}

fn short_id(device_id: &str) -> String {
    device_id.chars().filter(|c| c.is_ascii_hexdigit()).take(12).collect::<String>().to_lowercase()
}

pub fn file_name(platform: &str, device_id: &str) -> String {
    format!("{PREFIX}{platform}-{}.json", short_id(device_id), PREFIX = PREFIX, platform = platform)
}

/// È un file di backup di Hybris (di qualsiasi dispositivo)?
pub fn is_backup_name(name: &str) -> bool {
    name.starts_with(PREFIX) && name.ends_with(".json") && super::folder::safe_name(name)
}

/// "2026-11-30".
pub fn day_string(d: Date) -> String {
    format!("{:04}-{:02}-{:02}", d.y, d.m, d.d)
}

/// "AAAA-MM-GG" valido (niente 31 febbraio), altrimenti None.
pub fn parse_day(s: &str) -> Option<Date> {
    let b = s.as_bytes();
    if b.len() != 10 || b[4] != b'-' || b[7] != b'-' || !b.iter().enumerate().all(|(i, c)| i == 4 || i == 7 || c.is_ascii_digit()) {
        return None;
    }
    let d = Date::new(s[0..4].parse().ok()?, s[5..7].parse().ok()?, s[8..10].parse().ok()?);
    ((1..=12).contains(&d.m) && d.d >= 1 && Date::from_days(d.days()) == d).then_some(d)
}

/// Nome della copia del giorno (dentro `versions/`).
pub fn version_name(platform: &str, device_id: &str, day: Date) -> String {
    format!("{PREFIX}{platform}-{}-{}.json", short_id(device_id), day_string(day), PREFIX = PREFIX, platform = platform)
}

/// Piattaforma, id e giorno di una copia giornaliera.
#[derive(Clone, Debug, PartialEq)]
pub struct VersionName {
    pub platform: String,
    pub id: String,
    pub day: Date,
}

pub fn parse_version(name: &str) -> Option<VersionName> {
    if !super::folder::safe_name(name) {
        return None;
    }
    let core = name.strip_prefix(PREFIX)?.strip_suffix(".json")?;
    if core.len() < 12 {
        return None;
    }
    let (head, day) = core.split_at(core.len() - 10);
    let day = parse_day(day)?;
    let (platform, id) = head.strip_suffix('-')?.split_once('-')?;
    let ok_id = !id.is_empty() && id.len() <= 12 && id.chars().all(|c| c.is_ascii_digit() || ('a'..='f').contains(&c));
    let ok_platform = !platform.is_empty() && platform.chars().all(|c| c.is_ascii_lowercase());
    (ok_id && ok_platform).then(|| VersionName { platform: platform.into(), id: id.into(), day })
}

/// Copie giornaliere di questo dispositivo da cancellare: quelle con la data prima di
/// oggi − 29 giorni che non sono tra le [KEEP_DAYS] più recenti del dispositivo. Il secondo
/// controllo protegge la cronologia se l'orologio va avanti di mesi: la copia con la data sbagliata
/// non fa sparire quelle vere. Le date future, i nomi non riconosciuti e i file degli altri
/// dispositivi restano.
pub fn to_prune(names: &[String], platform: &str, device_id: &str, today: Date) -> Vec<String> {
    let id = short_id(device_id);
    let first_kept = today.days() - (KEEP_DAYS - 1);
    let mut mine: Vec<(i64, &String)> = names
        .iter()
        .filter_map(|n| parse_version(n).filter(|v| v.platform == platform && v.id == id).map(|v| (v.day.days(), n)))
        .collect();
    mine.sort_by(|a, b| b.0.cmp(&a.0).then_with(|| a.1.cmp(b.1)));
    mine.into_iter().skip(KEEP_DAYS as usize).filter(|(day, _)| *day < first_kept).map(|(_, n)| n.clone()).collect()
}

/// Playlist, preferiti (con i brani che servono) e gli ultimi [PLAYS_MAX] ascolti, dal più vecchio.
pub fn reduce(full: &BackupSnapshot) -> BackupSnapshot {
    let mut keep: HashSet<&str> = full.playlists.iter().flat_map(|p| p.track_ids.iter().map(String::as_str)).collect();
    keep.extend(full.tracks.iter().filter(|t| t.favorite).map(|t| t.id.as_str()));
    let tracks = full.tracks.iter().filter(|t| keep.contains(t.id.as_str())).cloned().collect();
    let mut plays = full.plays.clone();
    plays.sort_by_key(|p| p.started_at);
    if plays.len() > PLAYS_MAX {
        plays.drain(..plays.len() - PLAYS_MAX);
    }
    BackupSnapshot {
        format: backup::FORMAT.into(),
        version: backup::VERSION,
        app_version: full.app_version.clone(),
        exported_at: full.exported_at,
        tracks,
        playlists: full.playlists.clone(),
        tags: Vec::new(),
        plays,
        lyrics: Vec::new(),
        followed: Vec::new(),
    }
}

/// Impronta di playlist e preferiti (senza data, ascolti e impostazioni): se non cambia, il
/// salvataggio automatico non ricarica il file. Gli ascolti viaggiano con il salvataggio
/// successivo o con la copia del giorno, così ascoltare musica non fa caricare niente.
pub fn content_hash(reduced: &BackupSnapshot) -> String {
    let mut s = reduced.clone();
    s.exported_at = 0;
    s.app_version.clear();
    s.plays.clear();
    for t in &mut s.tracks {
        t.last_played_at = 0;
    }
    let bytes = serde_json::to_vec(&s).unwrap_or_default();
    crate::connect::crypto::hex(&crate::connect::crypto::sha256(&[&bytes]))
}

/// Testo del file da caricare (uguale per l'ultima copia e per la copia del giorno).
pub fn encode(reduced: &BackupSnapshot, device: &Device, prefs: &Prefs) -> Vec<u8> {
    let mut v = serde_json::to_value(reduced).unwrap_or_default();
    if let Some(o) = v.as_object_mut() {
        o.insert("kind".into(), KIND.into());
        o.insert("device".into(), serde_json::to_value(device).unwrap_or_default());
        if !prefs.is_empty() {
            o.insert("settings".into(), serde_json::to_value(prefs).unwrap_or_default());
        }
    }
    serde_json::to_vec_pretty(&v).unwrap_or_default()
}

/// Legge un file scaricato (anche un backup manuale caricato a mano nella cartella).
pub fn decode(bytes: &[u8]) -> Result<Decoded, String> {
    let text = std::str::from_utf8(bytes).map_err(|_| tr("Il file non è un backup di Hybris.").to_string())?;
    let snap = backup::parse(text)?;
    let v = serde_json::from_str::<serde_json::Value>(text.trim_start_matches('\u{feff}')).ok();
    let device = v.as_ref().and_then(|v| serde_json::from_value::<Device>(v.get("device")?.clone()).ok()).unwrap_or_default();
    let prefs = v.as_ref().and_then(|v| serde_json::from_value::<Prefs>(v.get("settings")?.clone()).ok()).filter(|p| !p.is_empty());
    Ok(Decoded { snap, device, prefs })
}

/// Cosa ripristinare (le quattro caselle della pagina di ripristino).
#[derive(Clone, Copy, Debug, PartialEq, Eq)]
pub struct Parts {
    pub playlists: bool,
    pub favorites: bool,
    pub history: bool,
    pub settings: bool,
}

impl Parts {
    pub const ALL: Parts = Parts { playlists: true, favorites: true, history: true, settings: true };

    pub fn any(&self) -> bool {
        self.playlists || self.favorites || self.history || self.settings
    }

    /// Le caselle in ordine: 0 playlist, 1 preferiti, 2 cronologia, 3 impostazioni.
    pub fn get(&self, i: usize) -> bool {
        [self.playlists, self.favorites, self.history, self.settings].get(i).copied().unwrap_or(false)
    }

    pub fn toggle(&mut self, i: usize) {
        match i {
            0 => self.playlists ^= true,
            1 => self.favorites ^= true,
            2 => self.history ^= true,
            3 => self.settings ^= true,
            _ => {}
        }
    }
}

/// Il backup ridotto alle parti scelte, prima del solito piano d'importazione (che aggiunge e
/// basta). Un brano entra solo se sta in una playlist tenuta o tra i preferiti tenuti: mai solo
/// perché è stato ascoltato. Le impostazioni non stanno nel backup: le applica chi ripristina.
pub fn select(snap: &BackupSnapshot, parts: Parts) -> BackupSnapshot {
    let playlists = if parts.playlists { snap.playlists.clone() } else { Vec::new() };
    let mut keep: HashSet<&str> = playlists.iter().flat_map(|p| p.track_ids.iter().map(String::as_str)).collect();
    if parts.favorites {
        keep.extend(snap.tracks.iter().filter(|t| t.favorite).map(|t| t.id.as_str()));
    }
    let tracks = snap
        .tracks
        .iter()
        .filter(|t| keep.contains(t.id.as_str()))
        .map(|t| {
            let mut t = t.clone();
            if !parts.favorites {
                t.favorite = false;
                t.favorite_at = 0;
            }
            if !parts.history {
                t.last_played_at = 0;
            }
            t
        })
        .collect();
    BackupSnapshot {
        format: snap.format.clone(),
        version: snap.version,
        app_version: snap.app_version.clone(),
        exported_at: snap.exported_at,
        tracks,
        playlists,
        tags: Vec::new(),
        plays: if parts.history { snap.plays.clone() } else { Vec::new() },
        lyrics: Vec::new(),
        followed: Vec::new(),
    }
}
