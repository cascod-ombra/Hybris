//! Shuffle intelligente (porting di SmartShuffle.kt): ordine casuale pesato dallo storico, mai lo
//! stesso artista due volte di fila se si può evitare, un consigliato ogni tre brani propri.

use std::collections::HashMap;

pub const RECOMMEND_EVERY: usize = 3;
const RECENT_WINDOW_MS: i64 = 3 * 60 * 60 * 1000;

/// Storico di un brano.
#[derive(Clone, Copy, Debug, Default, PartialEq)]
pub struct Affinity {
    pub plays: i64,
    pub completes: i64,
    pub skips: i64,
    pub last_at: i64,
}

/// Peso: 1 = neutro, >1 tende a uscire prima, <1 dopo.
pub fn weight(a: Option<&Affinity>, now: i64) -> f64 {
    let Some(a) = a else { return 1.0 };
    let mut w = 1.0 + 0.15 * a.completes.min(6) as f64;
    if a.skips >= 2 && a.skips > a.completes {
        w *= 0.35;
    } else if a.skips > a.completes {
        w *= 0.7;
    }
    let age = now - a.last_at;
    if (0..RECENT_WINDOW_MS).contains(&age) {
        w *= 0.35;
    }
    w.clamp(0.05, 3.0)
}

/// Permutazione casuale pesata (Efraimidis–Spirakis), poi artisti distanziati.
pub fn order<T: Clone>(items: &[T], id_artist: impl Fn(&T) -> (String, String), affinity: &HashMap<String, Affinity>, now: i64, rng: &mut fastrand::Rng) -> Vec<T> {
    let mut keyed: Vec<(f64, &T)> = items
        .iter()
        .map(|it| {
            let w = weight(affinity.get(&id_artist(it).0), now);
            let u = rng.f64().clamp(1e-12, 1.0);
            (u.ln() / w, it)
        })
        .collect();
    keyed.sort_by(|a, b| b.0.partial_cmp(&a.0).unwrap_or(std::cmp::Ordering::Equal));
    let sorted: Vec<T> = keyed.into_iter().map(|(_, t)| t.clone()).collect();
    spread_artists(sorted, |t| id_artist(t).1)
}

fn norm(s: &str) -> String {
    s.trim().to_lowercase()
}

/// Sposta avanti un brano se ha lo stesso artista del precedente (cerca nei 6 successivi).
pub fn spread_artists<T>(mut list: Vec<T>, artist_of: impl Fn(&T) -> String) -> Vec<T> {
    for i in 1..list.len() {
        let prev = norm(&artist_of(&list[i - 1]));
        if norm(&artist_of(&list[i])) != prev {
            continue;
        }
        if let Some(j) = (i + 1..list.len().min(i + 7)).find(|&j| norm(&artist_of(&list[j])) != prev) {
            list.swap(i, j);
        }
    }
    list
}

/// Un consigliato dopo ogni `every` brani propri; quelli avanzati in fondo.
pub fn interleave<T>(own: Vec<T>, recommended: Vec<T>, every: usize) -> Vec<T> {
    let mut out = Vec::with_capacity(own.len() + recommended.len());
    let mut rec = recommended.into_iter();
    for (i, item) in own.into_iter().enumerate() {
        out.push(item);
        if (i + 1) % every == 0 {
            if let Some(r) = rec.next() {
                out.push(r);
            }
        }
    }
    out.extend(rec);
    out
}

pub fn recommendation_count(own: usize) -> usize {
    (own / RECOMMEND_EVERY).clamp(3, 25)
}

/// Semi per la radio: il brano in corso, poi i più "amati" della coda.
pub fn seeds(ids: &[String], affinity: &HashMap<String, Affinity>, current: Option<&str>, max: usize) -> Vec<String> {
    let mut uniq: Vec<&String> = Vec::new();
    for id in ids {
        if !uniq.contains(&id) {
            uniq.push(id);
        }
    }
    let score = |id: &String| affinity.get(id).map(|a| a.completes * 2 + a.plays - a.skips * 3).unwrap_or(0);
    uniq.sort_by_key(|id| std::cmp::Reverse(score(id)));
    let mut out: Vec<String> = current.map(str::to_string).into_iter().collect();
    for id in uniq {
        if !out.contains(id) {
            out.push(id.clone());
        }
    }
    out.truncate(max);
    out
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn weights_follow_android() {
        let now = 10 * RECENT_WINDOW_MS;
        assert_eq!(weight(None, now), 1.0);
        let loved = Affinity { plays: 9, completes: 9, skips: 0, last_at: 0 };
        assert!((weight(Some(&loved), now) - 1.9).abs() < 1e-9);
        let skipped = Affinity { plays: 3, completes: 0, skips: 3, last_at: 0 };
        assert!((weight(Some(&skipped), now) - 0.35).abs() < 1e-9);
        let recent = Affinity { last_at: now - 1000, ..loved };
        assert!((weight(Some(&recent), now) - 1.9 * 0.35).abs() < 1e-9);
    }

    #[test]
    fn spread_interleave_seeds() {
        let v = vec![("1", "A"), ("2", "A"), ("3", "B")];
        let s = spread_artists(v, |x| x.1.to_string());
        assert_eq!(s.iter().map(|x| x.1).collect::<String>(), "ABA");
        let out = interleave(vec![1, 2, 3, 4, 5, 6, 7], vec![100, 200, 300, 400], 3);
        assert_eq!(out, vec![1, 2, 3, 100, 4, 5, 6, 200, 7, 300, 400]);
        assert_eq!(recommendation_count(2), 3);
        assert_eq!(recommendation_count(300), 25);
        let mut aff = HashMap::new();
        aff.insert("b".to_string(), Affinity { plays: 5, completes: 5, ..Default::default() });
        let ids: Vec<String> = ["a", "b", "c", "b"].iter().map(|s| s.to_string()).collect();
        assert_eq!(seeds(&ids, &aff, Some("c"), 3), vec!["c", "b", "a"]);
        // L'ordine pesato contiene tutti e soli gli elementi.
        let mut rng = fastrand::Rng::with_seed(7);
        let items: Vec<(String, String)> = (0..20).map(|i| (i.to_string(), (i % 3).to_string())).collect();
        let mut o = order(&items, |x| x.clone(), &aff, 0, &mut rng);
        o.sort();
        let mut sorted = items.clone();
        sorted.sort();
        assert_eq!(o, sorted);
    }
}
