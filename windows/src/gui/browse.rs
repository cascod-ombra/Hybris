//! "Sfoglia tutto" della scheda Cerca e pagina di una categoria (BrowseCategories.kt di Android
//! 1.24): 18 categorie, ognuna con il suo colore e quattro playlist editoriali di YouTube Music.
//! I riquadri mostrano la copertina della prima playlist in bicromia (covers::duotone).
//! Novembre 2026: otto playlist editoriali erano sparite ("Playlist non disponibile"); al loro
//! posto altre editoriali dello stesso genere o, dove YouTube non ne ha (rap italiano, indie e
//! anni '80 italiani), playlist pubbliche molto ascoltate ("PL…").

use std::collections::HashMap;
use std::path::PathBuf;
use std::rc::Rc;

use super::model::{B, C};
use crate::theme::Rgb;
use super::pages::{Act, Built, Target};
use super::BlockKind as K;
use super::{spawn, App};
use crate::timeutil::now_ms;
use crate::i18n::tr;

pub struct Category {
    pub key: &'static str,
    pub title: &'static str,
    pub color: u32,
    /// ID ("RDCLAK5uy_…" editoriali, "PL…" pubbliche) e nome delle playlist.
    pub playlists: [(&'static str, &'static str); 4],
}

/// Le 18 categorie di Android 1.21+, stesse playlist e stessi colori.
pub const CATEGORIES: [Category; 18] = [
    Category { key: "pop", title: "Pop", color: 0xE0637F, playlists: [
        ("RDCLAK5uy_ln-TybP1LA9wDmD21Xd2wOPuVYd3kZJYA", "Pop Italiano"),
        ("RDCLAK5uy_kmPRjHDECIcuVwnKsx2Ng7fyNgFKWNJFs", "The Hit List"),
        ("RDCLAK5uy_lBNUteBRencHzKelu5iDHwLF6mYqjL-JU", "Pop Certified"),
        ("RDCLAK5uy_nmS3YoxSwVVQk9lEQJ0UX4ZCjXsW_psU8", "I più grandi successi pop di oggi"),
    ] },
    Category { key: "rap_it", title: "Rap Italiano", color: 0x6A88E3, playlists: [
        ("RDCLAK5uy_nM3xMi4xm4GLY9G62gDHjx7vI_CDD9DVc", "Rap Italiano"),
        ("PL2_c2iH404MziKCi6OYjQbR6sDGbuy2S9", "Trap e rap ITA 2016-2018"),
        ("PLkJr6gFD8OeZpPJ2fguz3JWUIUK8Sp2eU", "Rap italiano 2000-2020"),
        ("PLm90DCMQmtllnsRMEY2hPMQzeHDCEdJvI", "Best of rap e trap italiana"),
    ] },
    Category { key: "hiphop", title: "Hip Hop", color: 0xD9822B, playlists: [
        ("RDCLAK5uy_kw2wIlEv9llILhO0qoMTLsBBhmjzuibAc", "Hip Hop Hits"),
        ("RDCLAK5uy_lBGRuQnsG37Akr1CY4SxL0VWFbPrbO4gs", "I successi hip hop del momento"),
        ("RDCLAK5uy_kP2172rQNb3KFXz880xp6M98R_ME5CIKA", "Hip-Hop Classics"),
        ("RDCLAK5uy_mdFeaJL-S0sClXygtjtCC1WlP1F0-qRRk", "Il meglio dei party hip hop"),
    ] },
    Category { key: "indie", title: "Indie", color: 0x3FBC7C, playlists: [
        ("PLTFSew_4S3l5XLBE2Fw_zSLagC3gWczkh", "Indie italiano"),
        ("RDCLAK5uy_latg1ZI9CZNHAJVjUird8WRB6QB0NtA0E", "Alt-Pop Hits"),
        ("RDCLAK5uy_kOzMBBJdj2fDNgE-wnHOiQVOQtI1n26PI", "Indie e alternative anni 2010"),
        ("RDCLAK5uy_nwv9WTWpCNUphjwSIg0sQLlPqGZQ7pfnA", "Indie Folk Favorites"),
    ] },
    Category { key: "rock", title: "Rock", color: 0xC4302B, playlists: [
        ("RDCLAK5uy_k9WrixXcwLYdQ6au61ha-ZVVCM4plLuqY", "Billion Views Club - Rock"),
        ("RDCLAK5uy_mKmV5gD_kmjl2lFJYp9Pnw-dKjtidPDHs", "Rock Italiano"),
        ("RDCLAK5uy_m_h-nx7OCFaq9AlyXv78lG0AuloqW_NUA", "Anni '90: Alt-Rock"),
        ("RDCLAK5uy_klY80tDUG8t6V0eXb5ttfGqRZZb8c5JZg", "Party con i classici del rock"),
    ] },
    Category { key: "electronic", title: "Elettronica", color: 0x5F5BD9, playlists: [
        ("RDCLAK5uy_n3hik1j1i-ShX3hNloQZk3OEgXHiZgif0", "Dance & Electronic Hits 2025"),
        ("RDCLAK5uy_nBQm8_YpP--R6zU8p3dypKm1QKqzWY6qU", "Musica dance elettronica da urlo"),
        ("RDCLAK5uy_l7H4q0R8IUIwZI2gnfpnzQzkVUnnHqH00", "Modulation: Electronic Hits"),
        ("RDCLAK5uy_kIDM3Qg7EpNNnPRSkGeLp4vuK95Da8NHI", "Deep House 2026"),
    ] },
    Category { key: "rnb", title: "R&B", color: 0x8E4A9E, playlists: [
        ("RDCLAK5uy_nGZRi-an-ruqiZlNJSGhCDHucdp2FBNfI", "R&B Wave"),
        ("RDCLAK5uy_mu-BhJj3yO1OXEMzahs_aJVtNWJwAwFEE", "Highline R&B"),
        ("RDCLAK5uy_l8gRf-W7IZq0qHUkIiTiMvztkfkR-Q1lU", "Neo-Soul Revival"),
        ("RDCLAK5uy_mX4JK0m7lhZ8Egv1E7bbXox_e0k6rGejo", "R&B tranquillo"),
    ] },
    Category { key: "latin", title: "Latino", color: 0xF2545B, playlists: [
        ("RDCLAK5uy_mB1zoU6QkDs2Ls369_DU8_JbHCp3Wdd90", "Urbano 2026"),
        ("RDCLAK5uy_mFaoBNPmTUVcY51UGFuAYedXv4kXuqg5M", "Reggaeton essenziale"),
        ("RDCLAK5uy_lEIMX3v7KtrJVKpVYEJOimWoJpmGAtK1g", "Hits Del Verano 2026"),
        ("RDCLAK5uy_kLYyE7wnPy-CdtP7hzzpru0iPr-eY2ea4", "Bachata Mix"),
    ] },
    Category { key: "jazz", title: "Jazz", color: 0x2E6F8E, playlists: [
        ("RDCLAK5uy_m7EF_vYZXBhXNuduyXmhT00DYapc8cobs", "I pilastri del jazz"),
        ("RDCLAK5uy_nm4NA8cldZNPqj1D0ayZxfySeY89qedRs", "I brani più smooth dello smooth jazz"),
        ("RDCLAK5uy_m6aBO70zO2mNRnBrz9vLCLyjMf8hsZKeE", "Jazz da bar"),
        ("RDCLAK5uy_mdTxN0bl86mzbRbdr9gW6MEXhBJ8h-mME", "Dive del jazz"),
    ] },
    Category { key: "classical", title: "Classica", color: 0x8C6B4F, playlists: [
        ("RDCLAK5uy_mv1P2oVguxLCIDXavV-jcDG1lQyukfSpo", "Essential Classical"),
        ("RDCLAK5uy_kmK1aMjb7sJ6eWV95Co02JwJJmdi0z05M", "Assoli classici per piano"),
        ("RDCLAK5uy_nBOvRANXhyfsK6oGe_wTHNwOW-0kSMB8w", "Classical Calm"),
        ("RDCLAK5uy_kfCVjCCPVWTEtmpQ8b6VfSZLuZLKJm-Yg", "Essential Opera"),
    ] },
    Category { key: "kpop", title: "K-Pop", color: 0xE85AA6, playlists: [
        ("RDCLAK5uy_l7wbVbkC-dG5fyEQQsBfjm_z3dLAhYyvo", "K-HITLIST"),
        ("RDCLAK5uy_l7K78k4EkjcFojhd1617rmUjY-aet6-t0", "K-Pop Party Hits"),
        ("RDCLAK5uy_lRJL69-EgXkWeTAXA3v__oMk-3IWf2NA0", "Cafe Korean Indie Music"),
        ("RDCLAK5uy_n0GWMmsPfhEskbfm_bwY5b7iYZa8HA99I", "Korean Hip Hop Hits 2025"),
    ] },
    Category { key: "80s", title: "Anni '80", color: 0x7E3FB5, playlists: [
        ("RDCLAK5uy_lMzHW51iFg1Kx0d_2EHpzbOgCrwtu8cgI", "Grandi successi anni '80"),
        ("PLmefx6GjV2z6wPHoJAjtw4yhwWhb4bXnu", "Musica italiana anni '80"),
        ("RDCLAK5uy_k1Wu8QbZASiGVqr1wmie9NIYo38aBqscQ", "Pop anni '80"),
        ("RDCLAK5uy_lvHI2Z7dSfpD5g8wvmePjWPfYwq5IgkLo", "Anni '80: Pop Rock"),
    ] },
    Category { key: "90s", title: "Anni '90", color: 0x2D8F9E, playlists: [
        ("RDCLAK5uy_n6SrZCXHJyauQkV7oJurMirl_-kbQAqEg", "Mega successi degli anni '90"),
        ("RDCLAK5uy_l0bXVFPS1J5YdFKRuHUAHSnPZq__2TEWw", "Italia anni 90"),
        ("RDCLAK5uy_ltlS29HmNHZb3oCsEjfXmZhIGaWpaDZck", "'90s Dance"),
        ("RDCLAK5uy_l0pAECrSAnyfXn-bgZ6XveIzAjDixOiX0", "Anni '90: Hip Hop"),
    ] },
    Category { key: "2000s", title: "Anni 2000", color: 0xB5367A, playlists: [
        ("RDCLAK5uy_l2pHac-aawJYLcesgTf67gaKU-B9ekk1o", "The Hits: '00s"),
        ("RDCLAK5uy_mVQsicmiGWIirrcMMQO4g7QL3BQKuKCSM", "I successi del decennio 2000-2009"),
        ("RDCLAK5uy_lycn0IZh7mgjhya6dJr1KN2VQ2VirfMw8", "Pop anni 2000"),
        ("RDCLAK5uy_keb_mIiClglpMd5ycINvnTwCkoIu5Ce3k", "'00s Rock"),
    ] },
    Category { key: "relax", title: "Relax", color: 0x4E8F6A, playlists: [
        ("RDCLAK5uy_kfEoXjtVgX1p_8Fer0ajD9wM5qSn-MGP8", "Chill Tracks 2026"),
        ("RDCLAK5uy_kjbesFvpAjQl3z_xUxMArIfRpubFn791o", "Una giornata di relax"),
        ("RDCLAK5uy_mkPdnadBmgXk28mbGxm_5uGeKvHrec208", "Pop acustico"),
        ("RDCLAK5uy_kb7EBi6y3GrtJri4_ZH56Ms786DFEimbM", "Loft Lo-fi"),
    ] },
    Category { key: "focus", title: "Concentrazione", color: 0x4A5A73, playlists: [
        ("RDCLAK5uy_nZJzoZEBYRptA2XXskbxGTvKkevapT_F4", "Concentrazione massima con Lo-Fi"),
        ("RDCLAK5uy_nvRGXHpFzon8qbPTZhuoSq3WO4ccYvmHM", "Concentrarsi con l'elettronica"),
        ("RDCLAK5uy_kk9Tes94U0LHlttI2bfPQ1Ifm_pdVlBXQ", "Studio classico"),
        ("RDCLAK5uy_lX29m3FBic7gGpiZ_4hhJWAzLu4Sz6OME", "Ambient Focus"),
    ] },
    Category { key: "workout", title: "Allenamento", color: 0xE0472D, playlists: [
        ("RDCLAK5uy_mcd5hbKGTuwPRREfC4-0foufnfjx90hrg", "HIIT Workout"),
        ("RDCLAK5uy_mkE6r615BalCSEv66e0vFgWKbTe8nbq00", "Beast Mode Phonk"),
        ("RDCLAK5uy_kPqJ_FiGk-lbXtgM4IF42uokskSJZiVTI", "Cardio Pop"),
        ("RDCLAK5uy_nKbdRGm-ovEaiFG7smcm4hgTi2_w01ZLc", "Allenamento a ritmo di hip-hop"),
    ] },
    Category { key: "party", title: "Festa", color: 0xD4489A, playlists: [
        ("RDCLAK5uy_kdvWR_QRHLWglseXUQFRCR0vTMLV61QFQ", "Successi da festa degli anni 2000"),
        ("RDCLAK5uy_lo1rxfx0HRJdglxLdURvYubCw38krUM4w", "Summer Hits 2026"),
        ("RDCLAK5uy_ntIE9b2pz2SvPq_Ky2l_M4pBK5Bsv1quM", "Underground Dance Party"),
        ("RDCLAK5uy_lMOM_CHAx7ddzJ8nBcmrtMH4fS6Us8pGM", "Sounds of Ibiza 2025"),
    ] },
];

pub fn category(key: &str) -> Option<&'static Category> {
    CATEGORIES.iter().find(|c| c.key == key)
}

pub fn rgb_of(color: u32) -> Rgb {
    Rgb((color >> 16) as u8, (color >> 8) as u8, color as u8)
}

/// Indirizzo della copertina in bicromia: il loader delle copertine riconosce il prefisso.
pub fn duo_url(color: u32, url: &str) -> String {
    format!("duo:{:06X}:{url}", color & 0xFF_FFFF)
}

/// Dopo 24 ore la copertina salvata si richiede (come BROWSE_COVER_TTL_MS di Android).
const TTL_MS: i64 = 24 * 3600 * 1000;

/// Copertine dei riquadri: l'URL resta salvato e il riquadro lo mostra subito; dopo 24 ore si
/// richiede con una sola richiesta leggera (playlist_thumb).
#[derive(Default)]
pub struct BrowseCovers {
    map: HashMap<String, (String, i64)>,
    /// Controllo delle copertine vecchie già partito in questa sessione.
    pub(crate) checked: bool,
}

fn path() -> PathBuf {
    crate::diag::data_dir().join("browse_covers.json")
}

impl BrowseCovers {
    pub fn load() -> BrowseCovers {
        let map = std::fs::read_to_string(path()).ok().and_then(|t| serde_json::from_str(&t).ok()).unwrap_or_default();
        BrowseCovers { map, checked: false }
    }

    fn save(&self) {
        if crate::diag::shots() { return; }
        let p = path();
        let tmp = p.with_extension("json.tmp");
        let ok = std::fs::write(&tmp, serde_json::to_string(&self.map).expect("json")).and_then(|_| std::fs::rename(&tmp, &p));
        if let Err(e) = ok {
            crate::diag::log(format!("UI: copertine di Sfoglia tutto non salvate: {e}"));
        }
    }

    pub fn get(&self, id: &str) -> Option<&str> {
        self.map.get(id).map(|(u, _)| u.as_str()).filter(|u| !u.is_empty())
    }

    fn stale(&self, id: &str, now: i64) -> bool {
        self.map.get(id).is_none_or(|(_, at)| !(0..TTL_MS).contains(&(now - at)))
    }

    /// Copertina nuova: true se è cambiata.
    fn set(&mut self, id: &str, url: &str, now: i64) -> bool {
        let changed = self.get(id) != Some(url);
        self.map.insert(id.to_string(), (url.to_string(), now));
        changed
    }
}

impl App {
    /// "Sfoglia tutto": titolo e riquadri a due colonne (o più, se la finestra è larga).
    pub(crate) fn browse_all(&self, out: &mut Built) {
        let cards = CATEGORIES
            .iter()
            .map(|c| {
                // Come Android: un po' più scuro dove serve, il nome bianco si deve leggere.
                let base = crate::theme::readable_on(rgb_of(c.color), Rgb(255, 255, 255), 4.5);
                let tint = u32::from_be_bytes([0, base.0, base.1, base.2]);
                C {
                    title: tr(c.title).into(),
                    cover: self.browse.get(c.playlists[0].0).map(|u| duo_url(tint, u)).unwrap_or_default(),
                    color: Some(base),
                    ..Default::default()
                }
            })
            .collect();
        let acts = CATEGORIES.iter().map(|c| Act::Open(Target::Category { key: c.key.into(), title: tr(c.title).into() })).collect();
        out.push(B { kind: K::Tiles, title: tr("Sfoglia tutto").into(), cards, ..Default::default() }, Act::Cards(Rc::new(acts)));
    }

    /// Una volta per apertura di Cerca (set_tab): le copertine dei riquadri mancanti o vecchie,
    /// sei alla volta (prefetchBrowseCovers di Android).
    pub(crate) fn refresh_browse_covers(&mut self) {
        if self.browse.checked {
            return;
        }
        self.browse.checked = true;
        let now = now_ms();
        let ids: Vec<String> = CATEGORIES.iter().map(|c| c.playlists[0].0.to_string()).filter(|id| self.browse.stale(id, now)).collect();
        // Mai due giri insieme, anche uscendo e rientrando in Cerca con la rete lenta.
        if ids.is_empty() || !self.yt_loading.insert("browse".into()) {
            return;
        }
        spawn(
            &self.net,
            move |n| {
                let yt = n.yt();
                let mut found = Vec::new();
                for group in ids.chunks(6) {
                    std::thread::scope(|s| {
                        let hs: Vec<_> = group.iter().map(|id| (id.clone(), s.spawn(|| yt.playlist_thumb(id)))).collect();
                        for (id, h) in hs {
                            match h.join() {
                                Ok(Ok(url)) if !url.is_empty() => found.push((id, url)),
                                Ok(Err(e)) => crate::diag::log(format!("UI: copertina di Sfoglia tutto non letta: {e}")),
                                _ => {}
                            }
                        }
                    });
                }
                Ok::<_, String>(found)
            },
            |app, r| {
                app.yt_loading.remove("browse");
                let Ok(found) = r else { return };
                let now = now_ms();
                let mut changed = 0;
                for (id, url) in &found {
                    changed += app.browse.set(id, url, now) as usize;
                }
                app.browse.save();
                if changed > 0 {
                    crate::diag::log(format!("UI: copertine di Sfoglia tutto: {changed} aggiornate"));
                    app.render();
                }
            },
        );
    }

    /// Una playlist di "Sfoglia tutto" appena letta aggiorna anche la copertina del riquadro.
    pub(crate) fn browse_cover_seen(&mut self, id: &str, thumb: &str) {
        if thumb.is_empty() || !CATEGORIES.iter().any(|c| c.playlists[0].0 == id) {
            return;
        }
        if self.browse.set(id, thumb, now_ms()) {
            self.browse.save();
        }
    }

    /// Pagina della categoria: il colore in alto che sfuma nel fondo, il nome grande e le playlist.
    pub(crate) fn build_category(&self, key: &str, title: &str) -> Built {
        let mut out = Built::new();
        let Some(c) = category(key) else { return out };
        out.halo = Some(rgb_of(c.color));
        out.push(B { kind: K::Hero, title: title.into(), subtitle: tr("Playlist").into(), ..Default::default() }, Act::None);
        let before = out.blocks.len();
        self.category_mix(c, &mut out);
        if out.blocks.len() > before {
            out.section(tr("Playlist"));
        }
        let cards = c
            .playlists
            .iter()
            .map(|(id, name)| {
                let page = self.yt_lists.get(*id);
                C {
                    title: (*name).into(),
                    subtitle: page.map(|p| tf!("YouTube Music · {} brani", p.tracks.len())).unwrap_or_else(|| "YouTube Music".into()),
                    cover: page.map(|p| p.thumb.clone()).unwrap_or_default(),
                    ..Default::default()
                }
            })
            .collect();
        let acts = c.playlists.iter().map(|(id, name)| Act::Open(Target::YtList { id: (*id).into(), title: (*name).into() })).collect();
        out.push(B { kind: K::Grid, cards, value: 200.0, ..Default::default() }, Act::Cards(Rc::new(acts)));
        out
    }

    /// Le playlist della categoria non ancora lette (poi restano in cache come le altre).
    pub(crate) fn load_category(&mut self, key: &str) {
        let Some(c) = category(key) else { return };
        let key = c.key;
        for (id, _) in c.playlists.iter() {
            // Prefisso: una richiesta delle Tendenze per la stessa playlist non aggiorna questa pagina.
            let loading = format!("cat:{id}");
            if self.yt_lists.contains_key(*id) || !self.yt_loading.insert(loading.clone()) {
                continue;
            }
            let id = id.to_string();
            let id2 = id.clone();
            spawn(&self.net, move |n| super::with_retries(|| n.yt().playlist(&id, None, 500, |_, _| {})).map_err(|e| e.to_string()), move |app, r| {
                app.yt_loading.remove(&loading);
                match r {
                    Ok(pg) => {
                        app.browse_cover_seen(&id2, &pg.thumb);
                        app.yt_lists.insert(id2, pg);
                        app.mix_category_loaded(key);
                        let shown = matches!(app.stack.last(), Some((super::Page::Category { key: k, .. }, _)) if *k == key);
                        app.page_loaded(shown);
                    }
                    Err(e) => crate::diag::log(format!("UI: playlist della categoria non letta: {e}")),
                }
            });
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn categories_are_complete_and_unique() {
        assert_eq!(CATEGORIES.len(), 18);
        let mut keys: Vec<_> = CATEGORIES.iter().map(|c| c.key).collect();
        keys.sort_unstable();
        keys.dedup();
        assert_eq!(keys.len(), 18);
        for c in &CATEGORIES {
            for (id, name) in &c.playlists {
                assert!((id.starts_with("RDCLAK5uy_") && id.len() == 43) || (id.starts_with("PL") && id.len() >= 18), "{id}");
                assert!(!name.is_empty());
            }
        }
        assert_eq!(category("rap_it").map(|c| c.title), Some("Rap Italiano"));
        assert!(category("nope").is_none());
    }

    #[test]
    fn duo_url_and_ttl() {
        assert_eq!(duo_url(0xE0637F, "https://x/y=w544"), "duo:E0637F:https://x/y=w544");
        let mut b = BrowseCovers::default();
        assert!(b.stale("a", 1000));
        assert!(b.set("a", "u", 1000));
        assert!(!b.set("a", "u", 1000), "stesso URL: niente da ridisegnare");
        assert!(!b.stale("a", 1000 + TTL_MS - 1));
        assert!(b.stale("a", 1000 + TTL_MS));
        assert!(b.stale("a", 999), "orologio indietro: si richiede");
        assert_eq!(b.get("a"), Some("u"));
    }
}
