//! Immagine del Wrapped da condividere: PNG verticale 1080×1920 (formato delle storie) con i dati
//! principali, il logo e i colori del tema attivo. Il disegno è tutto qui, senza finestra né Slint:
//! così si prova nei test e funziona anche con pochi dati, nomi lunghi o copertine che mancano.

use ab_glyph::{Font, FontRef, PxScale, ScaleFont, VariableFont};
use image::{Rgba, RgbaImage};

use crate::theme::{Palette, Rgb};
use crate::i18n::tr;

pub const WIDTH: u32 = 1080;
pub const HEIGHT: u32 = 1920;

/// Lato delle copertine nelle liste (e dei cerchi degli artisti).
pub const COVER_PX: u32 = 96;
/// Passo tra una riga e l'altra delle liste.
const ROW_PITCH: i32 = COVER_PX as i32 + 20;

const FONT: &[u8] = include_bytes!("../ui/fonts/Inter-VariableFont.ttf");
const LOGO: &[u8] = include_bytes!("../assets/logo_mask_256.png");

const MARGIN: i32 = 84;
/// Righe al massimo per ciascuna lista.
pub const MAX_ROWS: usize = 5;

/// Una riga di classifica: artista (copertina tonda) o brano (quadrata).
#[derive(Clone, Debug, Default)]
pub struct Row {
    pub title: String,
    pub subtitle: String,
    /// Copertina già scaricata; `None` se manca (si disegna un segnaposto con l'iniziale).
    pub cover: Option<RgbaImage>,
}

#[derive(Clone, Debug, Default)]
pub struct Data {
    /// "Wrapped 2026", "Wrapped del mese"...
    pub title: String,
    /// Periodo con le date, che restano vere nel tempo.
    pub period: String,
    pub minutes: String,
    pub plays: String,
    pub tracks: String,
    pub artists: String,
    pub listener: Option<String>,
    pub artist_rows: Vec<Row>,
    pub track_rows: Vec<Row>,
    /// Niente ascolti nel periodo: si disegna solo l'invito ad ascoltare.
    pub empty: bool,
}

struct Fonts {
    regular: FontRef<'static>,
    bold: FontRef<'static>,
}

fn fonts() -> Fonts {
    let make = |w: f32| {
        let mut f = FontRef::try_from_slice(FONT).expect("font incluso valido");
        f.set_variation(b"wght", w);
        f
    };
    Fonts { regular: make(500.0), bold: make(800.0) }
}

fn px(c: Rgb) -> [f32; 3] {
    [c.0 as f32, c.1 as f32, c.2 as f32]
}

fn blend(img: &mut RgbaImage, x: i32, y: i32, c: [f32; 3], a: f32) {
    if x < 0 || y < 0 || x >= img.width() as i32 || y >= img.height() as i32 || a <= 0.0 {
        return;
    }
    let a = a.min(1.0);
    let p = img.get_pixel_mut(x as u32, y as u32);
    for i in 0..3 {
        p.0[i] = (p.0[i] as f32 * (1.0 - a) + c[i] * a).round() as u8;
    }
    p.0[3] = 255;
}

/// Larghezza in pixel di una riga di testo.
fn text_width(font: &FontRef<'_>, size: f32, text: &str) -> f32 {
    let f = font.as_scaled(PxScale::from(size));
    let mut w = 0.0;
    let mut prev = None;
    for ch in text.chars() {
        let id = f.glyph_id(ch);
        if id.0 == 0 {
            continue;
        }
        if let Some(p) = prev {
            w += f.kern(p, id);
        }
        w += f.h_advance(id);
        prev = Some(id);
    }
    w
}

/// Il testo senza i caratteri che Inter non ha (alfabeti non latini, emoji); "–" se non resta niente.
fn printable(font: &FontRef<'_>, text: &str) -> String {
    let t: String = text.chars().filter(|&c| c.is_whitespace() || font.glyph_id(c).0 != 0).collect();
    let t = t.split_whitespace().collect::<Vec<_>>().join(" ");
    if t.is_empty() { "–".to_string() } else { t }
}

/// Accorcia con "…" finché il testo sta in `max_w`.
fn fit(font: &FontRef<'_>, size: f32, text: &str, max_w: f32) -> String {
    let text = text.trim();
    if text_width(font, size, text) <= max_w {
        return text.to_string();
    }
    let chars: Vec<char> = text.chars().collect();
    let mut n = chars.len();
    while n > 0 {
        let s: String = chars[..n].iter().collect::<String>().trim_end().to_string() + "…";
        if text_width(font, size, &s) <= max_w {
            return s;
        }
        n -= 1;
    }
    "…".to_string()
}

/// Va a capo a parole in al più `max_lines` righe; l'ultima si accorcia con "…". Parole più
/// larghe della riga (nomi lunghissimi senza spazi) si spezzano da sole nell'accorciamento.
fn wrap(font: &FontRef<'_>, size: f32, text: &str, max_w: f32, max_lines: usize) -> Vec<String> {
    let mut lines: Vec<String> = Vec::new();
    let mut cur = String::new();
    let mut words = text.split_whitespace().peekable();
    while let Some(w) = words.next() {
        let cand = if cur.is_empty() { w.to_string() } else { format!("{cur} {w}") };
        if text_width(font, size, &cand) <= max_w {
            cur = cand;
            continue;
        }
        if cur.is_empty() {
            // Parola sola più larga della riga.
            cur = w.to_string();
        } else {
            lines.push(std::mem::take(&mut cur));
            cur = w.to_string();
        }
        if lines.len() + 1 >= max_lines {
            // Ultima riga disponibile: ci va tutto il resto, accorciato.
            let mut rest = cur.clone();
            for r in words.by_ref() {
                rest.push(' ');
                rest.push_str(r);
            }
            lines.push(fit(font, size, &rest, max_w));
            return lines;
        }
    }
    if !cur.is_empty() {
        lines.push(fit(font, size, &cur, max_w));
    }
    lines
}

/// Disegna una riga di testo con la linea di base in `baseline`. Ritorna la larghezza usata.
fn draw_text(img: &mut RgbaImage, font: &FontRef<'_>, size: f32, x: f32, baseline: f32, text: &str, color: Rgb, alpha: f32) -> f32 {
    let scale = PxScale::from(size);
    let f = font.as_scaled(scale);
    let c = px(color);
    let mut caret = x;
    let mut prev = None;
    for ch in text.chars() {
        let id = f.glyph_id(ch);
        // Caratteri che Inter non ha (alfabeti non latini, emoji): si saltano invece di disegnare riquadri.
        if id.0 == 0 {
            continue;
        }
        if let Some(p) = prev {
            caret += f.kern(p, id);
        }
        let glyph = id.with_scale_and_position(scale, ab_glyph::point(caret, baseline));
        if let Some(o) = font.outline_glyph(glyph) {
            let b = o.px_bounds();
            o.draw(|gx, gy, cov| blend(img, b.min.x as i32 + gx as i32, b.min.y as i32 + gy as i32, c, cov * alpha));
        }
        caret += f.h_advance(id);
        prev = Some(id);
    }
    caret - x
}

fn draw_centered(img: &mut RgbaImage, font: &FontRef<'_>, size: f32, cx: f32, baseline: f32, text: &str, color: Rgb, alpha: f32) {
    let w = text_width(font, size, text);
    draw_text(img, font, size, cx - w / 2.0, baseline, text, color, alpha);
}

/// Rettangolo con angoli arrotondati (`r` ≥ lato/2 dà un cerchio); bordi con sfumatura di 1 px.
fn fill_round(img: &mut RgbaImage, x: i32, y: i32, w: i32, h: i32, r: f32, c: Rgb, alpha: f32) {
    let col = px(c);
    for yy in y..y + h {
        for xx in x..x + w {
            let (fx, fy) = (xx as f32 + 0.5 - x as f32, yy as f32 + 0.5 - y as f32);
            let dx = (r - fx).max(fx - (w as f32 - r)).max(0.0);
            let dy = (r - fy).max(fy - (h as f32 - r)).max(0.0);
            let d = (dx * dx + dy * dy).sqrt() - r;
            let cov = (0.5 - d).clamp(0.0, 1.0);
            blend(img, xx, yy, col, cov * alpha);
        }
    }
}

/// Copertina (o segnaposto con l'iniziale) in un quadrato `size`, tondo o con angoli arrotondati.
fn draw_cover(img: &mut RgbaImage, f: &Fonts, x: i32, y: i32, size: i32, round: bool, row: &Row, pal: &Palette) {
    let r = if round { size as f32 / 2.0 } else { 16.0 };
    match &row.cover {
        Some(cv) if cv.width() > 0 && cv.height() > 0 => {
            // Ritaglio centrale quadrato, ridimensionato alla misura voluta.
            let side = cv.width().min(cv.height());
            let (ox, oy) = ((cv.width() - side) / 2, (cv.height() - side) / 2);
            let crop = image::imageops::crop_imm(cv, ox, oy, side, side).to_image();
            let small = image::imageops::resize(&crop, size as u32, size as u32, image::imageops::FilterType::Lanczos3);
            for yy in 0..size {
                for xx in 0..size {
                    let (fx, fy) = (xx as f32 + 0.5, yy as f32 + 0.5);
                    let dx = (r - fx).max(fx - (size as f32 - r)).max(0.0);
                    let dy = (r - fy).max(fy - (size as f32 - r)).max(0.0);
                    let cov = (0.5 - ((dx * dx + dy * dy).sqrt() - r)).clamp(0.0, 1.0);
                    let p = small.get_pixel(xx as u32, yy as u32);
                    blend(img, x + xx, y + yy, [p[0] as f32, p[1] as f32, p[2] as f32], cov * (p[3] as f32 / 255.0));
                }
            }
        }
        _ => {
            fill_round(img, x, y, size, size, r, pal.elevated_surface, 0.85);
            let initial = row.title.chars().find(|c| c.is_alphanumeric()).map(|c| c.to_uppercase().to_string()).unwrap_or_else(|| "♪".into());
            let initial = if text_width(&f.bold, 44.0, &initial) > 0.0 { initial } else { "?".into() };
            draw_centered(img, &f.bold, 44.0, x as f32 + size as f32 / 2.0, y as f32 + size as f32 / 2.0 + 15.0, &initial, pal.accent_light, 1.0);
        }
    }
}

fn draw_logo(img: &mut RgbaImage, x: i32, y: i32, size: u32) {
    let Ok(logo) = image::load_from_memory(LOGO) else { return };
    let small = image::imageops::resize(&logo.to_rgba8(), size, size, image::imageops::FilterType::Lanczos3);
    for (lx, ly, p) in small.enumerate_pixels() {
        blend(img, x + lx as i32, y + ly as i32, [255.0, 255.0, 255.0], p[3] as f32 / 255.0);
    }
}

fn draw_list(img: &mut RgbaImage, f: &Fonts, y: &mut i32, heading: &str, rows: &[Row], n: usize, round: bool, pal: &Palette) {
    if rows.is_empty() {
        return;
    }
    draw_text(img, &f.bold, 30.0, MARGIN as f32, *y as f32 + 24.0, &heading.to_uppercase(), Rgb(255, 255, 255), 0.75);
    *y += 56;
    let text_x = MARGIN + COVER_PX as i32 + 28;
    let max_w = (WIDTH as i32 - MARGIN - text_x) as f32;
    for (i, row) in rows.iter().take(n).enumerate() {
        draw_cover(img, f, MARGIN, *y, COVER_PX as i32, round, row, pal);
        let title = fit(&f.bold, 38.0, &format!("{}. {}", i + 1, printable(&f.bold, &row.title)), max_w);
        let has_sub = !row.subtitle.trim().is_empty();
        let base = if has_sub { *y as f32 + 44.0 } else { *y as f32 + 62.0 };
        draw_text(img, &f.bold, 38.0, text_x as f32, base, &title, Rgb(255, 255, 255), 1.0);
        if has_sub {
            let sub = fit(&f.regular, 29.0, &printable(&f.regular, &row.subtitle), max_w);
            draw_text(img, &f.regular, 29.0, text_x as f32, *y as f32 + 82.0, &sub, Rgb(255, 255, 255), 0.72);
        }
        *y += ROW_PITCH;
    }
    *y += 28;
}

/// Disegna l'immagine intera.
pub fn render(data: &Data, pal: &Palette) -> RgbaImage {
    let f = fonts();
    let mut img = RgbaImage::new(WIDTH, HEIGHT);
    // Sfondo: lo stesso sfumato verticale delle schede della storia.
    for y in 0..HEIGHT {
        let t = y as f32 / (HEIGHT - 1) as f32;
        let c = pal.story[0].lerp(pal.story[1], t);
        for x in 0..WIDTH {
            img.put_pixel(x, y, Rgba([c.0, c.1, c.2, 255]));
        }
    }
    let white = Rgb(255, 255, 255);
    let inner_w = (WIDTH as i32 - 2 * MARGIN) as f32;

    // Intestazione: logo e nome.
    draw_logo(&mut img, MARGIN, 96, 112);
    draw_text(&mut img, &f.bold, 56.0, (MARGIN + 112 + 20) as f32, 170.0, "Hybris", white, 1.0);

    // Piè di pagina.
    let foot = tr("Il mio Wrapped, fatto con Hybris");
    draw_centered(&mut img, &f.regular, 28.0, WIDTH as f32 / 2.0, HEIGHT as f32 - 84.0, foot, white, 0.6);

    if data.empty {
        let mid = HEIGHT as f32 / 2.0;
        let lines = wrap(&f.bold, 72.0, tr("Ancora niente da raccontare"), inner_w, 3);
        for (i, l) in lines.iter().enumerate() {
            draw_text(&mut img, &f.bold, 72.0, MARGIN as f32, mid + i as f32 * 88.0, l, white, 1.0);
        }
        let sub_y = mid + lines.len() as f32 * 88.0 + 20.0;
        draw_text(&mut img, &f.regular, 36.0, MARGIN as f32, sub_y, &fit(&f.regular, 36.0, tr("Ascolta un po' di musica e torna qui."), inner_w), white, 0.8);
        if !data.period.is_empty() {
            draw_text(&mut img, &f.bold, 34.0, MARGIN as f32, mid - 110.0, &fit(&f.bold, 34.0, &data.period, inner_w), white, 0.75);
        }
        return img;
    }

    // Corpo: titolo, minuti, numeri e liste, centrato tra intestazione e piè di pagina.
    let title_lines = wrap(&f.bold, 84.0, &data.title, inner_w, 2);
    let minutes = fit(&f.bold, 150.0, &data.minutes, inner_w);
    let stats_h = 130;
    let top = 250;
    let bottom = HEIGHT as i32 - 140;
    let mut head_h = 56 + title_lines.len() as i32 * 98 + 40 + 150 + 50 + stats_h + 40;
    if data.listener.is_some() {
        head_h += 100;
    }
    // Quante righe per lista ci stanno (al più MAX_ROWS): con i nomi lunghi o molti dati si scende.
    let list_h = |len: usize, n: usize| if len == 0 { 0 } else { 56 + len.min(n) as i32 * ROW_PITCH + 28 };
    let n = (1..=MAX_ROWS).rev().find(|&n| head_h + list_h(data.artist_rows.len(), n) + list_h(data.track_rows.len(), n) <= bottom - top).unwrap_or(1);
    let body_h = head_h + list_h(data.artist_rows.len(), n) + list_h(data.track_rows.len(), n);
    let mut y = (top + (bottom - top - body_h).max(0) / 2).max(top);

    draw_text(&mut img, &f.bold, 32.0, MARGIN as f32, y as f32 + 30.0, &fit(&f.bold, 32.0, &data.period, inner_w), white, 0.75);
    y += 56;
    for l in &title_lines {
        draw_text(&mut img, &f.bold, 84.0, MARGIN as f32, y as f32 + 76.0, l, white, 1.0);
        y += 98;
    }
    y += 40;
    draw_text(&mut img, &f.bold, 150.0, MARGIN as f32 - 4.0, y as f32 + 120.0, &minutes, pal.cta[0].lerp(white, 0.55), 1.0);
    y += 150;
    draw_text(&mut img, &f.regular, 36.0, MARGIN as f32, y as f32 + 34.0, tr("di musica"), white, 0.8);
    y += 50;

    // Tre numeri affiancati.
    let col_w = inner_w / 3.0;
    for (i, (v, l)) in [(&data.plays, "ascolti"), (&data.tracks, "brani"), (&data.artists, "artisti")].into_iter().enumerate() {
        let x = MARGIN as f32 + col_w * i as f32;
        draw_text(&mut img, &f.bold, 60.0, x, y as f32 + 66.0, &fit(&f.bold, 60.0, v, col_w - 12.0), white, 1.0);
        draw_text(&mut img, &f.regular, 28.0, x, y as f32 + 108.0, l, white, 0.7);
    }
    y += stats_h + 40;
    if let Some(l) = &data.listener {
        let text = fit(&f.bold, 36.0, l, inner_w - 56.0);
        let w = text_width(&f.bold, 36.0, &text) as i32 + 56;
        fill_round(&mut img, MARGIN, y, w, 58, 29.0, white, 0.2);
        draw_text(&mut img, &f.bold, 36.0, MARGIN as f32 + 28.0, y as f32 + 41.0, &text, white, 1.0);
        y += 100;
    }
    draw_list(&mut img, &f, &mut y, tr("I tuoi artisti top"), &data.artist_rows, n, true, pal);
    draw_list(&mut img, &f, &mut y, tr("Le tue canzoni top"), &data.track_rows, n, false, pal);
    img
}

pub fn encode_png(img: &RgbaImage) -> Result<Vec<u8>, String> {
    let mut out = Vec::new();
    img.write_to(&mut std::io::Cursor::new(&mut out), image::ImageFormat::Png).map_err(|e| e.to_string())?;
    Ok(out)
}

/// Dati del Wrapped → immagine, senza copertine (si aggiungono dopo, scaricate).
pub fn data_from(s: &crate::stats::Summary) -> Data {
    use crate::gui::pages::{minutes_label, num};
    if s.is_empty() {
        return Data { title: String::new(), period: s.range.fixed_label(), empty: true, ..Default::default() };
    }
    let (kind, _) = crate::stats::listener_type(s.peak_hour());
    Data {
        title: crate::gui::pages::wrapped_title(s),
        period: s.range.fixed_label(),
        minutes: minutes_label(s.minutes),
        plays: num(s.plays),
        tracks: num(s.distinct_tracks),
        artists: num(s.distinct_artists),
        listener: Some(kind.to_string()),
        artist_rows: s.top_artists.iter().take(MAX_ROWS).map(|a| Row { title: a.name.clone(), subtitle: minutes_label(a.listened_ms / 60_000), cover: None }).collect(),
        track_rows: s.top_tracks.iter().take(MAX_ROWS).map(|t| Row { title: t.title.clone(), subtitle: t.artist.clone(), cover: None }).collect(),
        empty: false,
    }
}

/// Indirizzi delle copertine nello stesso ordine di `artist_rows` poi `track_rows`.
pub fn cover_urls(s: &crate::stats::Summary) -> Vec<String> {
    s.top_artists.iter().take(MAX_ROWS).map(|a| a.thumb_url.clone()).chain(s.top_tracks.iter().take(MAX_ROWS).map(|t| t.thumb_url.clone())).collect()
}

/// Mette le copertine scaricate (stesso ordine di [`cover_urls`]); quelle mancanti restano `None`.
pub fn attach_covers(data: &mut Data, covers: Vec<Option<RgbaImage>>) {
    let na = data.artist_rows.len();
    for (i, c) in covers.into_iter().enumerate() {
        if i < na {
            data.artist_rows[i].cover = c;
        } else if let Some(r) = data.track_rows.get_mut(i - na) {
            r.cover = c;
        }
    }
}

/// Bitmap per gli appunti: CF_DIB = intestazione BITMAPINFOHEADER + righe BGR dal basso in alto,
/// ciascuna riempita a multipli di 4 byte.
pub fn to_dib(img: &RgbaImage) -> Vec<u8> {
    let (w, h) = (img.width(), img.height());
    let stride = (w * 3).div_ceil(4) * 4;
    let mut out = Vec::with_capacity(40 + (stride * h) as usize);
    out.extend_from_slice(&40u32.to_le_bytes());
    out.extend_from_slice(&(w as i32).to_le_bytes());
    out.extend_from_slice(&(h as i32).to_le_bytes());
    out.extend_from_slice(&1u16.to_le_bytes());
    out.extend_from_slice(&24u16.to_le_bytes());
    out.extend_from_slice(&0u32.to_le_bytes()); // BI_RGB
    out.extend_from_slice(&(stride * h).to_le_bytes());
    out.extend_from_slice(&[0u8; 16]);
    for y in (0..h).rev() {
        for x in 0..w {
            let p = img.get_pixel(x, y);
            out.extend_from_slice(&[p[2], p[1], p[0]]);
        }
        out.extend(std::iter::repeat_n(0u8, (stride - w * 3) as usize));
    }
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    fn pal() -> Palette {
        crate::theme::palette("emerald")
    }

    fn cover(c: [u8; 3]) -> RgbaImage {
        RgbaImage::from_pixel(300, 200, Rgba([c[0], c[1], c[2], 255]))
    }

    fn rows(n: usize, long: bool) -> Vec<Row> {
        (0..n)
            .map(|i| Row {
                title: if long { "Un titolo davvero lunghissimo che non entra mai in una riga sola dell'immagine condivisa".repeat(2) } else { format!("Brano {i}") },
                subtitle: if long { "Un artista dal nome altrettanto lungo, feat. tanti altri artisti ospiti".into() } else { "Artista".into() },
                cover: if i % 2 == 0 { Some(cover([200, 80, 40])) } else { None },
            })
            .collect()
    }

    fn full(long: bool) -> Data {
        Data {
            title: if long { "Wrapped di un periodo con un nome lunghissimo e senza fine".into() } else { "Wrapped 2026".into() },
            period: "2026".into(),
            minutes: "1.234 h 56 min".into(),
            plays: "9.999".into(),
            tracks: "1.234".into(),
            artists: "321".into(),
            listener: Some("Nottambulo".into()),
            artist_rows: rows(5, long),
            track_rows: rows(5, long),
            empty: false,
        }
    }

    fn differs_from_background(img: &RgbaImage) -> usize {
        let p = pal();
        let mut n = 0;
        for y in (0..HEIGHT).step_by(7) {
            let c = p.story[0].lerp(p.story[1], y as f32 / (HEIGHT - 1) as f32);
            for x in (0..WIDTH).step_by(7) {
                let q = img.get_pixel(x, y);
                if (q[0] as i32 - c.0 as i32).abs() + (q[1] as i32 - c.1 as i32).abs() + (q[2] as i32 - c.2 as i32).abs() > 30 {
                    n += 1;
                }
            }
        }
        n
    }

    /// Se HYBRIS_WRAPPED_PNG_DIR è impostata, salva gli esempi per guardarli a occhio.
    fn maybe_dump(name: &str, img: &RgbaImage) {
        if let Ok(dir) = std::env::var("HYBRIS_WRAPPED_PNG_DIR") {
            std::fs::write(std::path::Path::new(&dir).join(name), encode_png(img).unwrap()).unwrap();
        }
    }

    #[test]
    fn full_image_has_story_size_and_content() {
        let img = render(&full(false), &pal());
        assert_eq!((img.width(), img.height()), (WIDTH, HEIGHT));
        assert!(differs_from_background(&img) > 500, "poco contenuto disegnato");
        assert!(img.pixels().all(|p| p[3] == 255));
        // Niente tra l'ultima lista e il piè di pagina: il contenuto non esce dall'immagine.
        let p = pal();
        for y in (HEIGHT - 135)..(HEIGHT - 112) {
            let c = p.story[0].lerp(p.story[1], y as f32 / (HEIGHT - 1) as f32);
            for x in 0..WIDTH {
                let q = img.get_pixel(x, y);
                let d = (q[0] as i32 - c.0 as i32).abs() + (q[1] as i32 - c.1 as i32).abs() + (q[2] as i32 - c.2 as i32).abs();
                assert!(d < 12, "contenuto troppo in basso a ({x},{y})");
            }
        }
        maybe_dump("completo.png", &img);
    }

    #[test]
    fn long_names_stay_inside_margins() {
        let img = render(&full(true), &pal());
        // Fascia destra oltre il margine: solo sfondo (niente testo che esce).
        let p = pal();
        for y in (300..HEIGHT - 160).step_by(3) {
            let c = p.story[0].lerp(p.story[1], y as f32 / (HEIGHT - 1) as f32);
            for x in (WIDTH - MARGIN as u32 + 6)..WIDTH {
                let q = img.get_pixel(x, y);
                let d = (q[0] as i32 - c.0 as i32).abs() + (q[1] as i32 - c.1 as i32).abs() + (q[2] as i32 - c.2 as i32).abs();
                assert!(d < 12, "testo fuori dal margine a ({x},{y})");
            }
        }
        maybe_dump("nomi-lunghi.png", &img);
    }

    #[test]
    fn few_data_and_no_covers() {
        let d = Data {
            title: "Wrapped della settimana".into(),
            period: "1 – 7 dic 2026".into(),
            minutes: "4 min".into(),
            plays: "1".into(),
            tracks: "1".into(),
            artists: "1".into(),
            listener: None,
            artist_rows: vec![Row { title: "Solo Uno".into(), subtitle: "4 min".into(), cover: None }],
            track_rows: vec![Row { title: "東京 夜".into(), subtitle: String::new(), cover: None }],
            empty: false,
        };
        let img = render(&d, &pal());
        assert!(differs_from_background(&img) > 200);
        maybe_dump("pochi-dati.png", &img);
    }

    #[test]
    fn empty_wrapped_draws_invitation_only() {
        let d = Data { period: "Questa settimana".into(), empty: true, ..Default::default() };
        let img = render(&d, &pal());
        assert!(differs_from_background(&img) > 100);
        maybe_dump("vuoto.png", &img);
    }

    #[test]
    fn zero_rows_and_blank_strings_do_not_panic() {
        let d = Data { empty: false, ..Default::default() };
        let img = render(&d, &pal());
        assert_eq!(img.width(), WIDTH);
        let d = Data { artist_rows: vec![Row::default()], track_rows: vec![Row::default(); 9], ..Default::default() };
        render(&d, &pal());
    }

    #[test]
    fn every_theme_renders() {
        for (key, ..) in crate::theme::THEMES {
            let img = render(&full(false), &crate::theme::palette(key));
            assert!(differs_from_background(&img) > 0 || key == "adattivo");
        }
    }

    #[test]
    fn fit_shortens_with_ellipsis_and_never_overflows() {
        let f = fonts();
        let long = "parola ".repeat(40);
        let s = fit(&f.bold, 38.0, &long, 300.0);
        assert!(s.ends_with('…'));
        assert!(text_width(&f.bold, 38.0, &s) <= 300.0);
        assert_eq!(fit(&f.bold, 38.0, "ciao", 300.0), "ciao");
        // Parola unica lunghissima, larghezza minuscola.
        let s = fit(&f.bold, 38.0, &"x".repeat(200), 5.0);
        assert!(text_width(&f.bold, 38.0, &s) <= 5.0 || s == "…");
    }

    #[test]
    fn printable_drops_missing_glyphs() {
        let f = fonts();
        assert_eq!(printable(&f.bold, "東京 夜"), "–");
        assert_eq!(printable(&f.bold, "Perché 東京 sì"), "Perché sì");
    }

    #[test]
    fn wrap_limits_lines() {
        let f = fonts();
        let lines = wrap(&f.bold, 60.0, &"parola ".repeat(50), 500.0, 2);
        assert_eq!(lines.len(), 2);
        assert!(lines[1].ends_with('…'));
        assert!(wrap(&f.bold, 60.0, "", 500.0, 2).is_empty());
    }

    #[test]
    fn png_has_signature_and_roundtrips() {
        let img = render(&full(false), &pal());
        let bytes = encode_png(&img).unwrap();
        assert_eq!(&bytes[..8], b"\x89PNG\r\n\x1a\n");
        let back = image::load_from_memory(&bytes).unwrap();
        assert_eq!((back.width(), back.height()), (WIDTH, HEIGHT));
    }

    /// Tocca gli appunti dell'utente: si prova a mano con `cargo test -- --ignored clipboard`.
    #[test]
    #[ignore]
    fn clipboard_image_for_manual_check() {
        let img = render(&full(false), &pal());
        let png = encode_png(&img).unwrap();
        assert!(crate::win::copy_image(&to_dib(&img), &png));
    }

    #[test]
    fn dib_layout_is_bottom_up_bgr() {
        let mut img = RgbaImage::from_pixel(3, 2, Rgba([0, 0, 0, 255]));
        img.put_pixel(0, 0, Rgba([10, 20, 30, 255])); // alto a sinistra
        img.put_pixel(0, 1, Rgba([1, 2, 3, 255])); // basso a sinistra
        let d = to_dib(&img);
        let stride = 12; // 3*3=9 → 12
        assert_eq!(d.len(), 40 + stride * 2);
        // La prima riga nel file è quella in basso.
        assert_eq!(&d[40..43], &[3, 2, 1]);
        assert_eq!(&d[40 + stride..40 + stride + 3], &[30, 20, 10]);
    }

    #[test]
    fn attach_covers_matches_order_and_tolerates_missing() {
        let mut d = full(false);
        d.artist_rows.truncate(2);
        d.track_rows.truncate(1);
        for r in d.artist_rows.iter_mut().chain(d.track_rows.iter_mut()) {
            r.cover = None;
        }
        attach_covers(&mut d, vec![None, Some(cover([1, 2, 3])), Some(cover([4, 5, 6])), Some(cover([7, 8, 9]))]);
        assert!(d.artist_rows[0].cover.is_none());
        assert!(d.artist_rows[1].cover.is_some());
        assert!(d.track_rows[0].cover.is_some());
    }
}
