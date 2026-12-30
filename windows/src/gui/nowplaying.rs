//! Brano in ascolto: mini player, player grande, coda, testi (LRCLIB), conteggio degli ascolti e
//! shuffle intelligente (porta di MainViewModel.kt). Lo stato del player si legge ogni 200 ms.

use std::collections::HashSet;
use std::rc::Rc;
use std::time::Instant;

use slint::{ComponentHandle, ModelRc, SharedString, VecModel};

use super::model::{self, CoverEntry, B};
use super::pages::{track_block, Act, Origin, TrackAct};
use super::{friendly, mmss, spawn, with_app, App, AppWindow, BlockKind as K, LyricLine, ListNow, NowPlaying};
use crate::audio::{Cmd, PlayState, QueueView, Repeat, ShuffleMode};
use crate::covers;
use crate::diag;
use crate::library::count_label;
use crate::lyrics::{self, LrcLine, LyricsResult};
use crate::queue::{self, Track};
use crate::smart;
use crate::stats;
use crate::timeutil::now_ms;
use crate::tracker::{Now, Reason, Tracker};
use crate::win::MediaKey;
use crate::i18n::tr;

/// I brani ascoltati nelle ultime 24 ore non tornano tra i consigli.
const RECENT_EXCLUDE_MS: i64 = 24 * 60 * 60 * 1000;
const SMART_SEEDS: usize = 3;

pub struct NowState {
    /// Volume prima di azzerarlo con l'altoparlante.
    pub volume_before_mute: f32,
    pub current_id: String,
    pub source: String,
    pub smart: bool,
    pub smart_busy: bool,
    /// Stato già mostrato dai pulsanti delle liste (Pausa, Casuale acceso): si ridisegna la
    /// pagina solo quando cambia.
    pub list_playing: bool,
    pub list_shuffle: ShuffleMode,
    /// Lo shuffle intelligente da avviare appena la nuova coda (con questa provenienza) è pronta.
    pub pending_smart: Option<String>,
    /// "{client} · {codec} {kbps} kbps · {kHz} kHz" dell'ultimo brano caricato.
    pub last_source: String,
    pub queue: QueueView,
    shown_version: u64,
    pub(super) cover_url: Option<String>,
    last_note: String,
    last_error: String,
    last_play: u64,
    tracker: Tracker,
    /// Stato su Discord, acceso solo con l'impostazione (e un ID nella build).
    discord: Option<crate::discord::Discord>,
    started: Instant,
    lyrics: LyricsView,
    /// Timer di spegnimento (sleep.rs).
    pub sleep: super::sleep::Sleep,
    /// Puntata di podcast in ascolto: id, ultima posizione e durata viste (per riprendere).
    pod: (String, u64, u64),
    pod_saved: Instant,
    /// Puntata già portata al punto di ripresa (una volta per avvio della puntata).
    pod_resumed: String,
}

/// Come LEAD_MS di LyricsPanel.kt: la riga cambia un attimo prima, per non sembrare in ritardo.
const LYRICS_LEAD_MS: i64 = 150;
const LYRICS_TICK_MS: u64 = 50;

/// Riga da evidenziare con quello che si sente ora e lo spostamento scelto (LyricsPanel.kt).
fn lyric_line(lines: &[LrcLine], heard_ms: u64, offset_ms: i64) -> i32 {
    lyrics::current_index(lines, heard_ms as i64 + LYRICS_LEAD_MS - offset_ms)
}

/// Punto del brano a cui saltare toccando una riga (inverso di `lyric_line`, senza anticipo).
fn lyric_seek(line_ms: i64, offset_ms: i64) -> u64 {
    (line_ms + offset_ms).max(0) as u64
}

#[derive(Default)]
struct LyricsView {
    track_id: String,
    seq: u64,
    lines: Vec<LrcLine>,
    offset: i64,
    current: i32,
    /// Aggiorna la riga ogni 50 ms, solo mentre il testo è sullo schermo.
    timer: slint::Timer,
}

impl NowState {
    pub fn new() -> NowState {
        NowState {
            volume_before_mute: 1.0,
            current_id: String::new(),
            source: String::new(),
            smart: false,
            smart_busy: false,
            pending_smart: None,
            last_source: String::new(),
            queue: QueueView {
                version: u64::MAX,
                items: Vec::new(),
                current: None,
                shuffle: ShuffleMode::Off,
                repeat: Repeat::Off,
                source: String::new(),
                no_rec: false,
            },
            shown_version: u64::MAX,
            cover_url: None,
            last_note: String::new(),
            last_error: String::new(),
            last_play: 0,
            tracker: Tracker::default(),
            discord: None,
            started: Instant::now(),
            lyrics: LyricsView::default(),
            sleep: Default::default(),
            list_playing: false,
            list_shuffle: ShuffleMode::Off,
            pod: (String::new(), 0, 0),
            pod_saved: Instant::now(),
            pod_resumed: String::new(),
        }
    }

    pub fn attach(&self, ui: &AppWindow) {
        ui.global::<NowPlaying>().set_has_current(false);
    }

    fn mono(&self) -> u64 {
        self.started.elapsed().as_millis() as u64
    }

    pub fn current_track(&self) -> Option<&Track> {
        self.queue.current_track()
    }
}

fn offset_text(ms: i64) -> String {
    if ms == 0 {
        return String::new();
    }
    let s = format!("{:.1}", ms.abs() as f64 / 1000.0).replace('.', ",");
    format!("{}{s} s", if ms > 0 { "+" } else { "-" })
}

impl App {
    /// Timer di spegnimento: pausa quando scade (anche con il player chiuso).
    fn sleep_tick(&mut self) {
        let at = Instant::now();
        let timer_open = matches!(self.dialog, Some(super::actions::Dialog::Timer));
        if self.now.sleep.active() {
            let s = self.player.status();
            if self.now.sleep.due(at, &self.now.current_id, s.position_ms, s.duration_ms) {
                self.now.sleep = super::sleep::Sleep::Off;
                if timer_open { self.show_dialog(); }
                if s.state == PlayState::Playing {
                    self.player.send(Cmd::Toggle);
                }
                diag::log("Timer di spegnimento: pausa");
                self.toast(tr("Timer di spegnimento: musica in pausa"));
            }
        }
        let np = self.np();
        let label = self.now.sleep.label(at);
        if timer_open && np.get_sleep_label() != label.as_str() {
            self.ui.global::<super::DialogState>().set_body(self.now.sleep.description(at).into());
        }
        np.set_sleep_label(label.into());
        np.set_sleep_active(self.now.sleep.active());
    }

    pub(crate) fn np(&self) -> NowPlaying<'_> {
        self.ui.global::<NowPlaying>()
    }

    /// Lettura periodica dello stato del player.
    pub fn tick(&mut self) {
        self.arrival_tick(crate::timeutil::now_ms());
        self.sleep_tick();
        self.personal_tick();
        // Videoclip appena sostituiti dal brano: copertina e durata del brano in coda e in libreria.
        for id in crate::songswap::take_podcasts() {
            self.lib.mark_podcast(&id);
        }
        let looks = crate::songswap::take_looks();
        if !looks.is_empty() {
            let mut lib_changed = false;
            for (id, song) in &looks {
                self.player.send(Cmd::Look(id.clone(), song.thumbnail.clone(), song.duration.clone()));
                lib_changed |= self.lib.set_look(id, song);
            }
            if lib_changed {
                self.render();
            }
        }
        let s = self.player.status();
        let version = self.player.queue_version();
        let mut changed_track = false;
        if version != self.now.shown_version {
            self.now.queue = self.player.queue();
            self.now.shown_version = self.now.queue.version;
            changed_track = self.queue_changed();
        }
        let np = self.np();
        np.set_playing(s.state == PlayState::Playing);
        np.set_loading(s.state == PlayState::Loading);
        self.ui.global::<ListNow>().set_playing(matches!(s.state, PlayState::Playing | PlayState::Loading));
        // Durata non ancora letta dal flusso (copia su disco senza intestazione, primo istante):
        // quella del brano, come Android. Senza nessuna delle due la barra resta vuota, non piena.
        let known = if s.duration_ms > 0 { s.duration_ms } else { self.now.queue.current_track().map_or(0, |t| t.duration_sec() * 1000) };
        np.set_progress(progress(s.position_ms, known));
        np.set_position_text(mmss(s.position_ms).into());
        np.set_duration_text(mmss(known).into());
        np.set_remaining_text(if known > 0 { format!("-{}", mmss(known.saturating_sub(s.position_ms.min(known)))) } else { "--:--".into() }.into());
        if self.ui.get_show_full() {
            let id = self.now.current_id.as_str();
            np.set_offline(!id.is_empty() && crate::store::is_offline(id));
            np.set_downloading(!id.is_empty() && crate::store::is_downloading(id));
        }
        // Anche mentre carica: il pulsante della lista diventa subito Pausa, come su Android.
        let playing = matches!(s.state, PlayState::Playing | PlayState::Loading);
        if playing != self.now.list_playing {
            self.now.list_playing = playing;
            if !self.stack.is_empty() {
                self.render();
            }
        }
        if matches!(s.state, PlayState::Playing | PlayState::Paused | PlayState::Ended) && !s.codec.is_empty() {
            self.now.last_source = tf!("{} · {} {} kbps · {} kHz", s.client, s.codec, s.kbps, s.rate as f32 / 1000.0);
        }
        // Ascolti: si registrano quando finiscono (come PlayTracker su Android).
        let mono = self.now.mono();
        let wall = now_ms();
        let track = self.now.queue.current_track().cloned();
        let source = self.now.queue.source.clone();
        let done = self.now.tracker.observe(
            mono,
            wall,
            Now { play: s.play, track: track.as_ref(), source: &source, playing: s.state == PlayState::Playing, ended: s.state == PlayState::Ended, duration_ms: s.duration_ms },
        );
        if let Some(p) = done {
            self.lib.record_play(p);
        }
        self.podcast_tick(s.position_ms, known, s.state == PlayState::Playing);
        if s.play != self.now.last_play && s.state == PlayState::Playing {
            self.now.last_play = s.play;
            if let Some(t) = &track {
                self.lib.mark_played(t, wall);
                if self.tab == 0 && self.stack.is_empty() {
                    self.render();
                }
            }
        }
        // Stato su Discord: il brano solo mentre suona (in pausa sparisce dopo qualche secondo).
        let discord_on = self.settings.discord && crate::discord::app_id().is_some();
        if discord_on != self.now.discord.is_some() {
            self.now.discord = if discord_on { crate::discord::app_id().map(crate::discord::Discord::start) } else { None };
        }
        if let Some(d) = self.now.discord.as_mut() {
            let p = track.as_ref().filter(|_| s.state == PlayState::Playing).map(|t| crate::discord::Presence::new(t, s.position_ms, known, wall));
            d.update(p);
        }
        // Avvisi del player.
        for m in self.player.take_messages() {
            self.toast(m);
        }
        if let PlayState::Error(e) = &s.state {
            if self.now.last_error != *e {
                self.now.last_error = e.clone();
                self.toast(format!("Errore: {e}"));
            }
        } else {
            self.now.last_error.clear();
        }
        if s.note != self.now.last_note {
            self.now.last_note = s.note.clone();
            if !s.note.is_empty() {
                self.toast(s.note.clone());
            }
        }
        // Riga del testo sincronizzato (poi ci pensa il timer da 50 ms).
        self.lyrics_tick();
        // Col player aperto il testo serve anche all'anteprima nella scheda (come Android).
        if changed_track && self.cards_shown() {
            self.load_lyrics(false);
        }
        if let Some((_, at)) = &self.toast {
            if at.elapsed() >= std::time::Duration::from_secs(3) {
                self.toast = None;
                self.show_toast();
            }
        }
        self.connect_tick();
        self.cast_tick();
        self.cloud_tick();
    }

    /// Puntate dei podcast: riprendono da dove le avevi lasciate (come Android). La posizione si
    /// salva al cambio di puntata, in pausa e ogni 15 secondi; a fine puntata si toglie.
    fn podcast_tick(&mut self, pos: u64, dur: u64, playing: bool) {
        let id = self.now.current_id.clone();
        if self.now.pod.0 != id {
            let (old, p, d) = std::mem::take(&mut self.now.pod);
            if !old.is_empty() && self.now.pod_resumed == old {
                self.lib.set_podcast_position(&old, p, d);
            }
            self.now.pod = (id.clone(), 0, 0);
            self.now.pod_resumed.clear();
        }
        if id.is_empty() || !self.lib.is_podcast(&id) {
            self.now.pod.0 = id;
            return;
        }
        if playing && self.now.pod_resumed != id {
            self.now.pod_resumed = id.clone();
            let saved = self.lib.podcast_position(&id);
            if saved > 0 && pos < 5_000 {
                diag::log(format!("Podcast: riprendo {id} da {} s", saved / 1000));
                self.player.send(Cmd::Seek(saved));
                self.now.pod = (id, saved, dur);
                return;
            }
        }
        self.now.pod = (id.clone(), pos, dur);
        // In pausa si salva subito (set_podcast_position non riscrive se non cambia nulla).
        // Solo dopo averla sentita suonare: una puntata ancora ferma all'avvio non cancella il punto salvato.
        if self.now.pod_resumed == id && (self.now.pod_saved.elapsed() >= std::time::Duration::from_secs(15) || !playing) {
            self.now.pod_saved = Instant::now();
            self.lib.set_podcast_position(&id, pos, dur);
        }
    }

    /// Coda cambiata: titolo, copertina, pulsanti. Restituisce true se è cambiato il brano.
    fn queue_changed(&mut self) -> bool {
        let qv = &self.now.queue;
        let cur = qv.current_track().cloned();
        let np = self.np();
        np.set_has_current(cur.is_some());
        np.set_has_next(qv.has_next());
        np.set_source(qv.source.as_str().into());
        np.set_shuffle(match qv.shuffle {
            ShuffleMode::Off => 0,
            ShuffleMode::On => 1,
            ShuffleMode::Smart => 2,
        });
        let ln = self.ui.global::<ListNow>();
        ln.set_has_current(cur.is_some());
        ln.set_source(qv.source.as_str().into());
        ln.set_shuffle(np.get_shuffle());
        np.set_repeat(match qv.repeat {
            Repeat::Off => 0,
            Repeat::All => 1,
            Repeat::One => 2,
        });
        self.now.smart = qv.shuffle == ShuffleMode::Smart;
        // Anche una coda nuova ridisegna: Pausa e Casuale della pagina seguono la lista in ascolto.
        let other_list = self.now.source != qv.source;
        self.now.source = qv.source.clone();
        if qv.shuffle != self.now.list_shuffle || other_list {
            self.now.list_shuffle = qv.shuffle;
            if !self.stack.is_empty() {
                self.render();
            }
        }
        let id = cur.as_ref().map(|t| t.id.clone()).unwrap_or_default();
        let changed = id != self.now.current_id;
        self.now.current_id = id;
        self.update_track_flags();
        let url = cur.as_ref().map(|t| t.thumbnail.clone()).unwrap_or_default();
        if self.now.cover_url.as_deref() != Some(url.as_str()) {
            self.now.cover_url = Some(url.clone());
            self.show_now_cover(&url, true);
            self.apply_player_backdrop();
        }
        if cur.is_none() {
            self.ui.set_show_full(false);
            self.ui.set_show_queue(false);
        }
        // Shuffle intelligente chiesto da un pulsante: parte appena la coda nuova è arrivata.
        if let Some(src) = self.now.pending_smart.clone() {
            if self.now.queue.source == src && self.now.queue.current.is_some() {
                self.now.pending_smart = None;
                self.start_smart();
            }
        }
        if self.ui.get_show_queue() {
            self.render_queue(false);
        }
        self.render_up_next();
        if changed {
            self.load_links();
        }
        if changed {
            // Riga evidenziata del brano in ascolto.
            self.render();
        }
        changed
    }

    /// Cuore, tag e "consigliato" del brano in ascolto.
    pub fn update_track_flags(&self) {
        let np = self.np();
        match self.now.queue.current_track() {
            Some(t) => {
                np.set_title(t.title.as_str().into());
                np.set_artist(t.artists.as_str().into());
                np.set_favorite(self.lib.is_favorite(&t.id));
                np.set_tags(crate::tags::line(&self.lib.tags_of(&t.id)).into());
                np.set_recommended(t.recommended);
            }
            None => {
                np.set_title(SharedString::new());
                np.set_artist(SharedString::new());
                np.set_favorite(false);
                np.set_tags(SharedString::new());
                np.set_recommended(false);
            }
        }
    }

    fn show_now_cover(&self, url: &str, fresh: bool) {
        let np = self.np();
        if url.is_empty() {
            np.set_cover(Default::default());
            np.set_big_cover(Default::default());
            np.set_panel_cover(Default::default());
            np.set_has_tint(false);
            self.ask_accent(super::accent::Target { accent: None, tint: None });
            return;
        }
        model::request(url, covers::SMALL, false);
        np.set_cover(model::image(url, covers::SMALL));
        model::request(url, covers::PANEL, false);
        np.set_panel_cover(model::image(url, covers::PANEL));
        model::request(url, covers::PLAYER, true);
        match model::cached(url, covers::PLAYER) {
            Some(e) => self.set_big(&e),
            None if fresh => np.set_big_cover(Default::default()),
            // Si tiene il colore di prima finché arriva quello nuovo (niente lampo grigio).
            None => {}
        }
    }

    fn set_big(&self, e: &CoverEntry) {
        let np = self.np();
        np.set_big_cover(e.image.clone());
        // Il colore arriva col ritardo e la sfumatura di Android (accent.rs), anche per il mini player.
        let rgb = |c: [u8; 3]| crate::theme::Rgb(c[0], c[1], c[2]);
        self.ask_accent(super::accent::Target { accent: e.accent.map(rgb), tint: e.tint.map(rgb) });
    }

    pub fn now_cover_arrived(&mut self, url: &str, size: u32, e: &CoverEntry) {
        if self.now.cover_url.as_deref() != Some(url) {
            return;
        }
        if size == covers::SMALL {
            self.np().set_cover(e.image.clone());
        } else if size == covers::PANEL {
            self.np().set_panel_cover(e.image.clone());
        } else if size == covers::PLAYER {
            self.set_big(e);
        }
        self.apply_player_backdrop();
    }

    // ------------------------------------------------------------------ coda

    pub fn render_queue(&mut self, reset: bool) {
        if !self.ui.get_show_queue() {
            return;
        }
        let qv = &self.now.queue;
        let mut blocks = Vec::new();
        let mut acts = Vec::new();
        let tagmap = self.lib.tag_map();
        let empty = Default::default();
        if let Some(c) = qv.current {
            let t = &qv.items[c].track;
            let mut b = track_block(t, true, self.lib.is_favorite(&t.id), tagmap.get(&t.id).unwrap_or(&empty));
            b.meta = String::new();
            blocks.push(b);
            acts.push(Act::Track(TrackAct { list: Rc::new(vec![t.clone()]), index: 0, source: qv.source.as_str().into(), origin: Origin::Queue(c), filtered: false }));
        }
        let start = qv.current.map(|c| c + 1).unwrap_or(0);
        let upcoming: Vec<Track> = qv.items.iter().skip(start).map(|q| q.track.clone()).collect();
        // Coda finita: se poi arrivano altri brani la lista riparte dall'inizio, non dal vecchio punto.
        if upcoming.is_empty() {
            self.ui.set_queue_y(0.0);
        }
        blocks.push(if upcoming.is_empty() {
            B { kind: K::Section, title: tr("Nessun brano dopo questo").into(), flag: true, ..Default::default() }
        } else {
            B::titled(K::Section, tf!("Prossimi · {}", count_label(upcoming.len())))
        });
        acts.push(Act::None);
        let list = Rc::new(upcoming);
        let src: Rc<str> = qv.source.as_str().into();
        for (i, t) in list.iter().enumerate() {
            let mut b = track_block(t, false, self.lib.is_favorite(&t.id), tagmap.get(&t.id).unwrap_or(&empty));
            b.mode = 3;
            b.meta.clear();
            blocks.push(b);
            acts.push(Act::Track(TrackAct { list: list.clone(), index: i, source: src.clone(), origin: Origin::Queue(start + i), filtered: false }));
        }
        let ui = self.ui.clone_strong();
        self.queue_list.sync(blocks, acts, &ui);
        if reset {
            self.ui.set_queue_y(0.0);
        }
    }

    // ------------------------------------------------------------------ comandi

    pub fn skip(&mut self, c: Cmd) {
        let mono = self.now.mono();
        self.now.tracker.mark(Reason::Skip, mono);
        self.player.send(c);
    }

    pub fn play_tracks(&mut self, list: &[Track], index: usize, source: &str, shuffle: bool, filtered: bool) {
        if list.is_empty() {
            return;
        }
        // File solo sull'altro dispositivo: restano fuori; si parte dal primo suonabile da `index`.
        let Some((here, index)) = playable_here(list, index) else {
            self.toast(tr("Questi file sono solo sull'altro dispositivo"));
            return;
        };
        let list = here.as_slice();
        let start = if shuffle { fastrand::usize(..list.len()) } else { index.min(list.len() - 1) };
        diag::log(format!("UI: suono \"{}\" da {source}", list[start].title));
        let mono = self.now.mono();
        self.now.tracker.mark(Reason::Replace, mono);
        self.player.send(Cmd::Play { tracks: list.to_vec(), start, source: source.to_string(), shuffle, no_rec: filtered });
    }

    /// Pulsante dello shuffle intelligente di una lista: lo spegne se sta già suonando quella.
    pub fn play_smart(&mut self, list: &[Track], source: &str, filtered: bool) {
        if list.is_empty() || self.now.smart_busy {
            return;
        }
        let Some((here, _)) = playable_here(list, 0) else {
            self.toast(tr("Questi file sono solo sull'altro dispositivo"));
            return;
        };
        let list = here.as_slice();
        if self.now.smart && self.now.queue.source == source {
            self.player.send(Cmd::Shuffle(false));
            return;
        }
        let mono = self.now.mono();
        self.now.tracker.mark(Reason::Replace, mono);
        self.now.pending_smart = Some(source.to_string());
        self.player.send(Cmd::Play { tracks: list.to_vec(), start: fastrand::usize(..list.len()), source: source.to_string(), shuffle: false, no_rec: filtered });
    }

    /// La lista `source` è quella in coda adesso (pulsanti Riproduci e Casuale delle pagine).
    pub fn list_is_current(&self, source: &str) -> bool {
        !source.is_empty() && self.now.queue.source == source && self.now.queue.current.is_some()
    }

    /// Riproduci di una lista: se è già in coda mette in pausa o riprende, altrimenti la avvia.
    pub fn list_play(&mut self, list: &[Track], source: &str) {
        if self.list_is_current(source) {
            self.player.send(Cmd::Toggle);
        } else {
            self.play_tracks(list, 0, source, false, false);
        }
    }

    /// Casuale di una lista: se è già in coda accende o spegne lo shuffle normale (senza passare
    /// da quello intelligente), altrimenti la avvia mescolata.
    pub fn list_shuffle(&mut self, list: &[Track], source: &str) {
        if !self.list_is_current(source) {
            self.play_tracks(list, 0, source, true, false);
        } else if !self.now.smart_busy {
            self.player.send(Cmd::Shuffle(self.now.queue.shuffle == ShuffleMode::Off));
        }
    }

    /// Pulsante dello shuffle del player: spento → casuale → intelligente → spento.
    pub fn cycle_shuffle(&mut self) {
        if self.now.smart_busy {
            return;
        }
        match self.now.queue.shuffle {
            ShuffleMode::Off => self.player.send(Cmd::Shuffle(true)),
            ShuffleMode::On => self.start_smart(),
            ShuffleMode::Smart => self.player.send(Cmd::Shuffle(false)),
        }
    }

    /// Shuffle intelligente: riordina la coda con gli ascolti e aggiunge un consiglio ogni tre.
    pub fn start_smart(&mut self) {
        let qv = self.player.queue();
        let Some((current, others)) = queue::smart_input(&qv.items, qv.current) else { return };
        let len = qv.items.len();
        let now = now_ms();
        let plays = self.lib.plays();
        let aff = stats::affinity(plays);
        let mut rng = fastrand::Rng::new();
        let ordered = smart::order(&others, |(_, t): &(usize, Track)| (t.id.clone(), stats::primary_artist(&t.artists)), &aff, now, &mut rng);
        let wanted = if qv.no_rec { 0 } else { smart::recommendation_count(others.len()) };
        let ids: Vec<String> = qv.items.iter().map(|q| q.track.id.clone()).collect();
        let seeds = smart::seeds(&ids, &aff, Some(&current.id), SMART_SEEDS);
        let mut exclude: HashSet<String> = ids.into_iter().collect();
        exclude.extend(plays.iter().filter(|p| p.started_at >= now - RECENT_EXCLUDE_MS).map(|p| p.track_id.clone()));
        let no_rec = qv.no_rec;
        self.now.smart_busy = true;
        spawn(
            &self.net,
            move |n| if wanted == 0 { Vec::new() } else { recommendations(n, &seeds, &exclude, wanted) },
            move |app, rec| {
                app.now.smart_busy = false;
                let n_rec = rec.len();
                let own: Vec<(Option<usize>, Track)> = ordered.into_iter().map(|(i, t)| (Some(i), t)).collect();
                let recs: Vec<(Option<usize>, Track)> = rec
                    .into_iter()
                    .map(|mut t| {
                        t.recommended = true;
                        (None, t)
                    })
                    .collect();
                let upcoming = smart::interleave(own, recs, smart::RECOMMEND_EVERY);
                diag::log(format!("Shuffle intelligente: {} brani, {n_rec} consigli", upcoming.len()));
                app.player.send(Cmd::Smart(current.id.clone(), len, upcoming));
                app.toast(if no_rec {
                    tr("Shuffle intelligente sui soli brani filtrati").to_string()
                } else if n_rec == 0 {
                    tr("Shuffle intelligente attivo (nessun consiglio disponibile ora)").to_string()
                } else {
                    tf!("Shuffle intelligente: {n_rec} brani consigliati aggiunti"; n_rec = n_rec)
                });
            },
        );
    }

    pub fn toggle_favorite(&mut self, t: &Track) {
        let on = !self.lib.is_favorite(&t.id);
        self.lib.set_favorite(t, on);
        self.update_track_flags();
        self.render();
        self.render_queue(false);
    }

    pub fn media_key(&mut self, k: MediaKey) {
        match k {
            MediaKey::PlayPause => self.player.send(Cmd::Toggle),
            MediaKey::Next => self.skip(Cmd::Next),
            MediaKey::Previous => self.skip(Cmd::Prev),
            MediaKey::Stop => self.player.send(Cmd::Stop),
        }
    }

    pub fn shutdown(&mut self) {
        let mono = self.now.mono();
        if let Some(p) = self.now.tracker.flush(mono) {
            self.lib.record_play(p);
        }
    }

    // ------------------------------------------------------------------ testi

    pub fn lyrics_visibility_changed(&mut self) {
        if self.cards_shown() {
            self.load_lyrics(false);
            self.player_cards();
        }
    }

    pub fn load_lyrics(&mut self, force: bool) {
        let Some(track) = self.now.queue.current_track().cloned() else { return };
        if !force && self.now.lyrics.track_id == track.id && self.np().get_lyrics_state() != 0 {
            return;
        }
        self.now.lyrics.track_id = track.id.clone();
        self.now.lyrics.seq += 1;
        let seq = self.now.lyrics.seq;
        let status = self.player.status();
        let duration_known = status.duration_ms > 0 && status.video_id == track.id;
        let playing_sec = if duration_known { (status.duration_ms / 1000) as i64 } else { track.duration_sec() as i64 };
        let now = now_ms();
        if !force {
            if let Some(e) = self.lib.lyrics(&track.id) {
                if lyrics::cached_is_usable(e, playing_sec, duration_known, now) {
                    let r = lyrics::to_result(e, playing_sec);
                    self.show_lyrics(r);
                    return;
                }
            }
        }
        let np = self.np();
        np.set_lyrics_state(0);
        np.set_lyrics_hint(SharedString::new());
        self.set_lyrics_preview(Vec::new());
        let cached = self.lib.lyrics(&track.id).cloned();
        let tid = track.id.clone();
        spawn(
            &self.net,
            move |n| lyrics::fetch_entry(&n.http, &track, playing_sec, now, cached.as_ref()),
            move |app, r| {
                if app.now.lyrics.seq != seq {
                    return;
                }
                match r {
                    Ok(entry) => {
                        let res = lyrics::to_result(&entry, playing_sec);
                        app.lib.put_lyrics(entry);
                        app.show_lyrics(res);
                    }
                    Err(e) => {
                        diag::log(format!("Testo non scaricato: {e}"));
                        // Ricontrollo senza rete: resta il testo salvato.
                        if let Some(c) = app.lib.lyrics(&tid).filter(|c| lyrics::has_fallback(c)) {
                            let res = lyrics::to_result(c, playing_sec);
                            app.show_lyrics(res);
                            return;
                        }
                        let np = app.np();
                        np.set_lyrics_error(friendly(&e).into());
                        np.set_lyrics_state(5);
                    }
                }
            },
        );
    }

    /// Riga corrente del testo come Android: si guarda 150 ms avanti e lo spostamento scelto
    /// (+ = testo più tardi) si toglie. Il timer da 50 ms gira solo col player aperto e il testo
    /// sincronizzato (pannello o anteprima nella scheda).
    fn lyrics_tick(&mut self) {
        let np = self.np();
        let visible = self.cards_shown() && !self.ui.get_show_queue() && !self.now.lyrics.lines.is_empty();
        if !visible {
            if self.now.lyrics.timer.running() {
                self.now.lyrics.timer.stop();
            }
            return;
        }
        // In pausa basta il tick già esistente (anche per un seek a brano fermo).
        if !np.get_playing() {
            if self.now.lyrics.timer.running() { self.now.lyrics.timer.stop(); }
        } else if !self.now.lyrics.timer.running() {
            self.now.lyrics.timer.start(slint::TimerMode::Repeated, std::time::Duration::from_millis(LYRICS_TICK_MS), || with_app(|app| app.lyrics_tick()));
        }
        let Some(pos) = self.player.heard_ms() else { return };
        let i = lyric_line(&self.now.lyrics.lines, pos, self.now.lyrics.offset);
        if i != self.now.lyrics.current {
            np.set_lyrics_current(i);
            self.now.lyrics.current = i;
            self.set_lyrics_preview(super::playercards::preview_synced(&self.now.lyrics.lines, i));
        }
    }

    pub(super) fn player_shot_content(&mut self, track: &Track, middle: bool) {
        self.now.cover_url = Some(track.thumbnail.clone());
        self.show_now_cover(&track.thumbnail, true);
        let start = if middle { 85_000 } else { 45_000 };
        let lines = [
            "Sul vetro appannato", "una linea sottile", "l’ultima luce del porto", "si spegne alle sei",
            "Sulla strada di casa", "le finestre si accendono", "e il vento solleva le foglie",
            "Una curva, un lampione", "poi la piazza deserta", "Il rumore dei passi", "arriva da lontano",
            "Le colline sul fondo", "disegnano il cielo", "fra le case di pietra", "e il mare di sera",
        ].into_iter().enumerate().map(|(i, s)| LrcLine { time_ms: start + i as i64 * 5_000, text: s.into() }).collect();
        self.now.lyrics.track_id = track.id.clone();
        self.show_lyrics(LyricsResult::Synced { lines, offset_ms: 0, version_diff_sec: 0.0 });
        let current = lyric_line(&self.now.lyrics.lines, if middle { 110_000 } else { 65_000 }, 0);
        self.now.lyrics.current = current;
        self.np().set_lyrics_current(current);
        self.set_lyrics_preview(super::playercards::preview_synced(&self.now.lyrics.lines, current));
    }

    pub(super) fn show_lyrics(&mut self, r: LyricsResult) {
        let ui = self.ui.clone_strong();
        let np = ui.global::<NowPlaying>();
        self.now.lyrics.lines.clear();
        self.now.lyrics.current = -1;
        np.set_lyrics_current(-1);
        np.set_lyrics_serial(np.get_lyrics_serial().wrapping_add(1));
        np.set_lyrics_hint(SharedString::new());
        match r {
            LyricsResult::Synced { lines, offset_ms, version_diff_sec } => {
                let model: Vec<LyricLine> = lines.iter().map(|l| LyricLine { text: l.text.as_str().into(), time_ms: l.time_ms as i32 }).collect();
                np.set_lyrics(ModelRc::new(VecModel::from(model)));
                np.set_lyrics_offset(offset_text(offset_ms).into());
                if version_diff_sec > 1.5 {
                    np.set_lyrics_hint(tr("Il testo è di un'altra versione del brano: il tempo può non tornare.").into());
                }
                self.set_lyrics_preview(super::playercards::preview_synced(&lines, -1));
                self.now.lyrics.lines = lines;
                self.now.lyrics.offset = offset_ms;
                np.set_lyrics_state(1);
            }
            LyricsResult::Plain(text) => {
                self.set_lyrics_preview(super::playercards::preview_plain(&text));
                let lines: Vec<_> = text.lines().map(|s| LyricLine { text: s.into(), time_ms: 0 }).collect();
                np.set_lyrics(ModelRc::new(VecModel::from(lines)));
                np.set_lyrics_plain(text.into());
                np.set_lyrics_state(2);
            }
            LyricsResult::Instrumental => {
                self.set_lyrics_preview(Vec::new());
                np.set_lyrics_state(3);
            }
            LyricsResult::NotFound => {
                self.set_lyrics_preview(Vec::new());
                np.set_lyrics_state(4);
            }
        }
    }

    fn shift_lyrics(&mut self, delta: i32) {
        let id = self.now.lyrics.track_id.clone();
        if id.is_empty() || self.now.lyrics.lines.is_empty() {
            return;
        }
        let want = if delta == 0 { 0 } else { self.now.lyrics.offset + delta as i64 };
        let got = self.lib.set_lyrics_offset(&id, want);
        self.now.lyrics.offset = got;
        self.np().set_lyrics_offset(offset_text(got).into());
    }
}

/// Radio di YouTube Music per ogni seme, alternate, senza doppioni né brani già in coda.
pub(crate) fn recommendations(n: &super::Net, seeds: &[String], exclude: &HashSet<String>, wanted: usize) -> Vec<Track> {
    let radios: Vec<Vec<Track>> = std::thread::scope(|s| {
        let hs: Vec<_> = seeds.iter().map(|seed| s.spawn(move || n.yt().radio(seed).unwrap_or_default())).collect();
        hs.into_iter().map(|h| h.join().unwrap_or_default()).collect()
    });
    let mut out: Vec<Track> = Vec::new();
    let mut keys: HashSet<String> = HashSet::new();
    let mut ids: HashSet<String> = HashSet::new();
    let longest = radios.iter().map(Vec::len).max().unwrap_or(0);
    'outer: for i in 0..longest {
        for r in &radios {
            if out.len() >= wanted {
                break 'outer;
            }
            let Some(t) = r.get(i) else { continue };
            let key = format!("{}|{}", t.title.to_lowercase(), stats::primary_artist(&t.artists).to_lowercase());
            if exclude.contains(&t.id) || ids.contains(&t.id) || !keys.insert(key) {
                continue;
            }
            ids.insert(t.id.clone());
            out.push(t.clone());
        }
    }
    out
}

/// Collega i comandi del player.
pub fn wire(ui: &AppWindow) {
    ui.on_wide_player_changed(|| with_app(|app| app.apply_player_backdrop()));
    let np = ui.global::<NowPlaying>();
    np.on_toggle(|| with_app(|app| app.player.send(Cmd::Toggle)));
    np.on_next(|| with_app(|app| app.skip(Cmd::Next)));
    np.on_prev(|| with_app(|app| app.skip(Cmd::Prev)));
    np.on_volume_changed(|v| {
        with_app(move |app| {
            let v = v.clamp(0.0, 1.0);
            // Azzerato con l'altoparlante: si ricorda il livello per riattivarlo uguale.
            if v == 0.0 && app.settings.volume > 0.0 {
                app.now.volume_before_mute = app.settings.volume;
            }
            let v = if v == 1.0 && app.settings.volume == 0.0 && app.now.volume_before_mute > 0.0 { app.now.volume_before_mute } else { v };
            app.player.send(Cmd::Volume(v));
            app.settings.volume = v;
            app.np().set_volume(v);
            app.connect.volume_dirty = Some(std::time::Instant::now());
        })
    });
    np.on_seek(|f| {
        with_app(move |app| {
            let s = app.player.status();
            if s.duration_ms > 0 && matches!(s.state, PlayState::Playing | PlayState::Paused | PlayState::Ended) {
                app.player.send(Cmd::Seek((s.duration_ms as f64 * f.clamp(0.0, 1.0) as f64) as u64));
            }
        })
    });
    np.on_favorite_clicked(|| {
        with_app(|app| {
            if let Some(t) = app.now.current_track().cloned() {
                app.toggle_favorite(&t);
            }
        })
    });
    np.on_shuffle_clicked(|| with_app(|app| app.cycle_shuffle()));
    np.on_repeat_clicked(|| with_app(|app| app.player.send(Cmd::Repeat(app.now.queue.repeat.next()))));
    np.on_artist_clicked(|| {
        with_app(|app| {
            if let Some(t) = app.now.current_track().cloned() {
                app.show_links(&t);
            }
        })
    });
    np.on_tags_clicked(|| {
        with_app(|app| {
            if let Some(t) = app.now.current_track().cloned() {
                app.edit_tags(vec![t]);
            }
        })
    });
    np.on_more_clicked(|x, y| with_app(move |app| app.open_player_menu("more", x, y)));
    np.on_speed_clicked(|| with_app(|app| app.open_player_menu("speed", 0.0, 0.0)));
    np.on_sleep_clicked(|x, y| with_app(move |app| app.open_player_menu("sleep", x, y)));
    // Download: un tocco scarica; se è già offline chiede prima di eliminarlo.
    np.on_download_clicked(|x, y| {
        with_app(move |app| {
            let Some(t) = app.now.current_track().cloned() else { return };
            if crate::store::is_offline(&t.id) {
                app.open_player_menu("download", x, y);
            } else if !crate::store::is_downloading(&t.id) {
                app.download_tracks(vec![t]);
            }
        })
    });
    // Condividi: su Windows titolo, artisti e link negli appunti (Android apre la condivisione).
    np.on_share_clicked(|| {
        with_app(|app| {
            let Some(t) = app.now.current_track().cloned() else { return };
            let text = format!("{} – {}
https://music.youtube.com/watch?v={}", t.title, t.artists, t.id);
            let ok = crate::win::copy_text(&text);
            app.toast(if ok { tr("Link del brano copiato") } else { tr("Impossibile copiare il link") });
        })
    });
    np.on_connect_clicked(|| with_app(|app| app.open_devices()));
    np.on_add_to_playlist(|| {
        with_app(|app| {
            if let Some(t) = app.now.current_track().cloned() {
                app.add_to_playlist(vec![t]);
            }
        })
    });
    np.on_lyrics_toggled(|| {
        with_app(|app| {
            let np = app.np();
            np.set_lyrics_open(!np.get_lyrics_open());
            app.lyrics_visibility_changed();
        })
    });
    np.on_lyrics_seek(|ms| {
        with_app(move |app| {
            let to = lyric_seek(ms as i64, app.now.lyrics.offset);
            app.player.send(Cmd::Seek(to));
        })
    });
    np.on_lyrics_shift(|d| with_app(move |app| app.shift_lyrics(d)));
    np.on_lyrics_retry(|| with_app(|app| app.load_lyrics(true)));
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn lyric_line_follows_android_offset_rule() {
        let l = lyrics::parse_lrc("[00:10.00]a
[00:20.00]b");
        // 150 ms di anticipo: a 9,85 s la prima riga è già accesa, a 9,80 no.
        assert_eq!(lyric_line(&l, 9_850, 0), 0);
        assert_eq!(lyric_line(&l, 9_800, 0), -1);
        // + 0,5 s = testo più tardi: serve mezzo secondo in più per accendere la riga.
        assert_eq!(lyric_line(&l, 10_000, 500), -1);
        assert_eq!(lyric_line(&l, 10_350, 500), 0);
        // − 0,5 s = testo prima.
        assert_eq!(lyric_line(&l, 9_400, -500), 0);
        // Toccare la riga porta dove quella riga si accende davvero.
        let to = lyric_seek(20_000, 500);
        assert_eq!(to, 20_500);
        assert_eq!(lyric_line(&l, to, 500), 1);
        assert_eq!(lyric_seek(200, -500), 0);
    }

    #[test]
    fn offset_label() {
        assert_eq!(offset_text(0), "");
        assert_eq!(offset_text(500), "+0,5 s");
        assert_eq!(offset_text(-1500), "-1,5 s");
    }
}

/// Avanzamento della barra (0–1); 0 se la durata non si conosce.
fn progress(position_ms: u64, duration_ms: u64) -> f32 {
    if duration_ms == 0 {
        return 0.0;
    }
    (position_ms.min(duration_ms) as f64 / duration_ms as f64) as f32
}

#[cfg(test)]
mod progress_tests {
    use super::progress;

    #[test]
    fn progress_is_empty_without_duration() {
        assert_eq!(progress(1000, 0), 0.0, "durata sconosciuta: barra vuota, non piena");
        assert_eq!(progress(0, 0), 0.0);
        assert_eq!(progress(30_000, 120_000), 0.25);
        assert_eq!(progress(200_000, 120_000), 1.0);
    }
}

/// I brani della lista che suonano qui e la posizione di partenza: il primo suonabile da `index`
/// in poi (o il primo in assoluto). None se nessuno è su questo dispositivo.
pub(crate) fn playable_here(list: &[Track], index: usize) -> Option<(Vec<Track>, usize)> {
    playable_by(list, index, |t| crate::personal::is_here(&t.id))
}

fn playable_by(list: &[Track], index: usize, here: impl Fn(&Track) -> bool) -> Option<(Vec<Track>, usize)> {
    let mut out = Vec::with_capacity(list.len());
    let mut start = None;
    for (i, t) in list.iter().enumerate() {
        if here(t) {
            if i >= index && start.is_none() {
                start = Some(out.len());
            }
            out.push(t.clone());
        }
    }
    if out.is_empty() {
        return None;
    }
    Some((out, start.unwrap_or(0)))
}

#[cfg(test)]
mod playable_tests {
    use super::*;

    fn t(id: &str) -> Track {
        Track { id: id.into(), ..Default::default() }
    }

    #[test]
    fn skips_tracks_that_are_not_here() {
        let list = vec![t("a"), t("x1"), t("b"), t("x2")];
        let here = |t: &Track| !t.id.starts_with('x');
        let (l, i) = playable_by(&list, 1, here).unwrap();
        assert_eq!(l.iter().map(|t| t.id.as_str()).collect::<Vec<_>>(), ["a", "b"]);
        assert_eq!(i, 1); // tocco su x1: parte da b
        assert_eq!(playable_by(&list, 3, here).unwrap().1, 0); // niente dopo: dal primo
        assert_eq!(playable_by(&list, 0, here).unwrap().1, 0);
        assert!(playable_by(&[t("x1")], 0, here).is_none());
    }
}
