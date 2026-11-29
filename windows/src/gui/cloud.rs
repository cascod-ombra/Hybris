//! Backup OneDrive nell'interfaccia: pagina delle impostazioni, finestre (codice, collegamento,
//! conferme), operazioni in sottofondo e salvataggio automatico dopo le modifiche alla libreria.
//! La logica (licenza, Microsoft, file) sta in crate::cloud.

use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

use crate::cloud::file::{self, Device};
use crate::cloud::license::{self, LicErr};
use crate::cloud::onedrive::OdErr;
use crate::cloud::state::{CloudState, Lic};
use crate::cloud::{self, Http, Ids, ops};
use crate::{diag, timeutil};

use super::actions::Dialog;
use super::model::{B, C, Ic};
use super::pages::{Act, Built};
use super::BlockKind as K;
use super::{App, DialogState, with_app};
use slint::ComponentHandle;

/// Attesa dopo l'ultima modifica prima del salvataggio automatico.
const AUTO_DELAY: Duration = Duration::from_secs(30);
/// Dopo un errore passeggero si riprova più tardi.
const RETRY_AFTER: Duration = Duration::from_secs(5 * 60);

pub(crate) struct CloudView {
    pub ids: Ids,
    pub st: CloudState,
    /// Operazione in corso (testo per la pagina).
    pub busy: Option<&'static str>,
    http: Arc<dyn Http>,
    seen_gen: u64,
    /// Da quando la libreria è cambiata senza un salvataggio (o quando riprovare).
    dirty_at: Option<Instant>,
    link_cancel: Arc<AtomicBool>,
}

impl CloudView {
    pub fn new() -> CloudView {
        let st = CloudState::load(&diag::data_dir());
        let ids = Ids::build();
        // All'avvio si controlla se c'è qualcosa da salvare (es. un salvataggio fallito prima di chiudere).
        let dirty_at = (st.linked() && st.instance_id.len() > 0).then(Instant::now);
        CloudView { ids, st, busy: None, http: Arc::new(cloud::Real::new()), seen_gen: 0, dirty_at, link_cancel: Arc::new(AtomicBool::new(false)) }
    }

    /// Generazione della libreria all'avvio: solo le modifiche successive fanno salvare.
    pub fn start_gen(&mut self, g: u64) {
        self.seen_gen = g;
    }

    fn save(&self) {
        self.st.save(&diag::data_dir());
    }
}

fn button(title: &str, icon: Ic, state: i32) -> C {
    C { title: title.into(), icon, state, ..Default::default() }
}

/// "29/11/2026 alle 18:05" (ora locale).
pub(crate) fn stamp(ms: i64) -> String {
    if ms <= 0 {
        return "mai".into();
    }
    let d = timeutil::local_date(ms);
    let mins = timeutil::local_wall_ms(ms).rem_euclid(86_400_000) / 60_000;
    format!("{:02}/{:02}/{} alle {:02}:{:02}", d.d, d.m, d.y, mins / 60, mins % 60)
}

pub(crate) const WHAT: &str = "Salva sul tuo OneDrive personale le playlist (con l'ordine dei brani) e i preferiti. Niente audio, testi, ascolti o statistiche. Un file per dispositivo, nella cartella App › Hybris: va direttamente da questo PC a Microsoft, senza server di Hybris in mezzo.";

const LINK_BODY: &str = "Cosa si salva: le playlist con l'ordine dei brani e i preferiti (titolo, artista, copertina di ogni brano). Niente audio, testi, ascolti o statistiche.\n\nDove: nella cartella App › Hybris del tuo OneDrive personale, un file per questo PC. Il file va direttamente da qui a Microsoft.\n\nPermesso chiesto: \"Files.ReadWrite.AppFolder\", cioè leggere e scrivere solo nella cartella di Hybris. Il resto del tuo OneDrive resta invisibile all'app.\n\nL'accesso si fa nel browser, sul sito di Microsoft: Hybris non vede la tua password.";

impl App {
    fn cloud_now() -> i64 {
        cloud::now_ms()
    }

    /// Lavoro di rete in sottofondo; `done` torna sul thread dell'interfaccia.
    fn cloud_spawn<T: Send + 'static>(&mut self, label: &'static str, work: impl FnOnce(&dyn Http) -> T + Send + 'static, done: impl FnOnce(&mut App, T) + Send + 'static) {
        self.cloud.busy = Some(label);
        let http = self.cloud.http.clone();
        std::thread::spawn(move || {
            let r = work(http.as_ref());
            let _ = slint::invoke_from_event_loop(move || {
                with_app(move |app| {
                    app.cloud.busy = None;
                    done(app, r);
                    app.render();
                })
            });
        });
        self.render();
    }

    // ------------------------------------------------------------------ pagina

    pub(super) fn cloud_page(&self, out: &mut Built) {
        let c = &self.cloud;
        let now = Self::cloud_now();
        out.back_title = "Backup OneDrive".into();
        out.section("Le tue playlist al sicuro");
        out.push(B { kind: K::Text, subtitle: WHAT.into(), ..Default::default() }, Act::None);
        if !c.ids.license_ready() || !c.ids.onedrive_ready() {
            out.push(
                B { kind: K::Info, title: "Non disponibile".into(), subtitle: "Questa versione di Hybris è stata compilata senza la configurazione del backup OneDrive. Il backup manuale (Impostazioni › Backup) funziona sempre.".into(), ..Default::default() },
                Act::None,
            );
            return;
        }
        if let Some(b) = c.busy {
            out.push(B { kind: K::Info, title: "In corso".into(), subtitle: b.into(), ..Default::default() }, Act::None);
        }
        out.section("Licenza");
        match c.st.lic(now) {
            Lic::None => {
                out.push(B { kind: K::Info, title: "Non attiva".into(), subtitle: "Acquisto una tantum di 9,90 €: un codice vale per due dispositivi, un telefono e un PC.".into(), ..Default::default() }, Act::None);
                let mut cards = vec![button("Inserisci il codice", Ic::Check, 1)];
                if buy_url().is_some() {
                    cards.push(button("Acquista", Ic::Favorite, 1));
                }
                out.push(B { kind: K::Buttons, cards, ..Default::default() }, Act::Key("cloud-lic"));
            }
            lic => {
                let sub = if lic == Lic::Stale {
                    "Da ricontrollare: collegati a Internet e apri questa pagina. Il salvataggio automatico è in pausa.".to_string()
                } else {
                    format!("Attiva su questo PC dal {}", stamp(c.st.activated_at))
                };
                out.push(B { kind: K::Info, title: "Attiva".into(), subtitle: sub, ..Default::default() }, Act::None);
                out.push(B { kind: K::Buttons, cards: vec![button("Disattiva su questo PC", Ic::Close, 1)], ..Default::default() }, Act::Key("cloud-lic"));
            }
        }
        if c.st.lic(now) == Lic::None {
            return;
        }
        out.section("OneDrive");
        if !c.st.linked() {
            out.push(B { kind: K::Info, title: "Non collegato".into(), subtitle: "Collega il tuo account Microsoft personale (Outlook, Hotmail, Live).".into(), ..Default::default() }, Act::None);
            out.push(B { kind: K::Buttons, cards: vec![button("Collega OneDrive", Ic::Link, 1)], ..Default::default() }, Act::Key("cloud-link"));
        } else {
            out.push(B { kind: K::Info, title: "Collegato".into(), subtitle: format!("Dal {} · file {}", stamp(c.st.linked_at), c.st.file_name()), ..Default::default() }, Act::None);
            out.push(B { kind: K::Info, title: "Ultimo backup riuscito".into(), subtitle: stamp(c.st.last_backup_at), ..Default::default() }, Act::None);
            out.push(
                B { kind: K::Buttons, cards: vec![button("Salva su OneDrive", Ic::Upload, 1), button("Ripristina da OneDrive", Ic::Download, 1)], ..Default::default() },
                Act::Key("cloud-drive"),
            );
            out.push(B { kind: K::Text, subtitle: "Ripristinare aggiunge solo quello che manca, dai backup di tutti i tuoi dispositivi: non cancella niente di quello che hai qui. Non è una sincronizzazione: ogni dispositivo salva il suo file.".into(), ..Default::default() }, Act::None);
            out.section("Salvataggio automatico");
            out.push(B { kind: K::Radio, title: "Acceso (dopo ogni modifica a playlist o preferiti)".into(), flag: c.st.auto, ..Default::default() }, Act::Key("cloud-auto-on"));
            out.push(B { kind: K::Radio, title: "Spento (salvi tu quando vuoi)".into(), flag: !c.st.auto, ..Default::default() }, Act::Key("cloud-auto-off"));
            out.push(B { kind: K::Buttons, cards: vec![button("Scollega OneDrive", Ic::Close, 1)], ..Default::default() }, Act::Key("cloud-unlink"));
        }
        if !c.st.last_error.is_empty() {
            out.push(B { kind: K::Info, title: format!("Errore del {}", stamp(c.st.last_error_at)), subtitle: c.st.last_error.clone(), ..Default::default() }, Act::None);
        }
    }

    pub fn cloud_key(&mut self, k: &str, j: usize) {
        if self.cloud.busy.is_some() && !matches!(k, "cloud-auto-on" | "cloud-auto-off") {
            self.toast("Aspetta che finisca l'operazione in corso");
            return;
        }
        match (k, j) {
            ("cloud-lic", 0) if self.cloud.st.lic(Self::cloud_now()) == Lic::None => self.open_dialog(Dialog::CloudCode { busy: false }),
            ("cloud-lic", 1) => {
                if let Some(u) = buy_url() {
                    let _ = std::process::Command::new("explorer.exe").arg(u).spawn();
                }
            }
            ("cloud-lic", _) => self.open_dialog(Dialog::CloudDeactivate),
            ("cloud-link", _) => self.open_dialog(Dialog::CloudLink { waiting: false }),
            ("cloud-drive", 0) => self.cloud_backup(true),
            ("cloud-drive", _) => self.cloud_restore(),
            ("cloud-unlink", _) => self.open_dialog(Dialog::CloudUnlink),
            ("cloud-auto-on", _) | ("cloud-auto-off", _) => {
                self.cloud.st.auto = k == "cloud-auto-on";
                self.cloud.save();
                if self.cloud.st.auto {
                    self.cloud.dirty_at = Some(Instant::now());
                }
                self.render();
            }
            _ => {}
        }
    }

    // ------------------------------------------------------------------ finestre

    pub(super) fn cloud_dialog_parts(&self, d: &Dialog) -> Option<(String, String, bool, &'static str, &'static str, bool, &'static str)> {
        Some(match d {
            Dialog::CloudCode { busy } => (
                "Attiva il backup OneDrive".into(),
                "Incolla il codice di licenza che hai ricevuto per email dopo l'acquisto. Un codice vale per due dispositivi: un telefono e un PC.".into(),
                !*busy,
                "Codice di licenza",
                if *busy { "" } else { "Attiva" },
                false,
                "Annulla",
            ),
            Dialog::CloudLink { waiting: false } => ("Collega OneDrive".into(), LINK_BODY.into(), false, "", "Continua nel browser", false, "Annulla"),
            Dialog::CloudLink { waiting: true } => (
                "Collega OneDrive".into(),
                "Completa l'accesso nella finestra del browser che si è aperta. Quando Microsoft ti chiede il permesso per Hybris, scegli Sì.".into(),
                false,
                "",
                "",
                false,
                "Annulla",
            ),
            Dialog::CloudUnlink => (
                "Scollegare OneDrive?".into(),
                "Hybris smette di salvare e dimentica l'accesso. I file già salvati restano nel tuo OneDrive (cartella App › Hybris) e puoi cancellarli da lì. Per togliere del tutto il permesso: account.live.com/consent/Manage.".into(),
                false,
                "",
                "Scollega",
                true,
                "Annulla",
            ),
            Dialog::CloudDeactivate => (
                "Disattivare la licenza su questo PC?".into(),
                "Il posto si libera per un altro dispositivo e il backup automatico si ferma. Puoi riattivarla qui con lo stesso codice.".into(),
                false,
                "",
                "Disattiva",
                true,
                "Annulla",
            ),
            _ => return None,
        })
    }

    pub(super) fn cloud_dialog_closed(&mut self) {
        if matches!(self.dialog, Some(Dialog::CloudLink { waiting: true })) {
            self.cloud.link_cancel.store(true, Ordering::Relaxed);
        }
    }

    /// Conferma di una finestra del backup OneDrive. Restituisce false se la finestra non è sua.
    pub(super) fn cloud_dialog_confirmed(&mut self, d: Dialog, text: &str) -> Result<(), Dialog> {
        match d {
            Dialog::CloudCode { busy: false } => {
                if text.is_empty() {
                    self.dialog = Some(Dialog::CloudCode { busy: false });
                    return Ok(());
                }
                self.dialog = Some(Dialog::CloudCode { busy: true });
                self.show_dialog();
                let ds = self.ui.global::<DialogState>();
                ds.set_busy(true);
                ds.set_progress("Controllo del codice…".into());
                self.cloud_activate(text.to_string());
            }
            Dialog::CloudLink { waiting: false } => {
                self.dialog = Some(Dialog::CloudLink { waiting: true });
                self.show_dialog();
                self.cloud_link();
            }
            Dialog::CloudUnlink => {
                self.close_dialog();
                self.cloud.st.unlink();
                self.cloud.st.last_error.clear();
                self.cloud.save();
                diag::log("OneDrive scollegato");
                self.toast("OneDrive scollegato");
                self.render();
            }
            Dialog::CloudDeactivate => {
                self.close_dialog();
                self.cloud_deactivate();
            }
            other @ (Dialog::CloudCode { busy: true } | Dialog::CloudLink { waiting: true }) => self.dialog = Some(other),
            other => return Err(other),
        }
        Ok(())
    }

    // ------------------------------------------------------------------ licenza

    fn cloud_activate(&mut self, key: String) {
        let ids = self.cloud.ids.clone();
        let name = format!("Hybris Windows {}", &self.cloud.st.device_id[..6]);
        let k2 = key.clone();
        self.cloud_spawn(
            "Controllo del codice…",
            move |http| license::activate(http, &ids, &k2, &name),
            move |app, r| {
                let still_open = matches!(app.dialog, Some(Dialog::CloudCode { .. }));
                match r {
                    Ok(a) => {
                        let now = Self::cloud_now();
                        if !app.cloud.st.set_license(&key, &a.instance_id, now) {
                            app.toast("Licenza non salvata: cifratura di Windows non disponibile");
                            return;
                        }
                        app.cloud.st.last_error.clear();
                        app.cloud.save();
                        diag::log("OneDrive: licenza attivata su questo PC");
                        if still_open {
                            app.close_dialog();
                        }
                        app.toast("Backup OneDrive attivato");
                    }
                    Err(e) => {
                        diag::log(format!("OneDrive: attivazione non riuscita ({e:?})").replace(&key, "…"));
                        if still_open {
                            app.dialog = Some(Dialog::CloudCode { busy: false });
                            app.show_dialog();
                            let ds = app.ui.global::<DialogState>();
                            ds.set_busy(false);
                            ds.set_progress("".into());
                            ds.set_error(e.message().into());
                        } else {
                            app.toast(e.message());
                        }
                    }
                }
            },
        );
    }

    fn cloud_deactivate(&mut self) {
        let (Some(key), inst) = (self.cloud.st.license_key(), self.cloud.st.instance_id.clone()) else {
            self.cloud.st.clear_license();
            self.cloud.save();
            self.render();
            return;
        };
        let ids = self.cloud.ids.clone();
        self.cloud_spawn(
            "Disattivazione…",
            move |http| license::deactivate(http, &ids, &key, &inst),
            |app, r| match r {
                Ok(()) => {
                    app.cloud.st.clear_license();
                    app.cloud.save();
                    diag::log("OneDrive: licenza disattivata su questo PC");
                    app.toast("Licenza disattivata: il posto è libero");
                }
                Err(e) => {
                    diag::log(format!("OneDrive: disattivazione non riuscita ({e:?})"));
                    app.toast(e.message());
                }
            },
        );
    }

    /// All'avvio: ricontrollo periodico della licenza (in sottofondo, senza avvisi se va bene).
    pub fn cloud_startup(&mut self) {
        let now = Self::cloud_now();
        if !self.cloud.st.validation_due(now) {
            return;
        }
        let Some(key) = self.cloud.st.license_key() else { return };
        let inst = self.cloud.st.instance_id.clone();
        let ids = self.cloud.ids.clone();
        self.cloud_spawn(
            "Controllo della licenza…",
            move |http| license::validate(http, &ids, &key, &inst),
            |app, r| match r {
                Ok(()) => {
                    app.cloud.st.validated_at = Self::cloud_now();
                    app.cloud.save();
                }
                Err(e) if e.transient() || e == LicErr::NotConfigured => diag::log(format!("OneDrive: licenza non ricontrollata ({e:?}), riprovo più tardi")),
                Err(e) => {
                    diag::log(format!("OneDrive: licenza non più valida ({e:?})"));
                    app.cloud.st.clear_license();
                    app.cloud.st.set_error("La licenza non è più valida (rimborsata, disattivata o di un altro prodotto). Il backup su OneDrive si è fermato.", Self::cloud_now());
                    app.cloud.save();
                    app.toast("Backup OneDrive: licenza non più valida");
                }
            },
        );
    }

    // ------------------------------------------------------------------ OneDrive

    fn cloud_link(&mut self) {
        let id = self.cloud.ids.ms_client_id.clone();
        let cancel = Arc::new(AtomicBool::new(false));
        self.cloud.link_cancel = cancel.clone();
        self.cloud_spawn(
            "Accesso a Microsoft nel browser…",
            move |http| ops::link(http, &id, |u| std::process::Command::new("explorer.exe").arg(u).spawn().is_ok(), &cancel),
            |app, r| {
                let open = matches!(app.dialog, Some(Dialog::CloudLink { .. }));
                match r {
                    Ok(refresh) => {
                        let now = Self::cloud_now();
                        if !app.cloud.st.set_refresh(&refresh) {
                            app.toast("Accesso non salvato: cifratura di Windows non disponibile");
                            return;
                        }
                        app.cloud.st.linked_at = now;
                        app.cloud.st.last_error.clear();
                        app.cloud.st.last_hash.clear();
                        app.cloud.save();
                        diag::log("OneDrive collegato");
                        if open {
                            app.close_dialog();
                        }
                        app.toast("OneDrive collegato: ora puoi salvare o ripristinare");
                    }
                    Err(e) => {
                        diag::log(format!("OneDrive: collegamento non riuscito ({e:?})"));
                        if open {
                            app.close_dialog();
                        }
                        if e != OdErr::Cancelled || open {
                            app.toast(e.message());
                        }
                    }
                }
            },
        );
    }

    fn cloud_device(&self) -> Device {
        Device { platform: file::PLATFORM.into(), id: self.cloud.st.device_id[..12].into(), name: crate::connect::server::pc_name() }
    }

    /// Carica il file di questo PC. `manual`: chiesto dall'utente (avvisi e caricamento anche se
    /// niente è cambiato).
    fn cloud_backup(&mut self, manual: bool) {
        let Some(refresh) = self.cloud.st.refresh_token() else { return };
        let snap = self.lib.snapshot(crate::APP_VERSION);
        let reduced = file::reduce(&snap);
        let hash = file::content_hash(&reduced);
        if !manual && hash == self.cloud.st.last_hash {
            return;
        }
        let id = self.cloud.ids.ms_client_id.clone();
        let name = self.cloud.st.file_name();
        let dev = self.cloud_device();
        let n = reduced.playlists.len();
        self.cloud_spawn(
            "Salvataggio su OneDrive…",
            move |http| ops::upload(http, &id, &refresh, &name, &reduced, &dev),
            move |app, d| {
                app.cloud_keep_refresh(&d.new_refresh);
                let now = Self::cloud_now();
                match d.result {
                    Ok(()) => {
                        app.cloud.st.last_backup_at = now;
                        app.cloud.st.last_hash = hash;
                        app.cloud.st.last_error.clear();
                        app.cloud.save();
                        diag::log(format!("OneDrive: backup salvato ({n} playlist{})", if manual { "" } else { ", automatico" }));
                        if manual {
                            app.toast(format!("Salvato su OneDrive: {n} playlist e i preferiti"));
                        }
                    }
                    Err(e) => app.cloud_failed(e, manual),
                }
            },
        );
    }

    fn cloud_restore(&mut self) {
        let Some(refresh) = self.cloud.st.refresh_token() else { return };
        let id = self.cloud.ids.ms_client_id.clone();
        self.cloud_spawn(
            "Ripristino da OneDrive…",
            move |http| ops::fetch_all(http, &id, &refresh),
            |app, d| {
                app.cloud_keep_refresh(&d.new_refresh);
                let files = match d.result {
                    Ok(f) => f,
                    Err(e) => return app.cloud_failed(e, true),
                };
                if files.is_empty() {
                    app.toast("Su OneDrive non c'è ancora nessun backup di Hybris");
                    return;
                }
                let mut added = Vec::new();
                let mut bad = 0;
                for f in files {
                    match f.data {
                        Ok((snap, dev)) => {
                            let plan = crate::backup::plan(&app.lib.snapshot(crate::APP_VERSION), &snap);
                            if !plan.is_empty() {
                                diag::log(format!("OneDrive: ripristino da {} ({}): {}", f.name, dev.platform, plan.describe()));
                                added.push(plan.describe());
                                app.lib.apply(plan);
                            }
                        }
                        Err(e) => {
                            bad += 1;
                            diag::log(format!("OneDrive: {} non letto ({e})", f.name));
                        }
                    }
                }
                app.cloud.st.last_error.clear();
                app.cloud.save();
                let tail = if bad > 0 { format!(" ({bad} file illeggibili saltati)") } else { String::new() };
                if added.is_empty() {
                    app.toast(format!("Ripristino fatto: la libreria aveva già tutto{tail}"));
                } else {
                    app.toast(format!("Ripristinato da OneDrive: {}{tail}", added.join("; ")));
                    app.update_track_flags();
                }
            },
        );
    }

    fn cloud_keep_refresh(&mut self, t: &Option<String>) {
        if let Some(t) = t {
            if self.cloud.st.set_refresh(t) {
                self.cloud.save();
            }
        }
    }

    fn cloud_failed(&mut self, e: OdErr, manual: bool) {
        diag::log(format!("OneDrive: operazione non riuscita ({e:?})"));
        let now = Self::cloud_now();
        self.cloud.st.set_error(&e.message(), now);
        match e {
            OdErr::Unlinked(_) => self.cloud.st.unlink(),
            OdErr::Network(_) | OdErr::Service(_) => self.cloud.dirty_at = Some(Instant::now() + RETRY_AFTER),
            _ => {}
        }
        self.cloud.save();
        if manual {
            self.toast(e.message());
        }
    }

    /// Ogni 200 ms: salvataggio automatico 30 s dopo l'ultima modifica a playlist o preferiti.
    pub fn cloud_tick(&mut self) {
        let g = self.lib.sync_gen();
        if g != self.cloud.seen_gen {
            self.cloud.seen_gen = g;
            self.cloud.dirty_at = Some(Instant::now());
        }
        let Some(at) = self.cloud.dirty_at else { return };
        if at.elapsed() < AUTO_DELAY || self.cloud.busy.is_some() {
            return;
        }
        self.cloud.dirty_at = None;
        if self.cloud.st.auto && self.cloud.st.linked() && self.cloud.st.lic(Self::cloud_now()) == Lic::Active && self.cloud.ids.onedrive_ready() {
            self.cloud_backup(false);
        }
    }
}

impl App {
    /// Solo per la prova visiva (HYBRIS_SHOTS): licenza e OneDrive finti in memoria, mai salvati,
    /// senza salvataggio automatico.
    pub(super) fn cloud_shots_state(&mut self) {
        let now = Self::cloud_now();
        let st = &mut self.cloud.st;
        st.auto = false;
        st.set_license("PROVA", "prova", now - 3 * 86_400_000);
        st.set_refresh("prova");
        st.linked_at = now - 3 * 86_400_000;
        st.last_backup_at = now - 120_000;
        self.cloud.dirty_at = None;
        self.render();
    }
}

/// Pagina d'acquisto (facoltativa, dalla build).
fn buy_url() -> Option<&'static str> {
    option_env!("HYBRIS_LS_BUY_URL").map(str::trim).filter(|u| u.starts_with("https://"))
}
