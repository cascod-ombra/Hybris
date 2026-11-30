//! Client InnerTube (come InnerTubeClient.kt + YouTubeMusicClient.search): richieste POST JSON
//! ai server di YouTube con i parametri della configurazione attiva.

use std::collections::HashMap;
use std::sync::{Arc, Mutex};
use std::time::{Duration, Instant};

use serde_json::{Map, Value, json};

use crate::config::{ClientConfig, ConfigRepository, Role};

#[derive(Debug)]
pub enum ItError {
    /// 429: YouTube chiede una verifica anti-bot.
    BotCheck,
    Http(u16),
    Network(String),
    Parse,
}

impl ItError {
    pub fn is_4xx(&self) -> bool {
        matches!(self, ItError::Http(c) if (400..500).contains(c))
    }
}

impl std::fmt::Display for ItError {
    fn fmt(&self, f: &mut std::fmt::Formatter<'_>) -> std::fmt::Result {
        match self {
            ItError::BotCheck => write!(f, "YouTube chiede una verifica (429)"),
            ItError::Http(c) => write!(f, "HTTP {c}"),
            ItError::Network(e) => write!(f, "rete: {e}"),
            ItError::Parse => write!(f, "risposta non leggibile"),
        }
    }
}

const VISITOR_TTL: Duration = Duration::from_secs(12 * 3600);
const SONGS_PARAMS: &str = "EgWKAQIIAWoMEA4QChADEAQQCRAF";

fn client_id_for(c: &ClientConfig) -> String {
    if !c.client_id.is_empty() {
        return c.client_id.clone();
    }
    match c.client_name.as_str() {
        "WEB" => "1",
        "ANDROID" => "3",
        "IOS" => "5",
        "WEB_REMIX" => "67",
        "ANDROID_VR" => "28",
        "VISIONOS" => "101",
        _ => "",
    }
    .to_string()
}

pub fn http_agent() -> ureq::Agent {
    ureq::Agent::config_builder()
        .http_status_as_error(false)
        // Schannel di Windows: niente certificati da aggiornare nell'app.
        .tls_config(ureq::tls::TlsConfig::builder().provider(ureq::tls::TlsProvider::NativeTls).root_certs(ureq::tls::RootCerts::PlatformVerifier).build())
        .timeout_global(Some(Duration::from_secs(20)))
        .timeout_connect(Some(Duration::from_secs(15)))
        .build()
        .into()
}

#[derive(Clone, Debug)]
pub struct AudioFormat {
    pub itag: i64,
    pub url: String,
    pub mime_type: String,
    pub bitrate: i64,
    pub average_bitrate: i64,
    pub content_length: u64,
    pub is_default_track: bool,
    pub is_drc: bool,
    /// Volume percepito del brano rispetto al riferimento di YouTube (dB, negativo = più basso).
    /// Serve alla normalizzazione; None se la risposta non lo dice.
    pub loudness_db: Option<f32>,
}

impl AudioFormat {
    pub fn is_opus(&self) -> bool {
        self.mime_type.starts_with("audio/webm")
    }
    pub fn kbps(&self) -> i64 {
        let b = if self.average_bitrate > 0 { self.average_bitrate } else { self.bitrate };
        (b / 1000).max(1)
    }
}

#[derive(Debug)]
pub struct PlayerResponse {
    pub status: String,
    pub reason: Option<String>,
    pub formats: Vec<AudioFormat>,
    pub expires_in_seconds: u64,
    pub length_seconds: u64,
}

#[derive(Clone, Debug, Default)]
pub struct SearchItem {
    pub video_id: String,
    pub title: String,
    pub artists: String,
    pub duration: String,
    pub thumbnail: Option<String>,
}

pub struct InnerTube {
    pub http: ureq::Agent,
    pub config: Arc<ConfigRepository>,
    visitors: Mutex<HashMap<String, (String, Instant)>>,
}

fn s(v: &Value) -> Option<&str> {
    v.as_str()
}

fn num(v: &Value) -> i64 {
    v.as_i64().or_else(|| v.as_str().and_then(|x| x.parse().ok())).unwrap_or(0)
}

impl InnerTube {
    pub fn new(http: ureq::Agent, config: Arc<ConfigRepository>) -> Self {
        InnerTube { http, config, visitors: Mutex::new(HashMap::new()) }
    }

    fn client_fields(&self, c: &ClientConfig, visitor: Option<&str>) -> Value {
        let mut m = Map::new();
        m.insert("clientName".into(), json!(c.client_name));
        m.insert("clientVersion".into(), json!(c.client_version));
        m.insert("hl".into(), json!("it"));
        m.insert("gl".into(), json!("IT"));
        // Un file remoto senza contesto (formato della 1.03) usa i dati del dispositivo integrati.
        let builtin;
        let ctx = if c.context.is_empty() {
            builtin = crate::config::defaults::players().into_iter().find(|d| d.client_name == c.client_name);
            builtin.as_ref().map(|d| &d.context)
        } else {
            Some(&c.context)
        };
        for (k, v) in ctx.into_iter().flatten() {
            m.insert(k.clone(), v.clone());
        }
        if let Some(v) = visitor {
            m.insert("visitorData".into(), json!(v));
        }
        Value::Object(m)
    }

    fn post(&self, c: &ClientConfig, endpoint: &str, body: &Value, extra_query: &str) -> Result<Value, ItError> {
        let mut url = format!("{}{}?prettyPrint=false", c.base_url, endpoint);
        if !c.api_key.is_empty() {
            url.push_str("&key=");
            url.push_str(&c.api_key);
        }
        url.push_str(extra_query);
        let is_music = c.client_name == "WEB_REMIX";
        let mut req = self
            .http
            .post(&url)
            .header("Content-Type", "application/json")
            .header("User-Agent", &c.user_agent)
            .header("X-Goog-Api-Format-Version", "2")
            .header("X-YouTube-Client-Version", &c.client_version);
        let id = client_id_for(c);
        if !id.is_empty() {
            req = req.header("X-YouTube-Client-Name", &id);
        }
        if is_music {
            req = req.header("Origin", "https://music.youtube.com").header("Referer", "https://music.youtube.com/");
        }
        let mut resp = req.send(body.to_string()).map_err(|e| ItError::Network(e.to_string()))?;
        let code = resp.status().as_u16();
        if code == 429 {
            return Err(ItError::BotCheck);
        }
        if !(200..300).contains(&code) {
            if is_music && (400..500).contains(&code) {
                self.config.report_failure(Role::Music, endpoint);
            }
            return Err(ItError::Http(code));
        }
        let text = resp.body_mut().with_config().limit(16 * 1024 * 1024).read_to_string().map_err(|e| ItError::Network(e.to_string()))?;
        let v: Value = serde_json::from_str(&text).map_err(|_| ItError::Parse)?;
        if is_music {
            self.config.report_success(Role::Music);
        }
        Ok(v)
    }

    /// visitorData per client, tenuto 12 ore (come su Android).
    fn visitor(&self, c: &ClientConfig) -> Option<String> {
        if let Some((v, at)) = self.visitors.lock().unwrap().get(&c.client_name) {
            if at.elapsed() < VISITOR_TTL && !v.is_empty() {
                return Some(v.clone());
            }
        }
        let body = json!({"context": {"client": self.client_fields(c, None)}});
        let v = self.post(c, "visitor_id", &body, "").ok()?;
        let data = v.pointer("/responseContext/visitorData").and_then(s)?.to_string();
        self.visitors.lock().unwrap().insert(c.client_name.clone(), (data.clone(), Instant::now()));
        Some(data)
    }

    pub fn invalidate_visitor(&self, client_name: &str) {
        self.visitors.lock().unwrap().remove(client_name);
    }

    pub fn player(&self, video_id: &str, c: &ClientConfig) -> Result<PlayerResponse, ItError> {
        let visitor = self.visitor(c);
        let body = json!({
            "context": {"client": self.client_fields(c, visitor.as_deref())},
            "videoId": video_id,
            "contentCheckOk": true,
            "racyCheckOk": true,
        });
        const ALPHA: &[u8] = b"ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-_";
        let t: String = (0..12).map(|_| ALPHA[fastrand::usize(..ALPHA.len())] as char).collect();
        let v = self.post(c, "player", &body, &format!("&t={t}&id={video_id}"))?;
        Ok(parse_player(&v))
    }

    /// Richiesta al client di YouTube Music (WEB_REMIX) con i campi di `extra` nel corpo.
    pub fn music(&self, endpoint: &str, extra: Value) -> Result<Value, ItError> {
        self.music_as(endpoint, extra, None)
    }

    /// Come [`music`], rimandando il visitorData di una risposta precedente: le pagine successive
    /// di una playlist senza di esso tornano uguali alla prima.
    pub fn music_as(&self, endpoint: &str, extra: Value, visitor: Option<&str>) -> Result<Value, ItError> {
        let c = self.config.current().music.clone();
        let mut body = json!({"context": {"client": self.client_fields(&c, visitor)}});
        if let (Some(b), Value::Object(e)) = (body.as_object_mut(), extra) {
            b.extend(e);
        }
        self.post(&c, endpoint, &body, "")
    }

    pub fn search_songs(&self, query: &str) -> Result<Vec<SearchItem>, ItError> {
        let c = self.config.current().music.clone();
        let body = json!({"context": {"client": self.client_fields(&c, None)}, "query": query, "params": SONGS_PARAMS});
        let v = self.post(&c, "search", &body, "")?;
        Ok(parse_search(&v))
    }
}

pub fn parse_player(v: &Value) -> PlayerResponse {
    let status = v.pointer("/playabilityStatus/status").and_then(s).unwrap_or("UNKNOWN").to_string();
    let reason = v.pointer("/playabilityStatus/reason").and_then(s).map(str::to_string);
    let loud = |x: Option<&Value>| x.and_then(Value::as_f64).filter(|d| d.is_finite() && d.abs() < 60.0).map(|d| d as f32);
    let player_loudness = loud(v.pointer("/playerConfig/audioConfig/loudnessDb"));
    let formats = v
        .pointer("/streamingData/adaptiveFormats")
        .and_then(Value::as_array)
        .map(|a| {
            a.iter()
                .filter_map(|f| {
                    let mime = f.get("mimeType").and_then(s)?;
                    if !mime.starts_with("audio/") {
                        return None;
                    }
                    let url = f.get("url").and_then(s)?;
                    Some(AudioFormat {
                        itag: num(&f["itag"]),
                        url: url.to_string(),
                        mime_type: mime.to_string(),
                        bitrate: num(&f["bitrate"]),
                        average_bitrate: num(&f["averageBitrate"]),
                        content_length: num(&f["contentLength"]).max(0) as u64,
                        is_default_track: f.pointer("/audioTrack/audioIsDefault").and_then(Value::as_bool).unwrap_or(true),
                        is_drc: f.get("isDrc").and_then(Value::as_bool).unwrap_or(false),
                        loudness_db: loud(f.get("loudnessDb")).or(player_loudness),
                    })
                })
                .collect()
        })
        .unwrap_or_default();
    PlayerResponse {
        status,
        reason,
        formats,
        expires_in_seconds: num(&v.pointer("/streamingData/expiresInSeconds").cloned().unwrap_or(Value::Null)).max(0) as u64,
        length_seconds: num(&v.pointer("/videoDetails/lengthSeconds").cloned().unwrap_or(Value::Null)).max(0) as u64,
    }
}

fn runs(v: &Value) -> Vec<&Value> {
    v.get("runs").and_then(Value::as_array).map(|a| a.iter().collect()).unwrap_or_default()
}

static DURATION: std::sync::LazyLock<regex_lite::Regex> =
    std::sync::LazyLock::new(|| regex_lite::Regex::new(r"^(\d{1,2}:)?\d{1,2}:\d{2}$").unwrap());

fn looks_like_duration(t: &str) -> bool {
    DURATION.is_match(t)
}

const TYPE_WORDS: [&str; 4] = ["Brano", "Video", "Episodio", "Song"];

pub fn parse_search(v: &Value) -> Vec<SearchItem> {
    let sections = v
        .pointer("/contents/tabbedSearchResultsRenderer/tabs/0/tabRenderer/content/sectionListRenderer/contents")
        .and_then(Value::as_array)
        .cloned()
        .unwrap_or_default();
    let mut out = Vec::new();
    for sec in &sections {
        let shelf = sec.get("musicShelfRenderer").or_else(|| sec.get("itemSectionRenderer")).or_else(|| sec.get("musicCardShelfRenderer"));
        let Some(items) = shelf.and_then(|x| x.get("contents")).and_then(Value::as_array) else { continue };
        for it in items {
            let Some(r) = it.get("musicResponsiveListItemRenderer") else { continue };
            if let Some(item) = parse_item(r) {
                out.push(item);
            }
        }
    }
    out
}

fn parse_item(r: &Value) -> Option<SearchItem> {
    let col = |i: usize| r.pointer(&format!("/flexColumns/{i}/musicResponsiveListItemFlexColumnRenderer/text"));
    let title_runs = col(0).map(runs).unwrap_or_default();
    let title = title_runs.first().and_then(|r| r.get("text")).and_then(s)?.to_string();
    let video_id = r
        .pointer("/playlistItemData/videoId")
        .and_then(s)
        .or_else(|| title_runs.first().and_then(|r| r.pointer("/navigationEndpoint/watchEndpoint/videoId")).and_then(s))?
        .to_string();
    let sub = col(1).map(runs).unwrap_or_default();
    let artist_runs: Vec<&str> = sub
        .iter()
        .filter(|r| {
            r.pointer("/navigationEndpoint/browseEndpoint/browseEndpointContextSupportedConfigs/browseEndpointContextMusicConfig/pageType")
                .and_then(s)
                == Some("MUSIC_PAGE_TYPE_ARTIST")
        })
        .filter_map(|r| r.get("text").and_then(s))
        .collect();
    let joined: String = sub.iter().filter_map(|r| r.get("text").and_then(s)).collect();
    let fields: Vec<&str> = joined.split(" • ").map(str::trim).filter(|x| !x.is_empty()).collect();
    let artists = if !artist_runs.is_empty() {
        artist_runs.join(", ")
    } else {
        fields.iter().find(|f| !TYPE_WORDS.contains(f) && !looks_like_duration(f)).map(|x| x.to_string()).unwrap_or_default()
    };
    let fixed: String = r
        .pointer("/fixedColumns/0/musicResponsiveListItemFixedColumnRenderer/text")
        .map(runs)
        .unwrap_or_default()
        .iter()
        .filter_map(|r| r.get("text").and_then(s))
        .collect();
    let duration = if looks_like_duration(&fixed) {
        fixed
    } else {
        fields.iter().find(|f| looks_like_duration(f)).map(|x| x.to_string()).unwrap_or_default()
    };
    let thumbnail = r
        .pointer("/thumbnail/musicThumbnailRenderer/thumbnail/thumbnails")
        .and_then(Value::as_array)
        .and_then(|a| a.iter().min_by_key(|t| (num(&t["width"]) - 226).abs()))
        .and_then(|t| t.get("url").and_then(s))
        .map(str::to_string);
    Some(SearchItem { video_id, title, artists, duration, thumbnail })
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn parses_player_audio_only_with_url() {
        let v = json!({
            "playabilityStatus": {"status": "OK"},
            "streamingData": {"expiresInSeconds": "21540", "adaptiveFormats": [
                {"itag": 251, "mimeType": "audio/webm; codecs=\"opus\"", "bitrate": 140000, "averageBitrate": 130000, "contentLength": "3000000", "url": "https://x/a"},
                {"itag": 140, "mimeType": "audio/mp4; codecs=\"mp4a.40.2\"", "bitrate": 130000, "url": "https://x/b", "isDrc": true},
                {"itag": 18, "mimeType": "video/mp4", "url": "https://x/v"},
                {"itag": 250, "mimeType": "audio/webm; codecs=\"opus\"", "signatureCipher": "s=..."}
            ]},
            "videoDetails": {"lengthSeconds": "215"}
        });
        let p = parse_player(&v);
        assert_eq!(p.status, "OK");
        assert_eq!(p.formats.len(), 2);
        assert_eq!(p.formats[0].kbps(), 130);
        assert!(p.formats[0].is_opus());
        assert!(p.formats[1].is_drc);
        assert_eq!(p.expires_in_seconds, 21540);
        assert_eq!(p.length_seconds, 215);
        assert_eq!(parse_player(&json!({})).status, "UNKNOWN");
    }

    #[test]
    fn parses_search_item() {
        let item = json!({"musicResponsiveListItemRenderer": {
            "flexColumns": [
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [{"text": "Titolo", "navigationEndpoint": {"watchEndpoint": {"videoId": "abc123def45"}}}]}}},
                {"musicResponsiveListItemFlexColumnRenderer": {"text": {"runs": [
                    {"text": "Brano"}, {"text": " • "},
                    {"text": "Artista", "navigationEndpoint": {"browseEndpoint": {"browseEndpointContextSupportedConfigs": {"browseEndpointContextMusicConfig": {"pageType": "MUSIC_PAGE_TYPE_ARTIST"}}}}},
                    {"text": " • "}, {"text": "Album"}, {"text": " • "}, {"text": "3:25"}
                ]}}}
            ],
            "thumbnail": {"musicThumbnailRenderer": {"thumbnail": {"thumbnails": [{"url": "s", "width": 60}, {"url": "m", "width": 226}, {"url": "l", "width": 544}]}}}
        }});
        let v = json!({"contents": {"tabbedSearchResultsRenderer": {"tabs": [{"tabRenderer": {"content": {"sectionListRenderer": {"contents": [{"musicShelfRenderer": {"contents": [item, {"other": 1}]}}]}}}}]}}});
        let r = parse_search(&v);
        assert_eq!(r.len(), 1);
        assert_eq!(r[0].video_id, "abc123def45");
        assert_eq!(r[0].artists, "Artista");
        assert_eq!(r[0].duration, "3:25");
        assert_eq!(r[0].thumbnail.as_deref(), Some("m"));
        assert!(parse_search(&json!({})).is_empty());
    }
}
