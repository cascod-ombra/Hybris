//! Lingue dell'app. I testi restano in italiano nel codice e passano da [`tr`] o da [`tf!`]: il
//! testo italiano è la chiave del catalogo della lingua scelta (`i18n/<lingua>.json` in cima al
//! progetto, lo stesso dell'app Android). Un testo che manca nel catalogo resta in italiano.
//! I testi scritti nei file `.slint` usano `@tr("ui" => …)` con gli stessi cataloghi (build.rs).

use std::collections::HashMap;
use std::fmt::Display;
use std::sync::OnceLock;
use std::sync::atomic::{AtomicUsize, Ordering};

/// Lingue tra cui scegliere: codice e nome scritto nella lingua stessa.
pub const LANGUAGES: [(&str, &str); 4] = [("it", "Italiano"), ("en", "English"), ("fr", "Français"), ("es", "Español")];

const SOURCES: [(&str, &str); 3] = [
    ("en", include_str!("../../i18n/en.json")),
    ("fr", include_str!("../../i18n/fr.json")),
    ("es", include_str!("../../i18n/es.json")),
];

type Catalog = HashMap<&'static str, &'static str>;

/// Cataloghi letti una volta sola (le stringhe restano per tutta la vita del programma).
fn catalogs() -> &'static [Catalog; 3] {
    static C: OnceLock<[Catalog; 3]> = OnceLock::new();
    C.get_or_init(|| SOURCES.map(|(_, json)| parse(json)))
}

pub(crate) fn parse(json: &'static str) -> Catalog {
    let map: HashMap<String, String> = serde_json::from_str(json).unwrap_or_default();
    map.into_iter()
        .filter(|(_, v)| !v.is_empty())
        .map(|(k, v)| (&*Box::leak(k.into_boxed_str()), &*Box::leak(v.into_boxed_str())))
        .collect()
}

/// Indice in [`LANGUAGES`] della lingua in uso (0 = italiano, il testo del codice).
static CURRENT: AtomicUsize = AtomicUsize::new(0);

/// Lingua in uso, come codice ("it", "en", …).
pub fn current() -> &'static str {
    LANGUAGES[CURRENT.load(Ordering::Relaxed)].0
}

/// Mette la lingua scelta nelle impostazioni ("" = quella di Windows) e la passa anche ai testi
/// dei file .slint. Restituisce il codice della lingua in uso.
pub fn apply(choice: &str) -> &'static str {
    let code = if choice.is_empty() { system_language() } else { resolve(choice) };
    let i = LANGUAGES.iter().position(|(c, _)| *c == code).unwrap_or(1);
    CURRENT.store(i, Ordering::Relaxed);
    // Italiano = testo originale dei file .slint. Senza finestra ancora aperta non c'è contesto:
    // la lingua si rimette dopo averla creata (gui::run).
    let _ = slint::select_bundled_translation(if i == 0 { "" } else { code });
    code
}

/// Una delle nostre lingue, altrimenti inglese.
pub fn resolve(code: &str) -> &'static str {
    let base = code.split(['-', '_']).next().unwrap_or("").to_ascii_lowercase();
    LANGUAGES.iter().find(|(c, _)| *c == base).map(|(c, _)| *c).unwrap_or("en")
}

/// Lingua dell'interfaccia di Windows (inglese se non è tra le nostre).
pub fn system_language() -> &'static str {
    #[cfg(windows)]
    {
        // LANGID: i 10 bit bassi sono la lingua principale.
        let id = unsafe { windows_sys::Win32::Globalization::GetUserDefaultUILanguage() } & 0x3ff;
        return match id {
            0x10 => "it",
            0x0c => "fr",
            0x0a => "es",
            _ => "en",
        };
    }
    #[allow(unreachable_code)]
    resolve(&std::env::var("LANG").unwrap_or_default())
}

/// Testo nella lingua in uso.
pub fn tr(text: &'static str) -> &'static str {
    let i = CURRENT.load(Ordering::Relaxed);
    if i == 0 {
        return text;
    }
    catalogs()[i - 1].get(text).copied().unwrap_or(text)
}

/// Un argomento di [`tf!`]: per posizione (`name` vuoto) o per nome.
pub struct Arg<'a> {
    pub name: &'static str,
    pub value: &'a dyn Display,
}

/// Mette gli argomenti nel modello tradotto: `{}` (il prossimo per posizione), `{0}`, `{nome}`,
/// con le stesse opzioni di `format!` per allineamento, larghezza e decimali (`{:>3}`, `{:.1}`,
/// `{n:02}`). `{{` e `}}` sono parentesi vere. Un segnaposto che non trova il suo argomento resta com'è.
pub fn fill(tpl: &str, args: &[Arg]) -> String {
    let positional: Vec<&Arg> = args.iter().filter(|a| a.name.is_empty()).collect();
    let mut out = String::with_capacity(tpl.len() + 16);
    let mut next = 0;
    let mut rest = tpl;
    while let Some(i) = rest.find(['{', '}']) {
        out.push_str(&rest[..i]);
        let tail = &rest[i..];
        if tail.starts_with("{{") || tail.starts_with("}}") {
            out.push_str(&tail[..1]);
            rest = &tail[2..];
            continue;
        }
        if tail.starts_with('}') {
            out.push('}');
            rest = &tail[1..];
            continue;
        }
        let Some(end) = tail.find('}') else {
            out.push_str(tail);
            rest = "";
            break;
        };
        let inner = &tail[1..end];
        let (key, spec) = inner.split_once(':').unwrap_or((inner, ""));
        let arg = if key.is_empty() {
            let a = positional.get(next).copied();
            next += 1;
            a
        } else if let Ok(n) = key.parse::<usize>() {
            positional.get(n).copied()
        } else {
            args.iter().find(|a| a.name == key)
        };
        match arg {
            Some(a) => out.push_str(&with_spec(a.value, spec)),
            None => out.push_str(&tail[..=end]),
        }
        rest = &tail[end + 1..];
    }
    out.push_str(rest);
    out
}

/// `format!` con le opzioni scritte nel testo: `[[riempimento]allineamento][0][larghezza][.decimali]`.
fn with_spec(v: &dyn Display, spec: &str) -> String {
    if spec.is_empty() {
        return v.to_string();
    }
    let mut s = spec;
    let mut fill = ' ';
    let mut align = None;
    let mut chars = s.chars();
    if let (Some(f), Some(a)) = (chars.next(), chars.next()) {
        if matches!(a, '<' | '>' | '^') {
            fill = f;
            align = Some(a);
            s = &s[f.len_utf8() + 1..];
        }
    }
    if align.is_none() {
        if let Some(a) = s.chars().next().filter(|c| matches!(c, '<' | '>' | '^')) {
            align = Some(a);
            s = &s[1..];
        }
    }
    let zero = s.starts_with('0') && align.is_none();
    if zero {
        s = &s[1..];
    }
    let (w, p) = s.split_once('.').map(|(w, p)| (w, Some(p))).unwrap_or((s, None));
    let width: usize = w.parse().unwrap_or(0);
    let prec: Option<usize> = p.and_then(|p| p.parse().ok());
    let body = match prec {
        Some(p) => format!("{v:.p$}"),
        None => v.to_string(),
    };
    if zero {
        let len = body.chars().count();
        if len >= width {
            return body;
        }
        // Lo zero va dopo il segno, come fa format!.
        let (sign, digits) = if let Some(d) = body.strip_prefix('-') { ("-", d) } else { ("", body.as_str()) };
        return format!("{sign}{}{digits}", "0".repeat(width - len));
    }
    let len = body.chars().count();
    if len >= width {
        return body;
    }
    let pad = width - len;
    let f = |n: usize| fill.to_string().repeat(n);
    match align {
        Some('>') => format!("{}{body}", f(pad)),
        Some('^') => format!("{}{body}{}", f(pad / 2), f(pad - pad / 2)),
        // Come format!: testo a sinistra; i numeri senza allineamento a destra non si distinguono qui.
        _ => format!("{body}{}", f(pad)),
    }
}

/// `format!` tradotto: `tf!("{} brani", n)`, `tf!("{n} di {tot}"; n = a, tot = b)`.
/// Gli argomenti per nome vanno dopo il `;` (anche quelli presi da una variabile con lo stesso nome).

macro_rules! tf {
    ($lit:literal $(, $arg:expr)* $(; $($name:ident = $narg:expr),+ )? $(,)?) => {
        $crate::i18n::fill(
            $crate::i18n::tr($lit),
            &[
                $($crate::i18n::Arg { name: "", value: &$arg },)*
                $($($crate::i18n::Arg { name: stringify!($name), value: &$narg },)+)?
            ],
        )
    };
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn fill_like_format() {
        let n = 3;
        let x = 2.345f64;
        assert_eq!(tf!("{} brani", n), format!("{} brani", n));
        assert_eq!(tf!("{n} di {tot}"; n = n, tot = 10), "3 di 10");
        assert_eq!(tf!("{0} e {0}", "a"), "a e a");
        assert_eq!(tf!("{:.1} MB", x), format!("{:.1} MB", x));
        assert_eq!(tf!("{:02}:{:02}", 5, 7), "05:07");
        assert_eq!(tf!("{:>4}|{:<4}|{:^5}", "a", "b", "c"), format!("{:>4}|{:<4}|{:^5}", "a", "b", "c"));
        assert_eq!(tf!("{{x}} {}", 1), "{x} 1");
        assert_eq!(tf!("{:-<3}", "a"), "a--");
        assert_eq!(fill("{:03}", &[Arg { name: "", value: &-5 }]), format!("{:03}", -5));
        // Segnaposto senza argomento: resta com'è, niente panico.
        assert_eq!(fill("{} e {}", &[Arg { name: "", value: &1 }]), "1 e {}");
        assert_eq!(fill("aperta {", &[]), "aperta {");
    }

    #[test]
    fn translation_can_move_arguments() {
        let cat = parse(Box::leak(r#"{"{a} di {b}": "{b}'s {a}", "Vuoto": ""}"#.to_string().into_boxed_str()));
        let tpl = cat.get("{a} di {b}").unwrap();
        assert_eq!(fill(tpl, &[Arg { name: "a", value: &"X" }, Arg { name: "b", value: &"Y" }]), "Y's X");
        // Traduzione vuota = non ancora tradotto: resta l'italiano.
        assert!(!cat.contains_key("Vuoto"));
    }

    #[test]
    fn resolve_falls_back_to_english() {
        assert_eq!(resolve("fr-FR"), "fr");
        assert_eq!(resolve("es_ES"), "es");
        assert_eq!(resolve("de"), "en");
        assert_eq!(resolve(""), "en");
        assert_eq!(resolve("IT"), "it");
    }

    #[test]
    fn catalogs_are_valid_json() {
        for (code, json) in SOURCES {
            assert!(serde_json::from_str::<HashMap<String, String>>(json).is_ok(), "catalogo {code}");
        }
    }
}
