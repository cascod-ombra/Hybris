//! Piccole cose di Windows senza dipendenze in più: area di lavoro dello schermo (per la misura
//! iniziale della finestra) e tasti multimediali globali (Play/Pausa, Avanti, Indietro, Stop).

use std::ffi::c_void;
use std::sync::atomic::{AtomicBool, AtomicIsize, Ordering};
use std::sync::OnceLock;

#[repr(C)]
#[derive(Default, Clone, Copy, Debug)]
pub struct Rect {
    pub left: i32,
    pub top: i32,
    pub right: i32,
    pub bottom: i32,
}

#[repr(C)]
struct Msg {
    hwnd: *mut c_void,
    message: u32,
    wparam: usize,
    lparam: isize,
    time: u32,
    pt: [i32; 2],
    private: u32,
}

#[link(name = "user32")]
unsafe extern "system" {
    fn SystemParametersInfoW(action: u32, uparam: u32, pv: *mut c_void, winini: u32) -> i32;
    fn RegisterHotKey(hwnd: *mut c_void, id: i32, modifiers: u32, vk: u32) -> i32;
    fn GetMessageW(msg: *mut Msg, hwnd: *mut c_void, min: u32, max: u32) -> i32;
}

const SPI_GETWORKAREA: u32 = 0x0030;
const WM_HOTKEY: u32 = 0x0312;
const MOD_NOREPEAT: u32 = 0x4000;

/// Area dello schermo principale senza la barra delle applicazioni, in pixel fisici.
pub fn work_area() -> Option<Rect> {
    let mut r = Rect::default();
    let ok = unsafe { SystemParametersInfoW(SPI_GETWORKAREA, 0, &mut r as *mut Rect as *mut c_void, 0) };
    (ok != 0 && r.right > r.left && r.bottom > r.top).then_some(r)
}

/// Misura e posizione iniziali della finestra: circa il 72% della larghezza e l'85% dell'altezza
/// dell'area di lavoro, non meno di 960×640 (o tutto lo spazio se lo schermo è più piccolo),
/// centrata. Né formato telefono né schermo intero.
pub fn initial_geometry(area: Rect, scale: f32) -> (i32, i32, i32, i32) {
    let (aw, ah) = (area.right - area.left, area.bottom - area.top);
    let min_w = ((960.0 * scale) as i32).min(aw);
    let min_h = ((640.0 * scale) as i32).min(ah);
    let max_w = ((1680.0 * scale) as i32).min(aw);
    let w = ((aw as f32 * 0.72) as i32).clamp(min_w, max_w.max(min_w));
    let h = ((ah as f32 * 0.85) as i32).clamp(min_h, ah);
    (area.left + (aw - w) / 2, area.top + (ah - h) / 2, w, h)
}

#[derive(Clone, Copy, Debug, PartialEq)]
pub enum MediaKey {
    PlayPause,
    Next,
    Previous,
    Stop,
}

/// Registra i tasti multimediali per tutto il sistema su un thread con la sua coda di messaggi.
/// Se un'altra app li ha già presi, quel tasto resta suo (si annota nel diario).
pub fn media_keys(on_key: impl Fn(MediaKey) + Send + 'static) {
    std::thread::Builder::new()
        .name("hybris-mediakeys".into())
        .spawn(move || {
            let keys = [(0xB3, MediaKey::PlayPause), (0xB0, MediaKey::Next), (0xB1, MediaKey::Previous), (0xB2, MediaKey::Stop)];
            let mut taken = 0;
            for (i, (vk, k)) in keys.iter().enumerate() {
                if unsafe { RegisterHotKey(std::ptr::null_mut(), i as i32 + 1, MOD_NOREPEAT, *vk) } != 0 {
                    taken += 1;
                } else {
                    crate::diag::log(format!("Tasto multimediale {k:?} già usato da un'altra app"));
                }
            }
            if taken == 0 {
                return;
            }
            let mut msg: Msg = unsafe { std::mem::zeroed() };
            while unsafe { GetMessageW(&mut msg, std::ptr::null_mut(), 0, 0) } > 0 {
                if msg.message == WM_HOTKEY {
                    if let Some((_, k)) = keys.get(msg.wparam.wrapping_sub(1)) {
                        on_key(*k);
                    }
                }
            }
        })
        .expect("thread tasti multimediali");
}

// ------------------------------------------------------------------ file e appunti

#[repr(C)]
struct OpenFileNameW {
    struct_size: u32,
    owner: *mut c_void,
    instance: *mut c_void,
    filter: *const u16,
    custom_filter: *mut u16,
    max_cust_filter: u32,
    filter_index: u32,
    file: *mut u16,
    max_file: u32,
    file_title: *mut u16,
    max_file_title: u32,
    initial_dir: *const u16,
    title: *const u16,
    flags: u32,
    file_offset: u16,
    file_extension: u16,
    def_ext: *const u16,
    cust_data: isize,
    hook: *mut c_void,
    template_name: *const u16,
    reserved_ptr: *mut c_void,
    reserved: u32,
    flags_ex: u32,
}

#[link(name = "comdlg32")]
unsafe extern "system" {
    fn GetOpenFileNameW(ofn: *mut OpenFileNameW) -> i32;
    fn GetSaveFileNameW(ofn: *mut OpenFileNameW) -> i32;
}

#[link(name = "user32")]
unsafe extern "system" {
    fn GetForegroundWindow() -> *mut c_void;
    fn OpenClipboard(owner: *mut c_void) -> i32;
    fn EmptyClipboard() -> i32;
    fn SetClipboardData(format: u32, mem: *mut c_void) -> *mut c_void;
    fn CloseClipboard() -> i32;
    fn RegisterClipboardFormatW(name: *const u16) -> u32;
}

#[link(name = "kernel32")]
unsafe extern "system" {
    fn GlobalAlloc(flags: u32, bytes: usize) -> *mut c_void;
    fn GlobalLock(mem: *mut c_void) -> *mut c_void;
    fn GlobalUnlock(mem: *mut c_void) -> i32;
    fn GlobalFree(mem: *mut c_void) -> *mut c_void;
}

const OFN_OVERWRITEPROMPT: u32 = 0x2;
const OFN_NOCHANGEDIR: u32 = 0x8;
const OFN_PATHMUSTEXIST: u32 = 0x800;
const OFN_FILEMUSTEXIST: u32 = 0x1000;
const OFN_EXPLORER: u32 = 0x80000;
const OFN_ALLOWMULTISELECT: u32 = 0x200;
const CF_UNICODETEXT: u32 = 13;
const CF_DIB: u32 = 8;
const GMEM_MOVEABLE: u32 = 0x2;

fn wide(s: &str) -> Vec<u16> {
    s.encode_utf16().chain(std::iter::once(0)).collect()
}

/// Finestra attiva (la nostra, se l'utente ha appena cliccato): diventa proprietaria dei dialoghi.
pub fn foreground() -> isize {
    unsafe { GetForegroundWindow() as isize }
}

/// Dialogo "Salva" o "Apri" di Windows per un file JSON. Blocca il thread che lo chiama:
/// va chiamato fuori dal thread dell'interfaccia.
pub fn file_dialog(owner: isize, save: bool, title: &str, default_name: &str) -> Option<std::path::PathBuf> {
    file_dialog_for(owner, save, title, default_name, "Backup di Hybris (*.json)\0*.json\0Tutti i file\0*.*\0\0", "json")
}

/// Come [`file_dialog`] con filtro ed estensione a scelta. `filter` è nel formato di Windows:
/// coppie "descrizione\0modello\0" chiuse da un doppio zero.
pub fn file_dialog_for(owner: isize, save: bool, title: &str, default_name: &str, filter: &str, default_ext: &str) -> Option<std::path::PathBuf> {
    let filter: Vec<u16> = filter.encode_utf16().collect();
    let title_w = wide(title);
    let ext = wide(default_ext);
    let mut buf = vec![0u16; 1024];
    for (i, c) in default_name.encode_utf16().take(1000).enumerate() {
        buf[i] = c;
    }
    let mut ofn: OpenFileNameW = unsafe { std::mem::zeroed() };
    ofn.struct_size = std::mem::size_of::<OpenFileNameW>() as u32;
    ofn.owner = owner as *mut c_void;
    ofn.filter = filter.as_ptr();
    ofn.filter_index = 1;
    ofn.file = buf.as_mut_ptr();
    ofn.max_file = buf.len() as u32;
    ofn.title = title_w.as_ptr();
    ofn.def_ext = ext.as_ptr();
    ofn.flags = OFN_EXPLORER | OFN_NOCHANGEDIR | OFN_PATHMUSTEXIST | if save { OFN_OVERWRITEPROMPT } else { OFN_FILEMUSTEXIST };
    let ok = unsafe { if save { GetSaveFileNameW(&mut ofn) } else { GetOpenFileNameW(&mut ofn) } };
    if ok == 0 {
        return None;
    }
    let len = buf.iter().position(|&c| c == 0).unwrap_or(buf.len());
    Some(std::path::PathBuf::from(String::from_utf16_lossy(&buf[..len])))
}

/// Dialogo "Apri" con più file: restituisce i percorsi scelti (vuoto se annullato).
/// Blocca il thread che lo chiama: va chiamato fuori dal thread dell'interfaccia.
pub fn open_files(owner: isize, title: &str, filter: &str) -> Vec<std::path::PathBuf> {
    let filter: Vec<u16> = filter.encode_utf16().collect();
    let title_w = wide(title);
    // Con molti file la lista è lunga: 64k caratteri bastano per qualche centinaio di nomi.
    let mut buf = vec![0u16; 65_536];
    let mut ofn: OpenFileNameW = unsafe { std::mem::zeroed() };
    ofn.struct_size = std::mem::size_of::<OpenFileNameW>() as u32;
    ofn.owner = owner as *mut c_void;
    ofn.filter = filter.as_ptr();
    ofn.filter_index = 1;
    ofn.file = buf.as_mut_ptr();
    ofn.max_file = buf.len() as u32;
    ofn.title = title_w.as_ptr();
    ofn.flags = OFN_EXPLORER | OFN_NOCHANGEDIR | OFN_PATHMUSTEXIST | OFN_FILEMUSTEXIST | OFN_ALLOWMULTISELECT;
    if unsafe { GetOpenFileNameW(&mut ofn) } == 0 {
        return Vec::new();
    }
    split_multi(&buf)
}

/// Risultato di un "Apri" a scelta multipla: cartella, poi i nomi dei file, separati da zeri e
/// chiusi da due zeri; oppure un solo percorso completo se il file è uno.
fn split_multi(buf: &[u16]) -> Vec<std::path::PathBuf> {
    let mut parts = Vec::new();
    let mut start = 0;
    for (i, &c) in buf.iter().enumerate() {
        if c == 0 {
            if i == start {
                break;
            }
            parts.push(String::from_utf16_lossy(&buf[start..i]));
            start = i + 1;
        }
    }
    match parts.len() {
        0 => Vec::new(),
        1 => vec![std::path::PathBuf::from(&parts[0])],
        _ => {
            let dir = std::path::PathBuf::from(&parts[0]);
            parts[1..].iter().map(|f| dir.join(f)).collect()
        }
    }
}

#[repr(C)]
struct BrowseInfoW {
    owner: *mut c_void,
    root: *mut c_void,
    display_name: *mut u16,
    title: *const u16,
    flags: u32,
    callback: *mut c_void,
    lparam: isize,
    image: i32,
}

#[link(name = "shell32")]
unsafe extern "system" {
    fn SHBrowseForFolderW(bi: *mut BrowseInfoW) -> *mut c_void;
    fn SHGetPathFromIDListW(pidl: *const c_void, path: *mut u16) -> i32;
}

#[link(name = "ole32")]
unsafe extern "system" {
    fn CoInitializeEx(reserved: *const c_void, coinit: u32) -> i32;
    fn CoUninitialize();
    fn CoTaskMemFree(p: *mut c_void);
}

const BIF_RETURNONLYFSDIRS: u32 = 0x1;
const BIF_NEWDIALOGSTYLE: u32 = 0x40;
const BIF_NONEWFOLDERBUTTON: u32 = 0x200;
const COINIT_APARTMENTTHREADED: u32 = 0x2;
const MAX_PATH: usize = 260;

/// Dialogo di Windows per scegliere una cartella. Blocca il thread che lo chiama: va chiamato
/// fuori dal thread dell'interfaccia.
pub fn pick_folder(owner: isize, title: &str) -> Option<std::path::PathBuf> {
    pick_folder_with(owner, title, false)
}

/// Come `pick_folder`; con `new_folder` c'è anche "Crea nuova cartella" (per esportare).
pub fn pick_folder_with(owner: isize, title: &str, new_folder: bool) -> Option<std::path::PathBuf> {
    let title_w = wide(title);
    let mut name = vec![0u16; MAX_PATH];
    let mut bi = BrowseInfoW {
        owner: owner as *mut c_void,
        root: std::ptr::null_mut(),
        display_name: name.as_mut_ptr(),
        title: title_w.as_ptr(),
        flags: BIF_RETURNONLYFSDIRS | BIF_NEWDIALOGSTYLE | if new_folder { 0 } else { BIF_NONEWFOLDERBUTTON },
        callback: std::ptr::null_mut(),
        lparam: 0,
        image: 0,
    };
    // Lo stile nuovo (ridimensionabile, con la barra degli indirizzi) vuole COM sul thread.
    let com = unsafe { CoInitializeEx(std::ptr::null(), COINIT_APARTMENTTHREADED) } >= 0;
    let pidl = unsafe { SHBrowseForFolderW(&mut bi) };
    let out = if pidl.is_null() {
        None
    } else {
        // Percorsi lunghi: SHGetPathFromIDListW scrive al massimo MAX_PATH caratteri.
        let mut path = vec![0u16; MAX_PATH + 1];
        let ok = unsafe { SHGetPathFromIDListW(pidl, path.as_mut_ptr()) } != 0;
        unsafe { CoTaskMemFree(pidl) };
        let len = path.iter().position(|&c| c == 0).unwrap_or(path.len());
        (ok && len > 0).then(|| std::path::PathBuf::from(String::from_utf16_lossy(&path[..len])))
    };
    if com {
        unsafe { CoUninitialize() };
    }
    out
}

/// Copia un testo negli appunti di Windows.
pub fn copy_text(text: &str) -> bool {
    let w = wide(text);
    unsafe {
        if OpenClipboard(std::ptr::null_mut()) == 0 {
            return false;
        }
        EmptyClipboard();
        let mem = GlobalAlloc(GMEM_MOVEABLE, w.len() * 2);
        let mut ok = false;
        if !mem.is_null() {
            let p = GlobalLock(mem) as *mut u16;
            if !p.is_null() {
                std::ptr::copy_nonoverlapping(w.as_ptr(), p, w.len());
                GlobalUnlock(mem);
                ok = !SetClipboardData(CF_UNICODETEXT, mem).is_null();
            }
            if !ok {
                GlobalFree(mem);
            }
        }
        CloseClipboard();
        ok
    }
}

// ------------------------------------------------------------ chiaro e scuro

#[link(name = "advapi32")]
unsafe extern "system" {
    fn RegGetValueW(key: *mut c_void, sub: *const u16, value: *const u16, flags: u32, kind: *mut u32, data: *mut c_void, len: *mut u32) -> u32;
}

#[link(name = "dwmapi")]
unsafe extern "system" {
    fn DwmSetWindowAttribute(hwnd: *mut c_void, attribute: u32, data: *const c_void, len: u32) -> i32;
}

type SubclassProc = unsafe extern "system" fn(*mut c_void, u32, usize, isize, usize, usize) -> isize;

#[link(name = "comctl32")]
unsafe extern "system" {
    fn SetWindowSubclass(hwnd: *mut c_void, proc: SubclassProc, id: usize, data: usize) -> i32;
    fn RemoveWindowSubclass(hwnd: *mut c_void, proc: SubclassProc, id: usize) -> i32;
    fn DefSubclassProc(hwnd: *mut c_void, msg: u32, wparam: usize, lparam: isize) -> isize;
}

const HKEY_CURRENT_USER: *mut c_void = 0x8000_0001usize as *mut c_void;
const RRF_RT_REG_DWORD: u32 = 0x10;
const DWMWA_USE_IMMERSIVE_DARK_MODE: u32 = 20;
const WM_SETTINGCHANGE: u32 = 0x001A;
const WM_NCDESTROY: u32 = 0x0082;

static TITLE_DARK: AtomicBool = AtomicBool::new(true);
static MAIN_WINDOW: AtomicIsize = AtomicIsize::new(0);
static SETTING_CHANGED: OnceLock<fn()> = OnceLock::new();

/// Windows è in tema scuro per le app (Impostazioni → Personalizzazione → Colori). Senza la
/// voce nel registro le app sono chiare.
pub fn system_dark() -> bool {
    // Prove: un file con "dark" o "light" al posto del registro, per cambiarlo ad app aperta.
    #[cfg(debug_assertions)]
    if let Some(f) = std::env::var_os("HYBRIS_SYSTEM_THEME_FILE") {
        return std::fs::read_to_string(f).is_ok_and(|s| s.trim() == "dark");
    }
    let (mut value, mut len) = (1u32, 4u32);
    let key = wide("Software\\Microsoft\\Windows\\CurrentVersion\\Themes\\Personalize");
    let name = wide("AppsUseLightTheme");
    let e = unsafe {
        RegGetValueW(HKEY_CURRENT_USER, key.as_ptr(), name.as_ptr(), RRF_RT_REG_DWORD, std::ptr::null_mut(), &mut value as *mut u32 as *mut c_void, &mut len)
    };
    e == 0 && value == 0
}

/// Barra del titolo scura o chiara come il tema dell'app (prima che la finestra esista resta
/// annotato, e lo mette `theme_window`).
pub fn title_bar(dark: bool) {
    if TITLE_DARK.swap(dark, Ordering::Relaxed) != dark {
        paint_title_bar();
    }
}

fn paint_title_bar() {
    let hwnd = MAIN_WINDOW.load(Ordering::Relaxed);
    if hwnd == 0 {
        return;
    }
    let dark = TITLE_DARK.load(Ordering::Relaxed) as i32;
    unsafe { DwmSetWindowAttribute(hwnd as *mut c_void, DWMWA_USE_IMMERSIVE_DARK_MODE, &dark as *const i32 as *const c_void, 4) };
}

unsafe extern "system" fn theme_messages(hwnd: *mut c_void, msg: u32, wparam: usize, lparam: isize, _id: usize, _data: usize) -> isize {
    if msg == WM_NCDESTROY {
        let _ = MAIN_WINDOW.compare_exchange(hwnd as isize, 0, Ordering::Relaxed, Ordering::Relaxed);
        unsafe { RemoveWindowSubclass(hwnd, theme_messages, _id) };
    }
    // Prima winit: quando cambia un'impostazione rimette la barra come quella di Windows.
    let out = unsafe { DefSubclassProc(hwnd, msg, wparam, lparam) };
    if msg == WM_SETTINGCHANGE {
        paint_title_bar();
        if let Some(f) = SETTING_CHANGED.get() {
            f();
        }
    }
    out
}

/// Aggancia la finestra principale (dal suo thread): barra del titolo del tema e avviso quando
/// Windows cambia le impostazioni, senza interrogarlo a intervalli. false se non c'è ancora.
pub fn theme_window(changed: fn()) -> bool {
    let Some(hwnd) = find_window(unsafe { GetCurrentProcessId() }) else { return false };
    let _ = SETTING_CHANGED.set(changed);
    if unsafe { SetWindowSubclass(hwnd as *mut c_void, theme_messages, 1, 0) } == 0 {
        return false;
    }
    MAIN_WINDOW.store(hwnd, Ordering::Relaxed);
    paint_title_bar();
    changed();
    true
}

// ------------------------------------------------------------ una sola Hybris aperta

#[link(name = "kernel32")]
unsafe extern "system" {
    fn CreateMutexW(attr: *mut c_void, initial_owner: i32, name: *const u16) -> *mut c_void;
    fn GetLastError() -> u32;
    fn GetCurrentProcessId() -> u32;
}

#[link(name = "user32")]
unsafe extern "system" {
    fn EnumWindows(cb: unsafe extern "system" fn(*mut c_void, isize) -> i32, lparam: isize) -> i32;
    fn GetWindowThreadProcessId(hwnd: *mut c_void, pid: *mut u32) -> u32;
    fn GetWindowTextW(hwnd: *mut c_void, text: *mut u16, max: i32) -> i32;
    fn GetClassNameW(hwnd: *mut c_void, name: *mut u16, max: i32) -> i32;
    fn IsIconic(hwnd: *mut c_void) -> i32;
    fn ShowWindow(hwnd: *mut c_void, cmd: i32) -> i32;
    fn SetForegroundWindow(hwnd: *mut c_void) -> i32;
}

const ERROR_ALREADY_EXISTS: u32 = 183;
const SW_RESTORE: i32 = 9;
const SW_SHOW: i32 = 5;

/// Nome del mutex: uno per cartella dei dati, così le prove con dati copiati altrove (APPDATA
/// diverso) non si scontrano con la Hybris di tutti i giorni.
pub fn instance_name(data_dir: &std::path::Path) -> String {
    let mut h: u64 = 0xcbf2_9ce4_8422_2325;
    for b in data_dir.to_string_lossy().to_lowercase().bytes() {
        h = (h ^ b as u64).wrapping_mul(0x100_0000_01b3);
    }
    format!("Local\\Hybris-{h:016x}")
}

/// true se questa è la prima Hybris aperta con questi dati. Se ce n'è già una, la sua finestra
/// torna in primo piano (anche se era ridotta a icona) e questa deve chiudersi: due copie
/// insieme raddoppiano la memoria e si contendono audio e tasti multimediali.
pub fn single_instance(data_dir: &std::path::Path) -> bool {
    let name = wide(&instance_name(data_dir));
    // Chi tiene il mutex scrive qui il suo pid: la seconda copia porta avanti proprio quella
    // finestra, non una Hybris qualsiasi (con dati diversi ce ne possono essere altre aperte).
    let pid_file = data_dir.join("instance.pid");
    // Il mutex resta aperto finché vive il processo: Windows lo chiude da solo all'uscita.
    let m = unsafe { CreateMutexW(std::ptr::null_mut(), 0, name.as_ptr()) };
    if m.is_null() || unsafe { GetLastError() } != ERROR_ALREADY_EXISTS {
        let _ = std::fs::write(&pid_file, unsafe { GetCurrentProcessId() }.to_string());
        return true;
    }
    let owner = std::fs::read_to_string(&pid_file).ok().and_then(|s| s.trim().parse::<u32>().ok());
    if let Some(hwnd) = owner.and_then(window_of) {
        unsafe {
            ShowWindow(hwnd as *mut c_void, if IsIconic(hwnd as *mut c_void) != 0 { SW_RESTORE } else { SW_SHOW });
            // Chi è appena stato avviato può dare il primo piano: la finestra viene davanti.
            SetForegroundWindow(hwnd as *mut c_void);
        }
    }
    false
}

/// Finestra principale della Hybris con questo pid (titolo "Hybris", classe delle finestre di
/// winit). Mai la nostra: se il pid nel file fosse il nostro, non c'è niente da portare avanti.
fn window_of(owner: u32) -> Option<isize> {
    if owner == unsafe { GetCurrentProcessId() } {
        return None;
    }
    find_window(owner)
}

/// La finestra principale di Hybris del processo `owner` (mai per il solo titolo: può essere
/// aperta anche l'altra Hybris, con altri dati).
fn find_window(owner: u32) -> Option<isize> {
    struct Search {
        owner: u32,
        found: isize,
    }
    unsafe extern "system" fn each(hwnd: *mut c_void, data: isize) -> i32 {
        let s = unsafe { &mut *(data as *mut Search) };
        let mut pid = 0u32;
        unsafe { GetWindowThreadProcessId(hwnd, &mut pid) };
        if pid != s.owner {
            return 1;
        }
        let read = |f: unsafe extern "system" fn(*mut c_void, *mut u16, i32) -> i32| {
            let mut buf = [0u16; 64];
            let n = unsafe { f(hwnd, buf.as_mut_ptr(), buf.len() as i32) }.max(0) as usize;
            String::from_utf16_lossy(&buf[..n])
        };
        if read(GetWindowTextW) == "Hybris" && read(GetClassNameW) == "Window Class" {
            s.found = hwnd as isize;
            return 0;
        }
        1
    }
    let mut s = Search { owner, found: 0 };
    unsafe { EnumWindows(each, &mut s as *mut Search as isize) };
    (s.found != 0).then_some(s.found)
}

/// Mette una immagine negli appunti: bitmap (CF_DIB, per Paint, Word...) e il PNG intero nel
/// formato "PNG" (per browser e app di chat, che lo preferiscono e tengono la qualità).
pub fn copy_image(dib: &[u8], png: &[u8]) -> bool {
    unsafe fn put(format: u32, bytes: &[u8]) -> bool {
        unsafe {
            let mem = GlobalAlloc(GMEM_MOVEABLE, bytes.len());
            if mem.is_null() {
                return false;
            }
            let p = GlobalLock(mem) as *mut u8;
            if p.is_null() {
                GlobalFree(mem);
                return false;
            }
            std::ptr::copy_nonoverlapping(bytes.as_ptr(), p, bytes.len());
            GlobalUnlock(mem);
            if SetClipboardData(format, mem).is_null() {
                GlobalFree(mem);
                return false;
            }
            true
        }
    }
    unsafe {
        if OpenClipboard(std::ptr::null_mut()) == 0 {
            return false;
        }
        EmptyClipboard();
        let ok = put(CF_DIB, dib);
        let fmt = RegisterClipboardFormatW(wide("PNG").as_ptr());
        if ok && fmt != 0 {
            put(fmt, png);
        }
        CloseClipboard();
        ok
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn instance_name_depends_on_data_dir_only() {
        let a = instance_name(std::path::Path::new(r"C:\Users\X\AppData\Roaming\Hybris"));
        assert_eq!(a, instance_name(std::path::Path::new(r"c:\users\x\appdata\roaming\HYBRIS")), "maiuscole uguali per Windows");
        assert_ne!(a, instance_name(std::path::Path::new(r"D:\prova\roaming\Hybris")));
        assert!(a.starts_with("Local\\Hybris-") && a.len() == "Local\\Hybris-".len() + 16);
    }

    #[test]
    fn geometry_is_desktop_sized_and_centred() {
        let full_hd = Rect { left: 0, top: 0, right: 1920, bottom: 1032 };
        let (x, y, w, h) = initial_geometry(full_hd, 1.0);
        assert_eq!((w, h), (1382, 877));
        assert_eq!((x, y), (269, 77));
        // Schermo piccolo: almeno 960×640 ma mai oltre l'area.
        let small = Rect { left: 0, top: 0, right: 1024, bottom: 600 };
        let (_, _, w, h) = initial_geometry(small, 1.0);
        assert_eq!((w, h), (960, 600));
        // 4K al 150%: niente finestra enorme oltre 1680 logici.
        let big = Rect { left: 0, top: 0, right: 3840, bottom: 2088 };
        let (_, _, w, _) = initial_geometry(big, 1.5);
        assert_eq!(w, 2520);
        assert!(work_area().is_some());
    }
}

#[cfg(test)]
mod multi_tests {
    #[test]
    fn split_multi_select() {
        let w = |s: &str| s.encode_utf16().collect::<Vec<u16>>();
        assert_eq!(super::split_multi(&w("C:\\Musica\\a.flac\0\0")), vec![std::path::PathBuf::from("C:\\Musica\\a.flac")]);
        assert_eq!(
            super::split_multi(&w("C:\\Musica\0a.flac\0b è.mp3\0\0")),
            vec![std::path::PathBuf::from("C:\\Musica\\a.flac"), std::path::PathBuf::from("C:\\Musica\\b è.mp3")]
        );
        assert!(super::split_multi(&w("\0\0")).is_empty());
    }
}
