//! Libreria locale: brani conosciuti, preferiti, playlist (con ordine), tag, artisti seguiti, testi e
//! ascolti. Un file JSON (`library.json`, scrittura atomica) più gli ascolti in `plays.jsonl`
//! (una riga per evento, solo in coda). Le strutture sono quelle del backup di Android, così export
//! e import sono diretti.

use std::collections::{BTreeSet, HashMap, HashSet};
use std::io::Write;
use std::path::{Path, PathBuf};

use serde::{Deserialize, Serialize};

use crate::backup::{self, BFollow, BLyrics, BPlay, BPlaylist, BTag, BTrack, BackupSnapshot, ImportPlan};
use crate::queue::{Track, format_duration, parse_duration};
use crate::sort::{SortKey, SortState, TrackExtra};
use crate::timeutil::now_ms;
use crate::i18n::tr;

#[derive(Clone, Debug, Default, PartialEq, Serialize, Deserialize)]
pub struct SkippedRow {
    pub label: String,
    pub reason: String,
    #[serde(default = "one")]
    pub count: u32,
}

fn one() -> u32 {
    1
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
struct SortRow {
    key: String,
    descending: bool,
}

#[derive(Clone, Debug, Default, Serialize, Deserialize)]
struct MetaRow {
    #[serde(default, skip_serializing_if = "Option::is_none")]
    album: Option<String>,
    #[serde(default, skip_serializing_if = "Option::is_none")]
    year: Option<i32>,
}

#[derive(Debug, Default, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
struct Data {
    #[serde(default)]
    tracks: Vec<BTrack>,
    #[serde(default)]
    playlists: Vec<BPlaylist>,
    #[serde(default)]
    tags: Vec<BTag>,
    #[serde(default)]
    lyrics: Vec<BLyrics>,
    #[serde(default)]
    followed: Vec<BFollow>,
    // Solo Windows (fuori dal formato di backup).
    #[serde(default)]
    main_artists: HashMap<String, String>,
    #[serde(default)]
    skipped: HashMap<String, Vec<SkippedRow>>,
    #[serde(default)]
    skipped_hidden: HashSet<String>,
    #[serde(default)]
    sorts: HashMap<String, SortRow>,
    #[serde(default)]
    meta: HashMap<String, MetaRow>,
    /// ID riconosciuti come puntate di podcast (fuori da statistiche e Wrapped).
    #[serde(default)]
    podcasts: HashSet<String>,
    /// Libreria › Podcast: programmi seguiti, puntate salvate, dove eri arrivato.
    #[serde(default)]
    podcast_shows: Vec<crate::ytmusic::PodcastItem>,
    #[serde(default)]
    podcast_episodes: Vec<SavedEpisode>,
    #[serde(default)]
    podcast_positions: HashMap<String, u64>,
}

/// Puntata salvata in Libreria › Podcast.
#[derive(Clone, Debug, Serialize, Deserialize)]
#[serde(rename_all = "camelCase")]
pub struct SavedEpisode {
    pub id: String,
    pub title: String,
    pub show: String,
    #[serde(default)]
    pub thumb: String,
    #[serde(default)]
    pub duration_sec: u64,
}

/// Sotto i 10 secondi la puntata riparte dall'inizio; negli ultimi 30 conta come finita.
pub fn keep_position(position_ms: u64, duration_ms: u64) -> u64 {
    if position_ms < 10_000 || (duration_ms > 0 && position_ms + 30_000 >= duration_ms) { 0 } else { position_ms }
}

#[derive(Clone, Debug, PartialEq)]
pub struct PlaylistSummary {
    pub uid: String,
    pub name: String,
    pub source: String,
    pub count: usize,
    pub thumb: String,
}

pub fn source_name(source: &str) -> &'static str {
    match source {
        "spotify" => tr("Da Spotify"),
        "youtube" => tr("Da YouTube"),
        _ => tr("Playlist"),
    }
}

pub fn count_label(n: usize) -> String {
    if n == 1 { tr("1 brano").into() } else { tf!("{n} brani"; n = n) }
}

pub fn skipped_title(rows: &[SkippedRow]) -> String {
    let n: u32 = rows.iter().map(|r| r.count).sum();
    match n {
        0 => tr("Brani non importati").into(),
        1 => tr("1 brano non importato").into(),
        _ => tf!("{n} brani non importati"; n = n),
    }
}

fn new_uid() -> String {
    let mut r = fastrand::Rng::new();
    (0..32).map(|_| char::from_digit(r.u32(0..16), 16).unwrap_or('0')).collect()
}

pub struct Library {
    path: PathBuf,
    plays_path: PathBuf,
    data: Data,
    index: HashMap<String, usize>,
    plays: Vec<BPlay>,
    /// Ultimo errore di salvataggio (mostrato una volta nella finestra).
    pub save_error: Option<String>,
    /// Cresce a ogni cambio di playlist o preferiti (Connect: i telefoni si risincronizzano).
    sync_gen: u64,
    sync_fp: u64,
}

impl Library {
    pub fn open(dir: &Path) -> Library {
        let path = dir.join("library.json");
        let plays_path = dir.join("plays.jsonl");
        let data: Data = std::fs::read_to_string(&path).ok().and_then(|s| serde_json::from_str(&s).ok()).unwrap_or_default();
        let plays = std::fs::read_to_string(&plays_path)
            .map(|s| s.lines().filter_map(|l| serde_json::from_str::<BPlay>(l).ok()).collect())
            .unwrap_or_default();
        let mut lib = Library { path, plays_path, data, index: HashMap::new(), plays, save_error: None, sync_gen: now_ms().max(1) as u64, sync_fp: 0 };
        lib.reindex();
        lib.sync_fp = lib.sync_fingerprint();
        lib
    }

    fn reindex(&mut self) {
        self.index = self.data.tracks.iter().enumerate().map(|(i, t)| (t.id.clone(), i)).collect();
    }

    fn save(&mut self) {
        if crate::diag::shots() { return; }
        let fp = self.sync_fingerprint();
        if fp != self.sync_fp {
            self.sync_fp = fp;
            self.sync_gen += 1;
        }
        let res = (|| -> std::io::Result<()> {
            if let Some(p) = self.path.parent() {
                std::fs::create_dir_all(p)?;
            }
            let tmp = self.path.with_extension("json.tmp");
            std::fs::write(&tmp, serde_json::to_vec(&self.data).map_err(std::io::Error::other)?)?;
            std::fs::rename(&tmp, &self.path)
        })();
        if let Err(e) = res {
            crate::diag::log(format!("Libreria non salvata: {e}"));
            self.save_error = Some(tf!("Libreria non salvata: {e}"; e = e));
        }
    }

    // ------------------------------------------------------------ brani

    fn to_track(&self, b: &BTrack) -> Track {
        Track {
            id: b.id.clone(),
            title: b.title.clone(),
            artists: b.artist.clone(),
            duration: if b.duration_sec > 0 { format_duration(b.duration_sec as u64) } else { String::new() },
            thumbnail: if b.low_thumb.is_empty() { b.high_thumb.clone() } else { b.low_thumb.clone() },
            main_artist: self.data.main_artists.get(&b.id).cloned().unwrap_or_default(),
            ..Default::default()
        }
    }

    pub fn track(&self, id: &str) -> Option<Track> {
        self.index.get(id).map(|&i| self.to_track(&self.data.tracks[i]))
    }

    /// Inserisce o aggiorna i dati di un brano senza toccare cuore e ultimo ascolto. Non salva.
    fn upsert(&mut self, t: &Track) {
        if t.id.is_empty() {
            return;
        }
        let dur = parse_duration(&t.duration).unwrap_or(0) as i64;
        if !t.main_artist.is_empty() {
            self.data.main_artists.insert(t.id.clone(), t.main_artist.clone());
        }
        match self.index.get(&t.id) {
            Some(&i) => {
                let b = &mut self.data.tracks[i];
                if !t.title.is_empty() {
                    b.title = t.title.clone();
                }
                if !t.artists.is_empty() {
                    b.artist = t.artists.clone();
                }
                if dur > 0 {
                    b.duration_sec = dur;
                }
                if !t.thumbnail.is_empty() {
                    b.low_thumb = t.low_thumb();
                    b.high_thumb = t.high_thumb();
                }
            }
            None => {
                self.index.insert(t.id.clone(), self.data.tracks.len());
                self.data.tracks.push(BTrack {
                    id: t.id.clone(),
                    title: t.title.clone(),
                    artist: t.artists.clone(),
                    duration_sec: dur,
                    low_thumb: t.low_thumb(),
                    high_thumb: t.high_thumb(),
                    ..Default::default()
                });
            }
        }
    }

    /// Copertina e durata del brano al posto di quelle del videoclip `id`, se è in libreria.
    pub fn set_look(&mut self, id: &str, song: &Track) -> bool {
        let Some(&i) = self.index.get(id) else { return false };
        let b = &mut self.data.tracks[i];
        let (low, high, dur) = (song.low_thumb(), song.high_thumb(), song.duration_sec() as i64);
        if b.low_thumb == low && (dur == 0 || b.duration_sec == dur) {
            return false;
        }
        if !song.thumbnail.is_empty() {
            b.low_thumb = low;
            b.high_thumb = high;
        }
        if dur > 0 {
            b.duration_sec = dur;
        }
        self.save();
        true
    }

    /// Tiene i dati dei brani offline e personali, con un solo salvataggio e solo
    /// se qualcosa è cambiato. true se è cambiato.
    pub fn remember_many(&mut self, ts: &[Track]) -> bool {
        let mut changed = false;
        for t in ts {
            let same = self.track(&t.id).is_some_and(|o| o.title == t.title && o.artists == t.artists && o.duration == t.duration && o.thumbnail == t.thumbnail);
            if !same {
                self.upsert(t);
                changed = true;
            }
        }
        if changed {
            self.save();
        }
        changed
    }

    pub fn is_favorite(&self, id: &str) -> bool {
        self.index.get(id).is_some_and(|&i| self.data.tracks[i].favorite)
    }

    pub fn set_favorite(&mut self, t: &Track, on: bool) {
        self.upsert(t);
        if let Some(&i) = self.index.get(&t.id) {
            let b = &mut self.data.tracks[i];
            b.favorite = on;
            b.favorite_at = now_ms();
        }
        self.save();
    }

    pub fn set_favorites(&mut self, ts: &[Track], on: bool) {
        let now = now_ms();
        for t in ts {
            self.upsert(t);
            if let Some(&i) = self.index.get(&t.id) {
                self.data.tracks[i].favorite = on;
                self.data.tracks[i].favorite_at = now;
            }
        }
        self.save();
    }

    /// Preferiti in ordine di titolo (come la query di Android).
    /// Per l'elenco laterale, senza ordinare o clonare tutti i brani.
    pub fn favorite_count(&self) -> usize {
        self.data.tracks.iter().filter(|t| t.favorite).count()
    }

    pub fn album_uids(&self) -> std::collections::HashSet<&str> {
        self.data.playlists.iter().filter(|p| p.source_url.as_deref()
            .is_some_and(|url| url.starts_with("https://music.youtube.com/browse/")))
            .map(|p| p.uid.as_str()).collect()
    }

    pub fn favorites(&self) -> Vec<Track> {
        let mut v: Vec<&BTrack> = self.data.tracks.iter().filter(|t| t.favorite).collect();
        v.sort_by(|a, b| crate::sort::fold(&a.title).cmp(&crate::sort::fold(&b.title)));
        v.into_iter().map(|b| self.to_track(b)).collect()
    }

    /// "Continua ad ascoltare": ultimi brani suonati.
    pub fn recent(&self, limit: usize) -> Vec<Track> {
        // Le puntate dei podcast non sono brani: stanno in Libreria › Podcast.
        let mut v: Vec<&BTrack> = self.data.tracks.iter().filter(|t| t.last_played_at > 0 && !self.data.podcasts.contains(&t.id)).collect();
        v.sort_by_key(|t| std::cmp::Reverse(t.last_played_at));
        v.into_iter().take(limit).map(|b| self.to_track(b)).collect()
    }

    pub fn mark_played(&mut self, t: &Track, at: i64) {
        self.upsert(t);
        if let Some(&i) = self.index.get(&t.id) {
            let b = &mut self.data.tracks[i];
            b.last_played_at = b.last_played_at.max(at);
        }
        self.save();
    }

    // ------------------------------------------------------------ playlist

    pub fn playlists(&self) -> Vec<PlaylistSummary> {
        self.data
            .playlists
            .iter()
            .map(|p| PlaylistSummary {
                uid: p.uid.clone(),
                name: p.name.clone(),
                source: p.source.clone(),
                count: p.track_ids.len(),
                thumb: crate::playlistcover::get(&p.uid).unwrap_or_else(|| self.cover_of(&p.track_ids)),
            })
            .collect()
    }

    /// Copertina di una playlist: quella del primo brano che ne ha una (un tuo file senza
    /// copertina in testa non lascia più la scheda vuota); se nessuno ce l'ha, il fotogramma del
    /// primo brano di YouTube.
    fn cover_of(&self, ids: &[String]) -> String {
        let tracks = ids.iter().filter_map(|id| self.index.get(id).map(|&i| &self.data.tracks[i]));
        if let Some(t) = tracks.clone().find(|t| !t.low_thumb.is_empty() || !t.high_thumb.is_empty()) {
            return if t.low_thumb.is_empty() { t.high_thumb.clone() } else { t.low_thumb.clone() };
        }
        ids.iter()
            .find(|id| !crate::personal::is_personal(id))
            .map(|id| format!("https://i.ytimg.com/vi/{id}/mqdefault.jpg"))
            .unwrap_or_default()
    }

    pub fn playlist(&self, uid: &str) -> Option<&BPlaylist> {
        self.data.playlists.iter().find(|p| p.uid == uid)
    }

    fn playlist_mut(&mut self, uid: &str) -> Option<&mut BPlaylist> {
        self.data.playlists.iter_mut().find(|p| p.uid == uid)
    }

    pub fn playlist_tracks(&self, uid: &str) -> Vec<Track> {
        self.playlist(uid)
            .map(|p| p.track_ids.iter().filter_map(|id| self.index.get(id).map(|&i| self.to_track(&self.data.tracks[i]))).collect())
            .unwrap_or_default()
    }

    pub fn create_playlist(&mut self, name: &str, source: &str, url: Option<&str>, tracks: &[Track]) -> String {
        let now = now_ms();
        let uid = new_uid();
        for t in tracks {
            self.upsert(t);
        }
        let mut ids: Vec<String> = Vec::new();
        for t in tracks {
            if !ids.contains(&t.id) {
                ids.push(t.id.clone());
            }
        }
        self.data.playlists.push(BPlaylist {
            uid: uid.clone(),
            name: name.trim().to_string(),
            source: source.into(),
            source_url: url.map(str::to_string),
            created_at: now,
            updated_at: now,
            track_ids: ids,
        });
        self.save();
        uid
    }

    pub fn rename_playlist(&mut self, uid: &str, name: &str) {
        let clean = name.trim();
        if clean.is_empty() {
            return;
        }
        if let Some(p) = self.playlist_mut(uid) {
            p.name = clean.into();
            p.updated_at = now_ms();
        }
        self.save();
    }

    pub fn delete_playlist(&mut self, uid: &str) {
        self.data.playlists.retain(|p| p.uid != uid);
        self.data.skipped.remove(uid);
        self.data.sorts.remove(uid);
        self.save();
        crate::playlistcover::clear(uid);
    }

    /// Aggiunge in fondo i brani che mancano; restituisce quanti sono entrati davvero.
    pub fn add_to_playlist(&mut self, uid: &str, tracks: &[Track]) -> usize {
        for t in tracks {
            self.upsert(t);
        }
        let mut added = 0;
        if let Some(p) = self.data.playlists.iter_mut().find(|p| p.uid == uid) {
            for t in tracks {
                if !p.track_ids.contains(&t.id) {
                    p.track_ids.push(t.id.clone());
                    added += 1;
                }
            }
            if added > 0 {
                p.updated_at = now_ms();
            }
        }
        self.save();
        added
    }

    /// Toglie i brani; restituisce (posizione, id) per poterli rimettere con "Annulla".
    pub fn remove_from_playlist(&mut self, uid: &str, ids: &[String]) -> Vec<(usize, String)> {
        let mut removed = Vec::new();
        if let Some(p) = self.playlist_mut(uid) {
            for (i, id) in p.track_ids.iter().enumerate() {
                if ids.contains(id) {
                    removed.push((i, id.clone()));
                }
            }
            p.track_ids.retain(|id| !ids.contains(id));
            p.updated_at = now_ms();
        }
        self.save();
        removed
    }

    pub fn restore_in_playlist(&mut self, uid: &str, removed: &[(usize, String)]) {
        if let Some(p) = self.playlist_mut(uid) {
            for (pos, id) in removed {
                if !p.track_ids.contains(id) {
                    let at = (*pos).min(p.track_ids.len());
                    p.track_ids.insert(at, id.clone());
                }
            }
            p.updated_at = now_ms();
        }
        self.save();
    }

    pub fn move_in_playlist(&mut self, uid: &str, from: usize, to: usize) {
        if let Some(p) = self.playlist_mut(uid) {
            if from < p.track_ids.len() && to < p.track_ids.len() && from != to {
                let id = p.track_ids.remove(from);
                p.track_ids.insert(to, id);
                p.updated_at = now_ms();
            }
        }
        self.save();
    }

    pub fn move_playlist(&mut self, from: usize, to: usize) {
        let n = self.data.playlists.len();
        if from < n && to < n && from != to {
            let p = self.data.playlists.remove(from);
            self.data.playlists.insert(to, p);
            self.save();
        }
    }

    pub fn skipped(&self, uid: &str) -> Vec<SkippedRow> {
        if self.data.skipped_hidden.contains(uid) {
            return Vec::new();
        }
        self.data.skipped.get(uid).cloned().unwrap_or_default()
    }

    pub fn set_skipped(&mut self, uid: &str, rows: Vec<SkippedRow>) {
        if rows.is_empty() {
            self.data.skipped.remove(uid);
        } else {
            self.data.skipped.insert(uid.into(), rows);
        }
        self.save();
    }

    pub fn hide_skipped(&mut self, uid: &str) {
        self.data.skipped_hidden.insert(uid.into());
        self.save();
    }

    pub fn sort_state(&self, uid: &str) -> SortState {
        self.data.sorts.get(uid).map(|r| SortState { key: SortKey::from_code(&r.key), descending: r.descending }).unwrap_or_default()
    }

    pub fn set_sort_state(&mut self, uid: &str, s: SortState) {
        self.data.sorts.insert(uid.into(), SortRow { key: s.key.code().into(), descending: s.descending });
        self.save();
    }

    pub fn extras(&self) -> HashMap<String, TrackExtra> {
        self.data.meta.iter().map(|(k, v)| (k.clone(), TrackExtra { album: v.album.clone(), year: v.year })).collect()
    }

    pub fn has_meta(&self, id: &str) -> bool {
        self.data.meta.contains_key(id)
    }

    pub fn set_meta(&mut self, items: Vec<(String, TrackExtra)>) {
        for (id, e) in items {
            self.data.meta.insert(id, MetaRow { album: e.album, year: e.year });
        }
        self.save();
    }

    // ------------------------------------------------------------ tag

    pub fn tags_of(&self, id: &str) -> BTreeSet<String> {
        self.data.tags.iter().filter(|t| t.track_id == id).map(|t| t.tag.clone()).collect()
    }

    pub fn tag_map(&self) -> HashMap<String, BTreeSet<String>> {
        let mut m: HashMap<String, BTreeSet<String>> = HashMap::new();
        for t in &self.data.tags {
            m.entry(t.track_id.clone()).or_default().insert(t.tag.clone());
        }
        m
    }

    /// Tutti i tag usati, i più usati prima (suggerimenti "Già usati").
    pub fn all_tags(&self) -> Vec<String> {
        let mut c: HashMap<&str, usize> = HashMap::new();
        for t in &self.data.tags {
            *c.entry(t.tag.as_str()).or_default() += 1;
        }
        let mut v: Vec<(&str, usize)> = c.into_iter().collect();
        v.sort_by(|a, b| b.1.cmp(&a.1).then(a.0.cmp(b.0)));
        v.into_iter().map(|(t, _)| t.to_string()).collect()
    }

    pub fn set_tags(&mut self, t: &Track, tags: &BTreeSet<String>) {
        self.upsert(t);
        let now = now_ms();
        let have = self.tags_of(&t.id);
        self.data.tags.retain(|x| x.track_id != t.id || tags.contains(&x.tag));
        for tag in tags.difference(&have) {
            self.data.tags.push(BTag { track_id: t.id.clone(), tag: tag.clone(), created_at: now });
        }
        self.save();
    }

    pub fn add_tags(&mut self, ts: &[Track], tags: &[String]) {
        let now = now_ms();
        for t in ts {
            self.upsert(t);
            let have = self.tags_of(&t.id);
            for tag in tags {
                if !have.contains(tag) {
                    self.data.tags.push(BTag { track_id: t.id.clone(), tag: tag.clone(), created_at: now });
                }
            }
        }
        self.save();
    }

    // ------------------------------------------------------------ artisti seguiti

    pub fn is_following(&self, id: &str) -> bool {
        self.data.followed.iter().any(|f| f.id == id)
    }

    pub fn followed(&self) -> &[BFollow] {
        &self.data.followed
    }

    pub fn set_following(&mut self, id: &str, name: &str, thumb: &str, on: bool) {
        self.data.followed.retain(|f| f.id != id);
        if on {
            self.data.followed.push(BFollow {
                id: id.into(),
                name: name.into(),
                thumb_url: (!thumb.is_empty()).then(|| thumb.to_string()),
                followed_at: now_ms(),
            });
        }
        self.save();
    }

    // ------------------------------------------------------------ testi

    pub fn lyrics(&self, id: &str) -> Option<&BLyrics> {
        self.data.lyrics.iter().find(|l| l.track_id == id)
    }

    pub fn put_lyrics(&mut self, entry: BLyrics) {
        match self.data.lyrics.iter_mut().find(|l| l.track_id == entry.track_id) {
            Some(l) => *l = entry,
            None => self.data.lyrics.push(entry),
        }
        self.save();
    }

    /// Sposta il testo sincronizzato (±60 s al massimo); restituisce il valore applicato.
    pub fn set_lyrics_offset(&mut self, id: &str, offset_ms: i64) -> i64 {
        let v = offset_ms.clamp(-crate::lyrics::MAX_OFFSET_MS, crate::lyrics::MAX_OFFSET_MS);
        if let Some(l) = self.data.lyrics.iter_mut().find(|l| l.track_id == id) {
            l.offset_ms = v;
            self.save();
        }
        v
    }

    // ------------------------------------------------------------ ascolti

    pub fn plays(&self) -> &[BPlay] {
        &self.plays
    }

    pub fn is_podcast(&self, id: &str) -> bool {
        self.data.podcasts.contains(id)
    }

    /// Puntate viste nella ricerca o nella pagina di un programma: subito fuori da statistiche e Wrapped.
    pub fn mark_podcasts(&mut self, ids: &[String]) {
        let fresh: Vec<&String> = ids.iter().filter(|id| !self.data.podcasts.contains(*id)).collect();
        if fresh.is_empty() {
            return;
        }
        let fresh: Vec<String> = fresh.into_iter().cloned().collect();
        for id in &fresh {
            self.data.podcasts.insert(id.clone());
        }
        self.save();
        let mut changed = false;
        for p in self.plays.iter_mut().filter(|p| !p.podcast && fresh.contains(&p.track_id)) {
            p.podcast = true;
            changed = true;
        }
        if changed {
            self.rewrite_plays();
        }
    }

    pub fn podcast_shows(&self) -> &[crate::ytmusic::PodcastItem] {
        &self.data.podcast_shows
    }

    pub fn is_followed_show(&self, id: &str) -> bool {
        self.data.podcast_shows.iter().any(|s| s.id == id)
    }

    pub fn toggle_follow_show(&mut self, show: &crate::ytmusic::PodcastItem) -> bool {
        let now = if self.is_followed_show(&show.id) {
            self.data.podcast_shows.retain(|s| s.id != show.id);
            false
        } else {
            self.data.podcast_shows.insert(0, show.clone());
            true
        };
        self.save();
        now
    }

    pub fn saved_episodes(&self) -> Vec<Track> {
        self.data
            .podcast_episodes
            .iter()
            .map(|e| Track {
                id: e.id.clone(),
                title: e.title.clone(),
                artists: e.show.clone(),
                duration: if e.duration_sec > 0 { format_duration(e.duration_sec) } else { String::new() },
                thumbnail: e.thumb.clone(),
                ..Default::default()
            })
            .collect()
    }

    pub fn is_saved_episode(&self, id: &str) -> bool {
        self.data.podcast_episodes.iter().any(|e| e.id == id)
    }

    pub fn toggle_saved_episode(&mut self, t: &Track) -> bool {
        let now = if self.is_saved_episode(&t.id) {
            self.data.podcast_episodes.retain(|e| e.id != t.id);
            false
        } else {
            self.data.podcast_episodes.insert(0, SavedEpisode { id: t.id.clone(), title: t.title.clone(), show: t.artists.clone(), thumb: t.thumbnail.clone(), duration_sec: t.duration_sec() });
            self.data.podcasts.insert(t.id.clone());
            true
        };
        self.save();
        now
    }

    pub fn podcast_position(&self, id: &str) -> u64 {
        self.data.podcast_positions.get(id).copied().unwrap_or(0)
    }

    /// Dove sei arrivato in una puntata (0 = appena iniziata o finita: si toglie).
    pub fn set_podcast_position(&mut self, id: &str, position_ms: u64, duration_ms: u64) {
        let keep = keep_position(position_ms, duration_ms);
        if keep == self.podcast_position(id) {
            return;
        }
        if keep > 0 {
            self.data.podcast_positions.insert(id.to_string(), keep);
        } else {
            self.data.podcast_positions.remove(id);
        }
        // Non cresce senza fine: oltre 200 puntate a metà si dimentica la posizione più bassa.
        if self.data.podcast_positions.len() > 200 {
            if let Some(k) = self.data.podcast_positions.iter().min_by_key(|(_, v)| **v).map(|(k, _)| k.clone()) {
                self.data.podcast_positions.remove(&k);
            }
        }
        self.save();
    }

    /// `id` è una puntata di podcast: lo restano anche gli ascolti già salvati.
    pub fn mark_podcast(&mut self, id: &str) {
        if !self.data.podcasts.insert(id.to_string()) {
            return;
        }
        self.save();
        let mut changed = false;
        for p in self.plays.iter_mut().filter(|p| p.track_id == id && !p.podcast) {
            p.podcast = true;
            changed = true;
        }
        if changed {
            self.rewrite_plays();
        }
    }

    /// Riscrive tutti gli ascolti (file temporaneo e poi rinomina: mai un file a metà).
    fn rewrite_plays(&self) {
        if crate::diag::shots() { return; }
        let mut out = String::new();
        for p in &self.plays {
            out.push_str(&serde_json::to_string(p).unwrap_or_default());
            out.push('\n');
        }
        let tmp = self.plays_path.with_extension("jsonl.tmp");
        if let Err(e) = std::fs::write(&tmp, out).and_then(|_| std::fs::rename(&tmp, &self.plays_path)) {
            crate::diag::log(format!("Ascolti non aggiornati su disco: {e}"));
        }
    }

    pub fn record_play(&mut self, mut p: BPlay) {
        p.podcast |= self.is_podcast(&p.track_id);
        if crate::diag::shots() {
            self.plays.push(p);
            return;
        }
        let line = serde_json::to_string(&p).unwrap_or_default();
        let res = std::fs::OpenOptions::new().create(true).append(true).open(&self.plays_path).and_then(|mut f| writeln!(f, "{line}"));
        if let Err(e) = res {
            crate::diag::log(format!("Ascolto non salvato: {e}"));
        }
        self.plays.push(p);
    }

    pub fn clear_plays(&mut self) {
        self.plays.clear();
        if crate::diag::shots() { return; }
        if let Err(e) = std::fs::write(&self.plays_path, b"") {
            crate::diag::log(format!("Statistiche non azzerate su disco: {e}"));
        }
    }

    // ------------------------------------------------------------ Connect

    /// Impronta di quello che si sincronizza col telefono (playlist e preferiti).
    fn sync_fingerprint(&self) -> u64 {
        use std::hash::{Hash, Hasher};
        let mut h = std::collections::hash_map::DefaultHasher::new();
        for p in &self.data.playlists {
            (&p.uid, &p.name, &p.source, &p.source_url, &p.track_ids, p.updated_at).hash(&mut h);
        }
        for t in self.data.tracks.iter().filter(|t| t.favorite) {
            t.id.hash(&mut h);
        }
        h.finish()
    }

    pub fn sync_gen(&self) -> u64 {
        self.sync_gen
    }

    /// Playlist e preferiti nella forma di Connect, già nei limiti che il telefono accetta.
    /// `v`: versione del protocollo del telefono (dalla 2 anche i tuoi file).
    pub fn sync_snapshot(&self, v: u8) -> crate::connect::proto::Snapshot {
        use crate::connect::proto::{self as p, SPlaylist, Snapshot, WTrack};
        let mut total = 0usize;
        let mut playlists = Vec::new();
        for b in &self.data.playlists {
            if playlists.len() >= p::LIMIT_PLAYLISTS || !p::is_hex(&b.uid, 32) {
                continue;
            }
            let mut seen = HashSet::new();
            let room = p::LIMIT_IDS_PER_PLAYLIST.min(p::LIMIT_IDS_TOTAL - total);
            let ids: Vec<String> = b.track_ids.iter().filter(|id| p::is_sync_id(id, v) && seen.insert(id.as_str())).take(room).cloned().collect();
            total += ids.len();
            let name = p::clean(b.name.trim(), 200);
            playlists.push(SPlaylist {
                uid: b.uid.clone(),
                name: if name.trim().is_empty() { tr("Playlist").into() } else { name },
                src: if matches!(b.source.as_str(), "local" | "youtube" | "spotify") { b.source.clone() } else { "local".into() },
                url: p::safe_url(b.source_url.as_deref().unwrap_or("")),
                ids,
                upd: b.updated_at.clamp(0, p::LIMIT_TIME_MS),
            });
        }
        let favs: Vec<String> = self.data.tracks.iter().filter(|t| t.favorite && p::is_sync_id(&t.id, v)).take(p::LIMIT_TRACKS).map(|t| t.id.clone()).collect();
        let used: HashSet<&str> = playlists.iter().flat_map(|p| p.ids.iter()).chain(favs.iter()).map(String::as_str).collect();
        let tracks = self
            .data
            .tracks
            .iter()
            .filter(|t| used.contains(t.id.as_str()))
            .take(p::LIMIT_TRACKS)
            .map(|t| WTrack {
                id: t.id.clone(),
                title: p::clean(&t.title, 300),
                artists: p::clean(&t.artist, 300),
                dur: t.duration_sec.clamp(0, 24 * 3600) as u32,
                thumb: p::safe_url(if t.low_thumb.is_empty() { &t.high_thumb } else { &t.low_thumb }),
            })
            .collect();
        Snapshot { tracks, playlists, favs }
    }

    /// Applica il risultato di un'unione con il telefono. true se è cambiato qualcosa.
    pub fn apply_sync(&mut self, s: &crate::connect::proto::Snapshot, v: u8) -> bool {
        use crate::connect::proto::{is_hex, is_sync_id};
        let before = self.sync_fingerprint();
        for w in &s.tracks {
            self.upsert(&Track {
                id: w.id.clone(),
                title: w.title.clone(),
                artists: w.artists.clone(),
                duration: if w.dur > 0 { format_duration(w.dur as u64) } else { String::new() },
                thumbnail: w.thumb.clone(),
                ..Default::default()
            });
        }
        let now = now_ms();
        let want: HashSet<&str> = s.favs.iter().map(String::as_str).collect();
        for id in &s.favs {
            if !self.index.contains_key(id) {
                self.upsert(&Track { id: id.clone(), ..Default::default() });
            }
        }
        for t in self.data.tracks.iter_mut() {
            let on = want.contains(t.id.as_str());
            // Solo i brani che la sincronizzazione conosce (ID di YouTube, dalla versione 2 anche
            // i tuoi file) perdono il cuore.
            if t.favorite != on && (on || is_sync_id(&t.id, v)) {
                t.favorite = on;
                t.favorite_at = now;
            }
        }
        // Playlist tolte dall'unione (solo quelle che si sincronizzano, con uid esadecimale).
        let keep: HashSet<&str> = s.playlists.iter().map(|p| p.uid.as_str()).collect();
        let gone: Vec<String> = self.data.playlists.iter().filter(|p| is_hex(&p.uid, 32) && !keep.contains(p.uid.as_str())).map(|p| p.uid.clone()).collect();
        for uid in &gone {
            self.data.playlists.retain(|p| &p.uid != uid);
            self.data.skipped.remove(uid);
            self.data.sorts.remove(uid);
        }
        for sp in &s.playlists {
            match self.data.playlists.iter_mut().find(|p| p.uid == sp.uid) {
                Some(p) => {
                    // Gli elementi che non si sincronizzano (non ID di YouTube) restano in fondo.
                    let ids = keep_local_items(&p.track_ids, &sp.ids, v);
                    if p.name != sp.name || p.track_ids != ids {
                        p.name = sp.name.clone();
                        p.track_ids = ids;
                        p.updated_at = p.updated_at.max(sp.upd);
                    }
                    if p.source_url.is_none() && !sp.url.is_empty() {
                        p.source_url = Some(sp.url.clone());
                    }
                }
                None => self.data.playlists.push(BPlaylist {
                    uid: sp.uid.clone(),
                    name: sp.name.clone(),
                    source: sp.src.clone(),
                    source_url: (!sp.url.is_empty()).then(|| sp.url.clone()),
                    created_at: now,
                    updated_at: sp.upd,
                    track_ids: sp.ids.clone(),
                }),
            }
        }
        let changed = self.sync_fingerprint() != before;
        self.save();
        changed
    }

    // ------------------------------------------------------------ backup

    pub fn snapshot(&self, app_version: &str) -> BackupSnapshot {
        BackupSnapshot {
            format: backup::FORMAT.into(),
            version: backup::VERSION,
            app_version: app_version.into(),
            exported_at: now_ms(),
            tracks: self.data.tracks.clone(),
            playlists: self.data.playlists.clone(),
            tags: self.data.tags.clone(),
            plays: self.plays.clone(),
            lyrics: self.data.lyrics.clone(),
            followed: self.data.followed.clone(),
        }
    }

    pub fn apply(&mut self, plan: ImportPlan) {
        for t in plan.new_tracks {
            if !self.index.contains_key(&t.id) {
                self.index.insert(t.id.clone(), self.data.tracks.len());
                self.data.tracks.push(t);
            }
        }
        for h in plan.hearts {
            if let Some(&i) = self.index.get(&h.id) {
                self.data.tracks[i].favorite = true;
                self.data.tracks[i].favorite_at = h.favorite_at;
            }
        }
        for (id, at) in plan.last_played {
            if let Some(&i) = self.index.get(&id) {
                let b = &mut self.data.tracks[i];
                b.last_played_at = b.last_played_at.max(at);
            }
        }
        for mut p in plan.new_playlists {
            if p.uid.trim().is_empty() || self.playlist(&p.uid).is_some() {
                p.uid = new_uid();
            }
            self.data.playlists.push(p);
        }
        for (uid, ids) in plan.appends {
            if let Some(p) = self.playlist_mut(&uid) {
                for id in ids {
                    if !p.track_ids.contains(&id) {
                        p.track_ids.push(id);
                    }
                }
                p.updated_at = now_ms();
            }
        }
        self.data.tags.extend(plan.tags);
        self.data.lyrics.extend(plan.lyrics);
        self.data.followed.extend(plan.follows);
        self.save();
        for p in plan.plays {
            self.record_play(p);
        }
    }
}

/// Brani della playlist dopo l'unione: [merged] dà gli ID di YouTube; gli altri elementi (file
/// locali, che non si sincronizzano) restano dopo lo stesso brano di prima, o in fondo se quel
/// brano non c'è più. Se gli ID di YouTube non cambiano, la playlist resta identica.
pub(crate) fn keep_local_items(old: &[String], merged: &[String], v: u8) -> Vec<String> {
    let is_video_id = |id: &str| crate::connect::proto::is_sync_id(id, v);
    let vids: Vec<&String> = old.iter().filter(|id| is_video_id(id)).collect();
    if vids.len() == merged.len() && vids.iter().zip(merged).all(|(a, b)| *a == b) {
        return old.to_vec();
    }
    let mut head: Vec<String> = Vec::new();
    let mut after: Vec<(String, Vec<String>)> = Vec::new();
    let mut prev: Option<String> = None;
    for id in old {
        if is_video_id(id) {
            prev = Some(id.clone());
        } else if let Some(p) = &prev {
            match after.iter_mut().find(|(k, _)| k == p) {
                Some((_, v)) => v.push(id.clone()),
                None => after.push((p.clone(), vec![id.clone()])),
            }
        } else {
            head.push(id.clone());
        }
    }
    let mut out = head;
    for id in merged {
        out.push(id.clone());
        if let Some(i) = after.iter().position(|(k, _)| k == id) {
            out.extend(after.remove(i).1);
        }
    }
    for (_, v) in after {
        out.extend(v);
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn tr(id: &str) -> Track {
        Track { id: id.into(), title: format!("T{id}"), artists: "A".into(), duration: "3:00".into(), thumbnail: "https://i.ytimg.com/vi/x/mqdefault.jpg".into(), ..Default::default() }
    }

    fn tmpdir(name: &str) -> PathBuf {
        let d = std::env::temp_dir().join(format!("hybris-test-{name}-{}", fastrand::u64(..)));
        std::fs::create_dir_all(&d).unwrap();
        d
    }

    #[test]
    fn remember_thousand_tracks_once_and_skip_unchanged() {
        let dir = tmpdir("bulk");
        let tracks: Vec<_> = (0..1000).map(|i| tr(&i.to_string())).collect();
        let mut lib = Library::open(&dir);
        assert!(lib.remember_many(&tracks));
        assert!(!lib.remember_many(&tracks));
        assert_eq!(Library::open(&dir).data.tracks.len(), 1000);
        std::fs::remove_dir_all(dir).unwrap();
    }

    #[test]
    fn local_files_stay_where_they_were_after_a_sync() {
        let s = |v: &[&str]| v.iter().map(|x| x.to_string()).collect::<Vec<_>>();
        let (a, b, c) = ("aaaaaaaaaaa", "bbbbbbbbbbb", "ccccccccccc");
        let old = s(&["C:/f0.mp3", a, "C:/f1.mp3", b]);
        assert_eq!(keep_local_items(&old, &s(&[a, b]), 1), old);
        assert_eq!(keep_local_items(&old, &s(&[b, a, c]), 1), s(&["C:/f0.mp3", b, a, "C:/f1.mp3", c]));
        assert_eq!(keep_local_items(&old, &s(&[b]), 1), s(&["C:/f0.mp3", b, "C:/f1.mp3"]));
        assert_eq!(keep_local_items(&[], &s(&[a]), 1), s(&[a]));
    }

    #[test]
    fn personal_files_sync_only_from_version_2() {
        use crate::connect::proto::check_snapshot;
        let dir = tmpdir("sync-local");
        let mut lib = Library::open(&dir);
        let yt = "aaaaaaaaaaa".to_string();
        let mine = "local-4f92bbe82ecdce41".to_string();
        let uid = lib.create_playlist("Mista", "local", None, &[tr(&yt), tr(&mine)]);
        lib.set_favorite(&tr(&mine), true);
        let v1 = lib.sync_snapshot(1);
        assert_eq!(v1.playlists[0].ids, vec![yt.clone()]);
        assert!(v1.favs.is_empty());
        let v2 = lib.sync_snapshot(2);
        assert!(check_snapshot(&v2, 2).is_ok());
        assert_eq!(v2.playlists[0].ids, vec![yt.clone(), mine.clone()]);
        assert_eq!(v2.favs, vec![mine.clone()]);
        // Con un telefono alla versione 1 il tuo file resta (non sincronizzato) e tiene il cuore.
        assert!(!lib.apply_sync(&v1, 1));
        assert!(lib.is_favorite(&mine));
        assert_eq!(lib.playlist(&uid).unwrap().track_ids, vec![yt.clone(), mine.clone()]);
        // Con la versione 2 il telefono può spostarlo e togliergli il cuore.
        let mut s = v2.clone();
        s.playlists[0].ids = vec![mine.clone(), yt.clone()];
        s.favs.clear();
        assert!(lib.apply_sync(&s, 2));
        assert_eq!(lib.playlist(&uid).unwrap().track_ids, vec![mine.clone(), yt.clone()]);
        assert!(!lib.is_favorite(&mine));
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn connect_snapshot_round_trip() {
        use crate::connect::proto::{SPlaylist, WTrack, check_snapshot};
        let dir = tmpdir("sync");
        let mut lib = Library::open(&dir);
        let g0 = lib.sync_gen();
        let id = |c: char| format!("{c}{}", "x".repeat(10));
        let uid = lib.create_playlist("Corsa", "local", None, &[tr(&id('a')), tr(&id('b')), tr("locale")]);
        lib.set_favorite(&tr(&id('b')), true);
        assert!(lib.sync_gen() > g0, "playlist e cuori cambiano la generazione");
        let g1 = lib.sync_gen();
        lib.mark_played(&tr(&id('a')), 9);
        assert_eq!(lib.sync_gen(), g1, "un ascolto non fa risincronizzare");
        let snap = lib.sync_snapshot(1);
        assert!(check_snapshot(&snap, 1).is_ok(), "il telefono accetta quello che il PC manda");
        assert_eq!(snap.playlists[0].ids, vec![id('a'), id('b')], "solo ID di YouTube");
        assert_eq!(snap.favs, vec![id('b')]);
        assert!(!lib.apply_sync(&snap, 1), "riapplicare la propria libreria non cambia niente");
        assert_eq!(lib.sync_gen(), g1);
        // Dal telefono: playlist rinominata con un brano in piu, nuova playlist, cuore spostato.
        let mut s2 = snap.clone();
        s2.playlists[0].name = "Corsa lunga".into();
        s2.playlists[0].ids.push(id('c'));
        s2.tracks.push(WTrack { id: id('c'), title: "Nuovo".into(), artists: "B".into(), dur: 200, thumb: String::new() });
        s2.playlists.push(SPlaylist { uid: "f".repeat(32), name: "Dal telefono".into(), src: "local".into(), url: String::new(), ids: vec![id('c')], upd: 5 });
        s2.favs = vec![id('c')];
        assert!(lib.apply_sync(&s2, 1));
        assert_eq!(lib.playlist(&uid).unwrap().name, "Corsa lunga");
        assert_eq!(lib.playlist(&uid).unwrap().track_ids, vec![id('a'), id('b'), "locale".to_string(), id('c')], "l'elemento non sincronizzato resta al suo posto");
        assert_eq!(lib.track(&id('c')).unwrap().title, "Nuovo");
        assert!(lib.is_favorite(&id('c')) && !lib.is_favorite(&id('b')));
        assert_eq!(lib.playlists().len(), 2);
        // Playlist cancellata dall'unione.
        let mut s3 = lib.sync_snapshot(1);
        s3.playlists.retain(|p| p.uid != uid);
        assert!(lib.apply_sync(&s3, 1));
        assert!(lib.playlist(&uid).is_none());
        let _ = std::fs::remove_dir_all(dir);
    }

    #[test]
    fn podcast_episodes_are_remembered_also_in_older_plays() {
        let dir = tmpdir("podcast");
        let mut lib = Library::open(&dir);
        let play = |id: &str| BPlay {
            track_id: id.into(),
            title: "T".into(),
            artist: "A".into(),
            primary_artist: "A".into(),
            thumb_url: String::new(),
            started_at: 5,
            listened_ms: 600_000,
            duration_ms: 1_200_000,
            completed: false,
            skipped: false,
            source: String::new(),
            recommended: false,
            podcast: false,
        };
        lib.record_play(play("song"));
        lib.record_play(play("ep"));
        lib.mark_podcast("ep");
        lib.mark_podcast("ep");
        lib.record_play(play("ep"));
        drop(lib);
        let lib = Library::open(&dir);
        assert!(lib.is_podcast("ep") && !lib.is_podcast("song"));
        let got: Vec<_> = lib.plays().iter().map(|p| (p.track_id.as_str(), p.podcast)).collect();
        assert_eq!(got, [("song", false), ("ep", true), ("ep", true)]);
        assert!(!dir.join("plays.jsonl.tmp").exists());
        // Un brano normale non scrive il campo: il file resta come prima.
        let raw = std::fs::read_to_string(dir.join("plays.jsonl")).unwrap();
        assert_eq!(raw.matches("podcast").count(), 2);
    }

    #[test]
    fn playlists_favorites_tags_persist() {
        let dir = tmpdir("lib");
        let mut lib = Library::open(&dir);
        let uid = lib.create_playlist(" Corsa ", "local", None, &[tr("a"), tr("b"), tr("a")]);
        assert_eq!(lib.playlists()[0].count, 2);
        assert_eq!(lib.add_to_playlist(&uid, &[tr("b"), tr("c")]), 1);
        let removed = lib.remove_from_playlist(&uid, &["a".to_string(), "c".to_string()]);
        assert_eq!(lib.playlist_tracks(&uid).iter().map(|t| t.id.as_str()).collect::<Vec<_>>(), ["b"]);
        lib.restore_in_playlist(&uid, &removed);
        assert_eq!(lib.playlist_tracks(&uid).iter().map(|t| t.id.as_str()).collect::<Vec<_>>(), ["a", "b", "c"]);
        lib.move_in_playlist(&uid, 2, 0);
        lib.set_favorite(&tr("b"), true);
        lib.set_tags(&tr("b"), &["corsa".to_string(), "chill".to_string()].into_iter().collect());
        lib.set_tags(&tr("b"), &["corsa".to_string()].into_iter().collect());
        lib.mark_played(&tr("c"), 5);
        lib.record_play(BPlay {
            track_id: "c".into(),
            title: "Tc".into(),
            artist: "A".into(),
            primary_artist: "A".into(),
            thumb_url: String::new(),
            started_at: 5,
            listened_ms: 40_000,
            duration_ms: 180_000,
            completed: false,
            skipped: false,
            source: "Prova".into(),
            recommended: false,
            podcast: false,
        });
        drop(lib);
        let lib = Library::open(&dir);
        assert_eq!(lib.playlists()[0].name, "Corsa");
        assert_eq!(lib.playlist_tracks(&uid).iter().map(|t| t.id.as_str()).collect::<Vec<_>>(), ["c", "a", "b"]);
        assert!(lib.is_favorite("b") && !lib.is_favorite("a"));
        assert_eq!(lib.favorites().len(), 1);
        assert_eq!(lib.tags_of("b").into_iter().collect::<Vec<_>>(), ["corsa"]);
        assert_eq!(lib.recent(10)[0].id, "c");
        assert_eq!(lib.plays().len(), 1);
        assert_eq!(lib.track("a").unwrap().duration, "3:00");
        // Backup di se stessi: niente da importare; in un'altra libreria arriva tutto.
        let snap = lib.snapshot("0.02(alpha)");
        assert!(backup::plan(&snap, &snap).is_empty());
        let mut other = Library::open(&tmpdir("lib2"));
        let p = backup::plan(&other.snapshot("x"), &snap);
        assert_eq!(p.describe(), "1 playlist nuova, 1 tag, 1 ascolto");
        other.apply(p);
        assert!(other.is_favorite("b"), "i brani nuovi arrivano col loro cuore");
        assert_eq!(other.playlists()[0].count, 3);
        assert!(backup::plan(&other.snapshot("x"), &snap).is_empty(), "reimportare non cambia niente");
        let _ = std::fs::remove_dir_all(dir);
    }
}
