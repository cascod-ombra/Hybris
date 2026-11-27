//! Copertine: scaricate e ridimensionate su 4 thread in sottofondo, con il colore per il mini
//! player e il player grande calcolato come su Android (CoverColor.kt). Le immagini pronte
//! tornano all'interfaccia come pixel RGBA; la cache vive nel thread dell'interfaccia (gui.rs).

use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::mpsc;
use std::sync::{Arc, Mutex};

use image::imageops::FilterType;
use image::{DynamicImage, RgbaImage};

// Misure in pixel logici, vicine a quelle mostrate: il renderer software di Slint, quando
// rimpicciolisce un'immagine più di 2 volte, salta dei pixel e la copertina viene sgranata.
// Il ridimensionamento di qualità (filtro a media) lo fa quindi il loader, alla misura giusta.
/// Lato delle copertine delle righe (righe da 44–56 px).
pub const SMALL: u32 = 56;
/// Lato delle copertine delle schede (156 px) e del risultato principale (96 px).
pub const MEDIUM: u32 = 192;
/// Lato delle copertine grandi (player, intestazioni di album e artista).
pub const BIG: u32 = 544;

/// Scala dello schermo (1.0 = 96 DPI), in bit di f32: le misure qui sopra la moltiplicano.
static SCALE: AtomicU32 = AtomicU32::new(0x3F80_0000);

pub fn set_scale(scale: f32) {
    if scale.is_finite() && scale > 0.0 {
        SCALE.store(scale.to_bits(), Ordering::Relaxed);
    }
}

/// Lato in pixel fisici per una misura logica.
pub fn physical(size: u32) -> u32 {
    ((size as f32) * f32::from_bits(SCALE.load(Ordering::Relaxed))).round().max(1.0) as u32
}

pub struct Loaded {
    pub key: String,
    pub pixels: Option<RgbaImage>,
    /// Colore scurito della copertina (solo per le richieste con `tint`).
    pub tint: Option<[u8; 3]>,
}

struct Job {
    key: String,
    url: String,
    size: u32,
    tint: bool,
}

pub struct Loader {
    tx: mpsc::Sender<Job>,
}

/// Chiave di cache: la stessa copertina può servire in due misure.
pub fn key(url: &str, size: u32) -> String {
    format!("{size}|{url}")
}

impl Loader {
    pub fn new(http: ureq::Agent, done: impl Fn(Loaded) + Send + Sync + 'static) -> Loader {
        let (tx, rx) = mpsc::channel::<Job>();
        let rx = Arc::new(Mutex::new(rx));
        let done = Arc::new(done);
        for _ in 0..4 {
            let (rx, done, http) = (rx.clone(), done.clone(), http.clone());
            std::thread::spawn(move || {
                loop {
                    let job = {
                        let Ok(r) = rx.lock() else { return };
                        match r.recv() {
                            Ok(j) => j,
                            Err(_) => return,
                        }
                    };
                    let px = physical(job.size);
                    let img = fetch(&http, &sized_url(&job.url, px)).and_then(|bytes| prepare(&bytes, &job.url));
                    let tint = if job.tint { img.as_ref().map(tone) } else { None };
                    let pixels = img.map(|i| image::imageops::resize(&i, px, px, FilterType::Triangle));
                    done(Loaded { key: job.key, pixels, tint });
                }
            });
        }
        Loader { tx }
    }

    pub fn request(&self, url: &str, size: u32, tint: bool) {
        let _ = self.tx.send(Job { key: key(url, size), url: url.to_string(), size, tint });
    }
}

fn fetch(http: &ureq::Agent, url: &str) -> Option<Vec<u8>> {
    let mut r = http.get(url).call().ok()?;
    if !r.status().is_success() {
        return None;
    }
    r.body_mut().with_config().limit(8 * 1024 * 1024).read_to_vec().ok()
}

/// Le copertine di YouTube Music (googleusercontent) si chiedono già della misura giusta.
pub fn sized_url(url: &str, size: u32) -> String {
    let re = regex_lite::Regex::new(r"=w\d+-h\d+[^/]*$").expect("regex");
    if re.is_match(url) { re.replace(url, format!("=w{size}-h{size}-l90-rj").as_str()).into_owned() } else { url.to_string() }
}

/// Ritaglio quadrato al centro. hqdefault/sddefault sono 4:3 con bande nere sopra e sotto il
/// 16:9: come su Android si tiene solo i 3/4 centrali, che le lasciano fuori.
fn prepare(bytes: &[u8], url: &str) -> Option<RgbaImage> {
    let img: DynamicImage = image::load_from_memory(bytes).ok()?;
    let (w, h) = (img.width(), img.height());
    if w == 0 || h == 0 {
        return None;
    }
    let mut side = w.min(h);
    if url.contains("/hqdefault") || url.contains("/sddefault") {
        side = side * 3 / 4;
    }
    let side = side.max(1);
    Some(img.crop_imm((w - side) / 2, (h - side) / 2, side, side).to_rgba8())
}

/// Media dei pixel pesata sulla saturazione, poi saturazione al massimo 0,70 e luminosità tra
/// 0,22 e 0,40: il testo bianco resta leggibile (stessi numeri di CoverColors.tone su Android).
pub fn tone(img: &RgbaImage) -> [u8; 3] {
    let small = image::imageops::resize(img, 24, 24, FilterType::Triangle);
    let (mut r, mut g, mut b, mut wsum) = (0f64, 0f64, 0f64, 0f64);
    for p in small.pixels() {
        let [pr, pg, pb, _] = p.0;
        let (_, s, v) = rgb_to_hsv(pr, pg, pb);
        let w = 0.05 + (s * v) as f64;
        r += pr as f64 * w;
        g += pg as f64 * w;
        b += pb as f64 * w;
        wsum += w;
    }
    let (h, s, v) = rgb_to_hsv((r / wsum) as u8, (g / wsum) as u8, (b / wsum) as u8);
    hsv_to_rgb(h, s.min(0.70), v.clamp(0.22, 0.40))
}

fn rgb_to_hsv(r: u8, g: u8, b: u8) -> (f32, f32, f32) {
    let (r, g, b) = (r as f32 / 255.0, g as f32 / 255.0, b as f32 / 255.0);
    let max = r.max(g).max(b);
    let min = r.min(g).min(b);
    let d = max - min;
    let h = if d == 0.0 {
        0.0
    } else if max == r {
        60.0 * ((g - b) / d).rem_euclid(6.0)
    } else if max == g {
        60.0 * ((b - r) / d + 2.0)
    } else {
        60.0 * ((r - g) / d + 4.0)
    };
    let s = if max == 0.0 { 0.0 } else { d / max };
    (h, s, max)
}

fn hsv_to_rgb(h: f32, s: f32, v: f32) -> [u8; 3] {
    let c = v * s;
    let x = c * (1.0 - ((h / 60.0).rem_euclid(2.0) - 1.0).abs());
    let m = v - c;
    let (r, g, b) = match (h / 60.0) as u32 {
        0 => (c, x, 0.0),
        1 => (x, c, 0.0),
        2 => (0.0, c, x),
        3 => (0.0, x, c),
        4 => (x, 0.0, c),
        _ => (c, 0.0, x),
    };
    [((r + m) * 255.0).round() as u8, ((g + m) * 255.0).round() as u8, ((b + m) * 255.0).round() as u8]
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn sized_url_rewrites_only_googleusercontent_sizes() {
        assert_eq!(
            sized_url("https://lh3.googleusercontent.com/abc=w120-h120-l90-rj", 544),
            "https://lh3.googleusercontent.com/abc=w544-h544-l90-rj"
        );
        let yt = "https://i.ytimg.com/vi/x/hqdefault.jpg?sqp=1";
        assert_eq!(sized_url(yt, 544), yt);
    }

    #[test]
    fn tone_is_dark_and_keeps_hue() {
        // Rosso pieno: tinta rossa, luminosità al massimo 0,40, saturazione al massimo 0,70.
        let img = RgbaImage::from_pixel(10, 10, image::Rgba([230, 20, 20, 255]));
        let [r, g, b] = tone(&img);
        assert!(r > g && r > b, "{r} {g} {b}");
        assert!(r <= 103, "troppo chiaro: {r}");
        // Grigio: resta grigio scuro, mai sotto 0,22 di luminosità.
        let [r, g, b] = tone(&RgbaImage::from_pixel(4, 4, image::Rgba([10, 10, 10, 255])));
        assert!(r == g && g == b && r >= 55, "{r} {g} {b}");
    }

    #[test]
    fn prepare_crops_square_and_drops_bands() {
        let mut png = Vec::new();
        DynamicImage::ImageRgba8(RgbaImage::new(480, 360))
            .write_to(&mut std::io::Cursor::new(&mut png), image::ImageFormat::Png)
            .unwrap();
        assert_eq!(prepare(&png, "https://i.ytimg.com/vi/x/hqdefault.jpg").unwrap().dimensions(), (270, 270));
        assert_eq!(prepare(&png, "https://lh3.googleusercontent.com/a=w60-h60").unwrap().dimensions(), (360, 360));
        assert!(prepare(b"non un'immagine", "x").is_none());
    }
}
