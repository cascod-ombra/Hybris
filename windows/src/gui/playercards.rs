//! Schede sotto il player grande (FullPlayer.kt di Android 1.24): anteprima del testo, "In coda",
//! "Artisti e album" con Segui e "Tag". Si riempiono solo con il player aperto.

use std::collections::HashMap;
use std::rc::Rc;

use slint::{ComponentHandle, ModelRc, SharedString, VecModel};

use super::model::{Ic, B};
use super::pages::{album_url, Act, Origin, Target, TrackAct};
use super::BlockKind as K;
use super::actions::Dialog;
use super::{spawn, App, Load};
use crate::ytmusic::{AlbumItem, ArtistItem};
use crate::diag;
use crate::lyrics::LrcLine;
use crate::queue::Track;
use crate::ytmusic::SongLinks;
use crate::i18n::tr;

/// Brani mostrati nella scheda "In coda".
pub const UP_NEXT: usize = 3;
/// Righe dell'anteprima del testo.
const PREVIEW: usize = 4;

/// Fino a 4 righe dei testi sincronizzati, dalla riga in corso (lyricsPreview di Android: le righe
/// vuote non contano, prima dell'inizio si parte dalla prima).
pub fn preview_synced(lines: &[LrcLine], current: i32) -> Vec<String> {
    let full: Vec<usize> = (0..lines.len()).filter(|&i| !lines[i].text.trim().is_empty()).collect();
    if full.is_empty() {
        return Vec::new();
    }
    let start = full.iter().rposition(|&i| current >= 0 && i <= current as usize).unwrap_or(0);
    full[start..].iter().take(PREVIEW).map(|&i| lines[i].text.trim().to_string()).collect()
}

/// Fino a 4 righe non vuote di un testo semplice.
pub fn preview_plain(text: &str) -> Vec<String> {
    text.lines().map(str::trim).filter(|l| !l.is_empty()).take(PREVIEW).map(String::from).collect()
}

/// Artisti e album del brano in ascolto, come li ha dati YouTube Music.
pub struct LinksCard {
    pub track_id: String,
    pub thumb: String,
    pub links: Option<SongLinks>,
    /// Foto delle pagine degli artisti, arrivate dopo: Segui si attiva quando c'è (come Android).
    pub photos: HashMap<String, String>,
    /// Album in salvataggio (si scaricano i brani prima di crearlo nella libreria).
    pub saving: bool,
    /// Risposta non definitiva (errore o ricerca dei feat del titolo fallita): si richiede la
    /// prossima volta che le schede si aprono, invece di tenerla per il brano.
    pub retry: bool,
}

impl App {
    /// Player aperto o brano cambiato: le schede che dipendono dal brano.
    /// Schede visibili: nel player grande o nel pannello In riproduzione a destra.
    pub(crate) fn cards_shown(&self) -> bool {
        self.ui.get_show_full() || self.ui.get_side_shown()
    }

    pub(crate) fn player_cards(&mut self) {
        self.render_up_next();
        self.load_links();
    }

    pub(crate) fn set_lyrics_preview(&self, lines: Vec<String>) {
        let model: Vec<SharedString> = lines.into_iter().map(SharedString::from).collect();
        self.np().set_lyrics_preview(ModelRc::new(VecModel::from(model)));
    }

    /// "In coda": i prossimi 3 brani; toccandone uno si salta lì.
    pub(crate) fn render_up_next(&mut self) {
        if !self.cards_shown() {
            return;
        }
        let qv = &self.now.queue;
        let start = qv.current.map(|c| c + 1).unwrap_or(0);
        let total = qv.items.len().saturating_sub(start);
        let list: Rc<Vec<Track>> = Rc::new(qv.items.iter().skip(start).take(UP_NEXT).map(|q| q.track.clone()).collect());
        let src: Rc<str> = qv.source.as_str().into();
        let blocks: Vec<B> = list.iter().map(|t| B { kind: K::Browse, title: t.title.clone(), subtitle: t.artists.clone(), cover: t.low_thumb(), ..Default::default() }).collect();
        let acts: Vec<Act> = (0..list.len()).map(|i| Act::Track(TrackAct { list: list.clone(), index: i, source: src.clone(), origin: Origin::Queue(start + i), filtered: false })).collect();
        self.np().set_up_next_count(total as i32);
        let ui = self.ui.clone_strong();
        self.upnext_list.sync(blocks, acts, &ui);
    }

    /// "Artisti e album": si chiede a YouTube Music una volta per brano, con il player aperto.
    pub(crate) fn load_links(&mut self) {
        if !self.cards_shown() {
            return;
        }
        let Some(t) = self.now.current_track().cloned() else { return };
        // Stesso brano: si tiene la risposta se è definitiva (o se un album è in salvataggio), si
        // aspetta quella in arrivo; una risposta non definitiva si richiede.
        if self.links.as_ref().is_some_and(|l| l.track_id == t.id && (l.links.is_none() || !l.retry || l.saving)) {
            return;
        }
        self.links = Some(LinksCard { track_id: t.id.clone(), thumb: t.thumbnail.clone(), links: None, photos: HashMap::new(), saving: false, retry: false });
        self.links_list.clear();
        self.np().set_links_state(0);
        let id = t.id.clone();
        spawn(
            &self.net,
            move |n| {
                let swapped = n.ex.swap_known(&t.id).flatten().map(|s| s.id);
                n.yt().song_links_full(&t, swapped).map_err(|e| e.to_string())
            },
            move |app, r| {
                let Some(card) = app.links.as_mut().filter(|c| c.track_id == id) else { return };
                card.retry = r.as_ref().map_or(true, |l| l.incomplete);
                card.links = Some(match r {
                    Ok(l) => l,
                    Err(e) => {
                        // Come Android: senza risposta la scheda dice che non ha trovato niente.
                        diag::log(format!("UI: artisti e album del brano non letti: {e}"));
                        SongLinks::default()
                    }
                });
                app.render_links();
                app.load_link_photos();
            },
        );
    }

    /// Pagine degli artisti del brano: la foto grande per la riga e per Segui.
    fn load_link_photos(&mut self) {
        let Some(LinksCard { links: Some(l), track_id, .. }) = &self.links else { return };
        for a in &l.artists {
            let (id, tid) = (a.id.clone(), track_id.clone());
            let id2 = id.clone();
            spawn(&self.net, move |n| n.yt().artist(&id).map(|p| p.image).map_err(|e| e.to_string()), move |app, r| {
                let Some(card) = app.links.as_mut().filter(|c| c.track_id == tid) else { return };
                match r {
                    Ok(img) => {
                        card.photos.insert(id2, img);
                        app.render_links();
                    }
                    Err(e) => diag::log(format!("UI: pagina dell'artista non letta: {e}")),
                }
            });
        }
    }

    fn album_saved(&self, id: &str, title: &str) -> bool {
        self.saved_uid(&album_url(id)).is_some() || self.lib.playlists().iter().any(|p| p.name == title)
    }

    /// Righe della scheda: prima gli artisti (con Segui), poi l'album.
    pub(crate) fn render_links(&mut self) {
        let Some(LinksCard { links: Some(l), thumb, photos, saving, .. }) = &self.links else { return };
        let blocks = self.link_rows(l, thumb, photos, *saving);
        let acts = vec![Act::Key("player-link"); blocks.len()];
        self.np().set_links_state(if blocks.is_empty() { 2 } else { 1 });
        let ui = self.ui.clone_strong();
        self.links_list.sync(blocks, acts, &ui);
    }

    /// Artisti (con Segui) e album (con ⊕): le stesse righe nella scheda del player e nella
    /// finestra che si apre toccando gli artisti di un brano.
    pub(crate) fn link_rows(&self, l: &SongLinks, thumb: &str, photos: &HashMap<String, String>, saving: bool) -> Vec<B> {
        let mut blocks = Vec::new();
        for a in &l.artists {
            let following = self.lib.is_following(&a.id);
            blocks.push(B {
                kind: K::Browse,
                title: a.name.clone(),
                subtitle: tr("Artista").into(),
                cover: photos.get(&a.id).filter(|p| !p.is_empty()).cloned().unwrap_or_else(|| a.thumb.clone()),
                round: true,
                meta: if following { tr("Segui già").into() } else { tr("Segui").into() },
                flag2: following,
                // Segui si può toccare quando la pagina dell'artista è arrivata.
                flag: photos.contains_key(&a.id),
                ..Default::default()
            });
        }
        if let Some(al) = &l.album {
            let saved = self.album_saved(&al.id, &al.title);
            blocks.push(B {
                kind: K::Browse,
                title: al.title.clone(),
                subtitle: tr("Album").into(),
                cover: if al.thumb.is_empty() { thumb.to_string() } else { al.thumb.clone() },
                icon: if saved { Ic::CheckCircle } else { Ic::AddCircle },
                favorite: saved,
                extra: if saved { tr("Album già in libreria").into() } else { tr("Salva l'album in libreria").into() },
                // In salvataggio: il pulsante gira.
                flag: saving,
                ..Default::default()
            });
        }
        blocks
    }

    /// Tocco su una riga di "Artisti e album": apre la pagina, oppure Segui sull'artista.
    pub(crate) fn player_link(&mut self, kind: &str, row: usize) {
        let Some(LinksCard { links: Some(l), .. }) = &self.links else { return };
        let artist = l.artists.get(row).cloned();
        let target = match (&artist, &l.album) {
            (Some(a), _) => Target::Artist { id: a.id.clone(), name: a.name.clone() },
            (None, Some(al)) if row == l.artists.len() => Target::Album { id: al.id.clone(), title: al.title.clone() },
            _ => return,
        };
        let photo = artist.as_ref().and_then(|a| self.links.as_ref().and_then(|c| c.photos.get(&a.id).cloned()));
        match (kind, artist) {
            ("pill", Some(a)) => {
                let Some(image) = photo else { return };
                self.toggle_follow(&a, &image);
                self.render_links();
            }
            ("pill", None) => self.save_link_album(false),
            _ => {
                self.ui.set_show_full(false);
                self.ui.invoke_player_opened(false);
                self.open_target(target);
            }
        }
    }
}

impl App {
    /// Segui / smetti di seguire un artista (dalla scheda del player o dalla finestra degli artisti).
    pub(crate) fn toggle_follow(&mut self, a: &ArtistItem, image: &str) {
        let on = !self.lib.is_following(&a.id);
        self.lib.set_following(&a.id, &a.name, image, on);
        if on {
            self.toast(if self.settings.hidden_home_sections.contains(super::home::RELEASES) {
                tf!("Ora segui {0}", a.name)
            } else {
                tf!("Segui {}: le sue uscite in Home", a.name)
            });
            if self.home_needs_releases() {
                self.check_artist_releases(a.id.clone());
            }
        } else {
            self.rel.forget(&a.id);
            self.toast(tf!("Non segui più {}", a.name));
        }
        self.render();
    }

    /// Album e stato "in salvataggio" della scheda del player o della finestra degli artisti.
    fn link_album(&mut self, dialog: bool) -> Option<(AlbumItem, &mut bool)> {
        if dialog {
            match self.dialog.as_mut() {
                Some(Dialog::Links { load: Load::Ready(l), saving, .. }) => Some((l.album.clone()?, saving)),
                _ => None,
            }
        } else {
            let card = self.links.as_mut()?;
            Some((card.links.as_ref()?.album.clone()?, &mut card.saving))
        }
    }

    fn redraw_links(&mut self, dialog: bool) {
        if dialog {
            if matches!(self.dialog, Some(Dialog::Links { .. })) {
                self.show_dialog();
            }
        } else {
            self.render_links();
        }
    }

    /// ⊕ sull'album: si leggono i brani e si salva nella libreria (saveAlbum di Android).
    pub(crate) fn save_link_album(&mut self, dialog: bool) {
        let Some((al, busy)) = self.link_album(dialog).map(|(al, s)| (al, *s)) else { return };
        if busy {
            return;
        }
        if self.album_saved(&al.id, &al.title) {
            self.toast(tr("Album già in libreria"));
            return;
        }
        if let Some((_, saving)) = self.link_album(dialog) {
            *saving = true;
        }
        self.redraw_links(dialog);
        let id = al.id.clone();
        let known = self.rel.known(&id);
        spawn(&self.net, move |n| {
            let yt = n.yt();
            let mut p = crate::upcoming::reread(yt.album(&id).map_err(|e| e.to_string())?, &yt);
            p.prefill(known, crate::timeutil::now_ms());
            let _ = p.resolve_date(&n.http);
            Ok::<_, String>(p)
        }, move |app, r| {
            if let Some((_, saving)) = app.link_album(dialog) {
                *saving = false;
            }
            match r {
                Ok(p) if p.restricted() => app.toast(tr("Questo brano non è ancora uscito")),
                Ok(p) if !p.tracks.is_empty() => {
                    let name = if p.title.is_empty() { al.title.clone() } else { p.title.clone() };
                    app.save_collection(&name, "youtube", &album_url(&al.id), &p.tracks);
                }
                Ok(_) => app.toast(tr("Album senza brani riproducibili")),
                Err(e) => app.toast(tf!("Album non salvato: {}", super::friendly(&e))),
            }
            app.redraw_links(dialog);
        });
    }

    /// Foto grandi degli artisti della finestra (servono anche per Segui, come nella scheda).
    pub(crate) fn load_dialog_link_photos(&mut self) {
        let Some(Dialog::Links { track, load: Load::Ready(l), .. }) = &self.dialog else { return };
        for a in &l.artists {
            let (id, tid) = (a.id.clone(), track.id.clone());
            let id2 = id.clone();
            spawn(&self.net, move |n| n.yt().artist(&id).map(|p| p.image).map_err(|e| e.to_string()), move |app, r| {
                let Some(Dialog::Links { track, photos, .. }) = app.dialog.as_mut() else { return };
                if track.id != tid {
                    return;
                }
                match r {
                    Ok(img) => {
                        photos.insert(id2, img);
                        app.show_dialog();
                    }
                    Err(e) => diag::log(format!("UI: pagina dell'artista non letta: {e}")),
                }
            });
        }
    }

    /// Tocco nella finestra degli artisti: apre la pagina, oppure Segui / salva l'album.
    pub(crate) fn dialog_link(&mut self, kind: &str, row: usize) {
        let Some(Dialog::Links { load: Load::Ready(l), photos, .. }) = &self.dialog else { return };
        let artist = l.artists.get(row).cloned();
        let target = match (&artist, &l.album) {
            (Some(a), _) => Target::Artist { id: a.id.clone(), name: a.name.clone() },
            (None, Some(al)) if row == l.artists.len() => Target::Album { id: al.id.clone(), title: al.title.clone() },
            _ => return,
        };
        let photo = artist.as_ref().and_then(|a| photos.get(&a.id).cloned());
        match (kind, artist) {
            ("pill", Some(a)) => {
                let Some(image) = photo else { return };
                self.toggle_follow(&a, &image);
                self.show_dialog();
                // La scheda del player mostra lo stesso artista: anche lì cambia Segui.
                self.render_links();
            }
            ("pill", None) => self.save_link_album(true),
            _ => {
                self.close_dialog();
                self.open_target(target);
            }
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn l(t: i64, s: &str) -> LrcLine {
        LrcLine { time_ms: t, text: s.into() }
    }

    #[test]
    fn synced_preview_starts_at_current_line() {
        let lines = vec![l(0, "uno"), l(1000, ""), l(2000, "due"), l(3000, "tre"), l(4000, "quattro"), l(5000, "cinque"), l(6000, "sei")];
        assert_eq!(preview_synced(&lines, -1), ["uno", "due", "tre", "quattro"], "prima dell'inizio: dalla prima");
        assert_eq!(preview_synced(&lines, 0), ["uno", "due", "tre", "quattro"]);
        // Riga vuota in corso: resta quella piena di prima, come indexOfLast sulle righe piene.
        assert_eq!(preview_synced(&lines, 1), ["uno", "due", "tre", "quattro"]);
        assert_eq!(preview_synced(&lines, 5), ["cinque", "sei"]);
        assert_eq!(preview_synced(&lines, 99), ["sei"]);
        assert!(preview_synced(&[l(0, "  ")], 0).is_empty());
        assert!(preview_synced(&[], 0).is_empty());
    }

    #[test]
    fn plain_preview_skips_blank_lines() {
        assert_eq!(preview_plain("  a \n\n b\nc\n\nd\ne"), ["a", "b", "c", "d"]);
        assert!(preview_plain("\n \n").is_empty());
    }
}
