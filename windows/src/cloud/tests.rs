//! Test con risposte simulate di Lemon Squeezy, Microsoft e Graph (nessun account vero).

use std::sync::Mutex;
use std::sync::atomic::AtomicBool;

use super::file::{self, Device, Parts, Prefs};
use super::license::{self, LicErr};
use super::onedrive::{self, OdErr};
use super::state::{CloudState, Lic};
use super::*;
use crate::backup::{self, BPlay, BPlaylist, BTrack, BackupSnapshot};
use crate::timeutil::Date;

/// Trasporto finto: per ogni chiamata la prima regola con l'URL che contiene il pezzo indicato.
#[derive(Default)]
struct Mock {
    rules: Mutex<Vec<(String, Result<Resp, NetErr>)>>,
    calls: Mutex<Vec<(String, String, Option<String>)>>,
}

impl Mock {
    fn on(self, part: &str, status: u16, body: &str) -> Self {
        self.rules.lock().unwrap().push((part.into(), Ok(Resp { status, body: body.as_bytes().to_vec() })));
        self
    }
    fn offline(self, part: &str) -> Self {
        self.rules.lock().unwrap().push((part.into(), Err(NetErr("dns".into()))));
        self
    }
    fn calls(&self) -> Vec<(String, String, Option<String>)> {
        self.calls.lock().unwrap().clone()
    }
}

impl Http for Mock {
    fn send(&self, url: &str, method: Method<'_>, bearer: Option<&str>) -> Result<Resp, NetErr> {
        let body = match method {
            Method::Get => String::new(),
            Method::PostForm(f) => f.iter().map(|(k, v)| format!("{k}={v}")).collect::<Vec<_>>().join("&"),
            Method::Put(b) | Method::PostJson(b) => String::from_utf8_lossy(b).into_owned(),
            Method::Delete => "DELETE".into(),
        };
        self.calls.lock().unwrap().push((url.into(), body, bearer.map(str::to_string)));
        let mut rules = self.rules.lock().unwrap();
        let i = rules.iter().position(|(p, _)| url.contains(p.as_str())).unwrap_or_else(|| panic!("nessuna risposta per {url}"));
        rules.remove(i).1
    }
}

fn ids() -> Ids {
    Ids { ms_client_id: "client-123".into(), ls_store_id: 11, ls_product_id: 22, ls_variant_id: 33 }
}

fn ls_ok(op: &str, store: u64, product: u64, variant: u64) -> String {
    let flag = match op {
        "activate" => "\"activated\": true",
        "validate" => "\"valid\": true",
        _ => "\"deactivated\": true",
    };
    format!(
        r#"{{ {flag}, "error": null, "license_key": {{"id": 1, "status": "active", "activation_limit": 2, "activation_usage": 1}},
            "instance": {{"id": "inst-1", "name": "Hybris Windows"}},
            "meta": {{"store_id": {store}, "order_id": 9, "product_id": {product}, "product_name": "Backup OneDrive", "variant_id": {variant}, "customer_email": "x@example.com"}} }}"#
    )
}

// ------------------------------------------------------------------ licenza

#[test]
fn valid_code_activates() {
    let m = Mock::default().on("/activate", 200, &ls_ok("activate", 11, 22, 33));
    let a = license::activate(&m, &ids(), "  ABCD-1234  ", "Hybris Windows").unwrap();
    assert_eq!(a.instance_id, "inst-1");
    let c = m.calls();
    assert_eq!(c.len(), 1);
    assert_eq!(c[0].0, "https://api.lemonsqueezy.com/v1/licenses/activate");
    assert_eq!(c[0].1, "license_key=ABCD-1234&instance_name=Hybris Windows", "chiave senza spazi ai bordi");
}

#[test]
fn wrong_code_is_invalid_not_network() {
    let m = Mock::default().on("/activate", 404, r#"{"activated": false, "error": "license_key not found.", "license_key": null, "instance": null, "meta": null}"#);
    let e = license::activate(&m, &ids(), "WRONG", "Hybris Windows").unwrap_err();
    assert!(matches!(e, LicErr::Invalid(_)), "{e:?}");
    assert!(!e.transient());
    assert!(e.message().contains("Codice non valido"));
}

#[test]
fn network_loss_is_network_error() {
    let m = Mock::default().offline("/activate");
    let e = license::activate(&m, &ids(), "ABCD", "Hybris Windows").unwrap_err();
    assert!(matches!(e, LicErr::Network(_)));
    assert!(e.transient());
    assert!(e.message().contains("Nessuna connessione"));
    assert!(!e.message().contains("non valido"));
}

#[test]
fn server_errors_are_not_invalid_codes() {
    for (status, body) in [(500, "oops"), (429, r#"{"error":"Too many"}"#), (502, "<html>"), (200, "non json")] {
        let m = Mock::default().on("/activate", status, body);
        let e = license::activate(&m, &ids(), "ABCD", "Hybris Windows").unwrap_err();
        assert!(matches!(e, LicErr::Service(_)), "HTTP {status}: {e:?}");
        assert!(e.transient());
    }
}

#[test]
fn activation_limit_reached() {
    let m = Mock::default().on("/activate", 400, r#"{"activated": false, "error": "This license key has reached the activation limit.", "meta": {"store_id": 11, "product_id": 22, "variant_id": 33}}"#);
    assert_eq!(license::activate(&m, &ids(), "ABCD", "x").unwrap_err(), LicErr::Limit);
}

#[test]
fn key_of_another_product_is_refused_and_slot_freed() {
    for (store, product, variant) in [(99, 22, 33), (11, 99, 33), (11, 22, 99)] {
        let m = Mock::default().on("/activate", 200, &ls_ok("activate", store, product, variant)).on("/deactivate", 200, &ls_ok("deactivate", store, product, variant));
        assert_eq!(license::activate(&m, &ids(), "ABCD", "x").unwrap_err(), LicErr::WrongProduct);
        let c = m.calls();
        assert_eq!(c.len(), 2, "il posto occupato si libera subito");
        assert!(c[1].0.ends_with("/deactivate") && c[1].1.contains("instance_id=inst-1"));
    }
}

#[test]
fn any_variant_when_not_configured() {
    let mut i = ids();
    i.ls_variant_id = 0;
    let m = Mock::default().on("/activate", 200, &ls_ok("activate", 11, 22, 777));
    assert!(license::activate(&m, &i, "ABCD", "x").is_ok());
}

#[test]
fn disabled_or_expired_key_is_invalid() {
    for status in ["disabled", "expired"] {
        let body = ls_ok("activate", 11, 22, 33).replace("\"active\"", &format!("\"{status}\""));
        let m = Mock::default().on("/activate", 200, &body);
        assert!(matches!(license::activate(&m, &ids(), "ABCD", "x").unwrap_err(), LicErr::Invalid(_)), "{status}");
    }
}

#[test]
fn not_configured_build_does_not_call_the_network() {
    let m = Mock::default();
    assert_eq!(license::activate(&m, &Ids::default(), "ABCD", "x").unwrap_err(), LicErr::NotConfigured);
    assert!(m.calls().is_empty());
}

#[test]
fn malformed_code_never_leaves_the_pc() {
    let m = Mock::default();
    for k in ["", "   ", "AB CD", &"x".repeat(300)] {
        assert!(matches!(license::activate(&m, &ids(), k, "x").unwrap_err(), LicErr::Invalid(_)));
    }
    assert!(m.calls().is_empty());
}

#[test]
fn validate_and_deactivate() {
    let m = Mock::default().on("/validate", 200, &ls_ok("validate", 11, 22, 33));
    assert!(license::validate(&m, &ids(), "ABCD", "inst-1").is_ok());
    let m = Mock::default().on("/validate", 200, &ls_ok("validate", 11, 22, 33));
    assert!(matches!(license::validate(&m, &ids(), "ABCD", "inst-OTHER").unwrap_err(), LicErr::Invalid(_)), "istanza diversa");
    let m = Mock::default().on("/validate", 404, r#"{"valid": false, "error": "license_key not found."}"#);
    assert!(matches!(license::validate(&m, &ids(), "ABCD", "inst-1").unwrap_err(), LicErr::Invalid(_)));
    let m = Mock::default().offline("/validate");
    assert!(license::validate(&m, &ids(), "ABCD", "inst-1").unwrap_err().transient());

    let m = Mock::default().on("/deactivate", 200, &ls_ok("deactivate", 11, 22, 33));
    assert!(license::deactivate(&m, &ids(), "ABCD", "inst-1").is_ok());
    let m = Mock::default().on("/deactivate", 404, r#"{"deactivated": false, "error": "license_key instance not found."}"#);
    assert!(license::deactivate(&m, &ids(), "ABCD", "inst-1").is_ok(), "istanza già sparita = posto libero");
    let m = Mock::default().offline("/deactivate");
    assert!(license::deactivate(&m, &ids(), "ABCD", "inst-1").unwrap_err().transient());
}

// ------------------------------------------------------------------ login Microsoft

#[test]
fn pkce_matches_rfc7636_example() {
    // Vettore dell'appendice B di RFC 7636.
    let bytes = [
        116, 24, 223, 180, 151, 153, 224, 37, 79, 250, 96, 125, 216, 173, 187, 186, 22, 212, 37, 77, 105, 214, 191, 240, 91, 88, 5, 88, 83, 132, 141, 121,
    ];
    let p = onedrive::Pkce::from_bytes(&bytes);
    assert_eq!(p.verifier, "dBjftJeZ4CVP-mB92K27uhbUJU1p1r_wW1gFWFOEjXk");
    assert_eq!(p.challenge, "E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM");
}

#[test]
fn auth_url_asks_only_the_app_folder() {
    let u = onedrive::auth_url("client-123", "http://localhost:5555/", "CH", "ST");
    let parsed = url::Url::parse(&u).unwrap();
    assert_eq!(parsed.host_str(), Some("login.microsoftonline.com"));
    assert!(parsed.path().starts_with("/consumers/"), "solo account personali");
    let q: std::collections::HashMap<_, _> = parsed.query_pairs().into_owned().collect();
    assert_eq!(q["scope"], "Files.ReadWrite.AppFolder offline_access");
    assert_eq!(q["code_challenge_method"], "S256");
    assert_eq!(q["redirect_uri"], "http://localhost:5555/");
    assert_eq!(q["state"], "ST");
    assert!(!u.contains("secret"));
}

#[test]
fn redirect_parsing() {
    assert_eq!(onedrive::parse_redirect("/?code=abc&state=S1", "S1"), Some(Ok("abc".into())));
    assert_eq!(onedrive::parse_redirect("/?code=abc&state=EVIL", "S1"), Some(Err(OdErr::Service("state diverso".into()))));
    assert_eq!(onedrive::parse_redirect("/?error=access_denied&state=S1", "S1"), Some(Err(OdErr::Cancelled)));
    assert_eq!(onedrive::parse_redirect("/favicon.ico", "S1"), None);
    assert_eq!(onedrive::parse_redirect("/", "S1"), None);
}

#[test]
fn loopback_receives_the_code_from_the_browser() {
    use std::io::{Read, Write};
    let lb = onedrive::Loopback::open().unwrap();
    let port: u16 = lb.redirect.trim_start_matches("http://localhost:").trim_end_matches('/').parse().unwrap();
    let browser = std::thread::spawn(move || {
        std::thread::sleep(std::time::Duration::from_millis(200));
        // Prima una richiesta qualsiasi (favicon), poi il ritorno del login.
        let mut s = std::net::TcpStream::connect(("127.0.0.1", port)).unwrap();
        s.write_all(b"GET /favicon.ico HTTP/1.1\r\nHost: localhost\r\n\r\n").unwrap();
        let mut a = String::new();
        let _ = s.read_to_string(&mut a);
        let mut s = std::net::TcpStream::connect(("127.0.0.1", port)).unwrap();
        s.write_all(b"GET /?code=THE-CODE&state=ST HTTP/1.1\r\nHost: localhost\r\n\r\n").unwrap();
        let mut b = String::new();
        let _ = s.read_to_string(&mut b);
        (a, b)
    });
    let cancel = AtomicBool::new(false);
    assert_eq!(lb.wait_code("ST", std::time::Duration::from_secs(10), &cancel), Ok("THE-CODE".into()));
    let (a, b) = browser.join().unwrap();
    assert!(a.starts_with("HTTP/1.1 404"));
    assert!(b.contains("OneDrive collegato"));
}

#[test]
fn loopback_also_answers_on_ipv6_localhost() {
    use std::io::{Read, Write};
    let lb = onedrive::Loopback::open().unwrap();
    let port: u16 = lb.redirect.trim_start_matches("http://localhost:").trim_end_matches('/').parse().unwrap();
    let browser = std::thread::spawn(move || {
        std::thread::sleep(std::time::Duration::from_millis(200));
        let mut s = std::net::TcpStream::connect(("::1", port)).unwrap();
        s.write_all(b"GET /?code=V6-CODE&state=ST HTTP/1.1\r\nHost: localhost\r\n\r\n").unwrap();
        let mut b = String::new();
        let _ = s.read_to_string(&mut b);
        b
    });
    let cancel = AtomicBool::new(false);
    assert_eq!(lb.wait_code("ST", std::time::Duration::from_secs(10), &cancel), Ok("V6-CODE".into()));
    assert!(browser.join().unwrap().contains("OneDrive collegato"));
}

fn token_ok(access: &str, refresh: &str) -> String {
    format!(r#"{{"token_type":"Bearer","scope":"Files.ReadWrite.AppFolder","expires_in":3600,"access_token":"{access}","refresh_token":"{refresh}"}}"#)
}

#[test]
fn code_exchange_sends_verifier_and_no_secret() {
    let m = Mock::default().on("/token", 200, &token_ok("AT", "RT"));
    let t = onedrive::exchange_code(&m, "client-123", "CODE", "VERIFIER", "http://localhost:1/").unwrap();
    assert_eq!((t.access.as_str(), t.refresh.as_str()), ("AT", "RT"));
    let c = &m.calls()[0];
    assert_eq!(c.0, "https://login.microsoftonline.com/consumers/oauth2/v2.0/token");
    assert!(c.1.contains("code_verifier=VERIFIER") && c.1.contains("grant_type=authorization_code"));
    assert!(!c.1.contains("client_secret"));
}

#[test]
fn revoked_refresh_means_unlinked() {
    let m = Mock::default().on("/token", 400, r#"{"error":"invalid_grant","error_description":"AADSTS70000"}"#);
    assert!(matches!(onedrive::refresh(&m, "c", "RT").unwrap_err(), OdErr::Unlinked(_)));
    let m = Mock::default().offline("/token");
    assert!(matches!(onedrive::refresh(&m, "c", "RT").unwrap_err(), OdErr::Network(_)));
}

// ------------------------------------------------------------------ file e Graph

fn track(id: &str, fav: bool) -> BTrack {
    BTrack { id: id.into(), title: format!("T {id}"), artist: "A".into(), duration_sec: 200, favorite: fav, favorite_at: if fav { 5 } else { 0 }, last_played_at: 999, ..Default::default() }
}

fn library() -> BackupSnapshot {
    BackupSnapshot {
        format: backup::FORMAT.into(),
        version: backup::VERSION,
        app_version: "0.05(alpha)".into(),
        exported_at: 123,
        tracks: vec![track("a", false), track("b", true), track("c", false), track("d", false)],
        playlists: vec![BPlaylist { uid: "p1".into(), name: "Viaggio".into(), source: "local".into(), source_url: None, created_at: 1, updated_at: 2, track_ids: vec!["c".into(), "a".into()] }],
        tags: vec![backup::BTag { track_id: "a".into(), tag: "x".into(), created_at: 1 }],
        plays: vec![play("d", 2_000), play("a", 1_000)],
        ..Default::default()
    }
}

fn play(id: &str, at: i64) -> BPlay {
    BPlay {
        track_id: id.into(),
        title: format!("T {id}"),
        artist: "A".into(),
        primary_artist: "A".into(),
        thumb_url: String::new(),
        started_at: at,
        listened_ms: 60_000,
        duration_ms: 200_000,
        completed: false,
        skipped: false,
        source: "home".into(),
        recommended: false,
        podcast: false,
    }
}

#[test]
fn reduced_file_keeps_playlists_favourites_and_history() {
    let r = file::reduce(&library());
    let ids: Vec<_> = r.tracks.iter().map(|t| t.id.as_str()).collect();
    assert_eq!(ids, ["a", "b", "c"], "d non è in playlist né tra i preferiti");
    assert!(r.tracks.iter().all(|t| t.last_played_at == 999), "l'ultimo ascolto fa parte della cronologia");
    assert_eq!(r.plays.len(), 2);
    assert!(r.tags.is_empty() && r.lyrics.is_empty() && r.followed.is_empty());
    assert_eq!(r.playlists[0].track_ids, ["c", "a"], "ordine dei brani conservato");
}

#[test]
fn file_round_trip_and_old_readers() {
    let r = file::reduce(&library());
    let dev = Device { platform: "windows".into(), id: "abcdef012345".into(), name: "PC".into() };
    let prefs = Prefs { theme: "lavanda".into(), audio_quality: "DATA_SAVER".into() };
    let bytes = file::encode(&r, &dev, &prefs);
    let dec = file::decode(&bytes).unwrap();
    let (back, d) = (dec.snap, dec.device);
    assert_eq!(d, dev);
    assert_eq!(dec.prefs, Some(prefs));
    assert_eq!(back.plays, r.plays);
    assert_eq!(back.playlists, r.playlists);
    assert_eq!(back.tracks, r.tracks);
    // Il lettore del backup manuale (anche quello di Android) ignora "kind" e "device".
    assert!(backup::parse(std::str::from_utf8(&bytes).unwrap()).is_ok());
    let v: serde_json::Value = serde_json::from_slice(&bytes).unwrap();
    assert_eq!(v["format"], "hybris-backup");
    assert_eq!(v["kind"], "onedrive");
    assert_eq!(v["settings"]["theme"], "lavanda");
    assert_eq!(v["settings"]["audioQuality"], "DATA_SAVER");
    // Senza impostazioni non si scrive "settings" e chi legge non trova niente.
    let plain = file::encode(&r, &dev, &Prefs::default());
    assert!(!std::str::from_utf8(&plain).unwrap().contains("settings"));
    assert_eq!(file::decode(&plain).unwrap().prefs, None);
    // Valori sconosciuti o un "settings" strano non rompono la lettura.
    let odd = br#"{"format":"hybris-backup","version":1,"settings":{"theme":7}}"#;
    assert!(file::decode(odd).unwrap().prefs.is_none());
}

#[test]
fn hash_ignores_the_date_and_the_history() {
    let mut a = file::reduce(&library());
    let h = file::content_hash(&a);
    a.exported_at = 999_999;
    assert_eq!(file::content_hash(&a), h);
    // Ascoltare musica non fa ricaricare il file in automatico.
    a.plays.push(play("c", 5_000));
    a.tracks[0].last_played_at = 123_456;
    assert_eq!(file::content_hash(&a), h);
    a.tracks[1].favorite = false;
    assert_ne!(file::content_hash(&a), h, "un cuore tolto sì");
    a.tracks[1].favorite = true;
    a.playlists[0].track_ids.reverse();
    assert_ne!(file::content_hash(&a), h, "anche l'ordine conta");
}

#[test]
fn file_names_and_backup_names() {
    assert_eq!(file::file_name("windows", "ABCDEF0123456789"), "hybris-windows-abcdef012345.json");
    assert!(file::is_backup_name("hybris-android-0123.json"));
    assert!(!file::is_backup_name("altro.json"));
    assert!(!file::is_backup_name("hybris-../x.json"));
}

fn tgt(prune: bool) -> ops::Target {
    ops::Target { platform: "windows".into(), device_id: "aa".into(), today: Date::new(2026, 11, 30), prune }
}

#[test]
fn upload_goes_to_the_app_folder_with_a_fresh_token() {
    let m = Mock::default()
        .on("/token", 200, &token_ok("AT1", "RT2"))
        .on("approot:/hybris-windows-aa.json:/content", 201, r#"{"id":"1"}"#)
        .on("approot:/versions/hybris-windows-aa-2026-11-30.json:/content", 201, r#"{"id":"2"}"#);
    let d = ops::upload(&m, "c", "RT1", &tgt(false), &file::reduce(&library()), &Device::default(), &Prefs::default());
    assert!(d.result.is_ok());
    assert_eq!(d.new_refresh.as_deref(), Some("RT2"), "token ruotato da salvare");
    let c = m.calls();
    assert_eq!(c[1].0, "https://graph.microsoft.com/v1.0/me/drive/special/approot:/hybris-windows-aa.json:/content");
    assert_eq!(c[1].2.as_deref(), Some("AT1"));
    // La copia del giorno è lo stesso file, nella cartella versions.
    assert_eq!(c[2].0, "https://graph.microsoft.com/v1.0/me/drive/special/approot:/versions/hybris-windows-aa-2026-11-30.json:/content");
    assert_eq!(c[2].1, c[1].1);
    assert_eq!(c.len(), 3, "senza pulizia nessun elenco né cancellazione");
}

#[test]
fn expired_access_is_renewed_once() {
    let m = Mock::default()
        .on("/token", 200, &token_ok("AT1", "RT1"))
        .on(":/content", 401, r#"{"error":{"code":"InvalidAuthenticationToken"}}"#)
        .on("/token", 200, &token_ok("AT2", "RT1"))
        .on(":/content", 200, "{}")
        .on("versions/", 200, "{}");
    let d = ops::upload(&m, "c", "RT1", &tgt(false), &file::reduce(&library()), &Device::default(), &Prefs::default());
    assert!(d.result.is_ok());
    assert_eq!(m.calls()[3].2.as_deref(), Some("AT2"));
}

#[test]
fn upload_errors() {
    let m = Mock::default().on("/token", 200, &token_ok("AT", "RT")).offline(":/content");
    assert!(matches!(ops::upload(&m, "c", "RT", &tgt(false), &BackupSnapshot::default(), &Device::default(), &Prefs::default()).result, Err(OdErr::Network(_))));
    let m = Mock::default().on("/token", 200, &token_ok("AT", "RT")).on(":/content", 507, r#"{"error":{"code":"quotaLimitReached"}}"#);
    assert_eq!(ops::upload(&m, "c", "RT", &tgt(false), &BackupSnapshot::default(), &Device::default(), &Prefs::default()).result, Err(OdErr::Full));
    let m = Mock::default().on("/token", 400, r#"{"error":"invalid_grant"}"#);
    assert!(matches!(ops::upload(&m, "c", "RT", &tgt(false), &BackupSnapshot::default(), &Device::default(), &Prefs::default()).result, Err(OdErr::Unlinked(_))));
}

#[test]
fn fetch_all_reads_every_device_newest_first_and_skips_bad_files() {
    let win = file::encode(&file::reduce(&library()), &Device { platform: "windows".into(), id: "w".into(), name: "PC".into() }, &Prefs::default());
    let list = r#"{"value":[
        {"name":"hybris-windows-aa.json","size":100,"lastModifiedDateTime":"2026-11-29T10:00:00Z"},
        {"name":"hybris-android-bb.json","size":100,"lastModifiedDateTime":"2026-11-29T12:00:00Z"},
        {"name":"foto.jpg","size":100,"lastModifiedDateTime":"2026-11-29T13:00:00Z"}]}"#;
    let m = Mock::default()
        .on("/token", 200, &token_ok("AT", "RT"))
        .on("/children", 200, list)
        .on("hybris-android-bb.json:/content", 200, "rotto")
        .on("hybris-windows-aa.json:/content", 200, std::str::from_utf8(&win).unwrap());
    let d = ops::fetch_all(&m, "c", "RT");
    let got = d.result.unwrap();
    assert_eq!(got.iter().map(|f| f.name.as_str()).collect::<Vec<_>>(), ["hybris-android-bb.json", "hybris-windows-aa.json"]);
    assert!(got[0].data.is_err());
    assert_eq!(got[1].data.as_ref().unwrap().snap.playlists[0].name, "Viaggio");
}

// ------------------------------------------------------------------ servizi veri (a richiesta)

/// Con la rete vera: un codice inventato va rifiutato da Lemon Squeezy come "non valido" (non
/// come errore di rete). `cargo test real_ -- --ignored`
#[test]
#[ignore]
fn real_lemon_squeezy_rejects_a_made_up_code() {
    let e = license::activate(&Real::new(), &Ids { ms_client_id: String::new(), ls_store_id: 1, ls_product_id: 1, ls_variant_id: 0 }, "HYBRIS-TEST-0000-0000-NOT-A-KEY", "Hybris test").unwrap_err();
    assert!(matches!(e, LicErr::Invalid(_)), "{e:?}");
}

/// Con la rete vera: un host che non esiste è un errore di trasporto.
#[test]
#[ignore]
fn real_unreachable_host_is_a_network_error() {
    assert!(Real::new().send("https://hybris-does-not-exist.invalid/x", Method::Get, None).is_err());
}

// ------------------------------------------------------------------ stato salvato

#[test]
fn state_is_encrypted_and_survives_reload() {
    let dir = std::env::temp_dir().join(format!("hybris-cloud-test-{}", crate::connect::crypto::hex(&crate::connect::crypto::random::<6>())));
    let mut s = CloudState::load(&dir);
    assert_eq!(s.device_id.len(), 32);
    assert!(s.auto);
    assert_eq!(s.code_lic(now_ms()), Lic::None);
    assert!(s.set_license("SECRET-KEY-1", "inst-1", now_ms()));
    assert!(s.set_refresh("REFRESH-TOKEN-1"));
    s.save(&dir);
    let raw = std::fs::read_to_string(CloudState::path(&dir)).unwrap();
    assert!(!raw.contains("SECRET-KEY-1") && !raw.contains("REFRESH-TOKEN-1"), "niente in chiaro su disco");
    let t = CloudState::load(&dir);
    assert_eq!(t.device_id, s.device_id);
    assert_eq!(t.license_key().as_deref(), Some("SECRET-KEY-1"));
    assert_eq!(t.refresh_token().as_deref(), Some("REFRESH-TOKEN-1"));
    assert_eq!(t.code_lic(now_ms()), Lic::Active);
    assert_eq!(t.code_lic(now_ms() + state::GRACE_MS + 1000), Lic::Stale);
    // Limiti esatti, contati dall'ultimo controllo riuscito: attiva fino a 45 giorni, da
    // ricontrollare fino a 90, poi scaduta; il codice resta e il controllo continua.
    let v = t.validated_at;
    assert_eq!(t.code_lic(v + state::GRACE_MS), Lic::Active);
    assert_eq!(t.code_lic(v + state::GRACE_MS + 1), Lic::Stale);
    assert_eq!(t.code_lic(v + state::EXPIRE_MS), Lic::Stale);
    assert_eq!(t.code_lic(v + state::EXPIRE_MS + 1), Lic::Expired);
    assert_eq!(t.code_lic(v + 5000 * 86_400_000), Lic::Expired);
    assert!(Lic::Active.usable() && Lic::Stale.usable());
    assert!(!Lic::Expired.usable() && !Lic::None.usable());
    assert_eq!(t.license_key().as_deref(), Some("SECRET-KEY-1"), "scaduta ma il codice resta");
    assert!(t.validation_due(v + state::EXPIRE_MS + 1), "scaduta: si ricontrolla ancora");
    assert!(t.validation_due(now_ms() + state::VALIDATE_EVERY_MS + 1000));
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn personal_version_stays_pro_after_updates_but_not_on_other_pcs() {
    let dir = std::env::temp_dir().join(format!("hybris-cloud-test-{}", crate::connect::crypto::hex(&crate::connect::crypto::random::<6>())));
    std::fs::create_dir_all(&dir).unwrap();
    let mut s = CloudState::load(&dir);
    assert_eq!(s.code_lic(0), Lic::None);
    assert!(s.mark_owner());
    assert!(!s.mark_owner(), "segnato una volta sola");
    s.save(&dir);
    // L'EXE pubblico rilegge lo stesso file: resta Pro, senza scadenza né controlli.
    let updated = CloudState::load(&dir);
    assert!(updated.owner());
    assert_eq!(updated.lic(5000 * 86_400_000), Lic::Active);
    assert!(!updated.validation_due(5000 * 86_400_000));
    // Il segno copiato su un altro PC (altro device_id) non vale, né scritto a mano in chiaro.
    let mut other = CloudState { device_id: "0".repeat(32), owner_enc: updated.owner_enc.clone(), ..Default::default() };
    assert!(!other.owner());
    other.owner_enc = crate::connect::crypto::hex(format!("hybris-owner-pro:{}", other.device_id).as_bytes());
    assert!(!other.owner());
    assert_eq!(other.code_lic(0), Lic::None);
    // Senza segno il file resta come prima (il campo non si scrive).
    let plain = CloudState { device_id: "1".repeat(32), ..Default::default() };
    assert!(!serde_json::to_string(&plain).unwrap().contains("ownerEnc"));
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn unreadable_state_starts_clean() {
    let dir = std::env::temp_dir().join(format!("hybris-cloud-test-{}", crate::connect::crypto::hex(&crate::connect::crypto::random::<6>())));
    std::fs::create_dir_all(&dir).unwrap();
    std::fs::write(CloudState::path(&dir), "{ rotto").unwrap();
    let s = CloudState::load(&dir);
    assert_eq!(s.code_lic(now_ms()), Lic::None);
    assert_eq!(s.lic(now_ms()), if state::PRO_FREE { Lic::Active } else { Lic::None }, "Pro gratis per ora: sbloccato senza codice");
    assert!(!s.linked());
    let mut s = s;
    s.license_enc = "00ff".into();
    s.instance_id = "x".into();
    assert_eq!(s.code_lic(now_ms()), Lic::None, "chiave non decifrabile = nessuna licenza");
    let _ = std::fs::remove_dir_all(&dir);
}

// ------------------------------------------------------------------ Windows → telefono

#[test]
fn restore_adds_a_playlist_made_on_another_device_and_keeps_local_data() {
    let pc = file::reduce(&library());
    let bytes = file::encode(&pc, &Device { platform: "windows".into(), id: "w".into(), name: "PC".into() }, &Prefs::default());
    let cloud = file::decode(&bytes).unwrap().snap;
    let phone = BackupSnapshot {
        tracks: vec![track("z", true)],
        playlists: vec![BPlaylist { uid: "q".into(), name: "Mia".into(), source: "local".into(), source_url: None, created_at: 1, updated_at: 1, track_ids: vec!["z".into()] }],
        ..Default::default()
    };
    let plan = backup::plan(&phone, &cloud);
    assert_eq!(plan.new_playlists.len(), 1);
    assert_eq!(plan.new_playlists[0].name, "Viaggio");
    assert_eq!(plan.new_playlists[0].track_ids, ["c", "a"]);
    // Il preferito "b" arriva come brano nuovo, già col cuore.
    assert!(plan.new_tracks.iter().any(|t| t.id == "b" && t.favorite));
    assert!(plan.new_tracks.iter().all(|t| t.id != "z"), "i dati del telefono restano com'erano");
    // Una seconda volta non aggiunge niente (stessa playlist riconosciuta per nome).
    let mut after = phone.clone();
    after.tracks.extend(plan.new_tracks.clone());
    after.playlists.extend(plan.new_playlists.clone());
    after.plays.extend(plan.plays.clone());
    assert!(backup::plan(&after, &cloud).is_empty());
}

/// Scrive il file che Windows caricherebbe su OneDrive, per il test di ripristino su Android
/// (android/app/src/test/resources/cloud/). `cargo test write_android_fixture -- --ignored`
#[test]
#[ignore]
fn write_android_fixture() {
    let mut lib = library();
    lib.playlists.push(BPlaylist { uid: "p2".into(), name: "Creata sul PC".into(), source: "local".into(), source_url: None, created_at: 10, updated_at: 20, track_ids: vec!["d".into(), "b".into()] });
    let bytes = file::encode(&file::reduce(&lib), &Device { platform: "windows".into(), id: "3900d6859f54".into(), name: "PC di prova".into() }, &Prefs::default());
    let dir = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../android/app/src/test/resources/cloud");
    std::fs::create_dir_all(&dir).unwrap();
    std::fs::write(dir.join("hybris-windows-3900d6859f54.json"), bytes).unwrap();
}

// ------------------------------------------------------------------ copie giornaliere

fn d(y: i32, m: u32, day: u32) -> Date {
    Date::new(y, m, day)
}

fn names(v: &[&str]) -> Vec<String> {
    v.iter().map(|s| s.to_string()).collect()
}

#[test]
fn version_names_round_trip_and_reject_odd_names() {
    let n = file::version_name("windows", "3900D6859F54ABCDEF", d(2026, 3, 7));
    assert_eq!(n, "hybris-windows-3900d6859f54-2026-03-07.json");
    let v = file::parse_version(&n).unwrap();
    assert_eq!((v.platform.as_str(), v.id.as_str(), v.day), ("windows", "3900d6859f54", d(2026, 3, 7)));
    assert_eq!(file::parse_version("hybris-android-0a1b-2024-02-29.json").unwrap().day, d(2024, 2, 29), "anno bisestile");
    for bad in [
        "hybris-windows-3900d6859f54.json",            // ultima copia, non giornaliera
        "hybris-windows-3900d6859f54-2026-02-30.json", // 30 febbraio
        "hybris-windows-3900d6859f54-2026-13-01.json",
        "hybris-windows-3900d6859f54-26-11-30.json",
        "hybris-windows-XYZ-2026-11-30.json", // id non esadecimale
        "hybris-windows--2026-11-30.json",
        "hybris-backup-2026-11-30.json", // backup manuale messo a mano
        "hybris-windows-aa-2026-11-30.txt",
        "altro-windows-aa-2026-11-30.json",
        "hybris-windows-aa-2026-11-30.json/../x",
    ] {
        assert!(file::parse_version(bad).is_none(), "{bad}");
    }
    assert_eq!(file::day_string(d(2026, 1, 5)), "2026-01-05");
    assert_eq!(file::parse_day("2026-01-05"), Some(d(2026, 1, 5)));
    assert_eq!(file::parse_day("2026-1-05"), None);
}

#[test]
fn rotation_keeps_thirty_days_of_this_device_only() {
    let today = d(2026, 11, 30);
    let day = |n: i64| format!("hybris-windows-aa-{}.json", Date::from_days(today.days() - n).iso());
    // 40 copie di fila fino a oggi, più file che non vanno mai toccati.
    let mut all: Vec<String> = (0..40).map(day).collect();
    all.extend(names(&[
        "hybris-windows-aa-2026-12-25.json", // nel futuro (orologio): resta
        "hybris-windows-bb-2020-01-01.json", // altro PC: resta
        "hybris-android-aa-2020-01-01.json", // telefono con lo stesso id corto: resta
        "hybris-windows-aa.json",            // ultima copia: resta
        "hybris-windows-aa-2026-02-31.json", // data impossibile: resta
        "foto.jpg",
    ]));
    let mut gone = file::to_prune(&all, "windows", "aa", today);
    gone.sort();
    // Restano le 30 più recenti (la futura conta tra queste) e quella di 29 giorni fa, ancora nei 30 giorni: via le 10 più vecchie.
    let mut expected: Vec<String> = (30..40).map(day).collect();
    expected.sort();
    assert_eq!(gone, expected);
    // Rifare la pulizia sullo stesso elenco già pulito non cancella altro.
    let left: Vec<String> = all.iter().filter(|n| !gone.contains(n)).cloned().collect();
    assert!(file::to_prune(&left, "windows", "aa", today).is_empty());
    // Pochi file vecchi non si cancellano: si tengono sempre le 30 copie più recenti.
    assert!(file::to_prune(&names(&["hybris-windows-aa-2000-01-01.json", "hybris-windows-aa-2026-11-30.json"]), "windows", "aa", today).is_empty());
    // Orologio avanti di mesi: la copia "del futuro" non fa sparire le 29 vere più recenti.
    let mut real: Vec<String> = (0..35).map(day).collect();
    real.push("hybris-windows-aa-2027-06-01.json".into());
    let mut gone = file::to_prune(&real, "windows", "aa", d(2027, 6, 1));
    gone.sort();
    let mut expected: Vec<String> = (29..35).map(day).collect();
    expected.sort();
    assert_eq!(gone, expected);
    // Al cambio d'anno e di mese (29 febbraio) i giorni si contano bene.
    let jan: Vec<String> = (0..31).map(|n| format!("hybris-windows-aa-{}.json", Date::from_days(d(2026, 1, 1).days() - n).iso())).collect();
    assert_eq!(file::to_prune(&jan, "windows", "aa", d(2026, 1, 1)), names(&["hybris-windows-aa-2025-12-02.json"]));
    let mar: Vec<String> = (0..31).map(|n| format!("hybris-windows-aa-{}.json", Date::from_days(d(2024, 3, 1).days() - n).iso())).collect();
    assert_eq!(file::to_prune(&mar, "windows", "aa", d(2024, 3, 1)), names(&["hybris-windows-aa-2024-01-31.json"]), "29 febbraio contato");
    // L'id completo del dispositivo vale come quello corto del nome.
    let long: Vec<String> = (0..31).map(|n| format!("hybris-windows-3900d6859f54-{}.json", Date::from_days(today.days() - n).iso())).collect();
    assert_eq!(file::to_prune(&long, "windows", "3900D6859F54FFFFFFFF", today).len(), 1);
}

#[test]
fn history_is_capped_to_the_most_recent_plays() {
    let mut lib = library();
    lib.plays = (0..(file::PLAYS_MAX as i64 + 50)).rev().map(|i| play("a", i)).collect();
    let r = file::reduce(&lib);
    assert_eq!(r.plays.len(), file::PLAYS_MAX);
    assert_eq!(r.plays.first().unwrap().started_at, 50, "i 50 più vecchi restano fuori");
    assert!(r.plays.windows(2).all(|w| w[0].started_at <= w[1].started_at), "dal più vecchio");
}

/// Elenco Graph con i nomi dati (stessa data di modifica).
fn listing(v: &[&str], next: Option<&str>) -> String {
    let items: Vec<String> = v.iter().map(|n| format!(r#"{{"name":"{n}","size":100,"lastModifiedDateTime":"2026-11-30T10:00:00Z"}}"#)).collect();
    match next {
        Some(n) => format!(r#"{{"value":[{}],"@odata.nextLink":"{n}"}}"#, items.join(",")),
        None => format!(r#"{{"value":[{}]}}"#, items.join(",")),
    }
}

#[test]
fn first_save_of_the_day_prunes_old_copies_following_pages() {
    // Oggi e i 29 giorni prima restano (le 30 copie più recenti); le due più vecchie vanno via.
    let mut first: Vec<String> = (1..=29).map(|n| format!("hybris-windows-aa-2026-11-{n:02}.json")).collect();
    first.insert(0, "hybris-windows-aa-2026-11-30.json".into());
    first.push("hybris-windows-aa-2026-10-01.json".into());
    let first: Vec<&str> = first.iter().map(String::as_str).collect();
    let m = Mock::default()
        .on("/token", 200, &token_ok("AT", "RT"))
        .on("approot:/hybris-windows-aa.json:/content", 200, "{}")
        .on("approot:/versions/hybris-windows-aa-2026-11-30.json:/content", 201, "{}")
        .on(
            "approot:/versions:/children",
            200,
            &listing(&first, Some("https://graph.microsoft.com/v1.0/pagina2")),
        )
        .on("pagina2", 200, &listing(&["hybris-windows-aa-2026-09-01.json", "hybris-android-cc-2026-01-01.json"], None))
        .on("approot:/versions/hybris-windows-aa-2026-10-01.json:", 204, "")
        .on("approot:/versions/hybris-windows-aa-2026-09-01.json:", 204, "");
    let d = ops::upload(&m, "c", "RT", &tgt(true), &file::reduce(&library()), &Device::default(), &Prefs::default());
    let up = d.result.unwrap();
    assert_eq!(up.pruned, names(&["hybris-windows-aa-2026-10-01.json", "hybris-windows-aa-2026-09-01.json"]));
    assert_eq!(up.prune_error, None);
    let deletes: Vec<String> = m.calls().into_iter().filter(|c| c.1 == "DELETE").map(|c| c.0).collect();
    assert_eq!(deletes.len(), 2, "il file del telefono non si tocca");
    assert!(deletes.iter().all(|u| u.ends_with(".json:") && u.contains("/approot:/versions/hybris-windows-aa-")));
}

#[test]
fn next_page_link_outside_graph_is_not_followed() {
    let m = Mock::default()
        .on("/token", 200, &token_ok("AT", "RT"))
        .on("approot:/hybris-windows-aa.json:/content", 200, "{}")
        .on("versions/hybris-windows-aa-2026-11-30.json:/content", 201, "{}")
        .on("approot:/versions:/children", 200, &listing(&["hybris-windows-aa-2026-11-30.json"], Some("https://altro.example/ruba-il-token")));
    let up = ops::upload(&m, "c", "RT", &tgt(true), &BackupSnapshot::default(), &Device::default(), &Prefs::default()).result.unwrap();
    assert!(up.pruned.is_empty() && up.prune_error.is_none());
    assert!(m.calls().iter().all(|c| !c.0.contains("altro.example")), "il token non va fuori da Graph");
}

#[test]
fn missing_versions_folder_is_created_once() {
    let m = Mock::default()
        .on("/token", 200, &token_ok("AT", "RT"))
        .on("approot:/hybris-windows-aa.json:/content", 200, "{}")
        .on("approot:/versions/hybris-windows-aa-2026-11-30.json:/content", 404, r#"{"error":{"code":"itemNotFound"}}"#)
        .on("approot/children", 201, r#"{"id":"dir"}"#)
        .on("approot:/versions/hybris-windows-aa-2026-11-30.json:/content", 201, "{}");
    let d = ops::upload(&m, "c", "RT", &tgt(false), &file::reduce(&library()), &Device::default(), &Prefs::default());
    assert!(d.result.is_ok());
    let c = m.calls();
    let create = c.iter().find(|x| x.0.ends_with("approot/children")).unwrap();
    let body: serde_json::Value = serde_json::from_str(&create.1).unwrap();
    assert_eq!(body["name"], "versions");
    assert!(body["folder"].is_object());
    // Se un altro dispositivo l'ha appena creata (409) va bene lo stesso.
    let m = Mock::default()
        .on("/token", 200, &token_ok("AT", "RT"))
        .on("approot:/hybris-windows-aa.json:/content", 200, "{}")
        .on("versions/hybris-windows-aa-2026-11-30.json:/content", 404, "{}")
        .on("approot/children", 409, r#"{"error":{"code":"nameAlreadyExists"}}"#)
        .on("versions/hybris-windows-aa-2026-11-30.json:/content", 201, "{}");
    assert!(ops::upload(&m, "c", "RT", &tgt(false), &BackupSnapshot::default(), &Device::default(), &Prefs::default()).result.is_ok());
}

#[test]
fn failed_cleanup_does_not_fail_the_save() {
    // 30 copie recenti più due vecchie da cancellare: la rete cade alla prima cancellazione.
    let mut list: Vec<String> = (1..=30).map(|n| format!("hybris-windows-aa-2026-11-{n:02}.json")).collect();
    list.extend(names(&["hybris-windows-aa-2026-01-01.json", "hybris-windows-aa-2026-01-02.json"]));
    let list: Vec<&str> = list.iter().map(String::as_str).collect();
    let m = Mock::default()
        .on("/token", 200, &token_ok("AT", "RT"))
        .on("approot:/hybris-windows-aa.json:/content", 200, "{}")
        .on("versions/hybris-windows-aa-2026-11-30.json:/content", 201, "{}")
        .on("approot:/versions:/children", 200, &listing(&list, None))
        .offline("approot:/versions/hybris-windows-aa-2026-01-02.json:")
        .offline("approot:/versions/hybris-windows-aa-2026-01-01.json:");
    let up = ops::upload(&m, "c", "RT", &tgt(true), &BackupSnapshot::default(), &Device::default(), &Prefs::default()).result.unwrap();
    assert!(up.prune_error.is_some());
    assert!(up.pruned.is_empty());
    // Copia del giorno non caricata = salvataggio non riuscito (si riprova).
    let m = Mock::default().on("/token", 200, &token_ok("AT", "RT")).on("approot:/hybris-windows-aa.json:/content", 200, "{}").offline("versions/");
    assert!(matches!(ops::upload(&m, "c", "RT", &tgt(true), &BackupSnapshot::default(), &Device::default(), &Prefs::default()).result, Err(OdErr::Network(_))));
}

#[test]
fn copies_list_latest_first_then_days_newest_first() {
    let top = r#"{"value":[
        {"name":"hybris-windows-aa.json","size":100,"lastModifiedDateTime":"2026-11-29T10:00:00Z"},
        {"name":"hybris-android-bb.json","size":100,"lastModifiedDateTime":"2026-11-30T09:00:00Z"},
        {"name":"versions","size":0,"lastModifiedDateTime":"2026-11-30T09:00:00Z"},
        {"name":"hybris-enorme.json","size":99999999999,"lastModifiedDateTime":"2026-11-30T09:00:00Z"}]}"#;
    let days = listing(&["hybris-windows-aa-2026-11-28.json", "hybris-android-bb-2026-11-30.json", "hybris-windows-aa-2026-11-29.json", "nota.txt"], None);
    let m = Mock::default().on("/token", 200, &token_ok("AT", "RT")).on("approot:/versions:/children", 200, &days).on("approot/children", 200, top);
    let v = ops::list_copies(&m, "c", "RT").result.unwrap();
    let paths: Vec<&str> = v.iter().map(|c| c.path.as_str()).collect();
    assert_eq!(
        paths,
        [
            "hybris-android-bb.json",
            "hybris-windows-aa.json",
            "versions/hybris-android-bb-2026-11-30.json",
            "versions/hybris-windows-aa-2026-11-29.json",
            "versions/hybris-windows-aa-2026-11-28.json"
        ]
    );
    assert_eq!((v[0].platform.as_str(), v[0].id.as_str(), v[0].day), ("android", "bb", None));
    assert_eq!(v[2].day, Some(d(2026, 11, 30)));
    // Prima del primo salvataggio giornaliero la cartella non c'è: solo le ultime copie.
    let m = Mock::default()
        .on("/token", 200, &token_ok("AT", "RT"))
        .on("approot:/versions:/children", 404, r#"{"error":{"code":"itemNotFound"}}"#)
        .on("approot/children", 200, top);
    assert_eq!(ops::list_copies(&m, "c", "RT").result.unwrap().len(), 2);
    // Proposta al primo collegamento: la più recente di un altro dispositivo, mai la propria.
    let mine = "hybris-android-bb.json";
    assert_eq!(ops::first_restore_candidate(&v, mine).unwrap().path, "hybris-windows-aa.json");
    assert_eq!(ops::first_restore_candidate(&v, "hybris-windows-zz.json").unwrap().path, "hybris-android-bb.json");
    assert!(ops::first_restore_candidate(&v[..1], mine).is_none(), "solo il proprio file: niente da proporre");
    assert!(ops::first_restore_candidate(&v[2..], "x").is_none(), "le copie giornaliere non si propongono");
    assert!(ops::first_restore_candidate(&[], mine).is_none());
}

#[test]
fn fetch_downloads_one_daily_copy() {
    let bytes = file::encode(&file::reduce(&library()), &Device { platform: "android".into(), id: "bb".into(), name: "Pixel".into() }, &Prefs { theme: "cyan".into(), audio_quality: "HIGH".into() });
    let m = Mock::default().on("/token", 200, &token_ok("AT", "RT")).on("approot:/versions/hybris-android-bb-2026-11-30.json:/content", 200, std::str::from_utf8(&bytes).unwrap());
    let got = ops::fetch(&m, "c", "RT", &names(&["versions/hybris-android-bb-2026-11-30.json"])).result.unwrap();
    let dec = got[0].data.as_ref().unwrap();
    assert_eq!(dec.device.name, "Pixel");
    assert_eq!(dec.prefs.as_ref().unwrap().theme, "cyan");
    assert_eq!(dec.snap.plays.len(), 2);
}

// ------------------------------------------------------------------ ripristino selettivo

/// Un telefono quasi vuoto: un brano suo, nessuna playlist.
fn phone() -> BackupSnapshot {
    BackupSnapshot { tracks: vec![BTrack { last_played_at: 1, ..track("a", false) }], ..Default::default() }
}

#[test]
fn selective_restore_everything() {
    let cloud = file::reduce(&library());
    let plan = backup::plan(&phone(), &file::select(&cloud, Parts::ALL));
    assert_eq!(plan.new_playlists.len(), 1);
    assert!(plan.new_tracks.iter().any(|t| t.id == "b" && t.favorite));
    assert_eq!(plan.plays.len(), 2);
    assert_eq!(plan.last_played.get("a"), Some(&999));
    // Tutto = lo stesso piano del ripristino di prima, senza scelte.
    let old = backup::plan(&phone(), &cloud);
    assert_eq!(
        (old.new_tracks.len(), old.new_playlists.len(), old.hearts.len(), old.plays.len()),
        (plan.new_tracks.len(), plan.new_playlists.len(), plan.hearts.len(), plan.plays.len())
    );
}

#[test]
fn selective_restore_without_favourites() {
    let parts = Parts { favorites: false, ..Parts::ALL };
    let plan = backup::plan(&phone(), &file::select(&file::reduce(&library()), parts));
    assert!(plan.hearts.is_empty());
    assert!(plan.new_tracks.iter().all(|t| !t.favorite && t.favorite_at == 0), "i brani delle playlist arrivano senza cuore");
    assert!(plan.new_tracks.iter().all(|t| t.id != "b"), "b era solo tra i preferiti");
    assert_eq!(plan.new_playlists[0].track_ids, ["c", "a"]);
    // Un cuore su un brano che c'è già non arriva.
    let mut local = phone();
    local.tracks.push(track("b", false));
    assert!(backup::plan(&local, &file::select(&file::reduce(&library()), parts)).hearts.is_empty());
    assert_eq!(backup::plan(&local, &file::select(&file::reduce(&library()), Parts::ALL)).hearts.len(), 1);
}

#[test]
fn selective_restore_without_playlists() {
    let parts = Parts { playlists: false, ..Parts::ALL };
    let plan = backup::plan(&phone(), &file::select(&file::reduce(&library()), parts));
    assert!(plan.new_playlists.is_empty() && plan.appends.is_empty());
    assert_eq!(plan.new_tracks.iter().map(|t| t.id.as_str()).collect::<Vec<_>>(), ["b"], "c stava solo in una playlist");
    assert_eq!(plan.plays.len(), 2);
}

#[test]
fn selective_restore_without_history() {
    let parts = Parts { history: false, ..Parts::ALL };
    let plan = backup::plan(&phone(), &file::select(&file::reduce(&library()), parts));
    assert!(plan.plays.is_empty());
    assert!(plan.last_played.is_empty());
    assert!(plan.new_tracks.iter().all(|t| t.last_played_at == 0));
    assert_eq!(plan.new_playlists.len(), 1);
}

#[test]
fn selective_restore_only_history_or_only_settings() {
    let cloud = file::reduce(&library());
    let only_history = Parts { playlists: false, favorites: false, history: true, settings: false };
    let h = backup::plan(&phone(), &file::select(&cloud, only_history));
    assert_eq!(h.plays.len(), 2);
    assert!(h.new_tracks.is_empty(), "un brano non entra solo perché è stato ascoltato");
    assert!(h.new_playlists.is_empty() && h.hearts.is_empty());
    // I brani non arrivano, quindi nemmeno il loro "ultimo ascolto": arrivano gli ascolti.
    assert!(h.last_played.is_empty());
    let s = backup::plan(&phone(), &file::select(&cloud, Parts { playlists: false, favorites: false, history: false, settings: true }));
    assert!(s.is_empty(), "le impostazioni non passano dal piano della libreria");
    assert!(!Parts { playlists: false, favorites: false, history: false, settings: false }.any());
    // Rifare lo stesso ripristino non aggiunge niente.
    let mut after = phone();
    after.plays.extend(h.plays.clone());
    assert!(backup::plan(&after, &file::select(&cloud, only_history)).is_empty());
}

#[test]
fn parts_toggle_in_page_order() {
    let mut p = Parts::ALL;
    p.toggle(2);
    assert!(!p.history && p.playlists && p.favorites && p.settings);
    assert!(!p.get(2) && p.get(3) && !p.get(9));
    p.toggle(9);
    p.toggle(2);
    assert_eq!(p, Parts::ALL);
}

#[test]
fn old_state_files_get_the_new_fields() {
    let dir = std::env::temp_dir().join(format!("hybris-cloud-old-{}", std::process::id()));
    std::fs::create_dir_all(&dir).unwrap();
    std::fs::write(CloudState::path(&dir), r#"{"deviceId":"00112233445566778899aabbccddeeff","auto":false,"lastHash":"x"}"#).unwrap();
    let s = CloudState::load(&dir);
    assert_eq!(s.device_id, "00112233445566778899aabbccddeeff");
    assert!(!s.auto && s.version_day.is_empty() && !s.restore_offered);
    let _ = std::fs::remove_dir_all(&dir);
}

/// Scrive un file del formato nuovo (cronologia e impostazioni) per il test di ripristino su
/// Android. `cargo test write_android_fixture_v2 -- --ignored`
#[test]
#[ignore]
fn write_android_fixture_v2() {
    let mut lib = library();
    lib.playlists.push(BPlaylist { uid: "p2".into(), name: "Creata sul PC".into(), source: "local".into(), source_url: None, created_at: 10, updated_at: 20, track_ids: vec!["d".into(), "b".into()] });
    let bytes = file::encode(&file::reduce(&lib), &Device { platform: "windows".into(), id: "3900d6859f54".into(), name: "PC di prova".into() }, &Prefs { theme: "lavanda".into(), audio_quality: "DATA_SAVER".into() });
    let dir = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../android/app/src/test/resources/cloud/versions");
    std::fs::create_dir_all(&dir).unwrap();
    std::fs::write(dir.join("hybris-windows-3900d6859f54-2026-11-30.json"), bytes).unwrap();
}
