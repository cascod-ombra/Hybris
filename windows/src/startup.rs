//! Avvio di Hybris con il PC e collegamento sul desktop.
//!
//! - Avvio con il PC: una voce nella chiave `Run` dell'utente (nessun permesso da amministratore).
//!   Parte con `--avvio`, così la finestra si apre già ridotta a icona e non copre quello che
//!   stai facendo.
//! - Collegamento sul desktop: Hybris è un solo EXE senza installer, quindi il collegamento si
//!   crea al primo avvio (una volta sola: se lo cancelli non torna).

use std::path::Path;

use std::ffi::c_void;

// Le poche funzioni del registro, dichiarate a mano come in win.rs (con il toolchain gnu le
// librerie di importazione di windows-sys vorrebbero dlltool).
type Hkey = *mut c_void;
const HKEY_CURRENT_USER: Hkey = 0x8000_0001usize as Hkey;
const KEY_SET_VALUE: u32 = 0x0002;
const REG_SZ: u32 = 1;
const RRF_RT_REG_SZ: u32 = 0x0000_0002;
const ERROR_SUCCESS: u32 = 0;

#[link(name = "advapi32")]
unsafe extern "system" {
    fn RegOpenKeyExW(key: Hkey, sub: *const u16, options: u32, sam: u32, out: *mut Hkey) -> u32;
    fn RegCloseKey(key: Hkey) -> u32;
    fn RegSetValueExW(key: Hkey, name: *const u16, reserved: u32, kind: u32, data: *const u8, size: u32) -> u32;
    fn RegDeleteValueW(key: Hkey, name: *const u16) -> u32;
    fn RegGetValueW(key: Hkey, sub: *const u16, name: *const u16, flags: u32, kind: *mut u32, data: *mut c_void, size: *mut u32) -> u32;
}

const RUN_KEY: &str = r"Software\Microsoft\Windows\CurrentVersion\Run";
pub const RUN_VALUE: &str = "Hybris";
/// Argomento con cui parte la voce di avvio.
pub const AUTOSTART_ARG: &str = "--avvio";
/// File nella cartella dei dati: il collegamento sul desktop è già stato creato (o rifiutato).
const SHORTCUT_FLAG: &str = "desktop-shortcut.done";

fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

/// Come si avvia Hybris all'accensione del PC: percorso tra virgolette + argomento.
pub fn run_command(exe: &Path) -> String {
    format!("\"{}\" {AUTOSTART_ARG}", exe.display())
}

fn read_value(name: &str) -> Option<String> {
    let (key, val) = (wide(RUN_KEY), wide(name));
    let mut size: u32 = 0;
    // Prima la lunghezza, poi il testo.
    let first = unsafe { RegGetValueW(HKEY_CURRENT_USER, key.as_ptr(), val.as_ptr(), RRF_RT_REG_SZ, std::ptr::null_mut(), std::ptr::null_mut(), &mut size) };
    if first != ERROR_SUCCESS || size < 2 {
        return None;
    }
    let mut buf = vec![0u16; (size as usize).div_ceil(2)];
    let mut size2 = (buf.len() * 2) as u32;
    let second = unsafe { RegGetValueW(HKEY_CURRENT_USER, key.as_ptr(), val.as_ptr(), RRF_RT_REG_SZ, std::ptr::null_mut(), buf.as_mut_ptr().cast::<c_void>(), &mut size2) };
    if second != ERROR_SUCCESS {
        return None;
    }
    let len = buf.iter().position(|&c| c == 0).unwrap_or(buf.len());
    Some(String::from_utf16_lossy(&buf[..len]))
}

fn write_value(name: &str, data: Option<&str>) -> Result<(), String> {
    let key = wide(RUN_KEY);
    let mut h: Hkey = std::ptr::null_mut();
    let r = unsafe { RegOpenKeyExW(HKEY_CURRENT_USER, key.as_ptr(), 0, KEY_SET_VALUE, &mut h) };
    if r != ERROR_SUCCESS {
        return Err(format!("registro di Windows non accessibile (codice {r})"));
    }
    let val = wide(name);
    let r = match data {
        Some(d) => {
            let w = wide(d);
            unsafe { RegSetValueExW(h, val.as_ptr(), 0, REG_SZ, w.as_ptr().cast(), (w.len() * 2) as u32) }
        }
        // Già assente va bene (2 = ERROR_FILE_NOT_FOUND).
        None => match unsafe { RegDeleteValueW(h, val.as_ptr()) } {
            2 => ERROR_SUCCESS,
            r => r,
        },
    };
    unsafe { RegCloseKey(h) };
    if r == ERROR_SUCCESS { Ok(()) } else { Err(format!("scrittura nel registro non riuscita (codice {r})")) }
}

/// L'avvio con il PC è acceso per questo EXE? Una voce che punta altrove (altra copia di Hybris)
/// non conta: si vede spento e riaccendendolo si corregge.
pub fn autostart_enabled() -> bool {
    let Ok(exe) = std::env::current_exe() else { return false };
    read_value(RUN_VALUE).is_some_and(|v| v.eq_ignore_ascii_case(&run_command(&exe)))
}

pub fn set_autostart(on: bool) -> Result<(), String> {
    let exe = std::env::current_exe().map_err(|e| e.to_string())?;
    write_value(RUN_VALUE, on.then(|| run_command(&exe)).as_deref())
}

/// Hybris è partito da solo con il PC (e non dall'utente)?
pub fn started_by_autostart() -> bool {
    std::env::args().skip(1).any(|a| a == AUTOSTART_ARG)
}

// ------------------------------------------------------------------ collegamento sul desktop

/// Il programma con cui si crea il collegamento: PowerShell c'è su ogni Windows 10/11 e sa
/// trovare il desktop vero anche se è spostato su OneDrive.
fn shortcut_script(exe: &Path, lnk_name: &str, dir: Option<&Path>) -> String {
    let q = |s: &str| s.replace('\'', "''");
    let exe_s = q(&exe.display().to_string());
    let work = q(&exe.parent().map(|p| p.display().to_string()).unwrap_or_default());
    let dir_expr = match dir {
        Some(d) => format!("'{}'", q(&d.display().to_string())),
        None => "[Environment]::GetFolderPath('Desktop')".to_string(),
    };
    format!(
        "$d = {dir_expr}; $p = Join-Path $d '{name}'; if (Test-Path -LiteralPath $p) {{ exit 3 }}; \
         $s = (New-Object -ComObject WScript.Shell).CreateShortcut($p); \
         $s.TargetPath = '{exe_s}'; $s.WorkingDirectory = '{work}'; $s.IconLocation = '{exe_s},0'; \
         $s.Description = 'Hybris'; $s.Save()",
        name = q(lnk_name)
    )
}

/// Crea il collegamento `lnk_name` in `dir` (None = desktop dell'utente). Se c'è già non lo tocca.
/// Ok(true) = creato, Ok(false) = già presente.
pub fn create_shortcut(exe: &Path, lnk_name: &str, dir: Option<&Path>) -> Result<bool, String> {
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    let out = std::process::Command::new("powershell.exe")
        .args(["-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", &shortcut_script(exe, lnk_name, dir)])
        .creation_flags(CREATE_NO_WINDOW)
        .output()
        .map_err(|e| format!("PowerShell non si avvia: {e}"))?;
    match out.status.code() {
        Some(0) => Ok(true),
        Some(3) => Ok(false),
        c => Err(format!("collegamento non creato (esito {c:?}): {}", String::from_utf8_lossy(&out.stderr).trim())),
    }
}

/// Una copia in sviluppo (cartella `target` di cargo) non deve riempire il desktop.
fn is_dev_build(exe: &Path) -> bool {
    exe.components().any(|c| c.as_os_str().eq_ignore_ascii_case("target"))
}

/// Al primo avvio: collegamento "Hybris" sul desktop. Si prova una volta sola per dati utente;
/// se l'utente lo cancella non viene ricreato. Va chiamata fuori dal thread dell'interfaccia.
pub fn ensure_desktop_shortcut(data_dir: &Path) {
    let flag = data_dir.join(SHORTCUT_FLAG);
    if flag.exists() {
        return;
    }
    let Ok(exe) = std::env::current_exe() else { return };
    if is_dev_build(&exe) {
        return;
    }
    match create_shortcut(&exe, "Hybris.lnk", None) {
        Ok(created) => {
            crate::diag::log(if created { "Collegamento sul desktop creato" } else { "Collegamento sul desktop già presente" });
            let _ = std::fs::write(&flag, b"1");
        }
        // Non si segna come fatto: si riprova al prossimo avvio.
        Err(e) => crate::diag::log(format!("Collegamento sul desktop: {e}")),
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn run_command_quotes_the_path_and_adds_the_start_argument() {
        assert_eq!(run_command(Path::new(r"C:\Program Files\Hybris\hybris.exe")), r#""C:\Program Files\Hybris\hybris.exe" --avvio"#);
    }

    #[test]
    fn registry_round_trip_with_a_private_value_name() {
        let name = format!("HybrisTest{}", std::process::id());
        assert_eq!(read_value(&name), None);
        write_value(&name, Some(r#""C:\prova è\h.exe" --avvio"#)).unwrap();
        assert_eq!(read_value(&name).as_deref(), Some(r#""C:\prova è\h.exe" --avvio"#));
        write_value(&name, Some("diverso")).unwrap();
        assert_eq!(read_value(&name).as_deref(), Some("diverso"));
        write_value(&name, None).unwrap();
        assert_eq!(read_value(&name), None);
        write_value(&name, None).unwrap(); // già assente: va bene
    }

    #[test]
    fn dev_builds_are_recognised() {
        assert!(is_dev_build(Path::new(r"C:\Users\x\Hybris\windows\target\release\hybris.exe")));
        assert!(is_dev_build(Path::new(r"C:\x\Target\debug\hybris.exe")));
        assert!(!is_dev_build(Path::new(r"C:\Users\x\Desktop\Hybris\hybris.exe")));
    }

    #[test]
    fn script_escapes_quotes_in_paths() {
        let s = shortcut_script(Path::new(r"C:\l'amico\h.exe"), "Hybris.lnk", Some(Path::new(r"C:\d'x")));
        assert!(s.contains(r"C:\l''amico\h.exe") && s.contains(r"'C:\d''x'"));
    }

    #[test]
    fn shortcut_is_created_once_and_points_to_the_exe() {
        let dir = std::env::temp_dir().join(format!("hybris-lnk-{}", std::process::id()));
        std::fs::create_dir_all(&dir).unwrap();
        let exe = dir.join("Hybris prova.exe");
        std::fs::write(&exe, b"x").unwrap();
        assert_eq!(create_shortcut(&exe, "Hybris.lnk", Some(&dir)), Ok(true));
        let lnk = dir.join("Hybris.lnk");
        assert!(lnk.metadata().unwrap().len() > 100, "un .lnk vero, non vuoto");
        // Il bersaglio letto da Windows è davvero l'EXE.
        let out = std::process::Command::new("powershell.exe")
            .args(["-NoProfile", "-NonInteractive", "-Command", &format!("(New-Object -ComObject WScript.Shell).CreateShortcut('{}').TargetPath", lnk.display())])
            .output()
            .unwrap();
        assert_eq!(String::from_utf8_lossy(&out.stdout).trim(), exe.display().to_string());
        // Una seconda volta non lo sovrascrive.
        assert_eq!(create_shortcut(&exe, "Hybris.lnk", Some(&dir)), Ok(false));
        let _ = std::fs::remove_dir_all(&dir);
    }
}
