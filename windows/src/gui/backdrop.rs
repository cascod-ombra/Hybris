//! Fondo dell'intestazione di playlist, album, artista e podcast (DetailBackdrop di Android): la
//! copertina sfocata (per l'artista la foto nitida) dietro il titolo, che svanisce nel fondo pagina.
//! Slint non sfoca: la copia sfocata si fa qui una volta per copertina, in un thread, da una copia
//! piccola (piccola e poi ingrandita non costa niente), e ne restano poche in memoria.

use std::collections::HashSet;

use image::RgbaImage;
use image::imageops::{self, FilterType};
use slint::{ComponentHandle, Image, Rgba8Pixel, SharedPixelBuffer};

use super::{App, model, with_app};
use crate::covers;

/// Lato della copia piccola su cui si sfoca.
const SMALL_SIDE: u32 = 64;
/// Circa il 6 % del lato, per una transizione morbida anche su finestre larghe.
const SIGMA: f32 = 4.0;
/// Lato dell'immagine consegnata: ingrandita qui con filtro, perché il renderer Leggero ingrandisce
/// a pixel pieni e da 64 px si vedrebbero i quadretti.
const OUT_SIDE: u32 = 384;
/// Quante copertine sfocate restano pronte (576 KB l'una).
const KEEP: usize = 4;

/// Copia sfocata di una copertina RGBA; `None` se i dati non sono un'immagine.
pub fn blurred(width: u32, height: u32, rgba: &[u8]) -> Option<RgbaImage> {
    if width == 0 || height == 0 || rgba.len() != width as usize * height as usize * 4 {
        return None;
    }
    let img = RgbaImage::from_raw(width, height, rgba.to_vec())?;
    let small = if width > SMALL_SIDE && height > SMALL_SIDE {
        imageops::thumbnail(&img, SMALL_SIDE, SMALL_SIDE)
    } else {
        imageops::resize(&img, SMALL_SIDE, SMALL_SIDE, FilterType::Triangle)
    };
    Some(imageops::resize(&imageops::blur(&small, SIGMA), OUT_SIDE, OUT_SIDE, FilterType::CatmullRom))
}

/// Il fondo che vuole la pagina mostrata e le copie sfocate già pronte.
#[derive(Default)]
pub struct Backdrops {
    /// Copertina della pagina in vista e se va nitida (foto dell'artista).
    want: Option<(String, bool)>,
    /// Pronte, dalla meno alla più recente.
    ready: Vec<(String, Image)>,
    busy: HashSet<String>,
}

impl Backdrops {
    /// La pagina è cambiata (o ridisegnata).
    pub fn set_want(&mut self, want: Option<(String, bool)>) {
        self.want = want.filter(|w| !w.0.is_empty());
    }

    pub fn wants(&self, url: &str) -> bool {
        self.want.as_ref().is_some_and(|w| w.0 == url)
    }

    /// Copia pronta di `url`, che diventa la più recente.
    fn get(&mut self, url: &str) -> Option<Image> {
        let i = self.ready.iter().position(|e| e.0 == url)?;
        let e = self.ready.remove(i);
        let img = e.1.clone();
        self.ready.push(e);
        Some(img)
    }

    /// Una copia finita: si tiene, ma a schermo va solo se la pagina vuole ancora quella (una
    /// copertina arrivata tardi non finisce sulla pagina sbagliata).
    fn put(&mut self, url: &str, img: Image) {
        self.busy.remove(url);
        self.ready.retain(|e| e.0 != url);
        self.ready.push((url.to_string(), img));
        let extra = self.ready.len().saturating_sub(KEEP);
        self.ready.drain(..extra);
    }

    /// La sfocata da mostrare adesso, se è pronta.
    fn current(&mut self) -> Option<Image> {
        let url = self.want.as_ref().filter(|w| !w.1)?.0.clone();
        self.get(&url)
    }
}

fn to_image(px: &RgbaImage) -> Image {
    Image::from_rgba8(SharedPixelBuffer::<Rgba8Pixel>::clone_from_slice(px.as_raw(), px.width(), px.height()))
}

impl App {
    /// Porta nella finestra il fondo della pagina mostrata; se manca, lo prepara.
    pub(crate) fn apply_backdrop(&mut self) {
        let Some((url, sharp)) = self.backdrop.want.clone() else {
            self.ui.set_backdrop_mode(0);
            self.ui.set_backdrop(Image::default());
            return;
        };
        if sharp {
            model::request(&url, covers::HERO, false);
            self.ui.set_backdrop(model::image(&url, covers::HERO));
            self.ui.set_backdrop_mode(2);
            return;
        }
        self.ui.set_backdrop_mode(1);
        let ready = self.backdrop.current();
        let missing = ready.is_none();
        self.ui.set_backdrop(ready.unwrap_or_default());
        if !missing || self.backdrop.busy.contains(&url) {
            return;
        }
        // La stessa copia che mostra l'intestazione: nessuno scaricamento in più.
        let Some(entry) = model::cached(&url, covers::MEDIUM) else {
            model::request(&url, covers::MEDIUM, false);
            return;
        };
        let Some(pixels) = entry.image.to_rgba8() else { return };
        self.backdrop.busy.insert(url.clone());
        std::thread::spawn(move || {
            let out = blurred(pixels.width(), pixels.height(), pixels.as_bytes());
            let _ = slint::invoke_from_event_loop(move || {
                with_app(move |app| {
                    match out {
                        Some(px) => app.backdrop.put(&url, to_image(&px)),
                        None => return,
                    }
                    app.apply_backdrop();
                    app.ui.window().request_redraw();
                })
            });
        });
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn solid(w: u32, h: u32, c: [u8; 4]) -> Vec<u8> {
        c.repeat((w * h) as usize)
    }

    #[test]
    fn blur_keeps_the_colours_where_they_were() {
        // Metà rossa e metà blu: i bordi restano dei loro colori, il centro si mescola.
        let (w, h) = (192u32, 192u32);
        let px: Vec<u8> = (0..w * h).flat_map(|i| if i % w < w / 2 { [255, 0, 0, 255] } else { [0, 0, 255, 255] }).collect();
        let start = std::time::Instant::now();
        let out = blurred(w, h, &px).unwrap();
        eprintln!("Sfocatura {w}x{h} → {OUT_SIDE}x{OUT_SIDE}: {:?}", start.elapsed());
        let row: Vec<_> = out.rows().nth(190).unwrap().map(|p| p[2]).collect();
        assert!(row.windows(2).all(|p| p[0].abs_diff(p[1]) <= 6));
        assert_eq!(out.dimensions(), (OUT_SIDE, OUT_SIDE));
        let left = out.get_pixel(10, 190);
        let right = out.get_pixel(OUT_SIDE - 10, 190);
        let mid = out.get_pixel(OUT_SIDE / 2, 190);
        assert!(left[0] > 240 && left[2] < 15, "{left:?}");
        assert!(right[2] > 240 && right[0] < 15, "{right:?}");
        assert!(mid[0] > 70 && mid[2] > 70, "{mid:?}");
    }

    #[test]
    fn tiny_and_broken_covers_do_not_panic() {
        let one = blurred(1, 1, &solid(1, 1, [10, 200, 30, 255])).unwrap();
        assert_eq!(one.dimensions(), (OUT_SIDE, OUT_SIDE));
        assert_eq!(one.get_pixel(5, 5).0, [10, 200, 30, 255]);
        assert!(blurred(3, 200, &solid(3, 200, [1, 2, 3, 255])).is_some(), "stretta e lunga");
        assert!(blurred(0, 10, &[]).is_none());
        assert!(blurred(4, 4, &[0; 7]).is_none(), "dati mancanti");
    }

    fn img(side: u32) -> Image {
        to_image(&RgbaImage::new(side, side))
    }

    #[test]
    fn a_late_cover_never_lands_on_the_wrong_page() {
        let mut b = Backdrops::default();
        b.set_want(Some(("b".into(), false)));
        // Arriva la copertina della pagina lasciata: si tiene, ma non si mostra.
        b.put("a", img(2));
        assert!(b.current().is_none());
        b.put("b", img(3));
        assert_eq!(b.current().unwrap().size().width, 3);
        // Tornando ad "a" è già pronta; senza copertina non si vuole niente.
        b.set_want(Some(("a".into(), false)));
        assert_eq!(b.current().unwrap().size().width, 2);
        b.set_want(Some((String::new(), false)));
        assert!(b.current().is_none() && !b.wants(""));
        b.set_want(None);
        assert!(b.current().is_none() && !b.wants("a"));
        // La foto nitida dell'artista non passa dalle sfocate.
        b.set_want(Some(("a".into(), true)));
        assert!(b.current().is_none());
    }

    #[test]
    fn blurred_cache_stays_small_and_drops_the_oldest() {
        let mut b = Backdrops::default();
        for url in ["a", "b", "c", "d"] {
            b.put(url, img(1));
        }
        assert!(b.get("a").is_some(), "usata: diventa la più recente");
        b.put("e", img(1));
        assert_eq!(b.ready.len(), KEEP);
        assert!(b.get("b").is_none() && b.get("a").is_some() && b.get("e").is_some());
        // La stessa copertina rimessa non occupa due posti.
        b.put("e", img(2));
        assert_eq!(b.ready.iter().filter(|e| e.0 == "e").count(), 1);
    }
}
