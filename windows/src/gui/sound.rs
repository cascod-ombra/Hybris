//! Impostazioni › Suono: preset dell'equalizzatore e AutoEQ (SoundSettings.kt di
//! Android). AutoEQ si sceglie in una finestra con ricerca che filtra l'elenco delle cuffie
//! mentre scrivi; il profilo scelto va nei cursori dell'equalizzatore.

use super::actions::Dialog;
use super::model::B;
use super::pages::Act;
use super::BlockKind as K;
use super::{spawn, App};
use slint::ComponentHandle;
use crate::autoeq::{self, Entry};
use crate::i18n::tr;

const SHOWN: usize = 40;

/// Stato della finestra AutoEQ.
pub struct AutoEqDialog {
    /// Elenco delle cuffie (None finché arriva).
    pub entries: Option<Vec<Entry>>,
    pub error: Option<String>,
    /// Elenco non scaricato: restano le cuffie incluse nell'app, e lo si dice.
    pub offline: Option<String>,
    /// Cuffie di cui si sta scaricando il profilo.
    pub busy: Option<String>,
}

impl App {
    /// Nome delle cuffie se le bande sono ancora quelle del profilo applicato.
    pub(crate) fn autoeq_applied(&self) -> Option<&str> {
        let s = &self.settings;
        let same = s.autoeq_gains.len() == 10 && s.autoeq_gains.iter().zip(&s.eq_gains).all(|(a, b)| (a - b).abs() < 0.01);
        (same && !s.autoeq_name.is_empty()).then_some(s.autoeq_name.as_str())
    }

    pub(crate) fn open_autoeq(&mut self) {
        self.open_dialog(Dialog::AutoEq(AutoEqDialog { entries: None, error: None, offline: None, busy: None }));
        spawn(&self.net, |n| autoeq::index(&n.http), |app, r| {
            let Some(Dialog::AutoEq(d)) = &mut app.dialog else { return };
            match r {
                Ok(v) => d.entries = Some(v),
                Err(e) => {
                    crate::diag::log(format!("AutoEQ: elenco non scaricato: {e}"));
                    d.entries = Some(autoeq::with_built_in(Vec::new()));
                    d.offline = Some(tr("Elenco delle cuffie non disponibile: controlla la connessione").into());
                }
            }
            app.show_dialog();
        });
    }

    /// Blocchi della finestra; restituisce il titolo.
    pub(crate) fn autoeq_blocks(&self, d: &AutoEqDialog, query: &str, blocks: &mut Vec<B>, acts: &mut Vec<Act>) -> String {
        let note = |s: &str| B { kind: K::Text, subtitle: s.into(), ..Default::default() };
        if let Some(e) = &d.error {
            blocks.push(note(e));
            acts.push(Act::None);
        } else if let Some(all) = &d.entries {
            if query.trim().is_empty() {
                blocks.push(note(d.offline.as_deref().unwrap_or(tr("Scrivi marca e modello, per esempio Sony WH-1000XM4."))));
                acts.push(Act::None);
            } else {
                let shown = autoeq::search(all, query, SHOWN);
                if shown.is_empty() {
                    blocks.push(note(d.offline.as_deref().unwrap_or(tr("Nessun profilo per queste cuffie."))));
                    acts.push(Act::None);
                }
                for (i, e) in shown.iter().enumerate() {
                    let sub = if d.busy.as_deref() == Some(e.name.as_str()) { tr("Scarico il profilo…").to_string() } else { tf!("Misurate da {}", e.source) };
                    blocks.push(B { kind: K::Radio, title: e.name.clone(), subtitle: sub, ..Default::default() });
                    acts.push(Act::KeyN("autoeq-pick", i));
                }
            }
        } else {
            blocks.push(B::titled(K::Loading, ""));
            acts.push(Act::None);
        }
        tr("Le tue cuffie").into()
    }

    pub(crate) fn autoeq_pick(&mut self, i: usize) {
        let Some(Dialog::AutoEq(d)) = &mut self.dialog else { return };
        if d.busy.is_some() {
            return;
        }
        // Le righe sono quelle della ricerca scritta ora (stesso filtro dei blocchi).
        let query = self.ui.global::<super::DialogState>().get_text().to_string();
        let Some(e) = d.entries.as_deref().and_then(|all| autoeq::search(all, &query, SHOWN).get(i).map(|e| (*e).clone())) else { return };
        d.busy = Some(e.name.clone());
        self.show_dialog();
        spawn(&self.net, move |n| (autoeq::bands(&n.http, &e), e), |app, (r, e)| {
            if let Some(Dialog::AutoEq(d)) = &mut app.dialog {
                d.busy = None;
            }
            match r {
                Ok(g) => {
                    crate::diag::log(format!("AutoEQ: {} ({}) {:?}", e.name, e.source, g));
                    app.settings.eq_gains = g.to_vec();
                    app.settings.autoeq_gains = g.to_vec();
                    app.settings.autoeq_name = e.name.clone();
                    app.settings.eq_on = true;
                    app.close_dialog();
                    app.toast(tf!("AutoEQ: {}", e.name));
                    app.apply_fx();
                }
                Err(err) => {
                    crate::diag::log(format!("AutoEQ: profilo di {} non scaricato: {err}", e.name));
                    if let Some(Dialog::AutoEq(d)) = &mut app.dialog {
                        d.error = Some(tr("Profilo non scaricato: controlla la connessione").into());
                    }
                    app.show_dialog();
                }
            }
        });
    }
}
