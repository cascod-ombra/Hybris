//! Chromecast nell'interfaccia del PC: righe della finestra "Dove ascolti" e inseguimento tra il
//! player del PC (muto) e il dispositivo che suona. La rete sta in `crate::cast`.

use std::time::{Duration, Instant};

use crate::audio::{Cmd, PlayState};
use crate::cast::{self, Device, Discovery, Phase, Session};
use serde_json::json;

use super::actions::Dialog;
use super::model::{B, Ic};
use super::pages::Act;
use super::App;
use super::BlockKind as K;
use crate::i18n::tr;

/// Scarto oltre cui la barra del PC si rimette dove è il dispositivo (o il dispositivo segue un salto).
const DRIFT_MS: u64 = 2_500;
const SEEK_MS: u64 = 2_000;
/// Dopo un nostro comando il dispositivo per qualche secondo dice cose vecchie.
const QUIET: Duration = Duration::from_secs(4);

#[derive(Default)]
pub(crate) struct CastView {
    pub session: Option<Session>,
    discovery: Option<Discovery>,
    seen_version: u64,
    manual: Option<Vec<Device>>,
    /// Ultimo brano mandato: (ID, numero dell'ascolto).
    key: (String, u64),
    state: PlayState,
    pos: u64,
    at: Option<Instant>,
    quiet_until: Option<Instant>,
    /// Ultimo stato mostrato nella finestra, per ridisegnarla solo se cambia.
    shown: String,
}

impl CastView {
    fn quiet(&self) -> bool {
        self.quiet_until.is_some_and(|t| Instant::now() < t)
    }

    fn hush(&mut self) {
        self.quiet_until = Some(Instant::now() + QUIET);
    }

    fn manual(&mut self) -> &mut Vec<Device> {
        self.manual.get_or_insert_with(cast::load_manual)
    }

    /// Trovati in rete più quelli aggiunti a mano (stesso indirizzo = uno solo).
    fn devices(&self) -> Vec<Device> {
        let mut v = self.discovery.as_ref().map(|d| d.devices()).unwrap_or_default();
        for m in self.manual.as_deref().unwrap_or(&[]) {
            if !v.iter().any(|d| d.host == m.host && d.port == m.port) {
                v.push(m.clone());
            }
        }
        v
    }
}

impl App {
    /// Righe Chromecast nella finestra "Dove ascolti", dopo il PC e i telefoni.
    /// Ricerca in rete e TV aggiunte a mano, prima di aprire la finestra.
    pub(crate) fn cast_prepare(&mut self) {
        if self.cast.discovery.is_none() {
            self.cast.discovery = Discovery::start();
        }
        self.cast.manual();
    }

    pub(crate) fn cast_blocks(&self, blocks: &mut Vec<B>, acts: &mut Vec<Act>) {
        let devices = self.cast.devices();
        let active = self.cast.session.as_ref().map(|s| (s.device.id.clone(), s.remote()));
        for d in &devices {
            let sub = match &active {
                Some((id, r)) if *id == d.id => match &r.phase {
                    Phase::Connecting => tr("Collegamento…").to_string(),
                    Phase::On if r.state == "PLAYING" => tr("Chromecast · suona qui").to_string(),
                    Phase::On if r.state == "PAUSED" => tr("Chromecast · in pausa").to_string(),
                    Phase::On => tr("Chromecast · carica il brano…").to_string(),
                    Phase::Failed(e) => tf!("Non collegato: {}", e),
                },
                _ if d.manual => tr("Chromecast · aggiunto a mano · clic per ascoltare qui").to_string(),
                _ => tr("Chromecast · clic per ascoltare qui").to_string(),
            };
            let current = active.as_ref().is_some_and(|(id, _)| *id == d.id);
            blocks.push(B { kind: K::Browse, title: d.name.clone(), subtitle: sub, icon: Ic::Devices, current, ..Default::default() });
            acts.push(Act::Key("dev-cast"));
        }
        blocks.push(B { kind: K::Browse, title: tr("TV non in elenco? Aggiungila con l'indirizzo IP").into(), subtitle: tr("Lo trovi nelle impostazioni di rete della TV.").into(), icon: Ic::Add, ..Default::default() });
        acts.push(Act::Key("dev-cast-add"));
        if !self.cast.manual.as_deref().unwrap_or(&[]).is_empty() && self.cast.session.as_ref().is_none_or(|s| !s.device.manual) {
            blocks.push(B { kind: K::Browse, title: tr("Rimuovi le TV aggiunte a mano").into(), icon: Ic::Close, ..Default::default() });
            acts.push(Act::Key("dev-cast-clear"));
        }
    }

    /// Clic su una riga Chromecast: `index` è la posizione tra le righe Chromecast.
    pub(crate) fn cast_key(&mut self, k: &str, index: usize) {
        match k {
            "dev-cast" => {
                let Some(d) = self.cast.devices().get(index).cloned() else { return };
                self.close_dialog();
                if self.cast.session.as_ref().is_some_and(|s| s.device.id == d.id && !matches!(s.remote().phase, Phase::Failed(_))) {
                    self.toast(tr("La musica suona già lì"));
                    return;
                }
                self.cast_stop(false);
                crate::diag::log(format!("Chromecast: trasmetto a {} ({}:{})", d.name, d.host, d.port));
                self.toast(tf!("Collegamento a \"{name}\"…"; name = d.name));
                self.cast.session = Some(Session::start(d, self.net.ex.clone(), self.settings.quality()));
                self.cast.key = (String::new(), 0);
            }
            "dev-cast-add" => self.open_dialog(Dialog::CastAddress),
            "dev-cast-clear" => {
                self.cast.manual().clear();
                cast::save_manual(&[]);
                self.show_dialog();
            }
            _ => {}
        }
    }

    /// Conferma della finestra "Indirizzo IP della TV".
    pub(crate) fn cast_add_address(&mut self, text: &str) -> bool {
        let Some(d) = Device::manual(text) else { return false };
        let list = self.cast.manual();
        if !list.iter().any(|m| m.id == d.id) {
            list.push(d);
        }
        let saved = list.clone();
        cast::save_manual(&saved);
        true
    }

    /// Torna ad ascoltare sul PC. `pause`: la musica non riparte dalle casse da sola (fine non voluta).
    pub(crate) fn cast_stop(&mut self, pause: bool) {
        let Some(s) = self.cast.session.take() else { return };
        s.stop();
        self.player.set_cast_mute(false);
        if pause && self.player.status().state == PlayState::Playing {
            self.player.send(Cmd::Toggle);
        }
    }

    /// Ogni 200 ms (dal timer del player).
    pub(crate) fn cast_tick(&mut self) {
        // Ricerca in rete solo con la finestra aperta.
        let open = matches!(self.dialog, Some(Dialog::Devices));
        if !open && self.cast.discovery.is_some() {
            self.cast.discovery = None;
        }
        if open {
            let v = self.cast.discovery.as_ref().map(|d| d.version.load(std::sync::atomic::Ordering::Relaxed)).unwrap_or(0);
            let shown = self.cast.session.as_ref().map(|s| format!("{:?}{}", s.remote().phase, s.remote().state)).unwrap_or_default();
            if v != self.cast.seen_version || shown != self.cast.shown {
                self.cast.seen_version = v;
                self.cast.shown = shown;
                self.show_dialog();
            }
        }
        let Some(s) = self.cast.session.as_ref() else { return };
        let r = s.remote();
        let name = s.device.name.clone();
        match &r.phase {
            Phase::Connecting => return,
            Phase::Failed(why) => {
                let why = why.clone();
                self.cast_stop(true);
                self.toast(tf!("{name}: {why}. Ora ascolti sul PC"; name = name, why = why));
                return;
            }
            Phase::On => {}
        }
        if r.state == "IDLE" && r.idle_reason == "CANCELLED" && r.url == r.loaded_url && !self.cast.quiet() {
            self.cast_stop(true);
            self.toast(tf!("{name}: fermata sulla TV. Ora ascolti sul PC"; name = name));
            return;
        }
        if r.state == "IDLE" && r.idle_reason == "ERROR" && r.url == r.loaded_url {
            self.cast_stop(true);
            self.toast(tf!("{name}: il dispositivo non riesce a suonare questo brano. Ora ascolti sul PC"; name = name));
            return;
        }
        self.player.set_cast_mute(true);
        let st = self.player.status();
        let speed = self.player.speed();
        let now = Instant::now();
        let key = (st.video_id.clone(), st.play);
        // La sessione esce per un momento da `self.cast`: i comandi qui sotto toccano anche il resto.
        let Some(s) = self.cast.session.take() else { return };
        self.cast_follow(&s, &r, st, speed, now, key);
        self.cast.session = Some(s);
    }

    fn cast_follow(&mut self, s: &Session, r: &cast::Remote, st: crate::audio::Status, speed: f32, now: Instant, key: (String, u64)) {
        if !st.video_id.is_empty() && key != self.cast.key && !matches!(st.state, PlayState::Idle | PlayState::Ended) {
            // Brano nuovo (o lo stesso da capo): il dispositivo lo carica dal punto del PC.
            let q = self.player.queue();
            if let Some(t) = q.current_track().filter(|t| t.id == st.video_id) {
                s.load(t, st.position_ms, st.state != PlayState::Paused, speed);
                self.cast.key = key;
                self.cast.hush();
            }
        } else if key == self.cast.key {
            let was = self.cast.state.clone();
            if st.state != was {
                match (&was, &st.state) {
                    (PlayState::Playing, PlayState::Paused) => s.media("PAUSE", json!({})),
                    (PlayState::Paused, PlayState::Playing) => s.media("PLAY", json!({})),
                    _ => {}
                }
                self.cast.hush();
            }
            // Salto nel brano dal PC: la posizione non è quella che ci si aspetta dal tempo passato.
            if let Some(at) = self.cast.at {
                let ran = if was == PlayState::Playing { (now.duration_since(at).as_millis() as f32 * speed) as u64 } else { 0 };
                let expected = self.cast.pos + ran;
                if matches!(st.state, PlayState::Playing | PlayState::Paused) && st.position_ms.abs_diff(expected) > SEEK_MS {
                    s.media("SEEK", json!({ "currentTime": st.position_ms as f64 / 1000.0 }));
                    self.cast.hush();
                }
            }
            // Il dispositivo comanda a sua volta: telecomando della TV, caricamento più lento.
            if !self.cast.quiet() && r.url == r.loaded_url && !r.loaded_url.is_empty() {
                if r.state == "PAUSED" && st.state == PlayState::Playing {
                    self.player.send(Cmd::Toggle);
                    self.cast.hush();
                } else if r.state == "PLAYING" && st.state == PlayState::Paused {
                    self.player.send(Cmd::Toggle);
                    self.cast.hush();
                } else if r.state == "PLAYING" && st.state == PlayState::Playing {
                    let tv = r.time_ms + (r.at.elapsed().as_millis() as f32 * speed) as u64;
                    if tv.abs_diff(st.position_ms) > DRIFT_MS {
                        self.player.send(Cmd::Seek(tv));
                        self.cast.hush();
                        self.cast.pos = tv;
                        self.cast.at = Some(now);
                        self.cast.state = st.state;
                        return;
                    }
                }
            }
        }
        self.cast.state = st.state;
        self.cast.pos = st.position_ms;
        self.cast.at = Some(now);
    }
}
