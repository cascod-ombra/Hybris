//! Piccole cose di Windows senza dipendenze in più: area di lavoro dello schermo (per la misura
//! iniziale della finestra) e tasti multimediali globali (Play/Pausa, Avanti, Indietro, Stop).

use std::ffi::c_void;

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
    pt: (i32, i32),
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

#[cfg(test)]
mod tests {
    use super::*;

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
