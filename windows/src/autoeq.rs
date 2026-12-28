//! AutoEQ: correzione delle cuffie dai profili del progetto AutoEq
//! (github.com/jaakkopasanen/AutoEq, licenza MIT). L'elenco e il profilo scelto si scaricano
//! quando servono. Il profilo (GraphicEQ) diventa le nostre 10 bande. Uguale su Android
//! (data/autoeq/AutoEq.kt).

use crate::dsp::{BANDS, BAND_MAX_DB};
use std::time::{Duration, SystemTime};

pub const BASE: &str = "https://raw.githubusercontent.com/jaakkopasanen/AutoEq/master/results";
const INDEX_MAX_AGE: Duration = Duration::from_secs(30 * 24 * 3600);

/// Un paio di cuffie: `path` è la cartella del profilo, già codificata come nell'elenco.
#[derive(Clone, Debug, PartialEq)]
pub struct Entry {
    pub name: String,
    pub path: String,
    pub source: String,
}

/// Chi misura meglio viene prima quando le stesse cuffie hanno più profili.
const SOURCES: [&str; 5] = ["oratory1990", "crinacle", "Rtings", "Innerfidelity", "Headphone.com Legacy"];

fn rank(source: &str) -> usize {
    SOURCES.iter().position(|s| *s == source).unwrap_or(SOURCES.len())
}

/// Righe "- [Nome](./fonte/tipo/Nome) by fonte [on banco]"; un profilo per nome, il migliore.
pub fn parse_index(text: &str) -> Vec<Entry> {
    let mut best: std::collections::HashMap<String, Entry> = std::collections::HashMap::new();
    for line in text.lines().map(str::trim) {
        let Some(rest) = line.strip_prefix("- [") else { continue };
        let Some(mid) = rest.find("](./") else { continue };
        let after = &rest[mid + 4..];
        // Le parentesi nel nome ("(ANC Off)") stanno anche nel percorso: si chiude prima di " by ".
        let Some(close) = after.find(") by ").or_else(|| after.find(')')) else { continue };
        let name = rest[..mid].trim();
        let path = after[..close].trim();
        let source = after[close + 1..].trim_start_matches(" by ").split(" on ").next().unwrap_or("").trim();
        if name.is_empty() || path.is_empty() || path.contains("..") {
            continue;
        }
        let e = Entry { name: name.into(), path: path.into(), source: source.into() };
        let key = name.to_lowercase();
        match best.get(&key) {
            Some(old) if rank(&old.source) <= rank(source) => {}
            _ => {
                best.insert(key, e);
            }
        }
    }
    let mut v: Vec<Entry> = best.into_values().collect();
    v.sort_by_key(|e| e.name.to_lowercase());
    v
}

/// Tutte le parole della ricerca devono esserci; prima chi inizia con la ricerca.
pub fn search<'a>(entries: &'a [Entry], query: &str, max: usize) -> Vec<&'a Entry> {
    let q = query.trim().to_lowercase();
    let words: Vec<&str> = q.split_whitespace().collect();
    if words.is_empty() {
        return Vec::new();
    }
    let mut v: Vec<&Entry> = entries
        .iter()
        .filter(|e| {
            let n = e.name.to_lowercase();
            words.iter().all(|w| n.contains(w))
        })
        .collect();
    v.sort_by_key(|e| !e.name.to_lowercase().starts_with(&q));
    v.truncate(max);
    v
}

pub fn profile_url(e: &Entry) -> String {
    let last = e.path.rsplit('/').next().unwrap_or(&e.path);
    format!("{BASE}/{}/{last}%20GraphicEQ.txt", e.path)
}

/// "GraphicEQ: 20 -0.2; 21 -0.2; …" → coppie (Hz, dB).
pub fn parse_graphic_eq(text: &str) -> Vec<(f32, f32)> {
    let Some((_, body)) = text.split_once("GraphicEQ:") else { return Vec::new() };
    let mut v: Vec<(f32, f32)> = body
        .split(';')
        .filter_map(|part| {
            let mut it = part.split_whitespace();
            let (f, g) = (it.next()?.parse::<f32>().ok()?, it.next()?.parse::<f32>().ok()?);
            (it.next().is_none() && f > 0.0 && f.is_finite() && g.is_finite()).then_some((f, g))
        })
        .collect();
    v.sort_by(|a, b| a.0.total_cmp(&b.0));
    v
}

/// Le 10 bande: media del profilo nell'ottava di ogni banda, poi tutto spostato in giù perché
/// la banda più alta stia a 0 (niente saturazione), a passi di mezzo dB come i cursori.
pub fn to_bands(points: &[(f32, f32)]) -> Option<[f32; 10]> {
    if points.len() < 10 {
        return None;
    }
    let mut raw = [0.0f32; 10];
    for (o, &f) in raw.iter_mut().zip(BANDS.iter()) {
        let (lo, hi) = (f / std::f32::consts::SQRT_2, f * std::f32::consts::SQRT_2);
        let inside: Vec<f32> = points.iter().filter(|p| p.0 >= lo && p.0 <= hi).map(|p| p.1).collect();
        *o = if inside.is_empty() { interpolate(points, f) } else { inside.iter().sum::<f32>() / inside.len() as f32 };
    }
    let top = raw.iter().cloned().fold(f32::MIN, f32::max);
    Some(raw.map(|g| {
        let v = (((g - top) * 2.0).round() / 2.0).clamp(-BAND_MAX_DB, 0.0);
        if v.abs() < 0.01 { 0.0 } else { v }
    }))
}

fn interpolate(points: &[(f32, f32)], f: f32) -> f32 {
    let (first, last) = (points[0], points[points.len() - 1]);
    if f <= first.0 {
        return first.1;
    }
    if f >= last.0 {
        return last.1;
    }
    let i = points.iter().position(|p| p.0 >= f).unwrap_or(points.len() - 1).max(1);
    let ((f0, g0), (f1, g1)) = (points[i - 1], points[i]);
    let t = (f.ln() - f0.ln()) / (f1.ln() - f0.ln());
    g0 + (g1 - g0) * t
}

/// Cuffie che il progetto AutoEq non ha, calcolate da noi con le stesse regole (bersaglio AutoEq
/// in-ear) dalle misure pubbliche di chi è indicato. Xiaomi Buds 5 Pro: boizoff.squig.link, agosto
/// 2025, banco tipo 711, ANC acceso, media dei due lati; un profilo per effetto scelto nell'app
/// Xiaomi. La banda a 16 kHz segue quella a 8: lì quel banco non è affidabile. Uguale su Android.
const BUILT_IN: [(&str, [f32; 10]); 4] = [
    ("Xiaomi Buds 5 Pro (Harman AudioEFX)", [-3.0, -4.5, -3.5, -4.5, -4.5, -4.0, -3.5, -3.5, 0.0, 0.0]),
    ("Xiaomi Buds 5 Pro (Harman Master)", [-6.5, -7.0, -4.0, -3.5, -3.0, -2.0, -4.0, -3.5, 0.0, 0.0]),
    ("Xiaomi Buds 5 Pro (Audiophile)", [0.0, -2.0, -1.0, -2.0, -1.5, -1.0, -2.5, -1.5, -1.5, -1.5]),
    ("Xiaomi Buds 5 Pro (Flat)", [-0.5, -3.0, -2.5, -2.5, -2.0, -1.0, -2.0, -1.5, 0.0, 0.0]),
];

/// L'elenco di AutoEq più le nostre; se un giorno AutoEq ha lo stesso nome, vale il suo.
pub fn with_built_in(mut v: Vec<Entry>) -> Vec<Entry> {
    for (name, _) in BUILT_IN {
        if !v.iter().any(|e| e.name.eq_ignore_ascii_case(name)) {
            v.push(Entry { name: name.into(), path: String::new(), source: "boizoff".into() });
        }
    }
    v.sort_by_key(|e| e.name.to_lowercase());
    v
}

fn built_in_bands(e: &Entry) -> Option<[f32; 10]> {
    if !e.path.is_empty() {
        return None;
    }
    BUILT_IN.iter().find(|(n, _)| *n == e.name).map(|(_, b)| *b)
}

fn get(http: &ureq::Agent, url: &str) -> Result<String, String> {
    let mut r = http.get(url).call().map_err(|e| format!("rete: {e}"))?;
    if r.status().as_u16() != 200 {
        return Err(format!("HTTP {}", r.status().as_u16()));
    }
    r.body_mut().with_config().limit(8 * 1024 * 1024).read_to_string().map_err(|e| format!("lettura: {e}"))
}

fn index_file() -> std::path::PathBuf {
    crate::store::base().join("autoeq_index.md")
}

/// L'elenco (circa 1 MB) si tiene un mese; senza rete va bene anche quello vecchio.
pub fn index(http: &ureq::Agent) -> Result<Vec<Entry>, String> {
    let file = index_file();
    let fresh = std::fs::metadata(&file)
        .and_then(|m| m.modified())
        .ok()
        .and_then(|t| SystemTime::now().duration_since(t).ok())
        .is_some_and(|age| age < INDEX_MAX_AGE);
    let text = match fresh.then(|| std::fs::read_to_string(&file).ok()).flatten() {
        Some(t) => t,
        None => match get(http, &format!("{BASE}/INDEX.md")) {
            Ok(t) => {
                let _ = std::fs::create_dir_all(crate::store::base());
                let _ = std::fs::write(&file, &t);
                t
            }
            Err(e) => std::fs::read_to_string(&file).map_err(|_| e)?,
        },
    };
    Ok(with_built_in(parse_index(&text)))
}

pub fn bands(http: &ureq::Agent, e: &Entry) -> Result<[f32; 10], String> {
    if let Some(b) = built_in_bands(e) {
        return Ok(b);
    }
    to_bands(&parse_graphic_eq(&get(http, &profile_url(e))?)).ok_or_else(|| "profilo non valido".to_string())
}

#[cfg(test)]
mod tests {
    use super::*;

    const INDEX: &str = "# Index\nThis is a list of all equalization profiles.\n\n\
- [1MORE Aero (ANC Off)](./HypetheSonics/GRAS%20RA0045%20in-ear/1MORE%20Aero%20(ANC%20Off)) by HypetheSonics on GRAS RA0045\n\
- [Sennheiser HD 600](./Super%20Review/over-ear/Sennheiser%20HD%20600) by Super Review\n\
- [Sennheiser HD 600](./oratory1990/over-ear/Sennheiser%20HD%20600) by oratory1990\n\
- [Sennheiser HD 600](./crinacle/GRAS%2043AG-7%20over-ear/Sennheiser%20HD%20600) by crinacle on GRAS 43AG-7\n\
- [Sony WH-1000XM4](./Rtings/over-ear/Sony%20WH-1000XM4) by Rtings\n\
- not a profile line\n\
- [Broken](no-path) by nobody\n";

    #[test]
    fn index_keeps_the_best_measurement_per_model() {
        let e = parse_index(INDEX);
        assert_eq!(e.iter().map(|x| x.name.as_str()).collect::<Vec<_>>(), ["1MORE Aero (ANC Off)", "Sennheiser HD 600", "Sony WH-1000XM4"]);
        assert_eq!(e[1].source, "oratory1990");
        assert_eq!(e[0].path, "HypetheSonics/GRAS%20RA0045%20in-ear/1MORE%20Aero%20(ANC%20Off)");
        assert_eq!(e[0].source, "HypetheSonics");
        assert_eq!(profile_url(&e[1]), format!("{BASE}/oratory1990/over-ear/Sennheiser%20HD%20600/Sennheiser%20HD%20600%20GraphicEQ.txt"));
    }

    #[test]
    fn our_own_profiles_join_the_list_once() {
        let all = with_built_in(parse_index(INDEX));
        let buds = search(&all, "xiaomi buds 5 pro", 40);
        assert_eq!(buds.len(), 4);
        for e in buds {
            let b = built_in_bands(e).unwrap();
            assert_eq!(b.iter().cloned().fold(f32::MIN, f32::max), 0.0);
            assert!(b.iter().all(|g| *g >= -12.0 && (g * 2.0).fract() == 0.0));
        }
        let official = Entry { name: "xiaomi buds 5 pro (flat)".into(), path: "x/y".into(), source: "Rtings".into() };
        let merged = with_built_in(vec![official.clone()]);
        assert_eq!(merged.len(), 4);
        assert!(merged.contains(&official) && built_in_bands(&official).is_none());
    }

    #[test]
    fn search_needs_every_word() {
        let e = parse_index(INDEX);
        assert_eq!(search(&e, "hd 600 senn", 40).iter().map(|x| x.name.as_str()).collect::<Vec<_>>(), ["Sennheiser HD 600"]);
        assert_eq!(search(&e, "SONY", 40)[0].name, "Sony WH-1000XM4");
        assert!(search(&e, "   ", 40).is_empty());
        assert!(search(&e, "beyerdynamic", 40).is_empty());
    }

    #[test]
    fn graphic_eq_becomes_ten_bands_with_the_top_at_zero() {
        let mut f = 20.0f32;
        let mut parts = Vec::new();
        while f <= 20000.0 {
            parts.push(format!("{} {}", f as u32, if f < 100.0 { 3.0 } else { -3.0 }));
            f *= 1.06;
        }
        let pts = parse_graphic_eq(&format!("GraphicEQ: {}", parts.join("; ")));
        assert!(pts.len() > 100);
        let b = to_bands(&pts).unwrap();
        assert_eq!(b[0], 0.0);
        assert_eq!(b[1], 0.0);
        assert_eq!(b[5], -6.0);
        assert_eq!(b[9], -6.0);
        assert!(b.iter().all(|g| *g <= 0.0 && *g >= -12.0 && (g * 2.0).fract() == 0.0));
    }

    #[test]
    fn broken_profiles_are_rejected() {
        assert!(to_bands(&parse_graphic_eq("")).is_none());
        assert!(to_bands(&parse_graphic_eq("<html>404</html>")).is_none());
        assert!(to_bands(&parse_graphic_eq("GraphicEQ: 20 x; 30 NaN; abc")).is_none());
        let text = format!("GraphicEQ: {}", (1..40).map(|i| format!("{} {}", 20 * i * i, if i < 10 { 0 } else { -50 })).collect::<Vec<_>>().join("; "));
        assert!(to_bands(&parse_graphic_eq(&text)).unwrap().iter().all(|g| *g >= -12.0));
    }

    /// Dati veri da GitHub (serve la rete): `cargo test real_profiles -- --ignored`.
    #[test]
    #[ignore]
    fn real_profiles() {
        let http = crate::audio::stream_agent();
        let txt = get(&http, &format!("{BASE}/INDEX.md")).unwrap();
        let e = parse_index(&txt);
        assert!(e.len() > 5000, "{}", e.len());
        let hd600 = search(&e, "Sennheiser HD 600", 5)[0].clone();
        assert_eq!(hd600.name, "Sennheiser HD 600");
        let b = bands(&http, &hd600).unwrap();
        eprintln!("{} {:?} {}", hd600.source, b, e.len());
        assert_eq!(b.iter().cloned().fold(f32::MIN, f32::max), 0.0);
    }
}
