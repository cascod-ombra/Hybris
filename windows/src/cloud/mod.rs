//! Backup in una cartella a scelta.
//!
//! - Cartella: una cartella normale di Windows scelta dall'utente. Nessun account e nessun
//!   server: se la cartella è sincronizzata da Google Drive, OneDrive, Dropbox o Syncthing, il
//!   cloud lo fa quell'app. Vedi folder.rs.
//! - File: un sottoinsieme del backup manuale (playlist, ordine dei brani, preferiti, ascolti e
//!   impostazioni principali), un file per dispositivo più una copia al giorno. Il ripristino usa
//!   lo stesso piano del backup manuale: aggiunge e basta. Vedi file.rs.

pub mod file;
pub mod folder;
pub mod ops;
pub mod state;
#[cfg(test)]
mod tests;

pub fn now_ms() -> i64 {
    std::time::SystemTime::now().duration_since(std::time::UNIX_EPOCH).map(|d| d.as_millis() as i64).unwrap_or(0)
}
