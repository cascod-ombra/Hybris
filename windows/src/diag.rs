//! Diagnostica: righe brevi su stderr e in %APPDATA%\Hybris\diagnostics.log (le ultime ~200 KB),
//! come PlaybackDiagnostics su Android. Mai token, chiavi o dati personali.

use std::fs::OpenOptions;
use std::io::Write;
use std::path::PathBuf;
use std::sync::Mutex;
use std::time::{SystemTime, UNIX_EPOCH};

static LOCK: Mutex<()> = Mutex::new(());
const MAX_BYTES: u64 = 200 * 1024;

/// Cartella dati dell'app (%APPDATA%\Hybris); la crea se manca.
pub fn data_dir() -> PathBuf {
    let base = std::env::var_os("APPDATA").map(PathBuf::from).unwrap_or_else(|| PathBuf::from("."));
    let dir = base.join("Hybris");
    let _ = std::fs::create_dir_all(&dir);
    dir
}

/// Schermate automatiche (HYBRIS_SHOTS): i passi mettono ricerche finte e cambiano la vista, quindi
/// i dati utente restano in memoria. Il log diagnostico continua a scrivere in APPDATA isolato.
pub fn shots() -> bool {
    std::env::var_os("HYBRIS_SHOTS").is_some()
}

static GO_OFFLINE: std::sync::atomic::AtomicBool = std::sync::atomic::AtomicBool::new(false);

/// Da qui in poi le schermate finte non usano rete né registro, anche se i passi prima erano online.
pub fn go_offline() {
    if shots() {
        GO_OFFLINE.store(true, std::sync::atomic::Ordering::Relaxed);
    }
}

/// Player e Impostazioni usano solo la cache. Senza finestra si resta offline, salvo HYBRIS_SHOTS_NET.
pub fn offline_shots() -> bool {
    static OFFLINE: std::sync::OnceLock<bool> = std::sync::OnceLock::new();
    GO_OFFLINE.load(std::sync::atomic::Ordering::Relaxed) || *OFFLINE.get_or_init(|| shots() && std::env::var_os("HYBRIS_SHOTS_PLAY").is_none() && std::env::var_os("HYBRIS_SHOTS_NET").is_none()
        && (std::env::var_os("HYBRIS_SHOTS_HEADLESS").is_some() || std::env::var("HYBRIS_SHOTS_ONLY").is_ok_and(|steps| steps.split(',').all(|s|
            matches!(s.trim(), "home" | "menu" | "dialogo" | "elimina" | "avviso" | "collegamenti")
                || crate::gui::SETTINGS_SHOTS.contains(&s.trim())
                || crate::gui::player_shots::STEPS.contains(&s.trim())))))
}

pub fn log(msg: impl AsRef<str>) {
    let msg = msg.as_ref();
    let ms = SystemTime::now().duration_since(UNIX_EPOCH).map(|d| d.as_millis()).unwrap_or(0);
    let line = format!("[{}.{:03}] {msg}\n", ms / 1000, ms % 1000);
    eprint!("{line}");
    if offline_shots() { return; }
    let _g = LOCK.lock();
    let path = data_dir().join("diagnostics.log");
    if std::fs::metadata(&path).map(|m| m.len() > MAX_BYTES).unwrap_or(false) {
        let _ = std::fs::rename(&path, data_dir().join("diagnostics.old.log"));
    }
    if let Ok(mut f) = OpenOptions::new().create(true).append(true).open(path) {
        let _ = f.write_all(line.as_bytes());
    }
}
