//! Backup OneDrive nell'interfaccia: pagina delle impostazioni, finestre (codice, collegamento,
//! conferme), operazioni in sottofondo e salvataggio automatico dopo le modifiche alla libreria.
//! La logica (licenza, Microsoft, file) sta in crate::cloud.

use std::sync::Arc;
use std::sync::atomic::{AtomicBool, Ordering};
use std::time::{Duration, Instant};

use crate::audio::Cmd;
use crate::cloud::file::{self, Device, Parts, Prefs};
use crate::cloud::license::{self, LicErr};
use crate::cloud::onedrive::OdErr;
use crate::cloud::ops::{CopyInfo, Fetched};
use crate::cloud::state::{CloudState, EXPIRE_MS, Lic};
use crate::cloud::{self, Http, Ids, ops};
use crate::extractor::AudioQuality;
use crate::{diag, theme, timeutil};

use super::actions::Dialog;
use super::model::{B, C, Ic};
use super::pages::{Act, Built, Target};
use super::BlockKind as K;
use super::{App, DialogState, SettingsPage, with_app};
use slint::ComponentHandle;
use crate::i18n::tr;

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
    /// Prossimo controllo della copia del giorno (dopo un errore si aspetta).
    next_daily: Instant,
    /// Pagina del ripristino selettivo.
    pub restore: RestoreView,
}

/// Pagina "Ripristina da OneDrive": elenco delle copie, scelta e caselle.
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
        let mut st = CloudState::load(&diag::data_dir());
        if cloud::state::owner_build() && st.mark_owner() {
            st.save(&diag::data_dir());
            diag::log("Versione personale: questo PC è Pro per sempre");
        }
        let ids = Ids::build();
        // All'avvio si controlla se c'è qualcosa da salvare (es. un salvataggio fallito prima di chiudere).
        let dirty_at = (st.linked() && st.instance_id.len() > 0).then(Instant::now);
        CloudView {
            ids,
            st,
            busy: None,
            http: Arc::new(cloud::Real::new()),
            seen_gen: 0,
            dirty_at,
            link_cancel: Arc::new(AtomicBool::new(false)),
            next_daily: Instant::now() + AUTO_DELAY,
            restore: RestoreView::default(),
        }
    }

    /// Colori riservati sbloccati: licenza attiva (anche da ricontrollare, non scaduta).
    pub fn unlocked(&self) -> bool {
        self.st.lic(cloud::now_ms()).usable()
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
    tf!("{:02}/{:02}/{} alle {:02}:{:02}", d.d, d.m, d.y, mins / 60, mins % 60)
}

/// "30/11/2026".
fn day_label(d: timeutil::Date) -> String {
    format!("{:02}/{:02}/{}", d.d, d.m, d.y)
}

/// Data di OneDrive ("2026-11-30T10:05:00Z", UTC) come "30/11/2026 alle 11:05" (ora locale).
fn iso_stamp(iso: &str) -> String {
    let Some(d) = iso.get(..10).and_then(file::parse_day) else { return tr("data sconosciuta").into() };
    let num = |r: std::ops::Range<usize>| iso.get(r).and_then(|s| s.parse::<i64>().ok()).unwrap_or(0);
    stamp(d.days() * 86_400_000 + num(11..13) * 3_600_000 + num(14..16) * 60_000 + num(17..19) * 1000)
}

fn today() -> timeutil::Date {
    timeutil::local_date(cloud::now_ms())
}

/// Stato di Hybris Pro in poche parole (titolo, dettaglio).
pub(crate) fn pro_status(owner: bool, free: bool, lic: Lic) -> (&'static str, &'static str) {
    match lic {
        _ if owner => (tr("Attivo"), tr("Versione personale: tutto sbloccato su questo PC, anche dopo gli aggiornamenti dall'app.")),
        _ if free => (tr("Gratis per ora"), tr("Per ora tutte le funzioni Pro sono gratis per tutti: backup OneDrive, AutoEQ, preset dell'equalizzatore e colori riservati.")),
        Lic::Active => (tr("Attivo"), tr("Grazie per sostenere Hybris: backup OneDrive, AutoEQ, preset dell'equalizzatore e colori riservati sono sbloccati.")),
        Lic::Stale => (tr("Da ricontrollare"), tr("Funziona ancora, ma serve un controllo online: collegati a Internet e apri Backup OneDrive.")),
        Lic::Expired => (tr("Sospeso"), tr("La licenza non si controlla da più di 90 giorni: collegati a Internet e apri Backup OneDrive per riattivarla.")),
        Lic::None => (tr("Non attivo"), tr("Hybris resta gratis e senza pubblicità. Pro aggiunge il backup automatico, AutoEQ e qualche stile in più.")),
    }
}

/// "1. …", "2. …" su righe separate.
fn numbered(steps: &[&str]) -> String {
    steps.iter().enumerate().map(|(i, s)| format!("{}. {s}", i + 1)).collect::<Vec<_>>().join("\n")
}

/// I passi del backup OneDrive; la versione personale non ha codice da inserire.
pub(crate) fn cloud_how(owner: bool) -> String {
    let mut steps = Vec::new();
    if !owner {
        steps.push(tr("Attiva Hybris Pro con il codice di licenza."));
    }
    steps.push(tr("Collega il tuo OneDrive: l'accesso si fa sul sito di Microsoft, Hybris non vede la password."));
    steps.push(tr("Da lì il backup va da solo dopo ogni modifica."));
    steps.push(if owner {
        tr("Su un PC nuovo o sul telefono colleghi lo stesso OneDrive e premi Ripristina.")
    } else {
        tr("Su un PC nuovo o sul telefono attivi lo stesso codice, colleghi lo stesso OneDrive e premi Ripristina.")
    });
    numbered(&steps)
}

#[cfg(test)]
mod pro_tests {
    use super::*;

    #[test]
    fn cloud_steps_are_numbered_and_owner_has_no_code() {
        let buyer: Vec<String> = cloud_how(false).lines().map(String::from).collect();
        assert_eq!(buyer.len(), 4);
        assert!(buyer.iter().enumerate().all(|(i, l)| l.starts_with(&format!("{}. ", i + 1))));
        assert!(buyer[0].contains("codice"));
        let owner: Vec<String> = cloud_how(true).lines().map(String::from).collect();
        assert_eq!(owner.len(), 3);
        assert!(owner.iter().all(|l| !l.contains("codice")));
    }

    #[test]
    fn pro_status_covers_every_state() {
        assert_eq!(pro_status(true, false, Lic::None).0, "Attivo");
        assert_eq!(pro_status(true, true, Lic::Expired).0, "Attivo");
        assert_eq!(pro_status(false, false, Lic::Active).0, "Attivo");
        assert_eq!(pro_status(false, true, Lic::Active).0, "Gratis per ora");
        assert_eq!(pro_status(false, false, Lic::Stale).0, "Da ricontrollare");
        assert_eq!(pro_status(false, false, Lic::Expired).0, "Sospeso");
        assert_eq!(pro_status(false, false, Lic::None).0, "Non attivo");
    }
}

pub(crate) const WHAT: &str = "Salva sul tuo OneDrive personale le playlist (con l'ordine dei brani), i preferiti, la cronologia degli ascolti, il tema e la qualità audio, con una copia al giorno tenuta 30 giorni. Niente audio né testi. I file vanno nella cartella App › Hybris, direttamente da questo PC a Microsoft, senza server di Hybris in mezzo.";

const LINK_BODY: &str = "Cosa si salva: le playlist con l'ordine dei brani, i preferiti (titolo, artista, copertina di ogni brano), gli ultimi 10.000 ascolti, il tema e la qualità audio. Niente audio né testi.\n\nDove: nella cartella App › Hybris del tuo OneDrive personale, l'ultima copia di questo PC più una copia al giorno, tenuta 30 giorni. I file vanno direttamente da qui a Microsoft.\n\nPermesso chiesto: \"Files.ReadWrite.AppFolder\", cioè leggere e scrivere solo nella cartella di Hybris. Il resto del tuo OneDrive resta invisibile all'app.\n\nL'accesso si fa nel browser, sul sito di Microsoft: Hybris non vede la tua password.";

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

    /// Tema da mostrare: un colore riservato senza licenza diventa Adattivo.
    pub fn theme_key(&self) -> &str {
        theme::effective(&self.settings.theme, self.cloud.unlocked())
    }

    /// La licenza è cambiata: un colore riservato si accende o si spegne subito.
    fn cloud_licence_changed(&mut self) {
        if theme::is_premium(&self.settings.theme) {
            self.apply_theme_now();
        }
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

    /// Impostazioni › Hybris Pro (come ProSettings.kt di Android).
    pub(super) fn pro_page(&self, out: &mut Built) {
        let c = &self.cloud;
        let owner = c.st.owner();
        let free = cloud::state::PRO_FREE && !owner;
        let lic = c.st.lic(Self::cloud_now());
        let active = owner || lic.usable();
        out.back_title = "Hybris Pro".into();
        let (state, detail) = pro_status(owner, free, lic);
        out.push(B { kind: K::Info, title: tf!("Hybris Pro: {state}"; state = state), subtitle: detail.into(), ..Default::default() }, Act::None);
        out.section(tr("Cosa sblocca"));
        out.push(B { kind: K::Info, title: tr("Backup automatico su OneDrive").into(), subtitle: tr("Playlist con l'ordine dei brani, preferiti, cronologia e impostazioni principali si salvano da sole dopo ogni modifica, più una copia al giorno tenuta per 30 giorni. Sul tuo OneDrive, senza server di Hybris in mezzo.").into(), ..Default::default() }, Act::None);
        out.push(B { kind: K::Info, title: tr("Ripristino da OneDrive").into(), subtitle: tr("Su questo PC, su un PC nuovo o sul telefono: scegli la copia (anche di un giorno passato) e cosa riportare. Aggiunge solo quello che manca, non cancella niente.").into(), ..Default::default() }, Act::None);
        out.push(B { kind: K::Info, title: tr("AutoEQ e preset dell'equalizzatore").into(), subtitle: tr("AutoEQ corregge il suono delle tue cuffie con un profilo misurato (oltre 6000 modelli); i preset Bassi, Alti, Voce, Rock, Pop, Elettronica e Acustica sono a un clic (Impostazioni › Suono).").into(), ..Default::default() }, Act::None);
        out.push(B { kind: K::Info, title: tr("Colori riservati").into(), subtitle: tr("Corallo, Lavanda e Cremisi per l'app (Impostazioni › Aspetto).").into(), ..Default::default() }, Act::None);
        out.section(tr("Cosa resta gratis"));
        out.push(B { kind: K::Text, subtitle: tr("Tutto il resto, per sempre e senza pubblicità: ascolto, download e brani offline con l'esportazione, podcast, playlist, equalizzatore a 10 bande regolato a mano, velocità di riproduzione, Chromecast, Connect con il telefono, statistiche e Wrapped, e il backup manuale in un file (Impostazioni › Backup › Backup manuale).").into(), ..Default::default() }, Act::None);
        out.section(tr("Quanto costa"));
        out.push(B { kind: K::Text, subtitle: if free { tr("Per ora niente: tutte le funzioni Pro sono gratis per tutti, senza codice. Più avanti Pro costerà 4 € una volta sola, senza abbonamento.") } else { tr("4 € una volta sola, nessun abbonamento. Un codice vale per due dispositivi: un telefono e un PC. Se cambi PC, disattivalo sul vecchio e attivalo sul nuovo.") }.into(), ..Default::default() }, Act::None);
        if !free {
        out.section(tr("Come si attiva"));
        let first = if buy_url().is_some() { tr("Acquista il codice con il pulsante Acquista qui sotto.") } else { tr("Procurati un codice di licenza.") };
        let steps = [first, tr("Apri Backup › Backup OneDrive, premi Inserisci il codice e incollalo."), tr("Premi Collega OneDrive e accedi con il tuo account Microsoft personale: da lì il backup va da solo.")];
        out.push(B { kind: K::Text, subtitle: numbered(&steps), ..Default::default() }, Act::None);
        out.push(B { kind: K::Text, subtitle: tr("La licenza si ricontrolla online una volta a settimana. Senza Internet tutto continua a funzionare; dopo 45 giorni il salvataggio automatico va in pausa e dopo 90 le funzioni Pro si sospendono, finché non torni online.").into(), ..Default::default() }, Act::None);
        }
        let mut cards = vec![button(if active { tr("Apri Backup OneDrive") } else { tr("Ho già un codice") }, Ic::BackupOutline, 1)];
        if !active && buy_url().is_some() {
            cards.push(button(tr("Acquista"), Ic::Favorite, 1));
        }
        out.push(B { kind: K::Buttons, cards, ..Default::default() }, Act::Key("pro-go"));
    }

    /// Pulsanti "pro-go": dalla pagina Backup OneDrive (0 = Hybris Pro) o dalla pagina Pro
    /// (0 = Backup OneDrive, 1 = Acquista).
    pub(super) fn pro_key(&mut self, j: usize) {
        let on_pro = matches!(self.stack.last(), Some((super::Page::Settings(SettingsPage::Pro), _)));
        match (on_pro, j) {
            (false, _) => self.open_target(super::pages::Target::Settings(SettingsPage::Pro)),
            (true, 0) => self.open_target(super::pages::Target::Settings(SettingsPage::Cloud)),
            (true, _) => {
                if let Some(u) = buy_url() {
                    let _ = std::process::Command::new("explorer.exe").arg(u).spawn();
                }
            }
        }
    }

    pub(super) fn cloud_page(&self, out: &mut Built) {
        let c = &self.cloud;
        let now = Self::cloud_now();
        out.back_title = tr("Backup OneDrive").into();
        out.section(tr("Le tue playlist al sicuro"));
        out.push(B { kind: K::Text, subtitle: tr(WHAT).into(), ..Default::default() }, Act::None);
        let owner = c.st.owner();
        // Versione personale o Pro gratis per tutti: niente codice da attivare o disattivare.
        let no_code = owner || cloud::state::PRO_FREE;
        let (state, detail) = pro_status(owner, cloud::state::PRO_FREE && !owner, c.st.lic(now));
        out.push(B { kind: K::Info, title: tf!("Hybris Pro: {state}"; state = state), subtitle: detail.into(), ..Default::default() }, Act::None);
        out.push(B { kind: K::Buttons, cards: vec![button(tr("Cosa dà Hybris Pro"), Ic::Smart, 1)], ..Default::default() }, Act::Key("pro-go"));
        if !(c.ids.license_ready() || no_code) || !c.ids.onedrive_ready() {
            out.push(
                B { kind: K::Info, title: tr("Non disponibile").into(), subtitle: tr("Questa versione di Hybris è stata compilata senza la configurazione del backup OneDrive. Il backup manuale (Impostazioni › Backup › Backup manuale) funziona sempre.").into(), ..Default::default() },
                Act::None,
            );
            return;
        }
        out.section(tr("Come funziona"));
        out.push(B { kind: K::Text, subtitle: cloud_how(no_code), ..Default::default() }, Act::None);
        if let Some(b) = c.busy {
            out.push(B { kind: K::Info, title: tr("In corso").into(), subtitle: b.into(), ..Default::default() }, Act::None);
        }
        // Versione personale: niente codice da attivare o disattivare, si passa a OneDrive.
        if !no_code {
            out.section(tr("Licenza"));
        }
        match c.st.lic(now) {
            _ if no_code => {}
            Lic::None => {
                out.push(B { kind: K::Info, title: tr("Non attiva").into(), subtitle: tr("Il backup OneDrive fa parte di Hybris Pro: 4 € una volta sola, un codice vale per due dispositivi, un telefono e un PC.").into(), ..Default::default() }, Act::None);
                let mut cards = vec![button(tr("Inserisci il codice"), Ic::Check, 1)];
                if buy_url().is_some() {
                    cards.push(button(tr("Acquista"), Ic::Favorite, 1));
                }
                out.push(B { kind: K::Buttons, cards, ..Default::default() }, Act::Key("cloud-lic"));
            }
            lic => {
                let (title, sub) = match lic {
                    Lic::Expired => (
                        tr("Scaduta"),
                        tr("Non si riesce a controllare la licenza da più di 90 giorni: backup, ripristino e colori riservati sono sospesi. Collegati a Internet e premi Ricontrolla: torna attiva da sola, senza reinserire il codice.").to_string(),
                    ),
                    Lic::Stale => (
                        tr("Da ricontrollare"),
                        tf!(
                            "Collegati a Internet e premi Ricontrolla. Il salvataggio automatico è in pausa; senza un controllo riuscito entro il {} la licenza scade.",
                            day_label(timeutil::local_date(c.st.validated_at + EXPIRE_MS))
                        ),
                    ),
                    _ => (tr("Attiva"), tf!("Attiva su questo PC dal {}", stamp(c.st.activated_at))),
                };
                out.push(B { kind: K::Info, title: title.into(), subtitle: sub, ..Default::default() }, Act::None);
                if lic != Lic::Active {
                    out.push(B { kind: K::Buttons, cards: vec![button(tr("Ricontrolla ora"), Ic::Check, 1)], ..Default::default() }, Act::Key("cloud-recheck"));
                }
                out.push(B { kind: K::Buttons, cards: vec![button(tr("Disattiva su questo PC"), Ic::Close, 1)], ..Default::default() }, Act::Key("cloud-lic"));
            }
        }
        if c.st.lic(now) == Lic::None {
            return;
        }
        let usable = c.st.lic(now).usable();
        out.section("OneDrive");
        if !c.st.linked() {
            out.push(B { kind: K::Info, title: tr("Non collegato").into(), subtitle: tr("Collega il tuo account Microsoft personale (Outlook, Hotmail, Live).").into(), ..Default::default() }, Act::None);
            out.push(B { kind: K::Buttons, cards: vec![button(tr("Collega OneDrive"), Ic::Link, 1)], ..Default::default() }, Act::Key("cloud-link"));
        } else {
            out.push(B { kind: K::Info, title: tr("Collegato").into(), subtitle: tf!("Dal {} · file {}", stamp(c.st.linked_at), c.st.file_name()), ..Default::default() }, Act::None);
            out.push(B { kind: K::Info, title: tr("Ultimo backup riuscito").into(), subtitle: stamp(c.st.last_backup_at), ..Default::default() }, Act::None);
            if usable {
                out.push(
                    B { kind: K::Buttons, cards: vec![button(tr("Salva su OneDrive"), Ic::Upload, 1), button(tr("Ripristina da OneDrive"), Ic::Download, 1)], ..Default::default() },
                    Act::Key("cloud-drive"),
                );
            }
            out.push(B { kind: K::Text, subtitle: tr("Ripristinare: scegli una copia (l'ultima di tutti i tuoi dispositivi o quella di un giorno) e cosa riprendere. Aggiunge solo quello che manca, non cancella niente di quello che hai qui. Non è una sincronizzazione: ogni dispositivo salva i suoi file.").into(), ..Default::default() }, Act::None);
            out.section(tr("Salvataggio automatico"));
            out.push(B { kind: K::Radio, title: tr("Acceso (dopo ogni modifica e una copia al giorno)").into(), flag: c.st.auto, ..Default::default() }, Act::Key("cloud-auto-on"));
            out.push(B { kind: K::Radio, title: tr("Spento (salvi tu quando vuoi)").into(), flag: !c.st.auto, ..Default::default() }, Act::Key("cloud-auto-off"));
            out.push(B { kind: K::Buttons, cards: vec![button(tr("Scollega OneDrive"), Ic::Close, 1)], ..Default::default() }, Act::Key("cloud-unlink"));
        }
        if !c.st.last_error.is_empty() {
            out.push(B { kind: K::Info, title: tf!("Errore del {}", stamp(c.st.last_error_at)), subtitle: c.st.last_error.clone(), ..Default::default() }, Act::None);
        }
    }

    /// Pagina "Ripristina da OneDrive".
    pub(super) fn cloud_restore_page(&self, out: &mut Built) {
        let c = &self.cloud;
        let r = &c.restore;
        out.back_title = tr("Ripristina da OneDrive").into();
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
                out.push(B { kind: K::Info, title: tr("Nessun backup").into(), subtitle: tr("Su OneDrive non c'è ancora nessun backup di Hybris.").into(), ..Default::default() }, Act::None);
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
        out.push(B { kind: K::Buttons, cards: vec![button(tr("Ripristina"), Ic::Download, if r.parts.any() { 1 } else { 0 })], ..Default::default() }, Act::Key("cloud-restore-go"));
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
            None => (who, tf!("Ultima copia, {}", iso_stamp(&c.modified))),
        }
    }

    fn cloud_open_restore(&mut self) {
        self.cloud.restore = RestoreView::default();
        self.open_target(Target::Settings(SettingsPage::CloudRestore));
        let Some(refresh) = self.cloud.st.refresh_token() else { return };
        let id = self.cloud.ids.ms_client_id.clone();
        self.cloud_spawn(
            tr("Elenco delle copie su OneDrive…"),
            move |http| ops::list_copies(http, &id, &refresh),
            |app, d| {
                app.cloud_keep_refresh(&d.new_refresh);
                app.cloud.restore.copies = Some(match d.result {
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
            ("cloud-lic", 0) if self.cloud.st.lic(Self::cloud_now()) == Lic::None => self.open_dialog(Dialog::CloudCode { busy: false }),
            ("cloud-lic", 1) => {
                if let Some(u) = buy_url() {
                    let _ = std::process::Command::new("explorer.exe").arg(u).spawn();
                }
            }
            ("cloud-lic", _) => self.open_dialog(Dialog::CloudDeactivate),
            ("cloud-recheck", _) => self.cloud_validate(true),
            ("cloud-link", _) => self.open_dialog(Dialog::CloudLink { waiting: false }),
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
            Dialog::CloudCode { busy } => (
                tr("Attiva il backup OneDrive").into(),
                tr("Incolla il codice di licenza che hai ricevuto per email dopo l'acquisto. Un codice vale per due dispositivi: un telefono e un PC.").into(),
                !*busy,
                tr("Codice di licenza"),
                if *busy { "" } else { tr("Attiva") },
                false,
                tr("Annulla"),
            ),
            Dialog::CloudLink { waiting: false } => (tr("Collega OneDrive").into(), tr(LINK_BODY).into(), false, "", tr("Continua nel browser"), false, tr("Annulla")),
            Dialog::CloudLink { waiting: true } => (
                tr("Collega OneDrive").into(),
                tr("Completa l'accesso nella finestra del browser che si è aperta. Quando Microsoft ti chiede il permesso per Hybris, scegli Sì.").into(),
                false,
                "",
                "",
                false,
                tr("Annulla"),
            ),
            Dialog::CloudUnlink => (
                tr("Scollegare OneDrive?").into(),
                tr("Hybris smette di salvare e dimentica l'accesso. I file già salvati restano nel tuo OneDrive (cartella App › Hybris) e puoi cancellarli da lì. Per togliere del tutto il permesso: account.live.com/consent/Manage.").into(),
                false,
                "",
                tr("Scollega"),
                true,
                tr("Annulla"),
            ),
            Dialog::CloudDeactivate => (
                tr("Disattivare la licenza su questo PC?").into(),
                tr("Il posto si libera per un altro dispositivo, il backup automatico si ferma e i colori Corallo, Lavanda e Cremisi tornano bloccati. Puoi riattivarla qui con lo stesso codice.").into(),
                false,
                "",
                tr("Disattiva"),
                true,
                tr("Annulla"),
            ),
            Dialog::CloudFirstRestore { label, .. } => (
                tr("Ripristinare il backup?").into(),
                tf!("Su OneDrive c'è un backup di Hybris: {label}.\n\nVuoi ripristinarlo su questo PC? Aggiunge le playlist, i preferiti, la cronologia e le impostazioni che qui mancano, senza cancellare niente.\n\nPuoi farlo anche più tardi da Impostazioni › Backup OneDrive › Ripristina da OneDrive."; label = label),
                false,
                "",
                tr("Ripristina"),
                false,
                tr("Non ora"),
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
                ds.set_progress(tr("Controllo del codice…").into());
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
                self.toast(tr("OneDrive scollegato"));
                self.render();
            }
            Dialog::CloudDeactivate => {
                self.close_dialog();
                self.cloud_deactivate();
            }
            Dialog::CloudFirstRestore { path, .. } => {
                self.close_dialog();
                self.cloud_restore_paths(Some(vec![path]), Parts::ALL);
            }
            other @ (Dialog::CloudCode { busy: true } | Dialog::CloudLink { waiting: true }) => self.dialog = Some(other),
            other => return Err(other),
        }
        Ok(())
    }

    // ------------------------------------------------------------------ licenza

    fn cloud_activate(&mut self, key: String) {
        let ids = self.cloud.ids.clone();
        let name = tf!("Hybris Windows {}", &self.cloud.st.device_id[..6]);
        let k2 = key.clone();
        self.cloud_spawn(
            tr("Controllo del codice…"),
            move |http| license::activate(http, &ids, &k2, &name),
            move |app, r| {
                let still_open = matches!(app.dialog, Some(Dialog::CloudCode { .. }));
                match r {
                    Ok(a) => {
                        let now = Self::cloud_now();
                        if !app.cloud.st.set_license(&key, &a.instance_id, now) {
                            app.toast(tr("Licenza non salvata: cifratura di Windows non disponibile"));
                            return;
                        }
                        app.cloud.st.last_error.clear();
                        app.cloud.save();
                        diag::log("OneDrive: licenza attivata su questo PC");
                        if still_open {
                            app.close_dialog();
                        }
                        app.cloud_licence_changed();
                        app.toast(tr("Backup OneDrive attivato"));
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
            tr("Disattivazione…"),
            move |http| license::deactivate(http, &ids, &key, &inst),
            |app, r| match r {
                Ok(()) => {
                    app.cloud.st.clear_license();
                    app.cloud.save();
                    app.cloud_licence_changed();
                    diag::log("OneDrive: licenza disattivata su questo PC");
                    app.toast(tr("Licenza disattivata: il posto è libero"));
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
        if self.cloud.st.validation_due(Self::cloud_now()) {
            self.cloud_validate(false);
        }
    }

    /// Controllo della licenza con Lemon Squeezy. `manual`: "Ricontrolla ora", con l'esito a video.
    fn cloud_validate(&mut self, manual: bool) {
        let Some(key) = self.cloud.st.license_key() else { return };
        let inst = self.cloud.st.instance_id.clone();
        let ids = self.cloud.ids.clone();
        self.cloud_spawn(
            tr("Controllo della licenza…"),
            move |http| license::validate(http, &ids, &key, &inst),
            move |app, r| match r {
                Ok(()) => {
                    let was = app.cloud.unlocked();
                    app.cloud.st.validated_at = Self::cloud_now();
                    app.cloud.save();
                    if !was {
                        app.cloud_licence_changed();
                    }
                    if manual {
                        app.toast(tr("Licenza controllata: attiva"));
                    }
                }
                Err(e) if e.transient() || e == LicErr::NotConfigured => {
                    diag::log(format!("OneDrive: licenza non ricontrollata ({e:?}), riprovo più tardi"));
                    if manual {
                        app.toast(tr("Controllo non riuscito: verifica la connessione e riprova"));
                    }
                }
                Err(e) => {
                    diag::log(format!("OneDrive: licenza non più valida ({e:?})"));
                    app.cloud.st.clear_license();
                    app.cloud.st.set_error(tr("La licenza non è più valida (rimborsata, disattivata o di un altro prodotto). Il backup su OneDrive si è fermato."), Self::cloud_now());
                    app.cloud.save();
                    app.cloud_licence_changed();
                    app.toast(tr("Backup OneDrive: licenza non più valida"));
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
            tr("Accesso a Microsoft nel browser…"),
            move |http| ops::link(http, &id, |u| std::process::Command::new("explorer.exe").arg(u).spawn().is_ok(), &cancel),
            |app, r| {
                let open = matches!(app.dialog, Some(Dialog::CloudLink { .. }));
                match r {
                    Ok(refresh) => {
                        let now = Self::cloud_now();
                        if !app.cloud.st.set_refresh(&refresh) {
                            app.toast(tr("Accesso non salvato: cifratura di Windows non disponibile"));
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
                        app.toast(tr("OneDrive collegato: ora puoi salvare o ripristinare"));
                        app.cloud_offer_restore();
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

    /// Tema e qualità audio da salvare con il backup.
    fn cloud_prefs(&self) -> Prefs {
        Prefs { theme: self.settings.theme.clone(), audio_quality: self.settings.audio_quality.clone() }
    }

    /// Carica il file di questo PC e la copia del giorno. `manual`: chiesto dall'utente (avvisi e
    /// caricamento anche se niente è cambiato). In automatico si carica se playlist o preferiti
    /// sono cambiati, o se oggi la copia del giorno non c'è ancora.
    fn cloud_backup(&mut self, manual: bool) {
        let Some(refresh) = self.cloud.st.refresh_token() else { return };
        if !self.cloud.st.lic(Self::cloud_now()).usable() {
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
        let id = self.cloud.ids.ms_client_id.clone();
        let target = ops::Target { platform: file::PLATFORM.into(), device_id: self.cloud.st.device_id.clone(), today, prune: new_day };
        let dev = self.cloud_device();
        let prefs = self.cloud_prefs();
        let n = reduced.playlists.len();
        self.cloud_spawn(
            tr("Salvataggio su OneDrive…"),
            move |http| ops::upload(http, &id, &refresh, &target, &reduced, &dev, &prefs),
            move |app, d| {
                app.cloud_keep_refresh(&d.new_refresh);
                let now = Self::cloud_now();
                match d.result {
                    Ok(up) => {
                        app.cloud.st.last_backup_at = now;
                        app.cloud.st.last_hash = hash;
                        app.cloud.st.last_error.clear();
                        // La copia del giorno c'è: una pulizia fallita si annota e si rifà domani
                        // (come su Android), senza ricaricare il file ogni pochi minuti.
                        app.cloud.st.version_day = day;
                        app.cloud.save();
                        diag::log(format!("OneDrive: backup salvato ({n} playlist{})", if manual { "" } else { ", automatico" }));
                        if !up.pruned.is_empty() {
                            diag::log(format!("OneDrive: {} copie giornaliere vecchie cancellate", up.pruned.len()));
                        }
                        if let Some(e) = up.prune_error {
                            diag::log(format!("OneDrive: pulizia delle copie vecchie non riuscita ({e}), riprovo domani"));
                        }
                        if manual {
                            app.toast(tf!("Salvato su OneDrive: {n} playlist, i preferiti e la cronologia"; n = n));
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
        let Some(refresh) = self.cloud.st.refresh_token() else { return };
        if !self.cloud.st.lic(Self::cloud_now()).usable() {
            self.toast(tr("Il ripristino da OneDrive richiede una licenza attiva"));
            return;
        }
        let id = self.cloud.ids.ms_client_id.clone();
        self.cloud_spawn(
            tr("Ripristino da OneDrive…"),
            move |http| match paths {
                Some(p) => ops::fetch(http, &id, &refresh, &p),
                None => ops::fetch_all(http, &id, &refresh),
            },
            move |app, d| {
                app.cloud_keep_refresh(&d.new_refresh);
                let files = match d.result {
                    Ok(f) => f,
                    Err(e) => return app.cloud_failed(e, true),
                };
                if files.is_empty() {
                    app.toast(tr("Su OneDrive non c'è ancora nessun backup di Hybris"));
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
                        diag::log(format!("OneDrive: ripristino da {} ({}): {}", f.name, d.device.platform, plan.describe()));
                        added.push(plan.describe());
                        self.lib.apply(plan);
                    }
                    if parts.settings && prefs.is_none() {
                        prefs = d.prefs;
                    }
                }
                Err(e) => {
                    bad += 1;
                    diag::log(format!("OneDrive: {} non letto ({e})", f.name));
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
        if added.is_empty() { tf!("Ripristino fatto: qui c'era già tutto{tail}"; tail = tail) } else { tf!("Ripristinato da OneDrive: {}{tail}", added.join("; "); tail = tail) }
    }

    /// Tema e qualità audio di un backup; true se è cambiato qualcosa. Valori sconosciuti ignorati.
    fn cloud_apply_prefs(&mut self, p: &Prefs) -> bool {
        let mut changed = false;
        let key = theme::canon(&p.theme);
        if theme::app_choices().into_iter().any(|i| theme::THEMES[i].0 == key) && key != self.settings.theme {
            self.settings.theme = key.to_string();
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
            diag::log(format!("OneDrive: impostazioni ripristinate (tema {}, qualità {})", self.settings.theme, self.settings.audio_quality));
        }
        changed
    }

    /// Dopo il primo collegamento su questo PC: se su OneDrive c'è il backup di un altro
    /// dispositivo, si propone di ripristinare il più recente. Una volta sola per dispositivo.
    fn cloud_offer_restore(&mut self) {
        if self.cloud.st.restore_offered {
            return;
        }
        self.cloud.st.restore_offered = true;
        self.cloud.save();
        let Some(refresh) = self.cloud.st.refresh_token() else { return };
        let id = self.cloud.ids.ms_client_id.clone();
        let own = self.cloud.st.file_name();
        self.cloud_spawn(
            tr("Controllo dei backup su OneDrive…"),
            move |http| ops::list_copies(http, &id, &refresh),
            move |app, d| {
                app.cloud_keep_refresh(&d.new_refresh);
                let Ok(copies) = d.result else { return };
                if let Some(c) = ops::first_restore_candidate(&copies, &own) {
                    let (who, when) = app.copy_label(c);
                    let label = format!("{who}, {}", when.to_lowercase());
                    app.open_dialog(Dialog::CloudFirstRestore { path: c.path.clone(), label });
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
                // Subito (senza i 30 s di attesa): cloud_backup carica perché il giorno è nuovo.
                self.cloud.dirty_at = Instant::now().checked_sub(AUTO_DELAY);
            }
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
