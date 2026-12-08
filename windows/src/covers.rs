//! Copertine: scaricate e ridimensionate su 4 thread in sottofondo, con il colore per il mini
//! player e il player grande calcolato come su Android (CoverColor.kt). Le immagini pronte
//! tornano all'interfaccia come pixel RGBA; la cache in RAM vive nel thread dell'interfaccia
//! (gui/model.rs), i byte scaricati restano anche su disco (covercache.rs).

use std::sync::atomic::{AtomicU32, Ordering};
use std::sync::mpsc;
use std::sync::{Arc, Mutex, OnceLock};
use std::time::Instant;

use image::imageops::FilterType;
use image::{DynamicImage, RgbaImage};

use crate::covercache::DiskCache;

// Misure in pixel logici, vicine a quelle mostrate: il renderer software di Slint, quando
// rimpicciolisce un'immagine più di 2 volte, salta dei pixel e la copertina viene sgranata.
// Il ridimensionamento di qualità (filtro a media) lo fa quindi il loader, alla misura giusta.
/// Lato delle copertine delle righe (righe da 44–56 px).
pub const SMALL: u32 = 56;
/// Lato delle copertine delle schede (156 px) e del risultato principale (96 px).
pub const MEDIUM: u32 = 192;
/// Lato delle copertine grandi (player, intestazioni di album e artista).
pub const BIG: u32 = 544;
/// Copertina dei riquadri di "Sfoglia tutto" (quadrato alto quanto il riquadro 16:9).
pub const TILE: u32 = 288;
/// Foto dell'intestazione artista: larga quanto la finestra, ritagliata in altezza (con 544 px
/// veniva allargata più di 2 volte e si vedeva sgranata).
pub const HERO: u32 = 1280;
/// Copertina del pannello In riproduzione a destra (lato 270–370 px).
pub const PANEL: u32 = 384;
/// Copertina del player: fino a 1080 px come Android 1.24 (alta risoluzione anche a schermo intero).
pub const PLAYER: u32 = 1080;
/// Oltre questo lato non serve chiedere di più (e la memoria resta sotto controllo).
const MAX_PX: u32 = 2048;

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
    /// Accento del tema Adattivo per questa copertina (solo con `tint`).
    pub accent: Option<[u8; 3]>,
    /// Non arrivata per un errore che può passare (rete lenta, offline, 5xx): non si ricorda come
    /// copertina mancante, così la riga la richiede di nuovo.
    pub transient: bool,
    /// La richiesta voleva anche il colore (per richiederla uguale).
    pub wants_tint: bool,
}

struct Job {
    key: String,
    url: String,
    size: u32,
    tint: bool,
    asked: Instant,
}

/// Da dove arriva una copertina (per la traccia HYBRIS_COVER_TRACE).
#[derive(Clone, Copy, Debug, PartialEq)]
enum Src {
    Net,
    Disk,
    Missing,
    /// Errore di rete anche dopo i tentativi.
    Failed,
}

impl Src {
    fn label(self) -> &'static str {
        match self {
            Src::Net => "rete",
            Src::Disk => "disco",
            Src::Missing => "niente",
            Src::Failed => "errore",
        }
    }
}

/// Con HYBRIS_COVER_TRACE ogni copertina scrive una riga in diagnostics.log: quando arriva
/// dall'avvio del loader, quanto ha atteso, da dove e quanti byte. Serve a misurare.
fn trace_on() -> bool {
    static ON: OnceLock<bool> = OnceLock::new();
    *ON.get_or_init(|| std::env::var_os("HYBRIS_COVER_TRACE").is_some())
}

static START: OnceLock<Instant> = OnceLock::new();

/// Cache su disco, aperta dal loader dell'app (il comando da riga di comando non la usa).
static DISK: OnceLock<DiskCache> = OnceLock::new();

pub struct Loader {
    tx: mpsc::Sender<Job>,
}

/// Chiave di cache: la stessa copertina può servire in due misure.
pub fn key(url: &str, size: u32) -> String {
    format!("{size}|{url}")
}

impl Loader {
    pub fn new(http: ureq::Agent, done: impl Fn(Loaded) + Send + Sync + 'static) -> Loader {
        START.get_or_init(Instant::now);
        DISK.get_or_init(|| DiskCache::new(crate::store::cover_cache_dir(), crate::covercache::LIMIT_BYTES));
        // Lo spazio si controlla in sottofondo, senza ritardare le prime copertine.
        std::thread::spawn(|| {
            if let Some(d) = DISK.get() {
                d.trim();
            }
        });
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
                    let px = physical(job.size).min(MAX_PX);
                    let (img, src, bytes) = load(&http, &job.url, px);
                    let avg = if job.tint { img.as_ref().map(average) } else { None };
                    let tint = avg.map(tone_of);
                    let accent = avg.map(|[r, g, b]| {
                        let a = crate::theme::adaptive_accent(crate::theme::Rgb(r, g, b));
                        [a.0, a.1, a.2]
                    });
                    // Mai ingrandire: un'immagine più piccola resta della sua misura.
                    let pixels = img.map(|i| {
                        let side = px.min(i.width());
                        if side == i.width() { i } else { image::imageops::resize(&i, side, side, FilterType::Triangle) }
                    });
                    if trace_on() {
                        let since = START.get().map(|s| s.elapsed().as_millis()).unwrap_or(0);
                        crate::diag::log(format!(
                            "copertina +{since} ms, attesa {} ms, {}, {bytes} B, {px} px",
                            job.asked.elapsed().as_millis(),
                            src.label()
                        ));
                    }
                    let transient = src == Src::Failed;
                    done(Loaded { key: job.key, pixels, tint, accent, transient, wants_tint: job.tint });
                }
            });
        }
        Loader { tx }
    }

    pub fn request(&self, url: &str, size: u32, tint: bool) {
        let _ = self.tx.send(Job { key: key(url, size), url: url.to_string(), size, tint, asked: Instant::now() });
    }
}

/// Copertina quadrata per un lato in pixel fisici (non ancora ridimensionata). Gli indirizzi
/// "duo:" dei riquadri di Sfoglia tutto tornano già in bicromia.
pub fn load_image(http: &ureq::Agent, url: &str, px: u32) -> Option<RgbaImage> {
    load(http, url, px).0
}

/// Come [`load_image`], con da dove arriva la copertina e quanti byte sono stati letti.
fn load(http: &ureq::Agent, url: &str, px: u32) -> (Option<RgbaImage>, Src, usize) {
    // Copertina incorporata in un tuo file: è già su disco, niente rete né cache.
    if url.starts_with(crate::personal::ART_SCHEME) {
        let img = crate::personal::art_bytes(url).and_then(|b| prepare(&b, url));
        return (img, Src::Disk, 0);
    }
    // Copertina di playlist scelta a mano: file nella cartella dell'app.
    if url.starts_with(crate::playlistcover::SCHEME) {
        let img = crate::playlistcover::bytes(url).and_then(|b| prepare(&b, url));
        return (img, Src::Disk, 0);
    }
    // Riquadri di Sfoglia tutto: si ritaglia una parte ingrandita, quindi si chiede più grande.
    let (duo, url) = match parse_duo(url) {
        Some((t, u)) => (Some(t), u),
        None => (None, url),
    };
    let want = if duo.is_some() { (px as f32 * DUO_ZOOM).round() as u32 } else { px };
    // Fotogrammi dei video in grande: maxresdefault (1280x720, senza bande) al posto
    // di hq/sd (480x360 e 640x480); se il video non l'ha, quello di prima.
    let big = big_frame(url, want);
    let bytes = std::cell::Cell::new(0usize);
    let src = std::cell::Cell::new(Src::Missing);
    let disk = DISK.get();
    let get = |u: &str, crop: &str| {
        if let Some(d) = disk {
            if let Some(b) = d.get(u) {
                if let Some(img) = prepare(&b, crop) {
                    src.set(Src::Disk);
                    return Some(img);
                }
                d.remove(u);
            }
            if d.known_missing(u) {
                return None;
            }
        }
        // Un errore che può passare (timeout con molte copertine insieme, 5xx, 429) si riprova due
        // volte: prima la copertina restava vuota per tutta la sessione (es. i brani in coda).
        let mut got = fetch(http, u);
        for wait in [700, 2500] {
            if !matches!(got, Fetched::Failed) {
                break;
            }
            std::thread::sleep(std::time::Duration::from_millis(wait));
            got = fetch(http, u);
        }
        match got {
            Fetched::Bytes(b) => {
                bytes.set(bytes.get() + b.len());
                let img = prepare(&b, crop)?;
                if let Some(d) = disk {
                    d.put(u, &b);
                }
                src.set(Src::Net);
                Some(img)
            }
            Fetched::NotFound => {
                if let Some(d) = disk {
                    d.mark_missing(u);
                }
                None
            }
            Fetched::Failed => {
                src.set(Src::Failed);
                None
            }
        }
    };
    let mut img = big.as_deref().and_then(|u| get(u, u)).or_else(|| get(&sized_url(url, want), url));
    // Indirizzo che non c'è o immagine rovinata: le riserve (la misura originale, gli altri
    // fotogrammi dello stesso video), come fa Android con lowResThumbUrl. Non dopo un errore di
    // rete: lì si riprova lo stesso indirizzo più tardi.
    if img.is_none() && src.get() != Src::Failed {
        for alt in fallbacks(url, want) {
            img = get(&alt, &alt);
            if img.is_some() || src.get() == Src::Failed {
                break;
            }
        }
    }
    let img = img.map(|img| match duo {
        Some(t) => duotone(&img, t),
        None => img,
    });
    (img, src.get(), bytes.get())
}

enum Fetched {
    Bytes(Vec<u8>),
    /// 404 o 410: l'indirizzo non c'è (si ricorda su disco). Gli altri errori no: offline,
    /// 5xx o 429 possono passare.
    NotFound,
    Failed,
}

fn fetch(http: &ureq::Agent, url: &str) -> Fetched {
    let Ok(mut r) = http.get(url).call() else { return Fetched::Failed };
    let status = r.status().as_u16();
    if status == 404 || status == 410 {
        return Fetched::NotFound;
    }
    if !r.status().is_success() {
        return Fetched::Failed;
    }
    match r.body_mut().with_config().limit(8 * 1024 * 1024).read_to_vec() {
        Ok(b) if !b.is_empty() => Fetched::Bytes(b),
        _ => Fetched::Failed,
    }
}

/// Fotogramma grande di un video di i.ytimg.com (mq/hq/sd → maxres) quando serve oltre 300 px.
pub fn big_frame(url: &str, px: u32) -> Option<String> {
    if px <= 300 {
        return None;
    }
    let re = regex_lite::Regex::new(r"^(https://i\.ytimg\.com/vi(?:_webp)?/[^/]+/)(?:mq|hq|sd)default\.(?:jpg|webp)(?:\?.*)?$").expect("regex");
    re.captures(url).map(|c| format!("{}maxresdefault.jpg", &c[1]))
}

/// Indirizzi di riserva per una copertina non trovata: la misura originale se è stata cambiata,
/// poi per i fotogrammi dei video quelli che YouTube ha sempre (hq, poi mq).
pub fn fallbacks(url: &str, size: u32) -> Vec<String> {
    let mut out = Vec::new();
    let sized = sized_url(url, size);
    if sized != url {
        out.push(url.to_string());
    }
    let re = regex_lite::Regex::new(r"^https://i\.ytimg\.com/vi(?:_webp)?/([^/]+)/").expect("regex");
    if let Some(c) = re.captures(url) {
        for f in ["hqdefault", "mqdefault"] {
            let alt = format!("https://i.ytimg.com/vi/{}/{f}.jpg", &c[1]);
            if !url.starts_with(&alt) {
                out.push(alt);
            }
        }
    }
    out
}

/// Le copertine di YouTube Music (googleusercontent) si chiedono già della misura giusta.
pub fn sized_url(url: &str, size: u32) -> String {
    let re = regex_lite::Regex::new(r"=w\d+-h\d+[^/]*$").expect("regex");
    if re.is_match(url) { re.replace(url, format!("=w{size}-h{size}-l90-rj", size = size).as_str()).into_owned() } else { url.to_string() }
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

/// Ingrandimento della copertina nei riquadri (scaleX/Y 1.45 di DuotoneArt su Android).
const DUO_ZOOM: f32 = 1.45;

/// "duo:RRGGBB:<url>" → colore della categoria e indirizzo vero.
pub fn parse_duo(url: &str) -> Option<([u8; 3], &str)> {
    let rest = url.strip_prefix("duo:")?;
    let (hex, real) = rest.split_once(':')?;
    let v = u32::from_str_radix(hex, 16).ok().filter(|_| hex.len() == 6)?;
    Some(([(v >> 16) as u8, (v >> 8) as u8, v as u8], real))
}

/// Copertina "a colori della categoria" (DuotoneArt di Android): ingrandita di 1,45 verso l'alto
/// (taglia le scritte in basso), in bianco e nero moltiplicata per il colore schiarito del 15 %,
/// e il bordo sinistro che sfuma nel colore pieno (stop 0 → 1, 0,2 → 0,85, 0,55 → 0).
pub fn duotone(img: &RgbaImage, tint: [u8; 3]) -> RgbaImage {
    let s = img.width().min(img.height());
    let c = ((s as f32 / DUO_ZOOM).round() as u32).clamp(1, s.max(1));
    let x0 = (s - c) / 2;
    let y0 = ((s - c) as f32 * 0.12).round() as u32;
    let t = tint.map(f32::from);
    let m = t.map(|v| v * 0.85 + 255.0 * 0.15);
    let mut out = RgbaImage::new(c, c);
    for (x, y, p) in out.enumerate_pixels_mut() {
        let [r, g, b, _] = img.get_pixel(x0 + x, y0 + y).0;
        // Stessi pesi di ColorMatrix.setToSaturation(0).
        let gray = 0.213 * r as f32 + 0.715 * g as f32 + 0.072 * b as f32;
        let a = duo_alpha((x as f32 + 0.5) / c as f32);
        let ch = |i: usize| (gray * m[i] / 255.0 * (1.0 - a) + t[i] * a).round().clamp(0.0, 255.0) as u8;
        *p = image::Rgba([ch(0), ch(1), ch(2), 255]);
    }
    out
}

fn duo_alpha(f: f32) -> f32 {
    if f < 0.2 {
        1.0 - 0.15 * f / 0.2
    } else if f < 0.55 {
        0.85 * (1.0 - (f - 0.2) / 0.35)
    } else {
        0.0
    }
}

/// Media dei pixel pesata sulla saturazione, poi saturazione al massimo 0,70 e luminosità tra
/// 0,22 e 0,40: il testo bianco resta leggibile (stessi numeri di CoverColors.tone su Android).
pub fn tone(img: &RgbaImage) -> [u8; 3] {
    tone_of(average(img))
}

fn tone_of(avg: [u8; 3]) -> [u8; 3] {
    let (h, s, v) = rgb_to_hsv(avg[0], avg[1], avg[2]);
    hsv_to_rgb(h, s.min(0.70), v.clamp(0.22, 0.40))
}

/// Media dei pixel (24x24) pesata sulla saturazione: i pixel quasi grigi o neri pesano poco.
pub fn average(img: &RgbaImage) -> [u8; 3] {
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
    [(r / wsum) as u8, (g / wsum) as u8, (b / wsum) as u8]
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
        assert_eq!(big_frame("https://i.ytimg.com/vi/abc/hqdefault.jpg?sqp=1", 1080).as_deref(), Some("https://i.ytimg.com/vi/abc/maxresdefault.jpg"));
        assert_eq!(big_frame("https://i.ytimg.com/vi/abc/mqdefault.jpg", 1080).as_deref(), Some("https://i.ytimg.com/vi/abc/maxresdefault.jpg"));
        assert_eq!(big_frame("https://i.ytimg.com/vi/abc/hqdefault.jpg", 192), None);
        assert_eq!(big_frame("https://i.ytimg.com/vi/abc/hq720.jpg", 1080), None);
        assert_eq!(big_frame("https://lh3.googleusercontent.com/x=w544-h544", 1080), None);
        let yt = "https://i.ytimg.com/vi/x/hqdefault.jpg?sqp=1";
        assert_eq!(sized_url(yt, 544), yt);
    }

    #[test]
    fn fallbacks_try_original_size_then_other_frames() {
        assert_eq!(
            fallbacks("https://lh3.googleusercontent.com/abc=w120-h120-l90-rj", 544),
            vec!["https://lh3.googleusercontent.com/abc=w120-h120-l90-rj".to_string()]
        );
        assert_eq!(
            fallbacks("https://i.ytimg.com/vi/xyz/sddefault.jpg?sqp=1", 192),
            vec!["https://i.ytimg.com/vi/xyz/hqdefault.jpg".to_string(), "https://i.ytimg.com/vi/xyz/mqdefault.jpg".to_string()]
        );
        // Già il fotogramma di riserva: niente giri a vuoto su se stesso.
        assert_eq!(fallbacks("https://i.ytimg.com/vi/xyz/mqdefault.jpg", 56), vec!["https://i.ytimg.com/vi/xyz/hqdefault.jpg".to_string()]);
        assert!(fallbacks("https://example.com/a.jpg", 56).is_empty());
    }

    #[test]
    fn duotone_tints_crops_and_fades_left_edge() {
        assert_eq!(parse_duo("duo:E0637F:https://a/b:c"), Some(([0xE0, 0x63, 0x7F], "https://a/b:c")));
        assert_eq!(parse_duo("https://a"), None);
        assert_eq!(parse_duo("duo:XYZ:https://a"), None);
        assert_eq!(parse_duo("duo:FFF:https://a"), None);
        let white = RgbaImage::from_pixel(145, 145, image::Rgba([255, 255, 255, 255]));
        let d = duotone(&white, [200, 100, 0]);
        assert_eq!(d.width(), 100, "ritaglio di 1/1,45");
        // A sinistra (quasi) il colore pieno; a destra il bianco moltiplicato per il colore schiarito.
        let left = d.get_pixel(0, 50).0;
        assert!(left[0].abs_diff(200) <= 1 && left[1].abs_diff(102) <= 2 && left[2] <= 2, "{left:?}");
        assert_eq!(d.get_pixel(99, 50).0, [208, 123, 38, 255]);
        let black = RgbaImage::from_pixel(10, 10, image::Rgba([0, 0, 0, 255]));
        assert_eq!(duotone(&black, [200, 100, 0]).get_pixel(6, 3).0, [0, 0, 0, 255], "le ombre restano scure");
        assert_eq!(duotone(&RgbaImage::new(1, 1), [1, 2, 3]).width(), 1);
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
