//! Impostazioni: i gruppi descrivono schede, la lista continua a virtualizzare le singole righe.
use std::rc::Rc;
use super::{App, BlockKind as K, CardPart, SettingsPage as P};
use super::model::{B, C, Ic};
use super::pages::{Act, Built, Target, BAR_PAGE, COUNTRIES, country_of_language, num};
use crate::{diag, dsp, i18n::{self, tr}, settings::Settings, store, theme};
use crate::extractor::AudioQuality;
use crate::library::count_label;

impl Built {
    pub(super) fn group(&mut self, title: &str, note: &str, rows: impl FnOnce(&mut Self)) {
        if !title.is_empty() {
            self.add(B::titled(K::SettingLabel, title));
        }
        let start = self.blocks.len();
        rows(self);
        let count = self.blocks.len() - start;
        for (i, b) in self.blocks[start..].iter_mut().enumerate() {
            b.part = match (i == 0, i + 1 == count) {
                (true, true) => CardPart::Single,
                (true, false) => CardPart::First,
                (false, true) => CardPart::Last,
                _ => CardPart::Middle,
            };
        }
        if !note.is_empty() {
            self.add(B::titled(K::SettingNote, note));
        }
        self.add(B { kind: K::Space, value: 22.0, ..Default::default() });
    }

    pub(super) fn info(&mut self, title: &str, hint: &str) {
        self.add(B { subtitle: hint.into(), ..B::titled(K::SettingInfo, title) });
    }

    pub(super) fn link(&mut self, title: &str, icon: Ic, value: &str, act: Act) {
        self.push(B { icon, meta: value.into(), ..B::titled(K::SettingLink, title) }, act);
    }

    pub(super) fn switch(&mut self, title: &str, hint: &str, on: bool, yes: &'static str, no: &'static str) {
        self.push(B { flag: on, subtitle: hint.into(), ..B::titled(K::SettingSwitch, title) }, Act::Key(if on { no } else { yes }));
    }

    pub(super) fn action(&mut self, title: &str, hint: &str, label: &str, danger: bool, act: Act) {
        self.push(B { subtitle: hint.into(), meta: label.into(), flag: danger, ..B::titled(K::SettingAction, title) }, act);
    }

    fn choice(&mut self, s: &Settings, which: Choice) {
        let options = which.options(s);
        let value = options.rows.iter().find(|r| r.current).map_or("", |r| r.title.as_str());
        self.push(B { meta: value.into(), ..B::titled(K::SettingValue, options.title) }, Act::Choice(which));
    }
}

#[derive(Clone, Copy, PartialEq, Debug)]
pub enum Choice { Quality, Language, Country, Graphics, Preset, Crossfade }

pub(super) struct Options {
    pub title: &'static str,
    pub hint: &'static str,
    pub rows: Vec<B>,
    pub acts: Vec<Act>,
}

fn language(code: &str) -> &'static str {
    i18n::LANGUAGES.iter().find(|(c, _)| *c == code).map_or("English", |(_, n)| *n)
}

fn country(code: &str) -> Option<&'static str> {
    COUNTRIES.iter().find(|(c, _)| *c == code).map(|(_, n)| tr(n))
}

impl Choice {
    pub(super) fn options(self, s: &Settings) -> Options {
        let mut rows = vec![];
        let mut acts = vec![];
        let mut add = |title: String, current, act| {
            rows.push(B { kind: K::Radio, title, current, ..Default::default() });
            acts.push(act);
        };
        let (title, hint) = match self {
            Self::Quality => {
                let high = s.quality() == AudioQuality::High;
                add(tr("Risparmio dati (~70 kbps)").into(), !high, Act::Key("quality-saver"));
                add(tr("Alta qualità (massima disponibile)").into(), high, Act::Key("quality-high"));
                (tr("Qualità audio"), tr("Vale subito, anche per il brano in ascolto e per la coda. Più alta = più dati."))
            }
            Self::Language => {
                let auto = !i18n::LANGUAGES.iter().any(|(c, _)| *c == s.language);
                add(tf!("Lingua di Windows ({})", language(i18n::system_language())), auto, Act::Key("lang-sys"));
                for (code, name) in i18n::LANGUAGES {
                    let k = match code { "it" => "lang-it", "en" => "lang-en", "fr" => "lang-fr", _ => "lang-es" };
                    add(name.into(), s.language == code, Act::Key(k));
                }
                (tr("Lingua"), tr("I titoli dei brani e i nomi delle playlist restano come sono."))
            }
            Self::Country => {
                let auto = country(country_of_language(i18n::current())).unwrap_or_default();
                add(tf!("Dalla lingua dell'app ({})", auto), country(&s.country).is_none(), Act::Key("country-auto"));
                for (code, name) in COUNTRIES {
                    let k = match code { "IT" => "country-IT", "US" => "country-US", "FR" => "country-FR", _ => "country-ES" };
                    add(tr(name).into(), s.country == code, Act::Key(k));
                }
                (tr("Paese"), tr("Decide quali Tendenze locali vedi in Home."))
            }
            Self::Graphics => {
                add(tr("Leggera (consigliata)").into(), !s.gpu(), Act::Key("render-light"));
                add(tr("Scheda video").into(), s.gpu(), Act::Key("render-gpu"));
                (tr("Grafica"), tr("Leggera disegna con il processore; Scheda video usa la grafica del PC. Vale dal prossimo avvio."))
            }
            Self::Preset => {
                let preset = dsp::preset_of(&dsp::gains_from(&s.eq_gains));
                if preset.is_none() {
                    add(tr("Personalizzato").into(), true, Act::None);
                }
                for (i, p) in dsp::PRESETS.iter().enumerate() {
                    add(tr(p.1).into(), preset == Some(i), Act::KeyN("eq-preset", i));
                }
                (tr("Preset"), "")
            }
            Self::Crossfade => {
                for (i, &x) in dsp::CROSSFADE_STEPS.iter().enumerate() {
                    add(if x == 0 { tr("Spento").into() } else { format!("{x} s") }, x == s.crossfade_s, Act::KeyN("crossfade", i));
                }
                (tr("Crossfade"), tr("Il brano che finisce sfuma mentre parte il successivo. Non vale per i brani molto brevi, con Ripeti brano o quando cambi brano tu."))
            }
        };
        Options { title, hint, rows, acts }
    }
}

fn startup() -> bool {
    !diag::shots() && crate::startup::autostart_enabled()
}

fn main_settings(s: &Settings, theme_key: &str, connect: &str, startup: bool, update: Option<&str>) -> Built {
    let mut out = Built::new();
    out.fix(B::titled(K::Title, tr("Impostazioni")), Act::None);
    out.add(B { kind: K::Appcard, subtitle: tf!("Versione {0}", crate::APP_VERSION), ..Default::default() });
    let open = |p| Act::Open(Target::Settings(p));
    if let Some(version) = update {
        out.group("", "", |o| {
            o.link(tr("Installa nuova versione"), Ic::Download, version, Act::Key("update-open"));
        });
    }
    out.group(tr("Ascolto"), "", |o| {
        let q = if s.quality() == AudioQuality::High { tr("Max") } else { tr("70 kbps") };
        o.link(tr("Qualità audio"), Ic::Headphones, q, Act::Choice(Choice::Quality));
        o.link(tr("Suono"), Ic::Equalizer, if s.eq_on { tr("Equalizzatore") } else { "" }, open(P::Sound));
        o.link(tr("Connect"), Ic::Devices, connect, open(P::Connect));
    });
    out.group(tr("Libreria e dati"), "", |o| {
        o.link(tr("Dati e spazio"), Ic::Storage, "", open(P::Storage));
        o.link(tr("Statistiche e privacy"), Ic::Chart, "", open(P::Privacy));
        o.link(tr("Backup"), Ic::Backup, "", open(P::Backup));
    });
    out.group(tr("App"), "", |o| {
        let lang = i18n::current();
        let region = country(&s.country).or_else(|| country(country_of_language(lang))).unwrap_or_default();
        o.link(tr("Aspetto"), Ic::Theme, tr(theme::THEMES[theme::index_of(theme_key)].1), open(P::Appearance));
        o.link(tr("Lingua"), Ic::Globe, language(lang), Act::Choice(Choice::Language));
        o.link(tr("Paese"), Ic::Flag, region, Act::Choice(Choice::Country));
        o.link(tr("Avvio"), Ic::Smart, if startup { tr("Acceso") } else { tr("Spento") }, open(P::Startup));
        o.link(tr("Info e diagnostica"), Ic::Info, "", open(P::Info));
        o.link(tr("Supporta Hybris"), Ic::Cup, "Ko-fi", Act::Key("kofi"));
    });
    out
}

impl App {
    pub(super) fn build_settings(&self) -> Built {
        let connected = self.connect.c.as_ref().is_some_and(|c| c.connected() > 0);
        let state = if connected { tr("Collegato") } else { tr("Non collegato") };
        main_settings(&self.settings, self.theme_key(), state, startup(), self.upd.avail.as_ref().map(|u| u.version.as_str()))
    }

    pub(super) fn build_settings_page(&self, page: P) -> Built {
        let mut out = Built::new();
        out.bar = BAR_PAGE;
        let s = &self.settings;
        match page {
            P::Sound => {
                out.back_title = tr("Suono").into();
                out.group("", "", |o| {
                    o.switch(tr("Normalizzazione del volume"), tr("Porta i brani allo stesso volume percepito, con i dati di volume di YouTube: niente salti tra un brano forte e uno piano."), s.normalize, "norm-on", "norm-off");
                    o.choice(s, Choice::Crossfade);
                });
                out.group(tr("Equalizzatore"), tr("Corregge il suono delle tue cuffie con un profilo misurato in laboratorio (progetto AutoEq, oltre 6000 modelli). Il profilo si scarica quando lo scegli e va nei cursori qui sopra."), |o| {
                    o.switch(tr("Equalizzatore"), tr("10 bande, da -12 a +12 dB. Le bande alzate abbassano un po' il volume generale, così il suono non distorce."), s.eq_on, "eq-on", "eq-off");
                    o.choice(s, Choice::Preset);
                    let gains = dsp::gains_from(&s.eq_gains);
                    let cards = dsp::BANDS.iter().zip(gains).map(|(&f, g)| C {
                        title: if f >= 1000.0 { format!("{}k", f / 1000.0) } else { format!("{f}") },
                        subtitle: if g == 0.0 { "0".into() } else { format!("{g:+}") },
                        value: (g + dsp::BAND_MAX_DB) / (2.0 * dsp::BAND_MAX_DB),
                        ..Default::default()
                    }).collect();
                    o.push(B { kind: K::Eq, flag: s.eq_on, cards, ..Default::default() }, Act::Key("eq-band"));
                    let hint = self.autoeq_applied().map_or_else(|| tr("Scegli le tue cuffie").into(), |name| tf!("In uso: {}", name));
                    o.action(tr("AutoEQ"), &hint, tr("Scegli"), false, Act::Key("autoeq"));
                });
            }
            P::Appearance => {
                out.back_title = tr("Aspetto").into();
                let follow = s.theme_follow_system;
                out.group("", "", |o| o.switch(tr("Segui il sistema"), tr("Un tema di giorno e uno di notte"), follow, "follow-system", "follow-system"));
                // Le anteprime degli Adattivi usano il colore della copertina che suona.
                let cover = self.accent.borrow().cover();
                let groups: [(&str, &[&str]); 3] = [
                    (tr("Dalla copertina che suona"), &["adattivo_pieno", "adattivo"]),
                    (tr("Scuri"), &["vetro", "scuro", "indigo", "prugna"]),
                    (tr("Chiari"), &["bianco", "rosa", "verde_chiaro"]),
                ];
                for (title, keys) in groups {
                    let mut cards = Vec::new();
                    let mut acts = Vec::new();
                    for &key in keys {
                        let i = theme::index_of(key);
                        // Seguendo il sistema sono scelti due temi: quello di giorno e quello di notte.
                        let selected = if follow { key == s.active_theme(true) || key == s.active_theme(false) } else { key == self.theme_key() };
                        cards.push(C { title: tr(theme::THEMES[i].1).into(), selected, swatch: Some(theme::palette_with(key, Some(cover))), ..Default::default() });
                        acts.push(Act::KeyN("theme", i));
                    }
                    out.push(B { kind: K::Themes, title: title.into(), cards, ..Default::default() }, Act::Cards(Rc::new(acts)));
                }
                out.group("", "", |o| o.choice(s, Choice::Graphics));
                out.group(tr("Sezioni della Home"), "", |o| {
                    for (i, (id, title)) in super::home::sections().into_iter().enumerate() {
                        let flag = !s.hidden_home_sections.contains(id);
                        o.push(B { flag, ..B::titled(K::SettingSwitch, title) }, Act::KeyN("home-section", i));
                    }
                });
            }
            P::Startup => {
                out.back_title = tr("Avvio").into();
                out.group("", "", |o| o.switch(tr("Avvia Hybris con il PC"), tr("Se acceso, Hybris parte da solo quando accedi a Windows, già ridotto a icona: non copre quello che stai facendo. Il collegamento sul desktop si crea al primo avvio."), startup(), "autostart-on", "autostart-off"));
            }
            P::Privacy => {
                out.back_title = tr("Statistiche e privacy").into();
                out.group("", tr("Gli ascolti restano solo su questo PC: servono a statistiche, Wrapped e shuffle intelligente. Conta un brano ascoltato per almeno 30 secondi."), |o| {
                    let count = format!("{} · {}", tr("Ascolti registrati"), num(self.lib.plays().len() as i64));
                    o.action(tr("Statistiche e Wrapped"), &count, tr("Azzera"), true, Act::Key("stats-reset"));
                });
                out.group("", "", |o| {
                    if crate::discord::app_id().is_some() {
                        o.switch(tr("Stato su Discord"), tr("Mostra ai tuoi amici su Discord il brano che stai ascoltando, con copertina e tempo. Serve l'app Discord aperta su questo PC. In pausa lo stato sparisce dopo qualche secondo."), s.discord, "discord-on", "discord-off");
                    } else {
                        o.info(tr("Stato su Discord"), tr("Non disponibile in questa versione di Hybris."));
                    }
                });
            }
            P::Storage => {
                out.back_title = tr("Dati e spazio").into();
                let mb = |b: u64| b as f64 / (1024.0 * 1024.0);
                let limit = store::limit_mb();
                let used = store::cache_bytes();
                out.group(tr("Cache audio"), tr("I brani ascoltati restano qui e non consumano più dati. Quando è piena si eliminano quelli ascoltati meno di recente."), |o| {
                    let cards = store::STOPS_MB.iter().map(|v| C { title: tf!("{0} MB", v), value: *v as f32, ..Default::default() }).collect();
                    let index = store::STOPS_MB.iter().position(|&x| x == limit).unwrap_or_default();
                    o.push(B { kind: K::CacheSlider, title: tr("Spazio massimo").into(), subtitle: tr("0 MB (solo RAM)").into(),
                        meta: tr("Con questo limite si libera subito lo spazio in eccesso.").into(), number: index as i32, value: mb(used) as f32, cards, ..Default::default() }, Act::Key("cache"));
                    let in_use = if limit == 0 { tr("Solo streaming: l'audio resta in RAM, sul disco non si salva niente").to_string() } else { tf!("In uso {0} di {1} MB", tf!("{0} MB", mb(used).round() as u64), limit) };
                    o.action(tr("Cache audio"), &in_use, tr("Svuota"), false, Act::KeyN("cache", 2));
                });
                out.group("", tr("Scaricati sul PC: non contano nella cache e non vengono mai eliminati da soli. Si scaricano dal menu di un brano o selezionando i brani di una playlist."), |o| {
                    let n = store::offline_index().ids.len();
                    o.info(tr("Brani offline"), &format!("{} · {}", tf!("{0} MB", mb(store::offline_bytes()).round() as u64), count_label(n)));
                    o.info(tr("Cartella"), &store::offline_dir().display().to_string());
                });
            }
            P::Backup => {
                out.back_title = tr("Backup").into();
                let note = format!("{}\n\n{}", tr("Playlist, cuori, tag, ascolti e testi in un file tuo."), tr("Importare aggiunge solo quello che manca, anche le playlist cancellate dopo il backup: non cancella niente."));
                out.group(tr("Backup manuale"), &note, |o| {
                    o.link(tr("Esporta"), Ic::Upload, "", Act::KeyN("backup", 0));
                    o.link(tr("Importa"), Ic::Download, "", Act::KeyN("backup", 1));
                });
                self.cloud_page(&mut out);
            }
            P::Connect => self.build_connect(&mut out),
            P::CloudRestore => self.cloud_restore_page(&mut out),
            P::Info => {
                out.back_title = tr("Info e diagnostica").into();
                out.group("", "", |o| {
                    o.add(B { kind: K::SettingInfo, title: format!("Hybris {}", crate::APP_VERSION), subtitle: tr("Solo audio, nessun account.").into(), flag: true, ..Default::default() });
                    let label = if self.upd.checking { tr("Controllo…") } else { tr("Verifica aggiornamenti") };
                    o.action("", "", label, false, Act::Key("update-check"));
                    if !self.upd.manual_note.is_empty() { o.info(&self.upd.manual_note, ""); }
                });
                out.group(tr("Sorgente audio"), tr("Se YouTube blocca un client si passa da solo al successivo. I client si aggiornano da remoto con un file firmato."), |o| {
                    let src = if self.now.last_source.is_empty() { tr("Nessun brano caricato da YouTube in questa sessione.").to_string() } else { tf!("Ultimo brano da: {}", self.now.last_source) };
                    let chain: Vec<String> = self.repo.current().player_chain().iter().map(|c| c.client_name.clone()).collect();
                    o.info(&src, &format!("{} · {}", tr("Ordine di prova"), tf!("{} › NewPipe", chain.join(" › "))));
                    o.info(tr("Configurazione dei client"), &self.config_origin());
                });
                out.group(tr("Diagnostica"), "", |o| {
                    o.info(tr("Registro"), &diag::data_dir().join("diagnostics.log").display().to_string());
                    o.action("", "", tr("Apri la cartella"), false, Act::Key("open-data-dir"));
                });
                out.group(tr("Licenze"), tr("Hybris è distribuito con la licenza GNU GPL versione 3 o successiva e usa componenti di terze parti, ognuno con la sua licenza."), |o| {
                    o.action("", "", tr("Licenze open source"), false, Act::Key("licenses"));
                });
            }
        }
        out
    }

    fn build_connect(&self, out: &mut Built) {
        out.back_title = tr("Connect").into();
        let r = self.connect_page_rows();
        out.group("", tr("Dal telefono comandi la musica del PC (play, coda, volume, shuffle) e le playlist e i preferiti restano uguali sui due. Solo sulla rete di casa (Wi-Fi o cavo), tutto cifrato. Ogni telefono si abbina una volta con un PIN."), |o| {
            if !r.available {
                o.info(tr("Stato"), tr("Non disponibile: il certificato del PC non si è potuto creare (vedi il registro in Info)."));
                return;
            }
            o.switch(tr("Telefono e PC insieme"), "", r.enabled, "connect-on", "connect-off");
            let state = if !r.enabled {
                tr("Spento (porta chiusa, il PC non si fa vedere in rete)").to_string()
            } else if r.port == 0 {
                tr("Avvio in corso…").to_string()
            } else if r.connected == 1 {
                tf!("In ascolto sulla porta {} · un telefono collegato", r.port)
            } else if r.connected > 0 {
                tf!("In ascolto sulla porta {} · {} collegati", r.port, r.connected)
            } else {
                tf!("In ascolto sulla porta {} · nessun telefono collegato", r.port)
            };
            o.info(tr("Stato"), &state);
            o.info(tr("Nome del PC"), &r.name);
            if r.enabled {
                if let Some(ip) = &r.address {
                    let addr = if r.port == crate::connect::server::PORT { ip.clone() } else { format!("{ip}:{}", r.port) };
                    o.info(tr("Indirizzo del PC"), &tf!("{addr} · da scrivere sul telefono solo se non trova il PC da solo"; addr = addr));
                }
                o.link(tr("Abbina un telefono"), Ic::Add, "", Act::Key("connect-pair"));
            }
        });
        if !r.available { return; }
        out.group(tr("Telefoni abbinati"), "", |o| {
            if r.devices.is_empty() {
                o.info(tr("Nessuno. Gli altri sulla stessa rete non vedono il nome di questo PC e non possono collegarsi senza il PIN."), "");
            }
            for (i, (name, seen)) in r.devices.iter().enumerate() {
                o.action(name, seen, tr("Rimuovi"), true, Act::KeyN("connect-remove", i));
            }
        });
        out.group(tr("Sicurezza"), tr("Il telefono la fissa all'abbinamento: se un altro dispositivo si spaccia per questo PC, il collegamento viene rifiutato."), |o| {
            o.info(tr("Impronta del certificato"), &r.fingerprint);
        });
    }
}

pub(crate) const SHOTS: &[&str] = &[
    "impostazioni", "impostazioni-giu", "qualita", "lingua", "paese", "aspetto", "aspetto-giu", "grafica", "suono", "suono-giu", "preset", "crossfade", "dati", "dati-giu", "privacy", "backup", "backup-giu", "onedrive", "onedrive-attivo", "onedrive-attivo-giu", "ripristina", "ripristina-giu", "connect", "connect-giu", "connect-acceso", "connect-acceso-giu", "avvio", "info", "info-giu", "info-verifica",
];

impl App {
    /// Ogni passo è autonomo anche con HYBRIS_SHOTS_ONLY. Nessuna azione reale sui dispositivi.
    pub(super) fn settings_shot(&mut self, step: &str) {
        use super::actions::Dialog;
        diag::go_offline();
        if self.tab != 3 { self.set_tab(3); }
        self.stack.clear();
        self.upd.manual_note = if step == "info-verifica" { tr("Hai già l'ultima versione.").into() } else { String::new() };
        let name = step.strip_suffix("-giu").unwrap_or(step);
        let page = match name {
            "aspetto" | "grafica" => Some(P::Appearance),
            "suono" | "preset" | "crossfade" => Some(P::Sound),
            "dati" => Some(P::Storage),
            "privacy" => Some(P::Privacy),
            "backup" | "onedrive" | "onedrive-attivo" => {
                if name == "onedrive-attivo" { self.cloud_shots_state(); }
                else { self.cloud.st = Default::default(); }
                Some(P::Backup)
            }
            "ripristina" => { self.restore_shots_state(); Some(P::CloudRestore) }
            "connect" | "connect-acceso" => {
                self.connect.shot_enabled = name == "connect-acceso";
                Some(P::Connect)
            }
            "avvio" => Some(P::Startup),
            "info" | "info-verifica" => Some(P::Info),
            _ => None,
        };
        if let Some(p) = page {
            self.stack.push((super::Page::Settings(p), super::Spot::default()));
        }
        self.render_scrolled(0.0);
        let choice = match name {
            "qualita" => Some(Choice::Quality),
            "lingua" => Some(Choice::Language),
            "paese" => Some(Choice::Country),
            "grafica" => Some(Choice::Graphics),
            "preset" => Some(Choice::Preset),
            "crossfade" => Some(Choice::Crossfade),
            _ => None,
        };
        if let Some(c) = choice { self.open_dialog(Dialog::Choice(c)); }
        if step.ends_with("-giu") || name == "grafica" || name == "onedrive" {
            self.ui.invoke_show_page_row(self.page.data.len().saturating_sub(2) as i32, 0.0);
        }
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn card_edges_follow_the_actual_rows() {
        use CardPart::*;
        for expected in [vec![Single], vec![First, Last], vec![First, Middle, Last]] {
            let mut out = Built::new();
            out.group("Test", "Nota", |o| {
                for _ in &expected { o.info("Titolo", ""); }
            });
            assert_eq!(out.blocks.iter().filter(|b| b.part != None).map(|b| b.part).collect::<Vec<_>>(), expected);
            assert_eq!(out.blocks.len(), out.acts.len());
            assert_eq!(out.blocks.last().unwrap().value, 22.0);
        }
    }

    #[test]
    fn all_settings_destinations_and_values() {
        let mut s = Settings::default();
        s.eq_on = true;
        s.country = "FR".into();
        s.set_quality(AudioQuality::DataSaver);
        let out = main_settings(&s, "bianco", "Online", true, Some("1.0"));
        let links: Vec<_> = out.blocks.iter().zip(&out.acts).filter(|(b, _)| b.kind == K::SettingLink).collect();
        assert_eq!(links.len(), 13);
        assert!(matches!(links[0].1, Act::Key("update-open")));
        for (i, c) in [(1, Choice::Quality), (8, Choice::Language), (9, Choice::Country)] {
            assert!(matches!(links[i].1, Act::Choice(v) if *v == c));
        }
        for (i, p) in [(2, P::Sound), (3, P::Connect), (4, P::Storage), (5, P::Privacy), (6, P::Backup), (7, P::Appearance), (10, P::Startup), (11, P::Info)] {
            assert!(matches!(links[i].1, Act::Open(Target::Settings(v)) if *v == p));
        }
        assert!(matches!(links[12].1, Act::Key("kofi")));
        for (i, value) in [(1, "70 kbps"), (2, "Equalizzatore"), (3, "Online"), (7, "Bianco"), (8, language(i18n::current())), (9, "Francia"), (10, "Acceso"), (12, "Ko-fi")] {
            assert_eq!(links[i].0.meta, value);
        }
        s.eq_on = false;
        s.set_quality(AudioQuality::High);
        let out = main_settings(&s, "scuro", "", false, None);
        assert!(!out.acts.iter().any(|a| matches!(a, Act::Key("update-open"))));
        let value = |t| out.blocks.iter().find(|b| b.title == t).unwrap().meta.as_str();
        assert_eq!((value("Suono"), value("Qualità audio"), value("Avvio")), ("", "Max", "Spento"));
    }

    #[test]
    fn each_sheet_has_one_selection_and_keeps_its_action_indices() {
        let mut s = Settings::default();
        s.language = "bad".into();
        s.country = "XX".into();
        s.eq_gains = vec![0.5; 10];
        for (choice, keys) in [
            (Choice::Quality, vec!["quality-saver", "quality-high"]),
            (Choice::Language, vec!["lang-sys", "lang-it", "lang-en", "lang-fr", "lang-es"]),
            (Choice::Country, vec!["country-auto", "country-IT", "country-US", "country-FR", "country-ES"]),
            (Choice::Graphics, vec!["render-light", "render-gpu"]),
            (Choice::Preset, vec![]), (Choice::Crossfade, vec![]),
        ] {
            let opts = choice.options(&s);
            assert_eq!(opts.rows.len(), opts.acts.len());
            assert_eq!(opts.rows.iter().filter(|b| b.current).count(), 1);
            assert!(opts.rows.iter().all(|b| b.kind == K::Radio && !b.title.is_empty()));
            match choice {
                Choice::Preset => {
                    assert!(opts.rows[0].current && matches!(opts.acts[0], Act::None));
                    assert_eq!(opts.acts.len(), dsp::PRESETS.len() + 1);
                    for (i, a) in opts.acts[1..].iter().enumerate() { assert!(matches!(a, Act::KeyN("eq-preset", n) if *n == i)); }
                }
                Choice::Crossfade => {
                    assert_eq!(opts.acts.len(), dsp::CROSSFADE_STEPS.len());
                    for (i, a) in opts.acts.iter().enumerate() { assert!(matches!(a, Act::KeyN("crossfade", n) if *n == i)); }
                }
                _ => {
                    assert_eq!(opts.acts.len(), keys.len());
                    for (a, k) in opts.acts.iter().zip(keys) { assert!(matches!(a, Act::Key(v) if *v == k)); }
                }
            }
        }
    }

    #[test]
    fn settings_catalogs_have_all_labels() {
        for source in [include_str!("../../../i18n/en.json"), include_str!("../../../i18n/es.json"), include_str!("../../../i18n/fr.json")] {
            let catalog = i18n::parse(source);
            let code = include_str!("settings_ui.rs").split("#[cfg(test)]").next().unwrap();
            for marker in ["tr(\"", "tf!(\""] {
                for tail in code.split(marker).skip(1) {
                    let key = tail.split('"').next().unwrap();
                    assert!(catalog.contains_key(key), "{key}");
                }
            }
            for key in ["Cartella del backup", "Scegli", "Smetti", "Cambia", "Salva ora", "Ripristina", "Come funziona", "Copie giornaliere", "Cosa ripristinare", "Salvataggio automatico", "mai"] {
                assert!(catalog.contains_key(key), "{key}");
            }
            for (_, name, _) in dsp::PRESETS { assert!(catalog.contains_key(name), "{name}"); }
        }
    }

    #[test]
    fn switch_dispatches_only_the_opposite_action() {
        let mut out = Built::new();
        for state in [false, true] {
            out.switch("Test", "", state, "on", "off");
        }
        assert!(matches!(out.acts[..], [Act::Key("on"), Act::Key("off")]));
        assert!(!out.blocks[0].flag && out.blocks[1].flag);
    }
}

// Eseguito dal test isolato di mod.rs, con backend software e cartella vuota.
#[cfg(test)]
pub(super) fn check_settings(app: &mut App, settle: impl Fn()) {
    use slint::ComponentHandle;
    use super::{actions::Dialog, DialogState};
    let ui = app.ui.clone_strong();
    let saved = app.settings.clone();
    app.settings_shot("impostazioni");
    settle();
    ui.set_page_y(-270.0);
    settle();
    let before = app.spot();
    assert!(before.y > 0.0);
    let lang = app.page.acts.iter().position(|a| matches!(a, Act::Choice(Choice::Language))).unwrap();
    app.on_act("page", "button", lang, 0);
    assert!(matches!(app.dialog, Some(Dialog::Choice(Choice::Language))));
    app.on_act("dialog", "pick", 3, 0);
    settle();
    assert!(!ui.global::<DialogState>().get_open());
    assert_eq!(i18n::current(), "fr");
    assert_eq!(app.fixed.data[0].title, "Paramètres");
    assert!(app.spot().y > 0.0);
    app.on_act("page", "button", lang, 0);
    app.on_act("dialog", "pick", 1, 0);
    settle();
    assert_eq!(app.fixed.data[0].title, "Impostazioni");
    let spot = app.spot();
    let sound = app.page.acts.iter().position(|a| matches!(a, Act::Open(Target::Settings(P::Sound)))).unwrap();
    app.on_act("page", "button", sound, 0);
    settle();
    assert_eq!(ui.get_back_title(), "Suono");
    app.back();
    settle();
    let after = app.spot();
    assert_eq!(spot.row, after.row, "{spot:?} -> {after:?}");
    assert!((spot.offset - after.offset).abs() < 3.0, "{spot:?} -> {after:?}");
    // Cambio di pagina dal fondo, con la stessa geometria delle schermate larghe.
    ui.window().set_size(slint::LogicalSize::new(1280.0, 860.0));
    app.np().set_has_current(true);
    app.settings_shot("impostazioni-giu");
    settle();
    assert!(app.spot().y > 0.0);
    app.settings_shot("aspetto");
    settle();
    assert!(app.spot().y.abs() < 1.0, "offset ereditato: {:?}", app.spot());
    ui.set_page_y(-90.);
    settle();
    let before = app.spot();
    let dark = app.page.data.iter().find(|b| b.kind == K::Themes && b.title == tr("Scuri")).unwrap();
    assert_eq!(dark.cards.iter().map(|c| c.title.as_str()).collect::<Vec<_>>(),
        [tr("Vetro"), tr("Scuro"), tr("Indaco"), tr("Prugna")]);
    let theme = app.page.data.iter().position(|b| b.kind == K::Themes).unwrap();
    app.on_act("page", "card", theme, 1);
    settle();
    assert!((app.spot().offset - before.offset).abs() < 3.0);
    app.np().set_has_current(false);
    ui.window().set_size(slint::LogicalSize::new(360.0, 660.0));
    for (step, keys) in [
        ("suono", &["eq-band", "autoeq"][..]),
        ("privacy", &["stats-reset"]),
        ("backup", &["backup:0", "backup:1", "cloud-pick"]),
        ("onedrive-attivo", &["cloud-drive:0", "cloud-drive:1", "cloud-drive:2", "cloud-unlink", "cloud-auto-on"]),
        ("ripristina", &["cloud-copy:0", "cloud-copy:5", "cloud-part:0", "cloud-part:1", "cloud-part:2", "cloud-part:3", "cloud-restore-go"]),
        ("connect", &["connect-on"]),
        ("connect-acceso", &["connect-off", "connect-pair", "connect-remove:0", "connect-remove:1"]),
        ("info", &["update-check", "open-data-dir", "licenses"]),
        ("avvio", &["autostart-on"]),
        ("aspetto", &["follow-system"]),
        ("dati", &["cache", "cache:2"]),
    ] {
        app.settings_shot(step);
        let all: Vec<_> = app.page.acts.iter().filter_map(|a| match a {
            Act::Key(k) => Some(k.to_string()),
            Act::KeyN(k, n) => Some(format!("{k}:{n}")),
            _ => None,
        }).collect();
        for k in keys { assert!(all.iter().any(|a| a == k), "{step} {k}"); }
    }
    // Eventi sul cursore vero con il Bridge intercettato: nessuna modifica al disco.
    use slint::platform::{Key, PointerEventButton, WindowEvent};
    let commits = Rc::new(std::cell::RefCell::new(Vec::new()));
    let record = commits.clone();
    let hit_row = Rc::new(std::cell::Cell::new(-1));
    let row = hit_row.clone();
    ui.global::<super::Bridge>().on_act(move |_, kind, block, sub| {
        row.set(block);
        record.borrow_mut().push((kind.to_string(), sub));
    });
    settle();
    let button = PointerEventButton::Left;
    let pos = |x| slint::LogicalPosition::new(x, 135. + ui.get_title_h());
    ui.window().dispatch_event(WindowEvent::PointerPressed { position: pos(72.), button });
    for x in [41., 38., 120., 320.] {
        ui.window().dispatch_event(WindowEvent::PointerMoved { position: pos(x) });
    }
    assert!(commits.borrow().is_empty(), "modifica prima del rilascio");
    ui.window().dispatch_event(WindowEvent::PointerReleased { position: pos(320.), button });
    assert_eq!(&*commits.borrow(), &[("cache-release".to_string(), 18)]);
    ui.window().dispatch_event(WindowEvent::KeyPressed { text: Key::Home.into() });
    assert_eq!(commits.borrow().len(), 1);
    ui.window().dispatch_event(WindowEvent::KeyReleased { text: Key::Home.into() });
    assert_eq!(commits.borrow()[1], ("cache-release".to_string(), 0));
    // Lasciata la pagina col cursore a fuoco, la tastiera torna all'app: Spazio è play/pausa.
    let press = |text: slint::SharedString| {
        ui.window().dispatch_event(WindowEvent::KeyPressed { text: text.clone() });
        ui.window().dispatch_event(WindowEvent::KeyReleased { text });
    };
    let toggles = Rc::new(std::cell::Cell::new(0));
    let count = toggles.clone();
    app.np().set_has_current(true);
    app.np().on_toggle(move || count.set(count.get() + 1));
    app.set_tab(2);
    settle();
    press(" ".into());
    assert_eq!(toggles.get(), 1, "tastiera muta dopo aver lasciato il cursore della cache");
    // Bande: la seconda freccia arriva anche dopo che la prima ha ridisegnato la pagina.
    app.settings_shot("suono");
    app.np().set_has_current(false);
    settle();
    let bands = || commits.borrow().iter().filter(|(k, _)| k == "band").count();
    for _ in 0..40 {
        if bands() > 0 { break; }
        press(Key::Tab.into());
        press(Key::UpArrow.into());
        settle();
    }
    assert_eq!(bands(), 1, "nessuna banda raggiunta col Tab");
    let eq = app.page.acts.iter().position(|a| matches!(a, Act::Key("eq-band"))).unwrap();
    let step = commits.borrow().last().unwrap().1;
    app.on_act("page", "band", eq, step);
    settle();
    press(Key::UpArrow.into());
    assert_eq!(bands(), 2, "banda senza focus dopo il ridisegno");
    // Lo stesso per i temi: Invio, cambio di tema, di nuovo Invio.
    app.settings_shot("aspetto");
    settle();
    let cards = || commits.borrow().iter().filter(|(k, _)| k == "card").count();
    for _ in 0..40 {
        if cards() > 0 { break; }
        press(Key::Tab.into());
        press(Key::Return.into());
        settle();
    }
    assert_eq!(cards(), 1, "nessun tema raggiunto col Tab");
    let (theme_row, theme_card) = (hit_row.get() as usize, commits.borrow().last().unwrap().1);
    let was = app.settings.theme.clone();
    for card in [theme_card + 1, theme_card] { app.on_act("page", "card", theme_row, card); }
    assert_ne!(app.settings.theme, was, "il tema non è cambiato");
    settle();
    press(Key::Return.into());
    assert_eq!(cards(), 2, "tema senza focus dopo il ridisegno");
    app.settings_shot("suono");
    settle();
    // La rotella scorre la pagina: ovunque passi, nessuna banda cambia.
    for y in (100..640).step_by(20) {
        ui.window().dispatch_event(WindowEvent::PointerScrolled { position: slint::LogicalPosition::new(180., y as f32), delta_x: 0., delta_y: -1. });
    }
    assert_eq!(bands(), 2, "la rotella ha cambiato l'equalizzatore");
    app.settings_shot("lingua");
    settle();
    let ds = ui.global::<DialogState>();
    let index = ds.get_option_index();
    ui.window().dispatch_event(WindowEvent::KeyPressed { text: Key::DownArrow.into() });
    assert_eq!(ds.get_option_index(), (index + 1) % 5);
    ui.window().dispatch_event(WindowEvent::KeyPressed { text: Key::Return.into() });
    assert_eq!(commits.borrow().last().unwrap().0, "pick");
    assert_eq!(hit_row.get(), (index + 1) % 5, "Invio ha scelto un'altra riga");
    let cancelled = Rc::new(std::cell::Cell::new(false));
    let hit = cancelled.clone();
    ds.on_cancelled(move || hit.set(true));
    ui.window().dispatch_event(WindowEvent::KeyPressed { text: Key::Escape.into() });
    assert!(cancelled.get());
    app.close_dialog();
    app.settings_shot("suono");
    settle();
    let norm = app.page.acts.iter().position(|a| matches!(a, Act::Key("norm-on" | "norm-off"))).unwrap();
    let was_on = app.settings.normalize;
    for expected in [!was_on, was_on] {
        app.on_act("page", "button", norm, 0);
        assert_eq!(app.settings.normalize, expected);
    }
    let eq = app.page.acts.iter().position(|a| matches!(a, Act::Key("eq-band"))).unwrap();
    app.on_act("page", "band", eq, 948);
    assert_eq!(app.settings.eq_gains[9], 12.0);
    assert!(app.settings.eq_on);
    app.settings_shot("preset");
    app.on_act("dialog", "pick", 2, 0);
    assert_eq!(app.settings.eq_gains, dsp::PRESETS[1].2);
    app.settings_shot("privacy");
    let reset = app.page.acts.iter().position(|a| matches!(a, Act::Key("stats-reset"))).unwrap();
    app.on_act("page", "button", reset, 0);
    assert!(matches!(app.dialog, Some(Dialog::ResetStats)));
    app.close_dialog();
    app.settings = saved;
    app.apply_theme_now();
    i18n::apply(&app.settings.language);
    app.set_tab(2);
    ui.invoke_focus_keys();
}
