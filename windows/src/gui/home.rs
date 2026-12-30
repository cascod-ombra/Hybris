//! Le chiavi sono condivise con Android e non dipendono dalla lingua o dal paese scelto.
use super::{App, pages};
use crate::i18n::tr;

pub const SHORTCUTS: &str = "shortcuts";
pub const WRAPPED: &str = "wrapped";
pub const RECENT: &str = "recent";
pub const MIXES: &str = "mixes";
pub const UPCOMING: &str = "upcoming";
pub const RELEASES: &str = "releases";
pub const LOCAL: &str = "trendsLocal";
pub const GLOBAL: &str = "trendsGlobal";
pub const PLAYLISTS: &str = "playlists";

pub fn sections() -> [(&'static str, &'static str); 9] {
    [
        (SHORTCUTS, tr("Scorciatoie playlist")),
        (WRAPPED, tr("Il tuo Wrapped settimanale")),
        (RECENT, tr("Ascoltati di recente")),
        (MIXES, tr("Mix per te")),
        (UPCOMING, tr("In arrivo")),
        (RELEASES, tr("Nuove uscite per te")),
        (LOCAL, tr(pages::trends_country().0)),
        (GLOBAL, tr("Tendenze nel mondo")),
        (PLAYLISTS, tr("Le tue playlist")),
    ]
}

impl App {
    pub(super) fn home_shows(&self, id: &str) -> bool {
        !self.settings.hidden_home_sections.contains(id) && match id {
            WRAPPED => self.home_filter == 0,
            RECENT | UPCOMING | RELEASES => self.home_filter != 1,
            _ => self.home_filter != 2,
        }
    }

    pub(super) fn home_needs_releases(&self) -> bool {
        self.home_shows(UPCOMING) || self.home_shows(RELEASES)
    }

    pub(super) fn home_trends(&self) -> Vec<(&'static str, &'static str, &'static [pages::Trend])> {
        let (country, local) = pages::trends_country();
        [(LOCAL, tr(country), local), (GLOBAL, tr("Tendenze nel mondo"), pages::TRENDS_GLOBAL)]
            .into_iter().filter(|(id, _, _)| self.home_shows(id)).collect()
    }
}

/// Nel renderer in memoria di detail_actions_and_shots_are_isolated, con una playlist di prova.
#[cfg(test)]
pub(super) fn check_home_sections(app: &mut App) {
    use super::{Act, BlockKind as K};
    app.settings_shot("aspetto");
    let rows: Vec<_> = app.page.acts.iter().enumerate().filter_map(|(i, a)| {
        matches!(a, Act::KeyN("home-section", _)).then_some(i)
    }).collect();
    assert_eq!(rows.len(), sections().len());
    for (&row, (id, title)) in rows.iter().zip(sections()) {
        assert_eq!(app.page.data[row].title, title);
        assert!(app.page.data[row].flag);
        app.on_act("page", "button", row, 0);
        assert!(!app.page.data[row].flag && app.settings.hidden_home_sections.contains(id));
    }
    app.set_tab(0);
    assert!(!app.home_needs_releases() && app.home_trends().is_empty());
    assert!(app.home_requests.values().all(|v| !v.load(std::sync::atomic::Ordering::Relaxed)));
    let blocks = app.build().blocks;
    assert_eq!(blocks.iter().map(|b| b.kind).collect::<Vec<_>>(), [K::Logo, K::Empty]);
    assert_eq!(blocks[1].title, tr("Nessuna sezione da mostrare"));
    app.settings_shot("aspetto");
    app.on_act("page", "button", *rows.last().unwrap(), 0);
    app.set_tab(0);
    assert_eq!(app.build().blocks[2].cards[0].title, "Test");
    app.settings.hidden_home_sections.remove(GLOBAL);
    assert_eq!(app.home_trends().len(), 1);
    assert_eq!(app.home_trends()[0].0, GLOBAL);
    app.arrival_shot("arrivo-home");
    for id in [UPCOMING, RELEASES] {
        app.settings.hidden_home_sections.remove(id);
        assert!(app.home_needs_releases());
        let blocks = app.build().blocks;
        for (key, title) in sections().into_iter().filter(|(k, _)| matches!(*k, UPCOMING | RELEASES)) {
            assert_eq!(blocks.iter().any(|b| b.title == title), id == key);
        }
        app.settings.hidden_home_sections.insert(id.into());
    }
    app.lib.set_following("UCshot", "Artista di prova", "", false);
    app.rel.forget("UCshot");
    app.settings.hidden_home_sections.clear();
    app.home_loads();
    app.set_tab(2);
}
