//! Test del backup in una cartella (nessun account, nessuna rete): formato del file, cartella
//! vera in una directory temporanea, copie giornaliere e ripristino selettivo.

use super::file::{self, Device, Parts, Prefs};
use super::folder::{Folder, FolderErr};
use super::state::CloudState;
use super::*;
use crate::backup::{self, BPlay, BPlaylist, BTrack, BackupSnapshot};
use crate::timeutil::Date;

/// Cartella temporanea nuova (si cancella da sola alla fine del test).
struct Tmp(std::path::PathBuf);

impl Tmp {
    fn new() -> Tmp {
        let p = std::env::temp_dir().join(format!("hybris-folder-test-{}", crate::connect::crypto::hex(&crate::connect::crypto::random::<6>())));
        std::fs::create_dir_all(&p).unwrap();
        Tmp(p)
    }
    fn folder(&self) -> Folder {
        Folder::new(self.0.clone())
    }
}

impl Drop for Tmp {
    fn drop(&mut self) {
        let _ = std::fs::remove_dir_all(&self.0);
    }
}

// ------------------------------------------------------------------ file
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
    let prefs = Prefs { theme: "lavanda".into(), audio_quality: "DATA_SAVER".into(), hidden_home_sections: Some(["recent".into(), "mixes".into()].into()) };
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
    assert_eq!(v["settings"]["hiddenHomeSections"], serde_json::json!(["mixes", "recent"]));
    let visible = Prefs { hidden_home_sections: Some(Default::default()), ..Default::default() };
    assert_eq!(file::decode(&file::encode(&r, &dev, &visible)).unwrap().prefs, Some(visible));
    let legacy: Prefs = serde_json::from_str(r#"{"theme":"indigo"}"#).unwrap();
    assert_eq!(legacy.hidden_home_sections, None);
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

// ------------------------------------------------------------------ cartella vera

fn tgt(prune: bool, today: Date) -> ops::Target {
    ops::Target { platform: "windows".into(), device_id: "aa".into(), today, prune }
}

fn write_day(f: &Folder, id: &str, day: Date) {
    f.upload_in(file::VERSIONS_DIR, &file::version_name("windows", id, day), b"{}").unwrap();
}

#[test]
fn upload_writes_latest_and_daily_copy_with_the_same_bytes() {
    let t = Tmp::new();
    let f = t.folder();
    let up = ops::upload(&f, &tgt(false, Date::new(2026, 11, 30)), &file::reduce(&library()), &Device::default(), &Prefs::default()).unwrap();
    assert_eq!(up, ops::Uploaded::default());
    let latest = f.download("hybris-windows-aa.json").unwrap();
    let daily = f.download("versions/hybris-windows-aa-2026-11-30.json").unwrap();
    assert_eq!(latest, daily);
    assert!(file::decode(&latest).is_ok());
    // Nessun file temporaneo rimasto in giro.
    let all: Vec<String> = f.list().unwrap().into_iter().map(|i| i.name).collect();
    assert_eq!(all, ["hybris-windows-aa.json"]);
}

#[test]
fn upload_overwrites_the_latest_file() {
    let t = Tmp::new();
    let f = t.folder();
    let a = file::reduce(&library());
    ops::upload(&f, &tgt(false, Date::new(2026, 11, 30)), &BackupSnapshot::default(), &Device::default(), &Prefs::default()).unwrap();
    ops::upload(&f, &tgt(false, Date::new(2026, 11, 30)), &a, &Device::default(), &Prefs::default()).unwrap();
    let got = file::decode(&f.download("hybris-windows-aa.json").unwrap()).unwrap();
    assert_eq!(got.snap.playlists.len(), a.playlists.len());
}

#[test]
fn first_save_of_the_day_prunes_only_old_copies_of_this_device() {
    let t = Tmp::new();
    let f = t.folder();
    let today = Date::new(2026, 11, 30);
    // 29 giorni recenti + la copia di oggi = 30 da tenere; le due più vecchie vanno via. Con meno
    // di 30 copie non si cancella mai niente (protegge la cronologia se l'orologio salta).
    for day in [Date::new(2026, 10, 1), Date::new(2026, 10, 30)].into_iter().chain((1..=29).map(|d| Date::new(2026, 11, d))) {
        write_day(&f, "aa", day);
    }
    write_day(&f, "bb", Date::new(2026, 1, 1)); // altro dispositivo: mai toccato
    let up = ops::upload(&f, &tgt(true, today), &file::reduce(&library()), &Device::default(), &Prefs::default()).unwrap();
    let mut pruned = up.pruned.clone();
    pruned.sort();
    assert_eq!(pruned, ["hybris-windows-aa-2026-10-01.json", "hybris-windows-aa-2026-10-30.json"]);
    assert!(up.prune_error.is_none());
    let left: Vec<String> = f.list_dir("versions").unwrap().into_iter().map(|i| i.name).collect();
    assert!(left.contains(&"hybris-windows-bb-2026-01-01.json".to_string()));
    assert!(left.contains(&"hybris-windows-aa-2026-11-02.json".to_string()));
    assert!(left.contains(&"hybris-windows-aa-2026-11-30.json".to_string()));
    assert!(!left.contains(&"hybris-windows-aa-2026-10-01.json".to_string()));
}

#[test]
fn fewer_than_thirty_copies_are_never_pruned() {
    let t = Tmp::new();
    let f = t.folder();
    write_day(&f, "aa", Date::new(2020, 1, 1));
    let up = ops::upload(&f, &tgt(true, Date::new(2026, 11, 30)), &BackupSnapshot::default(), &Device::default(), &Prefs::default()).unwrap();
    assert!(up.pruned.is_empty());
    assert_eq!(f.list_dir("versions").unwrap().len(), 2);
}

#[test]
fn without_prune_nothing_is_deleted() {
    let t = Tmp::new();
    let f = t.folder();
    write_day(&f, "aa", Date::new(2020, 1, 1));
    ops::upload(&f, &tgt(false, Date::new(2026, 11, 30)), &BackupSnapshot::default(), &Device::default(), &Prefs::default()).unwrap();
    assert_eq!(f.list_dir("versions").unwrap().len(), 2);
}

#[test]
fn missing_folder_is_gone_and_nothing_is_created() {
    let t = Tmp::new();
    let gone = t.0.join("non-esiste");
    let f = Folder::new(gone.clone());
    assert!(matches!(f.check(), Err(FolderErr::Gone(_))));
    assert!(matches!(ops::copies(&f, true), Err(FolderErr::Gone(_))));
    assert!(matches!(ops::upload(&f, &tgt(false, Date::new(2026, 11, 30)), &BackupSnapshot::default(), &Device::default(), &Prefs::default()), Err(FolderErr::Gone(_))));
    assert!(!gone.exists(), "una cartella sparita non si ricrea di nascosto");
}

#[test]
fn a_file_is_not_a_folder() {
    let t = Tmp::new();
    let p = t.0.join("file.txt");
    std::fs::write(&p, "x").unwrap();
    assert!(matches!(Folder::new(p).check(), Err(FolderErr::Gone(_))));
}

#[test]
fn names_with_paths_or_dots_are_refused() {
    let t = Tmp::new();
    let f = t.folder();
    for bad in ["../x.json", "a/b/c.json", "..", "", "a\\b.json", "versions/../x.json"] {
        assert!(matches!(f.download(bad), Err(FolderErr::Io(_))), "{bad:?}");
        assert!(matches!(f.upload(bad, b"x"), Err(FolderErr::Io(_))), "{bad:?}");
        assert!(matches!(f.delete(bad), Err(FolderErr::Io(_))), "{bad:?}");
    }
}

#[test]
fn deleting_a_missing_file_is_fine() {
    let t = Tmp::new();
    assert!(t.folder().delete("hybris-windows-zz.json").is_ok());
}

#[test]
fn copies_list_latest_first_then_days_newest_first() {
    let t = Tmp::new();
    let f = t.folder();
    f.upload("hybris-windows-aa.json", b"{}").unwrap();
    f.upload("hybris-android-bb.json", b"{}").unwrap();
    f.upload("foto.jpg", b"x").unwrap();
    write_day(&f, "aa", Date::new(2026, 11, 28));
    write_day(&f, "aa", Date::new(2026, 11, 30));
    write_day(&f, "bb", Date::new(2026, 11, 29));
    let only_latest = ops::copies(&f, false).unwrap();
    assert_eq!(only_latest.len(), 2);
    assert!(only_latest.iter().all(|c| c.is_latest() && c.modified > 0));
    let all = ops::copies(&f, true).unwrap();
    assert_eq!(all.len(), 5);
    assert!(all[..2].iter().all(|c| c.is_latest()));
    let days: Vec<Date> = all[2..].iter().map(|c| c.day.unwrap()).collect();
    assert_eq!(days, [Date::new(2026, 11, 30), Date::new(2026, 11, 29), Date::new(2026, 11, 28)]);
    assert_eq!(all[2].path, "versions/hybris-windows-aa-2026-11-30.json");
}

#[test]
fn first_restore_candidate_is_the_newest_other_device() {
    let mk = |path: &str, platform: &str, day: Option<Date>, modified: i64| ops::CopyInfo { path: path.into(), platform: platform.into(), id: "x".into(), day, modified };
    let v = vec![
        mk("hybris-windows-aa.json", "windows", None, 300),
        mk("hybris-android-bb.json", "android", None, 100),
        mk("hybris-android-cc.json", "android", None, 200),
        mk("versions/hybris-android-dd-2026-11-30.json", "android", Some(Date::new(2026, 11, 30)), 900),
    ];
    assert_eq!(ops::first_restore_candidate(&v, "hybris-windows-aa.json").unwrap().path, "hybris-android-cc.json");
    assert!(ops::first_restore_candidate(&v[..1], "hybris-windows-aa.json").is_none(), "solo la propria copia: niente da proporre");
    assert!(ops::first_restore_candidate(&[], "x").is_none());
}

#[test]
fn fetch_all_reads_every_device_and_skips_bad_files() {
    let t = Tmp::new();
    let f = t.folder();
    let win = file::encode(&file::reduce(&library()), &Device { platform: "windows".into(), id: "w".into(), name: "PC".into() }, &Prefs::default());
    f.upload("hybris-windows-aa.json", &win).unwrap();
    f.upload("hybris-android-bb.json", b"rotto").unwrap();
    let got = ops::fetch_all(&f).unwrap();
    assert_eq!(got.len(), 2);
    let ok = got.iter().find(|g| g.name == "hybris-windows-aa.json").unwrap();
    assert_eq!(ok.data.as_ref().unwrap().snap.playlists[0].name, "Viaggio");
    assert!(got.iter().find(|g| g.name == "hybris-android-bb.json").unwrap().data.is_err());
}

#[test]
fn fetch_downloads_one_daily_copy() {
    let t = Tmp::new();
    let f = t.folder();
    let body = file::encode(&file::reduce(&library()), &Device::default(), &Prefs::default());
    f.upload_in("versions", "hybris-windows-aa-2026-11-30.json", &body).unwrap();
    let got = ops::fetch(&f, &["versions/hybris-windows-aa-2026-11-30.json".to_string()]).unwrap();
    assert_eq!(got.len(), 1);
    assert!(got[0].data.is_ok());
}

#[test]
fn fetch_of_a_missing_file_is_an_error_for_that_file() {
    let t = Tmp::new();
    let f = t.folder();
    let got = ops::fetch(&f, &["hybris-windows-zz.json".to_string()]).unwrap();
    assert!(got[0].data.is_err());
}

// ------------------------------------------------------------------ stato salvato

fn tmp_dir(tag: &str) -> std::path::PathBuf {
    let p = std::env::temp_dir().join(format!("hybris-cloud-{tag}-{}", crate::connect::crypto::hex(&crate::connect::crypto::random::<6>())));
    std::fs::create_dir_all(&p).unwrap();
    p
}

#[test]
fn state_survives_reload_and_unlink_forgets_only_the_folder() {
    let dir = tmp_dir("state");
    let mut s = CloudState::load(&dir);
    assert_eq!(s.device_id.len(), 32);
    assert!(s.auto && !s.linked());
    s.set_folder(r"C:\Utenti\Prova\Hybris backup", 1000);
    s.last_hash = "h".into();
    s.save(&dir);
    let t = CloudState::load(&dir);
    assert_eq!(t.device_id, s.device_id);
    assert!(t.linked());
    assert_eq!(t.folder, r"C:\Utenti\Prova\Hybris backup");
    let mut t = t;
    t.unlink();
    assert!(!t.linked() && t.last_hash.is_empty());
    assert_eq!(t.device_id, s.device_id, "il dispositivo resta lo stesso");
    assert_eq!(t.file_name(), file::file_name("windows", &t.device_id));
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn unreadable_state_starts_clean() {
    let dir = tmp_dir("bad");
    std::fs::write(CloudState::path(&dir), "{ rotto").unwrap();
    let s = CloudState::load(&dir);
    assert!(!s.linked() && s.auto);
    assert_eq!(s.device_id.len(), 32);
    let _ = std::fs::remove_dir_all(&dir);
}

#[test]
fn state_files_from_the_onedrive_versions_still_load() {
    let dir = tmp_dir("old");
    std::fs::write(
        CloudState::path(&dir),
        r#"{"deviceId":"00112233445566778899aabbccddeeff","auto":false,"lastHash":"x","licenseEnc":"00ff","instanceId":"i","refreshEnc":"aa","ownerEnc":"bb","validatedAt":5}"#,
    )
    .unwrap();
    let s = CloudState::load(&dir);
    assert_eq!(s.device_id, "00112233445566778899aabbccddeeff");
    assert!(!s.auto && s.version_day.is_empty() && !s.restore_offered && !s.linked());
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

/// Scrive il file che Windows salverebbe nella cartella del backup, per il test di ripristino su Android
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
