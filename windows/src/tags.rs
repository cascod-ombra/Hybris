//! Tag "post-it" dei brani e filtro includi/escludi delle liste (porting di TagFilter.kt).

use std::collections::{BTreeSet, HashMap};

pub const MAX_LENGTH: usize = 24;

/// "#Corsa " → "corsa". Lettere (anche accentate), cifre, _ e -; None se non resta niente.
pub fn normalize(raw: &str) -> Option<String> {
    let lowered = raw.trim().trim_start_matches('#').trim().to_lowercase();
    let mut dashed = String::with_capacity(lowered.len());
    let mut in_space = false;
    for c in lowered.chars() {
        if c.is_whitespace() {
            if !in_space {
                dashed.push('-');
            }
            in_space = true;
        } else {
            dashed.push(c);
            in_space = false;
        }
    }
    let kept: String = dashed.chars().filter(|c| c.is_alphanumeric() || *c == '_' || *c == '-').collect();
    let cut: String = kept.trim_matches(|c| c == '-' || c == '_').chars().take(MAX_LENGTH).collect();
    (!cut.is_empty()).then_some(cut)
}

/// "#corsa, #chill notte" → [corsa, chill, notte].
pub fn parse_many(raw: &str) -> Vec<String> {
    let mut out: Vec<String> = Vec::new();
    for part in raw.split(|c: char| c == ',' || c == ';' || c.is_whitespace()) {
        if let Some(t) = normalize(part) {
            if !out.contains(&t) {
                out.push(t);
            }
        }
    }
    out
}

pub fn label(tag: &str) -> String {
    format!("#{tag}")
}

/// Riga "#a  #b" sotto un brano.
pub fn line(tags: &BTreeSet<String>) -> String {
    tags.iter().map(|t| label(t)).collect::<Vec<_>>().join("  ")
}

#[derive(Clone, Debug, Default, PartialEq)]
pub struct TagFilter {
    pub include: BTreeSet<String>,
    pub exclude: BTreeSet<String>,
    pub match_all: bool,
}

impl TagFilter {
    pub fn is_active(&self) -> bool {
        !self.include.is_empty() || !self.exclude.is_empty()
    }

    pub fn matches(&self, tags: &BTreeSet<String>) -> bool {
        if tags.iter().any(|t| self.exclude.contains(t)) {
            return false;
        }
        if self.include.is_empty() {
            return true;
        }
        if self.match_all { self.include.is_subset(tags) } else { tags.iter().any(|t| self.include.contains(t)) }
    }

    pub fn toggle_include(&mut self, tag: &str) {
        if !self.include.remove(tag) {
            self.include.insert(tag.into());
            self.exclude.remove(tag);
        }
    }

    pub fn toggle_exclude(&mut self, tag: &str) {
        if !self.exclude.remove(tag) {
            self.exclude.insert(tag.into());
            self.include.remove(tag);
        }
    }

    /// "#corsa · senza #triste".
    pub fn describe(&self) -> String {
        let inc = self.include.iter().map(|t| label(t)).collect::<Vec<_>>().join(if self.match_all { " + " } else { " o " });
        let exc = self.exclude.iter().map(|t| label(t)).collect::<Vec<_>>().join(", ");
        [inc, if exc.is_empty() { String::new() } else { format!("senza {exc}") }].into_iter().filter(|s| !s.is_empty()).collect::<Vec<_>>().join(" · ")
    }

    /// Tag da proporre nella barra: quelli della lista, i più usati prima, più quelli già scelti.
    pub fn available<'a>(tag_sets: impl Iterator<Item = &'a BTreeSet<String>>, filter: &TagFilter) -> Vec<String> {
        let mut counts: HashMap<String, usize> = HashMap::new();
        for set in tag_sets {
            for t in set {
                *counts.entry(t.clone()).or_default() += 1;
            }
        }
        for t in filter.include.iter().chain(filter.exclude.iter()) {
            counts.entry(t.clone()).or_insert(0);
        }
        let mut v: Vec<(String, usize)> = counts.into_iter().collect();
        v.sort_by(|a, b| b.1.cmp(&a.1).then_with(|| a.0.cmp(&b.0)));
        v.into_iter().map(|(t, _)| t).collect()
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn set(v: &[&str]) -> BTreeSet<String> {
        v.iter().map(|s| s.to_string()).collect()
    }

    #[test]
    fn normalize_and_parse() {
        assert_eq!(normalize("  #Corsa "), Some("corsa".into()));
        assert_eq!(normalize("Notte  Fonda!"), Some("notte-fonda".into()));
        assert_eq!(normalize("Città"), Some("città".into()));
        assert_eq!(normalize("#  "), None);
        assert_eq!(normalize("--_x_--"), Some("x".into()));
        assert_eq!(normalize(&"a".repeat(40)).unwrap().len(), MAX_LENGTH);
        assert_eq!(parse_many("#corsa, #chill notte;corsa"), vec!["corsa", "chill", "notte"]);
    }

    #[test]
    fn filter_include_exclude() {
        let mut f = TagFilter::default();
        assert!(f.matches(&set(&[])));
        f.toggle_include("corsa");
        f.toggle_include("chill");
        assert!(f.matches(&set(&["corsa"])));
        f.match_all = true;
        assert!(!f.matches(&set(&["corsa"])));
        assert!(f.matches(&set(&["corsa", "chill", "x"])));
        f.toggle_exclude("corsa");
        assert!(!f.include.contains("corsa"), "lo stesso tag non sta in entrambe");
        assert!(!f.matches(&set(&["corsa", "chill"])));
        assert_eq!(f.describe(), "#chill · senza #corsa");
        let sets = [set(&["a", "b"]), set(&["b"])];
        assert_eq!(TagFilter::available(sets.iter(), &f), vec!["b", "a", "chill", "corsa"]);
    }
}
