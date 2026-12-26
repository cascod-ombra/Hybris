//! Backup in una cartella nell'interfaccia: pagina delle impostazioni, finestre (conferme),
//! operazioni in sottofondo e salvataggio automatico dopo le modifiche alla libreria.
//! La logica (cartella, file) sta in crate::cloud.

use std::time::{Duration, Instant};

use crate::audio::Cmd;
use crate::cloud::file::{self, Device, Parts, Prefs};
use crate::cloud::folder::{Folder, FolderErr};
use crate::cloud::ops::{CopyInfo, Fetched};
use crate::cloud::state::CloudState;
use crate::cloud::{self, ops};
use crate::extractor::AudioQuality;
use crate::{diag, theme, timeutil};

use super::actions::Dialog;
use super::model::{B, C, Ic};
use super::pages::{Act, Built, Target};
use super::BlockKind as K;
use super::{App, SettingsPage, with_app};
use crate::i18n::tr;

/// Attesa dopo l'ultima modifica prima del salvataggio automatico.
const AUTO_DELAY: Duration = Duration::from_secs(30);
/// Dopo un errore passeggero si riprova più tardi.
const RETRY_AFTER: Duration = Duration::from_secs(5 * 60);

pub(crate) struct CloudView {
    pub st: CloudState,
    /// Operazione in corso (testo per la pagina).
    pub busy: Option<&'static str>,
    seen_gen: u64,
    /// Da quando la libreria è cambiata senza un salvataggio (o quando riprovare).
    dirty_at: Option<Instant>,
    /// Prossimo controllo della copia del giorno (dopo un errore si aspetta).
    next_daily: Instant,
    /// Pagina del ripristino selettivo.
    pub restore: RestoreView,
}

/// Pagina "Ripristina": elenco delle copie, scelta e caselle.
pub(crate) struct RestoreView {
    /// None = elenco in arrivo; Err = frase dell'errore.
    pub copies: Option<Result<Vec<CopyInfo>, String>>,
    /// 0 = l'ultima copia di tutti i dispositivi, i = copies[i - 1].
    pub pick: usize,
    pub parts: Parts,
}

impl Default for RestoreView {
    fn default() -> Self {
        RestoreView { copies: None, pick: 0, parts: Parts::ALL }
    }
}

impl CloudView {
    pub fn new() -> CloudView {
        // Le schermate non inizializzano l'identità di backup e non accedono alla cartella.
        let st = if diag::shots() { CloudState::default() } else { CloudState::load(&diag::data_dir()) };
        // All'avvio si controlla se c'è qualcosa da salvare (es. un salvataggio fallito prima di chiudere).
        let dirty_at = st.linked().then(Instant::now);
        CloudView { st, busy: None, seen_gen: 0, dirty_at, next_daily: Instant::now() + AUTO_DELAY, restore: RestoreView::default() }
    }

    /// Generazione della libreria all'avvio: solo le modifiche successive fanno salvare.
    pub fn start_gen(&mut self, g: u64) {
        self.seen_gen = g;
    }

    fn save(&self) {
        self.st.save(&diag::data_dir());
    }

    fn folder(&self) -> Folder {
        Folder::new(self.st.folder.clone())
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
    tf!("{:02}/{:02}/{} alle {:02}:{:02}", d.d, d.m, d.y, mins / 60, mins % 60)
}

/// "30/11/2026".
fn day_label(d: timeutil::Date) -> String {
    format!("{:02}/{:02}/{}", d.d, d.m, d.y)
}

fn today() -> timeutil::Date {
    timeutil::local_date(cloud::now_ms())
}

fn numbered(steps: &[&str]) -> String {
    steps.iter().enumerate().map(|(i, s)| format!("{}. {s}", i + 1)).collect::<Vec<_>>().join("\n")
}

/// I passi del backup, per chi non l'ha mai usato.
pub(crate) fn cloud_how() -> String {
    numbered(&[
        tr("Scegli una cartella: meglio una nuova, per esempio \"Hybris backup\"."),
        tr("Da lì il backup va da solo dopo ogni modifica."),
        tr("Per averlo anche su un altro dispositivo, fai sincronizzare quella cartella con Google Drive, OneDrive, Dropbox o simili, scegli la stessa cartella lì e premi Ripristina."),
    ])
}

#[cfg(test)]
mod how_tests {
    use super::*;

    #[test]
    fn cloud_steps_are_numbered_and_need_no_code_or_account() {
        let steps: Vec<String> = cloud_how().lines().map(String::from).collect();
        assert_eq!(steps.len(), 3);
        assert!(steps.iter().enumerate().all(|(i, l)| l.starts_with(&format!("{}. ", i + 1))));
        assert!(steps.iter().all(|l| !l.contains("codice") && !l.contains("licenza")));
        assert!(steps[0].starts_with("1. Scegli una cartella"));
    }
}

pub(crate) const WHAT: &str = "Salva in una cartella a tua scelta le playlist (con l'ordine dei brani), i preferiti, la cronologia degli ascolti, il tema e la qualità audio, con una copia al giorno tenuta 30 giorni. Niente audio né testi. Nessun account e nessun server di Hybris: se la cartella è sincronizzata dall'app del tuo cloud, il resto lo fa lei.";

/// Righe "Cosa ripristinare", nell'ordine di [Parts::get].
const PART_LABELS: [(&str, &str); 4] = [
    ("Playlist", "Le playlist che mancano e i brani che mancano in quelle che hai"),
    ("Preferiti", "I cuori"),
    ("Cronologia", "Gli ascolti, per statistiche e Wrapped"),
    ("Impostazioni", "Tema e qualità audio"),
];

impl App {
    fn cloud_now() -> i64 {
        cloud::now_ms()
    }

    /// Tema da mostrare (nessun colore è più riservato).
    pub fn theme_key(&self) -> &'static str {
        self.settings.active_theme(self.system_dark)
    }

    /// Lavoro sulla cartella in sottofondo; `done` torna sul thread dell'interfaccia.
    fn cloud_spawn<T: Send + 'static>(&mut self, label: &'static str, work: impl FnOnce() -> T + Send + 'static, done: impl FnOnce(&mut App, T) + Send + 'static) {
        self.cloud.busy = Some(label);
        std::thread::spawn(move || {
            let r = work();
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

    /// Impostazioni › Backup › Backup in una cartella (come CloudSettings.kt di Android).
    pub(super) fn cloud_page(&self, out: &mut Built) {
        let c = &self.cloud;
        out.back_title = tr("Backup in una cartella").into();
        out.section(tr("Le tue playlist al sicuro"));
        out.push(B { kind: K::Text, subtitle: tr(WHAT).into(), ..Default::default() }, Act::None);
        out.section(tr("Come funziona"));
        out.push(B { kind: K::Text, subtitle: cloud_how(), ..Default::default() }, Act::None);
        if let Some(b) = c.busy {
            out.push(B { kind: K::Info, title: tr("In corso").into(), subtitle: b.into(), ..Default::default() }, Act::None);
        }
        out.section(tr("Cartella del backup"));
        if !c.st.linked() {
            out.push(B { kind: K::Info, title: tr("Nessuna cartella").into(), subtitle: tr("Scegli dove salvare i file del backup.").into(), ..Default::default() }, Act::None);
            out.push(B { kind: K::Buttons, cards: vec![button(tr("Scegli la cartella"), Ic::Folder, 1)], ..Default::default() }, Act::Key("cloud-pick"));
        } else {
            out.push(B { kind: K::Info, title: tr("Cartella").into(), subtitle: c.st.folder.clone(), ..Default::default() }, Act::None);
            out.push(B { kind: K::Info, title: tr("Ultimo backup riuscito").into(), subtitle: stamp(c.st.last_backup_at), ..Default::default() }, Act::None);
            out.push(
                B { kind: K::Buttons, cards: vec![button(tr("Salva ora"), Ic::Upload, 1), button(tr("Ripristina"), Ic::Restore, 1), button(tr("Cambia cartella"), Ic::Folder, 1)], ..Default::default() },
                Act::Key("cloud-drive"),
            );
            out.push(B { kind: K::Text, subtitle: tr("Ripristinare: scegli una copia (l'ultima di tutti i tuoi dispositivi o quella di un giorno) e cosa riprendere. Aggiunge solo quello che manca, non cancella niente di quello che hai qui. Non è una sincronizzazione: ogni dispositivo salva i suoi file.").into(), ..Default::default() }, Act::None);
            out.section(tr("Salvataggio automatico"));
            out.push(B { kind: K::Radio, title: tr("Acceso (dopo ogni modifica e una copia al giorno)").into(), flag: c.st.auto, ..Default::default() }, Act::Key("cloud-auto-on"));
            out.push(B { kind: K::Radio, title: tr("Spento (salvi tu quando vuoi)").into(), flag: !c.st.auto, ..Default::default() }, Act::Key("cloud-auto-off"));
            out.push(B { kind: K::Buttons, cards: vec![button(tr("Smetti di usare la cartella"), Ic::Close, 1)], ..Default::default() }, Act::Key("cloud-unlink"));
        }
        if !c.st.last_error.is_empty() {
            out.push(B { kind: K::Info, title: tf!("Errore del {}", stamp(c.st.last_error_at)), subtitle: c.st.last_error.clone(), ..Default::default() }, Act::None);
        }
    }

    /// Pagina "Ripristina".
    pub(super) fn cloud_restore_page(&self, out: &mut Built) {
        let c = &self.cloud;
        let r = &c.restore;
        out.back_title = tr("Ripristina").into();
        if let Some(b) = c.busy {
            out.push(B { kind: K::Info, title: tr("In corso").into(), subtitle: b.into(), ..Default::default() }, Act::None);
        }
        out.section(tr("Quale copia"));
        let copies = match &r.copies {
            None => {
                out.push(B { kind: K::Info, title: tr("Elenco delle copie in arrivo…").into(), ..Default::default() }, Act::None);
                return;
            }
            Some(Err(e)) => {
                out.push(B { kind: K::Info, title: tr("Elenco non disponibile").into(), subtitle: e.clone(), ..Default::default() }, Act::None);
                return;
            }
            Some(Ok(v)) if v.is_empty() => {
                out.push(B { kind: K::Info, title: tr("Nessun backup").into(), subtitle: tr("Nella cartella non c'è ancora nessun backup di Hybris.").into(), ..Default::default() }, Act::None);
                return;
            }
            Some(Ok(v)) => v,
        };
        out.push(
            B { kind: K::Radio, title: tr("L'ultima copia di tutti i dispositivi").into(), subtitle: tr("Dalla più recente").into(), flag: r.pick == 0, ..Default::default() },
            Act::KeyN("cloud-copy", 0),
        );
        let mut day_section = false;
        for (i, cp) in copies.iter().enumerate() {
            if cp.day.is_some() && !day_section {
                day_section = true;
                out.section(tr("Copie giornaliere"));
            }
            let (title, subtitle) = self.copy_label(cp);
            out.push(B { kind: K::Radio, title, subtitle, flag: r.pick == i + 1, ..Default::default() }, Act::KeyN("cloud-copy", i + 1));
        }
        out.section(tr("Cosa ripristinare"));
        for (i, (t, s)) in PART_LABELS.iter().enumerate() {
            out.push(B { kind: K::Radio, title: tr(t).into(), subtitle: tr(s).into(), flag: r.parts.get(i), flag2: true, ..Default::default() }, Act::KeyN("cloud-part", i));
        }
        out.push(B { kind: K::Text, subtitle: tr("Aggiunge solo quello che manca: non cancella niente di quello che hai su questo PC.").into(), ..Default::default() }, Act::None);
        out.push(B { kind: K::Buttons, cards: vec![button(tr("Ripristina"), Ic::Restore, if r.parts.any() { 1 } else { 0 })], ..Default::default() }, Act::Key("cloud-restore-go"));
    }

    /// Titolo e sottotitolo di una copia nell'elenco.
    fn copy_label(&self, c: &CopyInfo) -> (String, String) {
        let mine = c.platform == file::PLATFORM && !c.id.is_empty() && self.cloud.st.device_id.starts_with(&c.id);
        let short: String = c.id.chars().take(6).collect();
        let who = match c.platform.as_str() {
            _ if mine => tr("Questo PC").to_string(),
            "windows" => tf!("PC Windows {short}"; short = short),
            "android" => tf!("Telefono Android {short}"; short = short),
            _ => tr("Backup messo a mano nella cartella").to_string(),
        };
        match c.day {
            Some(d) => (day_label(d), who),
            None => (who, tf!("Ultima copia, {}", if c.modified > 0 { stamp(c.modified) } else { tr("data sconosciuta").to_string() })),
        }
    }

    fn cloud_open_restore(&mut self) {
        self.cloud.restore = RestoreView::default();
        self.open_target(Target::Settings(SettingsPage::CloudRestore));
        if !self.cloud.st.linked() {
            return;
        }
        let folder = self.cloud.folder();
        self.cloud_spawn(
            tr("Elenco delle copie nella cartella…"),
            move || ops::copies(&folder, true),
            |app, r| {
                app.cloud.restore.copies = Some(match r {
                    Ok(v) => Ok(v),
                    Err(e) => {
                        let msg = e.message();
                        app.cloud_failed(e, false);
                        Err(msg)
                    }
                });
            },
        );
    }

    pub fn cloud_key(&mut self, k: &str, j: usize) {
        match k {
            "cloud-copy" => {
                self.cloud.restore.pick = j;
                return self.render();
            }
            "cloud-part" => {
                self.cloud.restore.parts.toggle(j);
                return self.render();
            }
            _ => {}
        }
        if self.cloud.busy.is_some() && !matches!(k, "cloud-auto-on" | "cloud-auto-off") {
            self.toast(tr("Aspetta che finisca l'operazione in corso"));
            return;
        }
        match (k, j) {
            ("cloud-pick", _) | ("cloud-drive", 2) => self.cloud_pick_folder(),
            ("cloud-drive", 0) => self.cloud_backup(true),
            ("cloud-drive", _) => self.cloud_open_restore(),
            ("cloud-restore-go", _) => self.cloud_restore_go(),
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
            Dialog::CloudUnlink => (
                tr("Smettere di usare la cartella?").into(),
                tr("Hybris smette di salvare e dimentica la cartella. I file già salvati restano dove sono e puoi cancellarli da lì.").into(),
                false,
                "",
                tr("Smetti"),
                true,
                tr("Annulla"),
            ),
            Dialog::CloudFirstRestore { label, .. } => (
                tr("Ripristinare il backup?").into(),
                tf!("Nella cartella c'è un backup di Hybris: {label}.\n\nVuoi ripristinarlo su questo PC? Aggiunge le playlist, i preferiti, la cronologia e le impostazioni che qui mancano, senza cancellare niente.\n\nPuoi farlo anche più tardi da Impostazioni › Backup › Backup in una cartella › Ripristina."; label = label),
                false,
                "",
                tr("Ripristina"),
                false,
                tr("Non ora"),
            ),
            _ => return None,
        })
    }

    pub(super) fn cloud_dialog_closed(&mut self) {}

    /// Conferma di una finestra del backup. Restituisce Err se la finestra non è sua.
    pub(super) fn cloud_dialog_confirmed(&mut self, d: Dialog, _text: &str) -> Result<(), Dialog> {
        match d {
            Dialog::CloudUnlink => {
                self.close_dialog();
                self.cloud.st.unlink();
                self.cloud.st.last_error.clear();
                self.cloud.save();
                diag::log("Backup: cartella dimenticata");
                self.toast(tr("Cartella dimenticata"));
                self.render();
            }
            Dialog::CloudFirstRestore { path, .. } => {
                self.close_dialog();
                self.cloud_restore_paths(Some(vec![path]), Parts::ALL);
            }
            other => return Err(other),
        }
        Ok(())
    }

    // ------------------------------------------------------------------ cartella

    /// Finestra di Windows per scegliere la cartella (fuori dal thread dell'interfaccia).
    fn cloud_pick_folder(&mut self) {
        let owner = crate::win::foreground();
        std::thread::spawn(move || {
            let Some(path) = crate::win::pick_folder_with(owner, tr("Dove vuoi salvare il backup?"), true) else { return };
            let path = path.to_string_lossy().into_owned();
            let _ = slint::invoke_from_event_loop(move || with_app(move |app| app.cloud_set_folder(path)));
        });
    }

    /// La cartella scelta: si controlla che si legga, si ricorda e si propone il ripristino.
    pub(super) fn cloud_set_folder(&mut self, path: String) {
        let folder = Folder::new(path.clone());
        self.cloud_spawn(
            tr("Controllo della cartella…"),
            move || ops::copies(&folder, false),
            move |app, r| match r {
                Ok(copies) => {
                    app.cloud.st.set_folder(&path, Self::cloud_now());
                    app.cloud.dirty_at = Some(Instant::now());
                    app.cloud.save();
                    diag::log("Backup: cartella scelta");
                    app.toast(tr("Cartella scelta: ora puoi salvare o ripristinare"));
                    app.cloud_offer_restore(&copies);
                }
                Err(e) => {
                    diag::log(format!("Backup: cartella non utilizzabile ({e:?})"));
                    app.toast(e.message());
                }
            },
        );
    }

    fn cloud_device(&self) -> Device {
        Device { platform: file::PLATFORM.into(), id: self.cloud.st.device_id[..12].into(), name: crate::connect::server::pc_name() }
    }

    /// Tema e qualità audio da salvare con il backup.
    fn cloud_prefs(&self) -> Prefs {
        Prefs { theme: theme::from_key(&self.settings.theme).into(), audio_quality: self.settings.audio_quality.clone() }
    }

    /// Salva il file di questo PC e la copia del giorno. `manual`: chiesto dall'utente (avvisi e
    /// salvataggio anche se niente è cambiato). In automatico si salva se playlist o preferiti
    /// sono cambiati, o se oggi la copia del giorno non c'è ancora.
    fn cloud_backup(&mut self, manual: bool) {
        if !self.cloud.st.linked() {
            return;
        }
        let snap = self.lib.snapshot(crate::APP_VERSION);
        let reduced = file::reduce(&snap);
        let hash = file::content_hash(&reduced);
        let today = today();
        let day = file::day_string(today);
        let new_day = self.cloud.st.version_day != day;
        if !manual && !new_day && hash == self.cloud.st.last_hash {
            return;
        }
        let folder = self.cloud.folder();
        let target = ops::Target { platform: file::PLATFORM.into(), device_id: self.cloud.st.device_id.clone(), today, prune: new_day };
        let dev = self.cloud_device();
        let prefs = self.cloud_prefs();
        let n = reduced.playlists.len();
        self.cloud_spawn(
            tr("Salvataggio nella cartella…"),
            move || ops::upload(&folder, &target, &reduced, &dev, &prefs),
            move |app, r| {
                let now = Self::cloud_now();
                match r {
                    Ok(up) => {
                        app.cloud.st.last_backup_at = now;
                        app.cloud.st.last_hash = hash;
                        app.cloud.st.last_error.clear();
                        // La copia del giorno c'è: una pulizia fallita si annota e si rifà domani
                        // (come su Android), senza risalvare il file ogni pochi minuti.
                        app.cloud.st.version_day = day;
                        app.cloud.save();
                        diag::log(format!("Backup: salvato ({n} playlist{})", if manual { "" } else { ", automatico" }));
                        if !up.pruned.is_empty() {
                            diag::log(format!("Backup: {} copie giornaliere vecchie cancellate", up.pruned.len()));
                        }
                        if let Some(e) = up.prune_error {
                            diag::log(format!("Backup: pulizia delle copie vecchie non riuscita ({e}), riprovo domani"));
                        }
                        if manual {
                            app.toast(tf!("Salvato nella cartella: {n} playlist, i preferiti e la cronologia"; n = n));
                        }
                    }
                    Err(e) => app.cloud_failed(e, manual),
                }
            },
        );
    }

    /// "Ripristina" nella pagina del ripristino: la copia scelta, solo le parti spuntate.
    fn cloud_restore_go(&mut self) {
        let r = &self.cloud.restore;
        if !r.parts.any() {
            self.toast(tr("Scegli almeno una cosa da ripristinare"));
            return;
        }
        let paths = match (r.pick, &r.copies) {
            (0, _) => None,
            (i, Some(Ok(v))) => match v.get(i - 1) {
                Some(c) => Some(vec![c.path.clone()]),
                None => return,
            },
            _ => return,
        };
        let parts = r.parts;
        self.cloud_restore_paths(paths, parts);
    }

    /// Ripristina le copie indicate (None = l'ultima di tutti i dispositivi), solo le parti scelte.
    fn cloud_restore_paths(&mut self, paths: Option<Vec<String>>, parts: Parts) {
        if !self.cloud.st.linked() {
            return;
        }
        let folder = self.cloud.folder();
        self.cloud_spawn(
            tr("Ripristino dalla cartella…"),
            move || match paths {
                Some(p) => ops::fetch(&folder, &p),
                None => ops::fetch_all(&folder),
            },
            move |app, r| {
                let files = match r {
                    Ok(f) => f,
                    Err(e) => return app.cloud_failed(e, true),
                };
                if files.is_empty() {
                    app.toast(tr("Nella cartella non c'è ancora nessun backup di Hybris"));
                    return;
                }
                let msg = app.cloud_apply(files, parts);
                app.cloud.st.last_error.clear();
                app.cloud.save();
                app.toast(msg);
            },
        );
    }
    /// Aggiunge alla libreria le parti scelte dei file scaricati (il più recente per primo) e
    /// applica le impostazioni del più recente che le ha. Restituisce l'avviso da mostrare.
    fn cloud_apply(&mut self, files: Vec<Fetched>, parts: Parts) -> String {
        let mut added = Vec::new();
        let mut bad = 0;
        let mut prefs: Option<Prefs> = None;
        for f in files {
            match f.data {
                Ok(d) => {
                    let plan = crate::backup::plan(&self.lib.snapshot(crate::APP_VERSION), &file::select(&d.snap, parts));
                    if !plan.is_empty() {
                        diag::log(format!("Backup: ripristino da {} ({}): {}", f.name, d.device.platform, plan.describe()));
                        added.push(plan.describe());
                        self.lib.apply(plan);
                    }
                    if parts.settings && prefs.is_none() {
                        prefs = d.prefs;
                    }
                }
                Err(e) => {
                    bad += 1;
                    diag::log(format!("Backup: {} non letto ({e})", f.name));
                }
            }
        }
        if !added.is_empty() {
            self.update_track_flags();
        }
        if let Some(p) = prefs {
            if self.cloud_apply_prefs(&p) {
                added.push("impostazioni".into());
            }
        }
        let tail = if bad > 0 { tf!(" ({bad} file illeggibili saltati)"; bad = bad) } else { String::new() };
        if added.is_empty() { tf!("Ripristino fatto: qui c'era già tutto{tail}"; tail = tail) } else { tf!("Ripristinato dalla cartella: {}{tail}", added.join("; "); tail = tail) }
    }

    /// Tema e qualità audio di un backup; true se è cambiato qualcosa. Valori sconosciuti ignorati.
    fn cloud_apply_prefs(&mut self, p: &Prefs) -> bool {
        let mut changed = false;
        if self.settings.restore_theme(&p.theme) {
            changed = true;
            self.apply_theme_now();
        }
        let q = match p.audio_quality.as_str() {
            "HIGH" => Some(AudioQuality::High),
            "DATA_SAVER" => Some(AudioQuality::DataSaver),
            _ => None,
        };
        if let Some(q) = q.filter(|&q| q != self.settings.quality()) {
            self.settings.set_quality(q);
            self.player.send(Cmd::Quality(q));
            changed = true;
        }
        if changed {
            self.save_settings();
            diag::log(format!("Backup: impostazioni ripristinate (tema {}, qualità {})", self.settings.theme, self.settings.audio_quality));
        }
        changed
    }

    /// Dopo la prima scelta della cartella su questo PC: se dentro c'è il backup di un altro
    /// dispositivo, si propone di ripristinare il più recente. Una volta sola per dispositivo.
    fn cloud_offer_restore(&mut self, copies: &[CopyInfo]) {
        if self.cloud.st.restore_offered {
            return;
        }
        self.cloud.st.restore_offered = true;
        self.cloud.save();
        let own = self.cloud.st.file_name();
        if let Some(c) = ops::first_restore_candidate(copies, &own) {
            let (who, when) = self.copy_label(c);
            let label = format!("{who}, {}", when.to_lowercase());
            self.open_dialog(Dialog::CloudFirstRestore { path: c.path.clone(), label });
        }
    }

    fn cloud_failed(&mut self, e: FolderErr, manual: bool) {
        diag::log(format!("Backup: operazione non riuscita ({e:?})"));
        let now = Self::cloud_now();
        self.cloud.st.set_error(&e.message(), now);
        match e {
            FolderErr::Gone(_) => self.cloud.st.unlink(),
            FolderErr::Io(_) => self.cloud.dirty_at = Some(Instant::now() + RETRY_AFTER),
            FolderErr::Full => {}
        }
        self.cloud.save();
        if manual {
            self.toast(e.message());
        }
    }

    /// Ogni 200 ms: salvataggio automatico 30 s dopo l'ultima modifica a playlist o preferiti, e
    /// la copia del giorno appena cambia la data.
    pub fn cloud_tick(&mut self) {
        let g = self.lib.sync_gen();
        if g != self.cloud.seen_gen {
            self.cloud.seen_gen = g;
            self.cloud.dirty_at = Some(Instant::now());
        }
        if self.cloud.dirty_at.is_none() && Instant::now() >= self.cloud.next_daily {
            self.cloud.next_daily = Instant::now() + RETRY_AFTER;
            if self.cloud.st.version_day != file::day_string(today()) {
                // Subito (senza i 30 s di attesa): cloud_backup salva perché il giorno è nuovo.
                self.cloud.dirty_at = Instant::now().checked_sub(AUTO_DELAY);
            }
        }
        let Some(at) = self.cloud.dirty_at else { return };
        if at.elapsed() < AUTO_DELAY || self.cloud.busy.is_some() {
            return;
        }
        self.cloud.dirty_at = None;
        if self.cloud.st.auto && self.cloud.st.linked() {
            self.cloud_backup(false);
        }
    }
}

impl App {
    /// Solo per la prova visiva (HYBRIS_SHOTS): una cartella finta in memoria, mai salvata, senza
    /// salvataggio automatico.
    pub(super) fn cloud_shots_state(&mut self) {
        let now = Self::cloud_now();
        let st = &mut self.cloud.st;
        st.auto = false;
        st.folder = r"C:\Users\Prova\Documenti\Hybris backup".into();
        st.linked_at = now - 3 * 86_400_000;
        st.last_backup_at = now - 120_000;
        self.cloud.dirty_at = None;
        self.render();
    }
}
