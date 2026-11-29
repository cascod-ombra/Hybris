//! Test con risposte simulate di Lemon Squeezy, Microsoft e Graph (nessun account vero).

use std::sync::Mutex;
use std::sync::atomic::AtomicBool;

use super::file::{self, Device};
use super::license::{self, LicErr};
use super::onedrive::{self, OdErr};
use super::state::{CloudState, Lic};
use super::*;
use crate::backup::{self, BPlaylist, BTrack, BackupSnapshot};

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
            Method::Put(b) => String::from_utf8_lossy(b).into_owned(),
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
        ..Default::default()
    }
}

#[test]
fn reduced_file_keeps_only_playlists_and_favourites() {
    let r = file::reduce(&library());
    let ids: Vec<_> = r.tracks.iter().map(|t| t.id.as_str()).collect();
    assert_eq!(ids, ["a", "b", "c"], "d non è in playlist né tra i preferiti");
    assert!(r.tracks.iter().all(|t| t.last_played_at == 0));
    assert!(r.tags.is_empty() && r.plays.is_empty() && r.lyrics.is_empty() && r.followed.is_empty());
    assert_eq!(r.playlists[0].track_ids, ["c", "a"], "ordine dei brani conservato");
}

#[test]
fn file_round_trip_and_old_readers() {
    let r = file::reduce(&library());
    let dev = Device { platform: "windows".into(), id: "abcdef012345".into(), name: "PC".into() };
    let bytes = file::encode(&r, &dev);
    let (back, d) = file::decode(&bytes).unwrap();
    assert_eq!(d, dev);
    assert_eq!(back.playlists, r.playlists);
    assert_eq!(back.tracks, r.tracks);
    // Il lettore del backup manuale (anche quello di Android) ignora "kind" e "device".
    assert!(backup::parse(std::str::from_utf8(&bytes).unwrap()).is_ok());
    let v: serde_json::Value = serde_json::from_slice(&bytes).unwrap();
    assert_eq!(v["format"], "hybris-backup");
    assert_eq!(v["kind"], "onedrive");
}

#[test]
fn hash_ignores_only_the_date() {
    let mut a = file::reduce(&library());
    let h = file::content_hash(&a);
    a.exported_at = 999_999;
    assert_eq!(file::content_hash(&a), h);
    a.playlists[0].track_ids.reverse();
    assert_ne!(file::content_hash(&a), h, "anche l'ordine conta");
}

#[test]
fn names() {
    assert_eq!(file::file_name("windows", "ABCDEF0123456789"), "hybris-windows-abcdef012345.json");
    assert!(file::is_backup_name("hybris-android-0123.json"));
    assert!(!file::is_backup_name("altro.json"));
    assert!(!file::is_backup_name("hybris-../x.json"));
}

#[test]
fn upload_goes_to_the_app_folder_with_a_fresh_token() {
    let m = Mock::default().on("/token", 200, &token_ok("AT1", "RT2")).on("approot:/hybris-windows-aa.json:/content", 201, r#"{"id":"1"}"#);
    let d = ops::upload(&m, "c", "RT1", "hybris-windows-aa.json", &file::reduce(&library()), &Device::default());
    assert!(d.result.is_ok());
    assert_eq!(d.new_refresh.as_deref(), Some("RT2"), "token ruotato da salvare");
    let c = m.calls();
    assert_eq!(c[1].0, "https://graph.microsoft.com/v1.0/me/drive/special/approot:/hybris-windows-aa.json:/content");
    assert_eq!(c[1].2.as_deref(), Some("AT1"));
}

#[test]
fn expired_access_is_renewed_once() {
    let m = Mock::default()
        .on("/token", 200, &token_ok("AT1", "RT1"))
        .on(":/content", 401, r#"{"error":{"code":"InvalidAuthenticationToken"}}"#)
        .on("/token", 200, &token_ok("AT2", "RT1"))
        .on(":/content", 200, "{}");
    let d = ops::upload(&m, "c", "RT1", "hybris-windows-aa.json", &file::reduce(&library()), &Device::default());
    assert!(d.result.is_ok());
    assert_eq!(m.calls()[3].2.as_deref(), Some("AT2"));
}

#[test]
fn upload_errors() {
    let m = Mock::default().on("/token", 200, &token_ok("AT", "RT")).offline(":/content");
    assert!(matches!(ops::upload(&m, "c", "RT", "hybris-windows-aa.json", &BackupSnapshot::default(), &Device::default()).result, Err(OdErr::Network(_))));
    let m = Mock::default().on("/token", 200, &token_ok("AT", "RT")).on(":/content", 507, r#"{"error":{"code":"quotaLimitReached"}}"#);
    assert_eq!(ops::upload(&m, "c", "RT", "hybris-windows-aa.json", &BackupSnapshot::default(), &Device::default()).result, Err(OdErr::Full));
    let m = Mock::default().on("/token", 400, r#"{"error":"invalid_grant"}"#);
    assert!(matches!(ops::upload(&m, "c", "RT", "hybris-windows-aa.json", &BackupSnapshot::default(), &Device::default()).result, Err(OdErr::Unlinked(_))));
}

#[test]
fn fetch_all_reads_every_device_newest_first_and_skips_bad_files() {
    let win = file::encode(&file::reduce(&library()), &Device { platform: "windows".into(), id: "w".into(), name: "PC".into() });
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
    assert_eq!(got[1].data.as_ref().unwrap().0.playlists[0].name, "Viaggio");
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
    assert_eq!(s.lic(now_ms()), Lic::None);
    assert!(s.set_license("SECRET-KEY-1", "inst-1", now_ms()));
    assert!(s.set_refresh("REFRESH-TOKEN-1"));
    s.save(&dir);
    let raw = std::fs::read_to_string(CloudState::path(&dir)).unwrap();
    assert!(!raw.contains("SECRET-KEY-1") && !raw.contains("REFRESH-TOKEN-1"), "niente in chiaro su disco");
    let t = CloudState::load(&dir);
    assert_eq!(t.device_id, s.device_id);
    assert_eq!(t.license_key().as_deref(), Some("SECRET-KEY-1"));
    assert_eq!(t.refresh_token().as_deref(), Some("REFRESH-TOKEN-1"));
    assert_eq!(t.lic(now_ms()), Lic::Active);
    assert_eq!(t.lic(now_ms() + state::GRACE_MS + 1000), Lic::Stale);
    assert!(t.validation_due(now_ms() + state::VALIDATE_EVERY_MS + 1000));
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn unreadable_state_starts_clean() {
    let dir = std::env::temp_dir().join(format!("hybris-cloud-test-{}", crate::connect::crypto::hex(&crate::connect::crypto::random::<6>())));
    std::fs::create_dir_all(&dir).unwrap();
    std::fs::write(CloudState::path(&dir), "{ rotto").unwrap();
    let s = CloudState::load(&dir);
    assert_eq!(s.lic(now_ms()), Lic::None);
    assert!(!s.linked());
    let mut s = s;
    s.license_enc = "00ff".into();
    s.instance_id = "x".into();
    assert_eq!(s.lic(now_ms()), Lic::None, "chiave non decifrabile = nessuna licenza");
    let _ = std::fs::remove_dir_all(&dir);
}

// ------------------------------------------------------------------ Windows → telefono

#[test]
fn restore_adds_a_playlist_made_on_another_device_and_keeps_local_data() {
    let pc = file::reduce(&library());
    let bytes = file::encode(&pc, &Device { platform: "windows".into(), id: "w".into(), name: "PC".into() });
    let (cloud, _) = file::decode(&bytes).unwrap();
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
    assert!(backup::plan(&after, &cloud).is_empty());
}

/// Scrive il file che Windows caricherebbe su OneDrive, per il test di ripristino su Android
/// (android/app/src/test/resources/cloud/). `cargo test write_android_fixture -- --ignored`
#[test]
#[ignore]
fn write_android_fixture() {
    let mut lib = library();
    lib.playlists.push(BPlaylist { uid: "p2".into(), name: "Creata sul PC".into(), source: "local".into(), source_url: None, created_at: 10, updated_at: 20, track_ids: vec!["d".into(), "b".into()] });
    let bytes = file::encode(&file::reduce(&lib), &Device { platform: "windows".into(), id: "3900d6859f54".into(), name: "PC di prova".into() });
    let dir = std::path::Path::new(env!("CARGO_MANIFEST_DIR")).join("../android/app/src/test/resources/cloud");
    std::fs::create_dir_all(&dir).unwrap();
    std::fs::write(dir.join("hybris-windows-3900d6859f54.json"), bytes).unwrap();
}
