//! Formato del backup (identico a BackupModel.kt di Android: un file fatto su Windows si importa sul
//! telefono e viceversa) e piano d'importazione, che aggiunge soltanto.

use std::collections::{HashMap, HashSet};

use serde::{Deserialize, Serialize};
use crate::i18n::tr;

pub const FORMAT: &str = "hybris-backup";
pub const OLD_FORMAT: &str = "hybris-sync";
pub const VERSION: i32 = 1;

fn format_default() -> String {
    FORMAT.into()
}
fn version_default() -> i32 {
    VERSION
}
fn local() -> String {
    "local".into()
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BackupSnapshot {
    #[serde(default = "format_default")]
    pub format: String,
    #[serde(default = "version_default")]
    pub version: i32,
    #[serde(default)]
    pub app_version: String,
    #[serde(default)]
    pub exported_at: i64,
    #[serde(default)]
    pub tracks: Vec<BTrack>,
    #[serde(default)]
    pub playlists: Vec<BPlaylist>,
    #[serde(default)]
    pub tags: Vec<BTag>,
    #[serde(default)]
    pub plays: Vec<BPlay>,
    #[serde(default)]
    pub lyrics: Vec<BLyrics>,
    #[serde(default)]
    pub followed: Vec<BFollow>,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BTrack {
    pub id: String,
    pub title: String,
    pub artist: String,
    #[serde(default)]
    pub duration_sec: i64,
    #[serde(default)]
    pub low_thumb: String,
    #[serde(default)]
    pub high_thumb: String,
    #[serde(default)]
    pub favorite: bool,
    #[serde(default)]
    pub favorite_at: i64,
    #[serde(default)]
    pub last_played_at: i64,
}

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BPlaylist {
    pub uid: String,
    pub name: String,
    #[serde(default = "local")]
    pub source: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub source_url: Option<String>,
    #[serde(default)]
    pub created_at: i64,
    #[serde(default)]
    pub updated_at: i64,
    #[serde(default)]
    pub track_ids: Vec<String>,
}

impl BPlaylist {
    /// Stessa playlist anche se creata su un altro dispositivo: stesso link d'origine, o lo stesso nome.
    pub fn match_key(&self) -> String {
        match self.source_url.as_deref().map(str::trim).filter(|u| !u.is_empty()) {
            Some(u) => format!("url:{u}"),
            None => format!("name:{}:{}", self.source, self.name.trim().to_lowercase()),
        }
    }
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BTag {
    pub track_id: String,
    pub tag: String,
    #[serde(default)]
    pub created_at: i64,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BPlay {
    pub track_id: String,
    pub title: String,
    pub artist: String,
    pub primary_artist: String,
    #[serde(default)]
    pub thumb_url: String,
    pub started_at: i64,
    pub listened_ms: i64,
    pub duration_ms: i64,
    pub completed: bool,
    pub skipped: bool,
    #[serde(default)]
    pub source: String,
    #[serde(default)]
    pub recommended: bool,
    /// Puntata di un podcast (YouTube Music: MUSIC_VIDEO_TYPE_PODCAST_EPISODE).
    #[serde(default, skip_serializing_if = "std::ops::Not::not")]
    pub podcast: bool,
}

/// Oltre questa durata non è un brano (puntate di prima del tipo salvato, mix di ore, album
/// interi in un video): non entra in statistiche e Wrapped. Uguale su Android.
pub const LONG_PLAY_MS: i64 = 30 * 60_000;

impl BPlay {
    /// Conta per statistiche e Wrapped: musica, non podcast.
    pub fn is_music(&self) -> bool {
        !self.podcast && self.duration_ms < LONG_PLAY_MS
    }
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BFollow {
    pub id: String,
    pub name: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub thumb_url: Option<String>,
    #[serde(default)]
    pub followed_at: i64,
}

#[derive(Clone, Debug, PartialEq, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct BLyrics {
    pub track_id: String,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub synced: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    pub plain: Option<String>,
    #[serde(default)]
    pub instrumental: bool,
    #[serde(default)]
    pub fetched_at: i64,
    #[serde(default)]
    pub duration_sec: f64,
    #[serde(default)]
    pub offset_ms: i64,
}

/// Legge un file di backup; l'errore è già la frase da mostrare.
pub fn parse(text: &str) -> Result<BackupSnapshot, String> {
    let s: BackupSnapshot = serde_json::from_str(text.trim_start_matches('\u{feff}')).map_err(|_| tr("Il file non è un backup di Hybris.").to_string())?;
    if s.format != FORMAT && s.format != OLD_FORMAT {
        return Err(tr("Il file non è un backup di Hybris.").into());
    }
    if s.version > VERSION {
        return Err(tr("Backup fatto con una versione più nuova di Hybris: aggiorna l'app.").into());
    }
    Ok(s)
}

/// Cosa aggiungere alla libreria importando un backup. Non contiene mai cancellazioni.
#[derive(Debug, Default)]
pub struct ImportPlan {
    pub new_tracks: Vec<BTrack>,
    pub hearts: Vec<BTrack>,
    pub last_played: HashMap<String, i64>,
    pub new_playlists: Vec<BPlaylist>,
    /// uid della playlist locale → brani da aggiungere in fondo (in ordine).
    pub appends: Vec<(String, Vec<String>)>,
    pub tags: Vec<BTag>,
    pub plays: Vec<BPlay>,
    pub lyrics: Vec<BLyrics>,
    pub follows: Vec<BFollow>,
}

impl ImportPlan {
    pub fn is_empty(&self) -> bool {
        self.new_tracks.is_empty()
            && self.hearts.is_empty()
            && self.new_playlists.is_empty()
            && self.appends.is_empty()
            && self.tags.is_empty()
            && self.plays.is_empty()
            && self.lyrics.is_empty()
            && self.follows.is_empty()
    }

    pub fn describe(&self) -> String {
        fn n(count: usize, one: &str, many: &str) -> String {
            format!("{count} {}", if count == 1 { one } else { many })
        }
        let added: usize = self.appends.iter().map(|(_, v)| v.len()).sum();
        let mut parts = Vec::new();
        if !self.new_playlists.is_empty() {
            parts.push(n(self.new_playlists.len(), tr("playlist nuova"), tr("playlist nuove")));
        }
        if added > 0 {
            parts.push(format!("{} a {}", n(added, tr("brano aggiunto"), tr("brani aggiunti")), n(self.appends.len(), "playlist", "playlist")));
        }
        if !self.hearts.is_empty() {
            parts.push(n(self.hearts.len(), "cuore", "cuori"));
        }
        if !self.tags.is_empty() {
            parts.push(format!("{} tag", self.tags.len()));
        }
        if !self.plays.is_empty() {
            parts.push(n(self.plays.len(), "ascolto", "ascolti"));
        }
        if !self.lyrics.is_empty() {
            parts.push(n(self.lyrics.len(), "testo", "testi"));
        }
        if !self.follows.is_empty() {
            parts.push(n(self.follows.len(), tr("artista seguito"), tr("artisti seguiti")));
        }
        if parts.is_empty() { tr("nessuna novità").into() } else { parts.join(", ") }
    }
}

fn distinct_by<T: Clone, K: std::hash::Hash + Eq>(v: impl Iterator<Item = T>, key: impl Fn(&T) -> K) -> Vec<T> {
    let mut seen = HashSet::new();
    v.filter(|x| seen.insert(key(x))).collect()
}

/// Porting 1:1 di BackupImport.plan: reimportare lo stesso backup non cambia niente.
pub fn plan(local: &BackupSnapshot, backup: &BackupSnapshot) -> ImportPlan {
    let local_tracks: HashMap<&str, &BTrack> = local.tracks.iter().map(|t| (t.id.as_str(), t)).collect();
    let new_tracks = distinct_by(backup.tracks.iter().filter(|t| !local_tracks.contains_key(t.id.as_str())).cloned(), |t| t.id.clone());
    let known: HashSet<String> = local_tracks.keys().map(|k| k.to_string()).chain(new_tracks.iter().map(|t| t.id.clone())).collect();
    let hearts = distinct_by(
        backup
            .tracks
            .iter()
            .filter(|t| local_tracks.get(t.id.as_str()).is_some_and(|l| t.favorite && !l.favorite && t.favorite_at >= l.favorite_at))
            .cloned(),
        |t| t.id.clone(),
    );
    let last_played = backup
        .tracks
        .iter()
        .filter_map(|t| local_tracks.get(t.id.as_str()).filter(|l| t.last_played_at > l.last_played_at).map(|_| (t.id.clone(), t.last_played_at)))
        .collect();
    let backup_playlists = distinct_by(backup.playlists.iter().cloned(), |p| p.uid.clone());
    let backup_uids: HashSet<&str> = backup_playlists.iter().map(|p| p.uid.as_str()).collect();
    let mut used: HashSet<String> = HashSet::new();
    let mut new_playlists = Vec::new();
    let mut appends = Vec::new();
    for bp in &backup_playlists {
        let ids = distinct_by(bp.track_ids.iter().filter(|i| known.contains(*i)).cloned(), |i| i.clone());
        let lp = local.playlists.iter().find(|p| p.uid == bp.uid).or_else(|| {
            let key = bp.match_key();
            let c: Vec<&BPlaylist> =
                local.playlists.iter().filter(|p| p.match_key() == key && !backup_uids.contains(p.uid.as_str()) && !used.contains(&p.uid)).collect();
            if c.len() == 1 { Some(c[0]) } else { None }
        });
        match lp {
            None => new_playlists.push(BPlaylist { track_ids: ids, ..bp.clone() }),
            Some(lp) => {
                used.insert(lp.uid.clone());
                let have: HashSet<&String> = lp.track_ids.iter().collect();
                let missing: Vec<String> = ids.into_iter().filter(|i| !have.contains(i)).collect();
                if !missing.is_empty() {
                    appends.push((lp.uid.clone(), missing));
                }
            }
        }
    }
    let tag_keys: HashSet<(&str, &str)> = local.tags.iter().map(|t| (t.track_id.as_str(), t.tag.as_str())).collect();
    let tags = distinct_by(
        backup.tags.iter().filter(|t| known.contains(&t.track_id) && !tag_keys.contains(&(t.track_id.as_str(), t.tag.as_str()))).cloned(),
        |t| (t.track_id.clone(), t.tag.clone()),
    );
    let play_keys: HashSet<(&str, i64)> = local.plays.iter().map(|p| (p.track_id.as_str(), p.started_at)).collect();
    let plays = distinct_by(backup.plays.iter().filter(|p| !play_keys.contains(&(p.track_id.as_str(), p.started_at))).cloned(), |p| (p.track_id.clone(), p.started_at));
    let lyric_ids: HashSet<&str> = local.lyrics.iter().map(|l| l.track_id.as_str()).collect();
    let lyrics = distinct_by(backup.lyrics.iter().filter(|l| !lyric_ids.contains(l.track_id.as_str())).cloned(), |l| l.track_id.clone());
    let followed: HashSet<&str> = local.followed.iter().map(|f| f.id.as_str()).collect();
    let follows = distinct_by(backup.followed.iter().filter(|f| !f.id.trim().is_empty() && !followed.contains(f.id.as_str())).cloned(), |f| f.id.clone());
    ImportPlan { new_tracks, hearts, last_played, new_playlists, appends, tags, plays, lyrics, follows }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn t(id: &str, fav: bool, fav_at: i64) -> BTrack {
        BTrack { id: id.into(), title: id.into(), artist: "A".into(), favorite: fav, favorite_at: fav_at, ..Default::default() }
    }

    fn pl(uid: &str, name: &str, ids: &[&str]) -> BPlaylist {
        BPlaylist { uid: uid.into(), name: name.into(), source: "local".into(), track_ids: ids.iter().map(|s| s.to_string()).collect(), ..Default::default() }
    }

    #[test]
    fn plan_only_adds_and_is_idempotent() {
        let local = BackupSnapshot { tracks: vec![t("a", false, 5), t("b", false, 0)], playlists: vec![pl("p1", "Corsa", &["a"])], ..Default::default() };
        let backup = BackupSnapshot {
            tracks: vec![t("a", true, 9), t("b", true, 0), t("c", false, 0)],
            // Stessa playlist creata altrove (uid diverso, stesso nome): si aggiungono i mancanti.
            playlists: vec![pl("x9", "corsa ", &["a", "c", "zz"]), pl("p2", "Nuova", &["b"])],
            tags: vec![BTag { track_id: "a".into(), tag: "chill".into(), created_at: 1 }, BTag { track_id: "zz".into(), tag: "x".into(), created_at: 1 }],
            ..Default::default()
        };
        let p = plan(&local, &backup);
        assert_eq!(p.new_tracks.iter().map(|t| t.id.as_str()).collect::<Vec<_>>(), ["c"]);
        // "a": cuore più recente di quando è stato tolto qui; "b": favoriteAt 0 >= 0.
        assert_eq!(p.hearts.len(), 2);
        assert_eq!(p.appends, vec![("p1".to_string(), vec!["c".to_string()])]);
        assert_eq!(p.new_playlists.len(), 1);
        assert_eq!(p.tags.len(), 1, "il tag di un brano sconosciuto non entra");
        assert_eq!(p.describe(), "1 playlist nuova, 1 brano aggiunto a 1 playlist, 2 cuori, 1 tag");
        // Il backup di se stessi non porta niente.
        let same = plan(&backup, &backup);
        assert!(same.is_empty(), "{}", same.describe());
    }

    #[test]
    fn json_matches_android_names() {
        let s = BackupSnapshot {
            format: FORMAT.into(),
            version: 1,
            playlists: vec![pl("u", "N", &["a"])],
            followed: vec![BFollow { id: "UC1".into(), name: "X".into(), thumb_url: None, followed_at: 3 }],
            ..Default::default()
        };
        let j = serde_json::to_string(&s).unwrap();
        assert!(j.contains("\"trackIds\":[\"a\"]") && j.contains("\"followedAt\":3") && j.contains("\"exportedAt\""));
        assert!(!j.contains("sourceUrl") && !j.contains("thumbUrl"), "null omessi come explicitNulls=false");
        let back = parse(&j).unwrap();
        assert_eq!(back.playlists[0].source, "local");
        assert!(parse("{\"format\":\"altro\"}").is_err());
        assert!(parse("non json").is_err());
        assert!(parse("{\"format\":\"hybris-sync\",\"tracks\":[{\"id\":\"a\",\"title\":\"t\",\"artist\":\"x\"}]}").is_ok());
    }
}
