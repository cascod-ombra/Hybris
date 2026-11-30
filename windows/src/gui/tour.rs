//! Giro di prova (HYBRIS_TOUR=1): la finestra, visibile, passa da sola per Home, Cerca, le 18
//! categorie con i loro Mix, ogni playlist della libreria e le Tendenze, poi suona tre brani a
//! volume zero e chiude. Ogni passo scrive "TOUR …" nel diagnostics.log, i problemi
//! "TOUR PROBLEMA …": serve per misurare la memoria sempre sulle stesse azioni.
//! Da usare su una copia dei dati (APPDATA e LOCALAPPDATA puntati altrove): gli ascolti contano.

use std::cell::Cell;
use std::rc::Rc;
use std::time::Duration;

use super::browse::CATEGORIES;
use super::pages::{self, Target};
use super::{App, AppWindow, NowPlaying, with_app};
use crate::audio::{Cmd, PlayState};
use crate::diag;
use slint::ComponentHandle;

/// Secondi di attesa dopo l'azione, e l'azione.
type Step = (u64, Box<dyn Fn(&mut App)>);

thread_local! {
    static PROBLEMS: Cell<usize> = const { Cell::new(0) };
}

fn problem(msg: String) {
    PROBLEMS.with(|p| p.set(p.get() + 1));
    diag::log(format!("TOUR PROBLEMA {msg}"));
}

fn step(wait: u64, f: impl Fn(&mut App) + 'static) -> Step {
    (wait, Box::new(f))
}

/// Le playlist delle categorie: quante sono arrivate, e quelle vuote o mancanti.
fn check_categories(app: &App, final_check: bool) -> usize {
    let mut ok = 0;
    for c in &CATEGORIES {
        for (id, name) in &c.playlists {
            match app.yt_lists.get(*id) {
                Some(p) if !p.tracks.is_empty() => ok += 1,
                Some(_) => {
                    if final_check {
                        problem(format!("playlist \"{name}\" ({}) vuota", c.title));
                    }
                }
                None => {
                    if final_check {
                        problem(format!("playlist \"{name}\" ({}) non caricata", c.title));
                    }
                }
            }
        }
    }
    ok
}

fn check_status(app: &App, what: &str) {
    let s = app.player.status();
    diag::log(format!(
        "TOUR {what}: {:?} {} a {} ms su {} ms, {} {} kbps, scaricati {}/{} byte",
        s.state, s.video_id, s.position_ms, s.duration_ms, s.codec, s.kbps, s.downloaded.0, s.downloaded.1
    ));
    if s.state != PlayState::Playing || s.position_ms == 0 {
        problem(format!("{what}: il brano non suona ({:?}, {} ms)", s.state, s.position_ms));
    }
}

pub fn start(ui: &AppWindow) {
    // HYBRIS_TOUR=mix: solo i Mix di tutte le categorie, dopo che i profili sono stati letti.
    if std::env::var("HYBRIS_TOUR").as_deref() == Ok("mix") {
        let steps: Vec<Step> = vec![
            step(45, |_| diag::log("TOUR home")),
            step(150, |app| {
                let (home, profiles) = app.mix_counts();
                diag::log(format!("TOUR mix: {home} nella Home, {profiles} categorie con profilo"));
                app.mix_report(0);
            }),
            step(0, |_| {
                diag::log(format!("TOUR fine: {} problemi", PROBLEMS.with(Cell::get)));
                let _ = slint::quit_event_loop();
            }),
        ];
        run(Rc::new(steps), 0);
        return;
    }
    let mut steps: Vec<Step> = vec![step(8, |_| diag::log("TOUR home")), step(5, |app| {
        diag::log("TOUR cerca");
        app.set_tab(1);
    })];
    for c in &CATEGORIES {
        steps.push(step(5, move |app| {
            diag::log(format!("TOUR categoria {}", c.key));
            app.open_target(Target::Category { key: c.key.into(), title: c.title.into() });
        }));
        steps.push(step(0, move |app| {
            let n = c.playlists.iter().filter(|(id, _)| app.yt_lists.get(*id).is_some_and(|p| !p.tracks.is_empty())).count();
            diag::log(format!("TOUR categoria {}: {n}/4 playlist", c.key));
            app.back();
        }));
    }
    steps.push(step(3, |app| {
        diag::log("TOUR libreria");
        app.set_tab(2);
    }));
    let uids: Vec<(String, String, usize)> = with_lib_playlists();
    for (uid, name, count) in uids {
        steps.push(step(2, move |app| {
            app.open_target(Target::Local(uid.clone()));
            let got = app.lib.playlist_tracks(&uid).len();
            diag::log(format!("TOUR playlist \"{name}\": {got}/{count} brani"));
            if got != count {
                problem(format!("playlist \"{name}\": {got} brani su {count}"));
            }
        }));
        steps.push(step(0, |app| app.back()));
    }
    for (id, title, _) in pages::trends_country().1.iter().chain(pages::TRENDS_GLOBAL.iter()) {
        steps.push(step(4, move |app| {
            app.set_tab(0);
            app.open_target(Target::YtList { id: (*id).into(), title: (*title).into() });
        }));
        steps.push(step(0, move |app| {
            match app.yt_lists.get(*id) {
                Some(p) if !p.tracks.is_empty() => diag::log(format!("TOUR tendenza \"{title}\": {} brani", p.tracks.len())),
                _ => problem(format!("tendenza \"{title}\" non caricata")),
            }
            app.back();
        }));
    }
    // Mix per te: quanti ne mostra la Home, poi quello del Pop suona davvero.
    steps.push(step(15, |app| {
        let (home, profiles) = app.mix_counts();
        diag::log(format!("TOUR mix: {home} nella Home, {profiles} categorie con profilo"));
        if profiles == 0 {
            problem("nessun profilo di categoria per i Mix".into());
        }
        app.player.send(Cmd::Volume(0.0));
        app.play_mix("pop");
    }));
    steps.push(step(0, |app| {
        let q = app.player.queue();
        diag::log(format!("TOUR mix pop: {} brani in coda, sorgente \"{}\"", q.items.len(), q.source));
        if q.items.len() < 10 || !q.source.starts_with("Mix") {
            problem(format!("il Mix del Pop non è partito ({} brani, \"{}\")", q.items.len(), q.source));
        }
        check_status(app, "mix pop");
    }));
    // I Mix di tutte le categorie, uno alla volta, scritti nel log per controllarne il genere.
    steps.push(step(90, |app| {
        diag::log("TOUR mix: preparo quelli di tutte le categorie");
        app.mix_report(0);
    }));
    // Tre brani a volume zero: download, decodifica e uscita audio come sempre.
    steps.push(step(25, |app| {
        app.player.send(Cmd::Volume(0.0));
        let recent = app.lib.recent(5);
        if recent.is_empty() {
            problem("nessun brano ascoltato di recente da suonare".into());
            return;
        }
        diag::log("TOUR suono");
        app.play_tracks(&recent, 0, "Prova", false, false);
    }));
    steps.push(step(6, |app| {
        check_status(app, "brano 1");
        app.ui.set_show_full(true);
        app.ui.invoke_player_opened(true);
        app.ui.global::<NowPlaying>().invoke_lyrics_toggled();
    }));
    steps.push(step(25, |app| {
        let state = app.np().get_lyrics_state();
        diag::log(format!("TOUR testo: stato {state}"));
        if state == 0 || state == 5 {
            problem(format!("testo non arrivato (stato {state})"));
        }
        app.ui.global::<NowPlaying>().invoke_lyrics_toggled();
        app.skip(Cmd::Next);
    }));
    steps.push(step(25, |app| {
        check_status(app, "brano 2");
        app.skip(Cmd::Next);
    }));
    steps.push(step(3, |app| {
        check_status(app, "brano 3");
        app.ui.set_show_full(false);
        app.ui.invoke_player_opened(false);
        app.demo("lucio dalla".into());
    }));
    steps.push(step(4, |app| {
        diag::log("TOUR impostazioni");
        app.set_tab(3);
    }));
    steps.push(step(30, |app| {
        diag::log("TOUR riposo");
        app.set_tab(0);
    }));
    steps.push(step(0, |app| {
        let ok = check_categories(app, true);
        diag::log(format!("TOUR playlist delle categorie: {ok}/{}", CATEGORIES.len() * 4));
        diag::log(format!("TOUR fine: {} problemi", PROBLEMS.with(Cell::get)));
        let _ = slint::quit_event_loop();
    }));
    let _ = ui;
    run(Rc::new(steps), 0);
}

fn with_lib_playlists() -> Vec<(String, String, usize)> {
    let out = Rc::new(std::cell::RefCell::new(Vec::new()));
    let o = out.clone();
    with_app(move |app| *o.borrow_mut() = app.lib.playlists().into_iter().map(|p| (p.uid, p.name, p.count)).collect());
    out.take()
}

fn run(steps: Rc<Vec<Step>>, i: usize) {
    let Some((wait, _)) = steps.get(i) else { return };
    let wait = *wait;
    let s = steps.clone();
    with_app(move |app| (s[i].1)(app));
    slint::Timer::single_shot(Duration::from_secs(wait), move || run(steps, i + 1));
}
