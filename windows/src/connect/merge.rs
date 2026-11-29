//! Unione a tre vie di playlist e preferiti tra PC e telefono, con la base = risultato
//! dell'ultima sincronizzazione con quel telefono. Nessun doppione e nessuna modifica persa:
//! - aggiunte e tolte fatte da una parte arrivano all'altra;
//! - se una parte cancella una playlist e l'altra la modifica, vince la modifica;
//! - stesso nome cambiato da entrambe: vince la modifica più recente;
//! - alla prima sincronizzazione due playlist con lo stesso link (o lo stesso nome) diventano
//!   una sola, con i brani di entrambe.

use std::collections::{HashMap, HashSet};

use super::proto::{SPlaylist, Snapshot, WTrack};

/// Elenco di brani: ordine della parte `a`, tolti quelli che `b` ha tolto, in fondo quelli che
/// `b` ha aggiunto. Senza base è l'unione.
pub fn list3(base: Option<&[String]>, a: &[String], b: &[String]) -> Vec<String> {
    let base: HashSet<&str> = base.unwrap_or(&[]).iter().map(String::as_str).collect();
    let in_a: HashSet<&str> = a.iter().map(String::as_str).collect();
    let in_b: HashSet<&str> = b.iter().map(String::as_str).collect();
    let mut seen = HashSet::new();
    let mut out = Vec::new();
    for x in a {
        if base.contains(x.as_str()) && !in_b.contains(x.as_str()) {
            continue; // tolto da b
        }
        if seen.insert(x.as_str()) {
            out.push(x.clone());
        }
    }
    for x in b {
        if in_a.contains(x.as_str()) || base.contains(x.as_str()) {
            continue; // già preso da a, o tolto da a
        }
        if seen.insert(x.as_str()) {
            out.push(x.clone());
        }
    }
    out
}

/// Insieme: c'è se c'è in entrambe, o se una parte l'ha aggiunto dopo la base.
pub fn set3(base: Option<&[String]>, a: &[String], b: &[String]) -> Vec<String> {
    let base: HashSet<&str> = base.unwrap_or(&[]).iter().map(String::as_str).collect();
    let in_a: HashSet<&str> = a.iter().map(String::as_str).collect();
    let in_b: HashSet<&str> = b.iter().map(String::as_str).collect();
    let keep = |x: &str| (in_a.contains(x) && in_b.contains(x)) || (in_a.contains(x) && !base.contains(x)) || (in_b.contains(x) && !base.contains(x));
    let mut seen = HashSet::new();
    a.iter().chain(b).filter(|x| keep(x) && seen.insert(x.as_str())).cloned().collect()
}

fn fold(s: &str) -> String {
    s.trim().to_lowercase()
}

fn changed(p: &SPlaylist, base: &SPlaylist) -> bool {
    p.name != base.name || p.ids != base.ids
}

/// Alla prima vista di una playlist del telefono, se il PC ne ha già una uguale (stesso link,
/// o stesso nome alla primissima sincronizzazione) si usa l'uid del PC: diventano una sola.
fn adopt_twins(base: Option<&Snapshot>, pc: &Snapshot, phone: &Snapshot) -> Snapshot {
    let base_uids: HashSet<&str> = base.map(|b| b.playlists.iter().map(|p| p.uid.as_str()).collect()).unwrap_or_default();
    let pc_uids: HashSet<&str> = pc.playlists.iter().map(|p| p.uid.as_str()).collect();
    let phone_uids: HashSet<&str> = phone.playlists.iter().map(|p| p.uid.as_str()).collect();
    let mut taken: HashSet<String> = HashSet::new();
    let mut out = phone.clone();
    for p in &mut out.playlists {
        if pc_uids.contains(p.uid.as_str()) || base_uids.contains(p.uid.as_str()) {
            continue;
        }
        let twin = pc.playlists.iter().find(|q| {
            !phone_uids.contains(q.uid.as_str())
                && !base_uids.contains(q.uid.as_str())
                && !taken.contains(&q.uid)
                && ((!p.url.is_empty() && p.url == q.url) || (base.is_none() && fold(&p.name) == fold(&q.name)))
        });
        if let Some(q) = twin {
            taken.insert(q.uid.clone());
            p.uid = q.uid.clone();
        }
    }
    out
}

pub fn merge3(base: Option<&Snapshot>, pc: &Snapshot, phone: &Snapshot) -> Snapshot {
    let phone = adopt_twins(base, pc, phone);
    let by = |s: &Snapshot| -> HashMap<String, SPlaylist> { s.playlists.iter().map(|p| (p.uid.clone(), p.clone())).collect() };
    let (a_map, b_map) = (by(pc), by(&phone));
    let base_map = base.map(by).unwrap_or_default();
    let mut order: Vec<String> = Vec::new();
    let mut seen = HashSet::new();
    for p in pc.playlists.iter().chain(&phone.playlists) {
        if seen.insert(p.uid.clone()) {
            order.push(p.uid.clone());
        }
    }
    let mut playlists = Vec::new();
    for uid in order {
        let bp = base_map.get(&uid);
        let merged = match (a_map.get(&uid), b_map.get(&uid)) {
            (Some(a), Some(b)) => {
                let name = match bp {
                    Some(bp) if a.name != bp.name && b.name != bp.name => {
                        if b.upd > a.upd { b.name.clone() } else { a.name.clone() }
                    }
                    Some(bp) if b.name != bp.name => b.name.clone(),
                    Some(_) => a.name.clone(),
                    None => {
                        if b.upd > a.upd { b.name.clone() } else { a.name.clone() }
                    }
                };
                Some(SPlaylist {
                    uid: uid.clone(),
                    name,
                    src: a.src.clone(),
                    url: if a.url.is_empty() { b.url.clone() } else { a.url.clone() },
                    ids: list3(bp.map(|p| p.ids.as_slice()), &a.ids, &b.ids),
                    upd: a.upd.max(b.upd),
                })
            }
            // Cancellata da una parte: resta solo se l'altra l'ha cambiata dopo la base.
            (Some(only), None) | (None, Some(only)) => match bp {
                Some(bp) if !changed(only, bp) => None,
                _ => Some(only.clone()),
            },
            (None, None) => None,
        };
        playlists.extend(merged);
    }
    let favs = set3(base.map(|b| b.favs.as_slice()), &pc.favs, &phone.favs);
    // Dati dei brani: quelli del PC, completati con quelli del telefono; solo i brani usati.
    let used: HashSet<&str> = playlists.iter().flat_map(|p| p.ids.iter()).chain(favs.iter()).map(String::as_str).collect();
    let mut tracks: HashMap<String, WTrack> = HashMap::new();
    for t in phone.tracks.iter().chain(&pc.tracks) {
        if !used.contains(t.id.as_str()) {
            continue;
        }
        let e = tracks.entry(t.id.clone()).or_insert_with(|| t.clone());
        if !t.title.is_empty() {
            e.title = t.title.clone();
        }
        if !t.artists.is_empty() {
            e.artists = t.artists.clone();
        }
        if t.dur > 0 {
            e.dur = t.dur;
        }
        if !t.thumb.is_empty() {
            e.thumb = t.thumb.clone();
        }
    }
    let mut tracks: Vec<WTrack> = tracks.into_values().collect();
    tracks.sort_by(|a, b| a.id.cmp(&b.id));
    Snapshot { tracks, playlists, favs }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn v(x: &[&str]) -> Vec<String> {
        x.iter().map(|s| s.to_string()).collect()
    }

    fn id(n: u8) -> String {
        format!("track{n:06}")
    }

    fn pl(uid: char, name: &str, ids: &[u8], upd: i64) -> SPlaylist {
        SPlaylist { uid: uid.to_string().repeat(32), name: name.into(), src: "local".into(), url: String::new(), ids: ids.iter().map(|n| id(*n)).collect(), upd }
    }

    fn snap(pls: Vec<SPlaylist>, favs: &[u8]) -> Snapshot {
        let mut ids: Vec<String> = pls.iter().flat_map(|p| p.ids.clone()).chain(favs.iter().map(|n| id(*n))).collect();
        ids.sort();
        ids.dedup();
        Snapshot { tracks: ids.into_iter().map(|id| WTrack { id, ..Default::default() }).collect(), playlists: pls, favs: favs.iter().map(|n| id(*n)).collect() }
    }

    #[test]
    fn lists_merge_both_sides() {
        assert_eq!(list3(Some(&v(&["a", "b", "c"])), &v(&["a", "b", "c", "x"]), &v(&["a", "c", "y"])), v(&["a", "c", "x", "y"]));
        assert_eq!(list3(None, &v(&["a", "b"]), &v(&["b", "c"])), v(&["a", "b", "c"]), "senza base: unione senza doppioni");
        assert_eq!(list3(Some(&v(&["a"])), &v(&[]), &v(&["a"])), v(&[]), "tolto da a resta tolto");
    }

    #[test]
    fn favourites_three_way() {
        let base = v(&["a", "b", "c"]);
        // a toglie b, b toglie c, a aggiunge x, b aggiunge y.
        assert_eq!(set3(Some(&base), &v(&["a", "c", "x"]), &v(&["a", "b", "y"])), v(&["a", "x", "y"]));
        assert_eq!(set3(None, &v(&["a"]), &v(&["b"])), v(&["a", "b"]));
    }

    #[test]
    fn first_sync_unifies_twins_without_duplicates() {
        let pc = snap(vec![pl('a', "Corsa", &[1, 2], 10)], &[1]);
        let phone = snap(vec![pl('b', "corsa ", &[2, 3], 20), pl('c', "Studio", &[4], 5)], &[3]);
        let m = merge3(None, &pc, &phone);
        assert_eq!(m.playlists.len(), 2, "Corsa unificata, Studio aggiunta");
        let corsa = m.playlists.iter().find(|p| p.uid == "a".repeat(32)).unwrap();
        assert_eq!(corsa.ids, vec![id(1), id(2), id(3)]);
        assert_eq!(corsa.name, "corsa ", "senza base vince la modifica più recente");
        assert_eq!(m.favs, vec![id(1), id(3)]);
        assert!(m.tracks.iter().any(|t| t.id == id(4)));
        // Rifacendo la stessa unione col risultato come base non cambia niente (idempotente).
        let again = merge3(Some(&m), &m, &m);
        assert_eq!(again, m);
    }

    #[test]
    fn deletions_and_edits() {
        let base = snap(vec![pl('a', "A", &[1], 1), pl('b', "B", &[2], 1)], &[]);
        // PC cancella A; telefono modifica A e cancella B.
        let pc = snap(vec![pl('b', "B", &[2], 1)], &[]);
        let phone = snap(vec![pl('a', "A", &[1, 3], 5)], &[]);
        let m = merge3(Some(&base), &pc, &phone);
        assert_eq!(m.playlists.len(), 1);
        assert_eq!(m.playlists[0].uid, "a".repeat(32), "la modifica vince sulla cancellazione");
        assert_eq!(m.playlists[0].ids, vec![id(1), id(3)]);
    }

    #[test]
    fn renames() {
        let base = snap(vec![pl('a', "A", &[1], 1)], &[]);
        let m = merge3(Some(&base), &snap(vec![pl('a', "A", &[1], 1)], &[]), &snap(vec![pl('a', "Nuovo", &[1], 9)], &[]));
        assert_eq!(m.playlists[0].name, "Nuovo");
        let m = merge3(Some(&base), &snap(vec![pl('a', "PC", &[1], 9)], &[]), &snap(vec![pl('a', "Tel", &[1], 4)], &[]));
        assert_eq!(m.playlists[0].name, "PC", "entrambi cambiati: il più recente");
        assert_eq!(m.playlists[0].upd, 9);
    }

    #[test]
    fn twins_by_name_only_on_the_first_sync() {
        let base = snap(vec![], &[]);
        let pc = snap(vec![pl('a', "Mix", &[1], 1)], &[]);
        let phone = snap(vec![pl('b', "Mix", &[2], 1)], &[]);
        assert_eq!(merge3(Some(&base), &pc, &phone).playlists.len(), 2, "dopo la prima volta due playlist con lo stesso nome restano due");
        let mut p2 = phone.clone();
        p2.playlists[0].url = "https://www.youtube.com/playlist?list=PL1".into();
        let mut pc2 = pc.clone();
        pc2.playlists[0].url = p2.playlists[0].url.clone();
        assert_eq!(merge3(Some(&base), &pc2, &p2).playlists.len(), 1, "stesso link: sempre la stessa playlist");
    }
}
