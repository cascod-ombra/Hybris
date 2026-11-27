//! Cancello del brano successivo (NextTrackGate.kt): l'URL di un brano che non è quello in
//! riproduzione si risolve solo negli ultimi 15 secondi del brano corrente, mai prima. Così se
//! salti prima non si è sprecata un'estrazione (e una richiesta a YouTube).

/// Finestra prima della fine in cui si risolve il brano successivo (PREFETCH_WINDOW_MS).
pub const PREFETCH_WINDOW_MS: u64 = 15_000;

/// Vero quando mancano al massimo 15 s alla fine. Durata ignota (0): mai.
pub fn prefetch_due(position_ms: u64, duration_ms: u64) -> bool {
    duration_ms > 0 && duration_ms.saturating_sub(position_ms) <= PREFETCH_WINDOW_MS
}

#[derive(Debug, Default)]
pub struct NextTrackGate {
    current: Option<String>,
    allowed_next: Option<String>,
}

impl NextTrackGate {
    /// Nuovo brano corrente: il cancello per i successivi si richiude.
    pub fn on_current(&mut self, id: Option<&str>) {
        self.current = id.map(str::to_string);
        self.allowed_next = None;
    }

    /// Negli ultimi 15 s: il brano `id` può essere risolto.
    pub fn open_next(&mut self, id: &str) {
        self.allowed_next = Some(id.to_string());
    }

    /// Più severo di Android: senza brano corrente non si risolve nulla.
    pub fn may_resolve(&self, id: &str) -> bool {
        self.current.as_deref() == Some(id) || self.allowed_next.as_deref() == Some(id)
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    #[test]
    fn window_is_last_15_seconds() {
        assert!(!prefetch_due(0, 200_000));
        assert!(!prefetch_due(184_999, 200_000));
        assert!(prefetch_due(185_000, 200_000));
        assert!(prefetch_due(199_999, 200_000));
        // Oltre la fine (posizione stimata in eccesso) resta aperto.
        assert!(prefetch_due(250_000, 200_000));
        // Durata ignota: mai.
        assert!(!prefetch_due(0, 0));
        assert!(!prefetch_due(10_000, 0));
        // Brano più corto della finestra: subito.
        assert!(prefetch_due(0, 10_000));
    }

    #[test]
    fn gate_only_current_or_opened_next() {
        let mut g = NextTrackGate::default();
        assert!(!g.may_resolve("a"));
        g.on_current(Some("a"));
        assert!(g.may_resolve("a"));
        assert!(!g.may_resolve("b"));
        g.open_next("b");
        assert!(g.may_resolve("b"));
        assert!(!g.may_resolve("c"));
        // Cambio brano: il successivo aperto prima si richiude.
        g.on_current(Some("c"));
        assert!(!g.may_resolve("b"));
        assert!(!g.may_resolve("a"));
        assert!(g.may_resolve("c"));
        g.on_current(None);
        assert!(!g.may_resolve("c"));
    }
}
