//! Aggiornamento dall'app (update.rs) nell'interfaccia, come su Android:
//! - "Installa nuova versione" compare in cima alle Impostazioni solo se su GitHub c'è una
//!   versione più nuova; senza, non c'è niente;
//! - una versione segnata come importante si propone da sola appena si apre l'app (una volta);
//! - la finestra mostra le note, poi scarica, controlla lo SHA-256, sostituisce l'EXE e riavvia.
//! Il controllo parte 5 s dopo l'avvio e si ripete ogni 6 ore; senza rete non si vede niente.

use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::Duration;

use slint::{ComponentHandle, SharedString};

use super::actions::Dialog;
use super::{App, DialogState, spawn, with_app};
use crate::diag;
use crate::update::{self, Update};
use crate::i18n::tr;

const FIRST_CHECK: Duration = Duration::from_secs(5);
const EVERY: Duration = Duration::from_secs(6 * 3600);

#[derive(Default)]
pub(crate) struct UpdateView {
    pub avail: Option<Update>,
    /// Download in corso: percentuale e interruttore per annullarlo.
    pub downloading: Option<(u8, Arc<AtomicBool>)>,
    pub error: String,
    important_shown: bool,
    pub checking: bool,
    /// Esito del tasto "Verifica aggiornamenti" (vuoto finché non lo si usa).
    pub manual_note: String,
    timer: slint::Timer,
}

/// Licenze mostrate da "Licenze open source": quella di Hybris e quelle dei componenti.
const LICENSE: &str = include_str!("../../../LICENSE");
const THIRD_PARTY: &str = include_str!("../../THIRD_PARTY_LICENSES.txt");

impl App {
    pub(crate) fn start_update_checks(&mut self) {
        update::cleanup_old();
        if !update::auto_check_enabled() {
            return;
        }
        slint::Timer::single_shot(FIRST_CHECK, || with_app(|app| app.check_update(false)));
        self.upd.timer.start(slint::TimerMode::Repeated, EVERY, || with_app(|app| app.check_update(false)));
    }

    /// `manual`: dal tasto "Verifica aggiornamenti" in Info (apre la finestra o scrive l'esito).
    pub(crate) fn check_update(&mut self, manual: bool) {
        if self.upd.checking || self.upd.downloading.is_some() {
            return;
        }
        self.upd.checking = true;
        if manual {
            self.upd.manual_note.clear();
            self.render();
        }
        spawn(
            &self.net,
            |n| update::check(&n.http),
            move |app, r| {
                app.upd.checking = false;
                match r {
                    Ok(found) => {
                        if let Some(u) = &found {
                            diag::log(format!("Aggiornamento disponibile: {}{}", u.version, if u.important { " (importante)" } else { "" }));
                        }
                        let show = (manual && found.is_some() || found.as_ref().is_some_and(|u| u.important) && !app.upd.important_shown) && app.dialog.is_none();
                        if manual && found.is_none() {
                            app.upd.manual_note = tr("Hai già l'ultima versione.").into();
                        }
                        app.upd.avail = found;
                        if show {
                            app.upd.important_shown = true;
                            app.open_dialog(Dialog::Update);
                            app.update_dialog_status();
                        }
                        // Solo per le prove (build di debug): installa subito quello che ha trovato.
                        #[cfg(debug_assertions)]
                        if !diag::shots() && app.upd.avail.is_some() && std::env::var_os("HYBRIS_UPDATE_AUTOINSTALL").is_some() {
                            if app.dialog.is_none() {
                                app.open_dialog(Dialog::Update);
                            }
                            app.update_confirmed();
                        }
                    }
                    Err(e) => {
                        diag::log(format!("Controllo aggiornamenti non riuscito: {e}"));
                        if manual {
                            app.upd.manual_note = tr("Controllo non riuscito: verifica la connessione.").into();
                        }
                    }
                }
                if manual {
                    app.render();
                }
            },
        );
    }

    /// Titolo, testo, pulsante di conferma e annulla della finestra.
    pub(crate) fn update_dialog_parts(&self) -> (String, String, &'static str, &'static str) {
        let Some(u) = &self.upd.avail else {
            return (tr("Hai già l'ultima versione").into(), format!("Hybris {}", crate::APP_VERSION), "", tr("Chiudi"));
        };
        let title = tf!("Nuova versione: Hybris {}", u.version);
        let mut body = tf!("Ora hai la {}.", crate::APP_VERSION);
        if u.important {
            body.push_str(tr(" È un aggiornamento importante."));
        }
        if !u.notes.is_empty() {
            body.push_str("\n\n");
            body.push_str(&u.notes);
        }
        if u.exe.is_none() {
            body.push_str(tr("\n\nQuesta versione non si installa dall'app: si apre la pagina della release."));
        }
        let confirm = match (&self.upd.downloading, &u.exe) {
            (Some(_), _) => "",
            (None, Some(_)) => tr("Installa e riavvia"),
            (None, None) => tr("Apri la pagina"),
        };
        (title, body, confirm, if self.upd.downloading.is_some() { tr("Annulla") } else { tr("Più tardi") })
    }

    /// Stato del download nella finestra (avanzamento o errore).
    pub(crate) fn update_dialog_status(&self) {
        let ds = self.ui.global::<DialogState>();
        match &self.upd.downloading {
            Some((pct, _)) => {
                ds.set_busy(true);
                ds.set_progress(tf!("Scarico la nuova versione… {pct} %"; pct = pct).into());
            }
            None => {
                ds.set_busy(false);
                ds.set_progress(SharedString::new());
            }
        }
        ds.set_error(self.upd.error.as_str().into());
    }

    pub(crate) fn update_confirmed(&mut self) {
        let Some(u) = self.upd.avail.clone() else { return };
        let Some(asset) = u.exe.clone() else {
            let _ = std::process::Command::new("explorer.exe").arg(&u.page).spawn();
            self.close_dialog();
            return;
        };
        if self.upd.downloading.is_some() {
            return;
        }
        let cancel = Arc::new(AtomicBool::new(false));
        self.upd.downloading = Some((0, cancel.clone()));
        self.upd.error.clear();
        self.show_dialog();
        spawn(
            &self.net,
            move |n| {
                update::download(&n.http, &asset, &update::download_dir(), &cancel, |got, total| {
                    let pct = (got * 100 / total.max(1)).min(100) as u8;
                    let _ = slint::invoke_from_event_loop(move || {
                        with_app(move |app| {
                            if let Some((p, _)) = &mut app.upd.downloading {
                                if *p != pct {
                                    *p = pct;
                                    if matches!(app.dialog, Some(Dialog::Update)) {
                                        app.update_dialog_status();
                                    }
                                }
                            }
                        })
                    });
                })
            },
            |app, r| {
                app.upd.downloading = None;
                match r {
                    Ok(path) => app.install_update(&path),
                    Err(e) if e == "annullato" => {}
                    Err(e) => {
                        diag::log(format!("Aggiornamento: {e}"));
                        app.upd.error = e;
                    }
                }
                if matches!(app.dialog, Some(Dialog::Update)) {
                    app.show_dialog();
                    app.update_dialog_status();
                }
            },
        );
    }

    /// Chiusa la finestra durante il download: si annulla.
    pub(crate) fn update_dialog_closed(&mut self) {
        if let Some((_, cancel)) = &self.upd.downloading {
            cancel.store(true, Ordering::Relaxed);
        }
        self.upd.error.clear();
    }

    fn install_update(&mut self, new_exe: &std::path::Path) {
        let result = std::env::current_exe().map_err(|e| e.to_string()).and_then(|exe| {
            let old = update::replace_exe(&exe, new_exe)?;
            // Copiato al posto del vecchio: lo scaricato non serve più (23 MB in TEMP).
            let _ = std::fs::remove_dir_all(update::download_dir());
            update::relaunch_after_exit(&exe, &old)
        });
        match result {
            Ok(()) => {
                diag::log("Aggiornamento installato: riavvio");
                let _ = slint::quit_event_loop();
            }
            Err(e) => {
                diag::log(format!("Aggiornamento non installato: {e}"));
                self.upd.error = e;
            }
        }
    }

    /// Apre le licenze (Hybris e componenti) nell'editor di testo di Windows.
    pub(crate) fn open_licenses(&mut self) {
        let path = std::env::temp_dir().join("Hybris - licenze.txt");
        let text = tf!("{THIRD_PARTY}\n\n{}\nLicenza di Hybris (GNU GPL v3)\n{}\n\n{LICENSE}", "=".repeat(72), "=".repeat(72); THIRD_PARTY = THIRD_PARTY, LICENSE = LICENSE);
        match std::fs::write(&path, text.replace('\n', "\r\n")) {
            Ok(()) => {
                let _ = std::process::Command::new("notepad.exe").arg(&path).spawn();
            }
            Err(e) => self.toast(tf!("Non riesco ad aprire le licenze: {e}"; e = e)),
        }
    }
}
