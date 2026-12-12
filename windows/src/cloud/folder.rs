//! La cartella del backup: una cartella normale di Windows scelta dall'utente. Nessun account e
//! nessun server: se la cartella è sincronizzata da Google Drive, OneDrive, Dropbox o Syncthing, il
//! cloud lo fa quell'app. Il telefono usa la stessa organizzazione (docs/folder-backup.md).

use std::io::Write;
use std::path::{Path, PathBuf};

use crate::i18n::tr;

/// Perché un'operazione sulla cartella non è riuscita.
#[derive(Clone, Debug, PartialEq)]
pub enum FolderErr {
    /// La cartella non c'è più (o non è una cartella): va scelta di nuovo.
    Gone(String),
    Full,
    Io(String),
}

impl FolderErr {
    pub fn message(&self) -> String {
        match self {
            FolderErr::Gone(_) => tr("La cartella del backup non c'è più: sceglila di nuovo.").to_string(),
            FolderErr::Full => tr("Lo spazio nella cartella del backup è finito.").to_string(),
            FolderErr::Io(d) => tf!("Non riesco a scrivere nella cartella del backup ({d}). Riprovo più tardi."; d = d),
        }
    }

    fn from_io(e: &std::io::Error) -> FolderErr {
        // 112 = ERROR_DISK_FULL, 39 = ERROR_HANDLE_DISK_FULL.
        if matches!(e.raw_os_error(), Some(112) | Some(39)) {
            FolderErr::Full
        } else {
            FolderErr::Io(e.to_string())
        }
    }
}

/// Un file della cartella. `modified` in millisecondi dal 1970 (0 se il sistema non lo dice).
#[derive(Clone, Debug, PartialEq)]
pub struct Item {
    pub name: String,
    pub size: u64,
    pub modified: i64,
}

/// Nome senza percorsi né caratteri strani: solo lettere, cifre, `-` e `.`.
pub fn safe_name(name: &str) -> bool {
    !name.is_empty() && !name.starts_with('.') && name.len() <= 100 && name.chars().all(|c| c.is_ascii_alphanumeric() || c == '-' || c == '.')
}

pub struct Folder {
    root: PathBuf,
}

impl Folder {
    pub fn new(root: impl Into<PathBuf>) -> Folder {
        Folder { root: root.into() }
    }

    /// La cartella esiste e si legge. Serve a scegliere: una cartella che non si apre non si ricorda.
    pub fn check(&self) -> Result<(), FolderErr> {
        match std::fs::metadata(&self.root) {
            Ok(m) if m.is_dir() => std::fs::read_dir(&self.root).map(|_| ()).map_err(|e| FolderErr::Gone(e.to_string())),
            Ok(_) => Err(FolderErr::Gone("non è una cartella".into())),
            Err(e) => Err(FolderErr::Gone(e.to_string())),
        }
    }

    /// Percorso di un file: `nome` oppure `cartella/nome`, tutti e due sicuri.
    fn path_of(&self, path: &str) -> Result<PathBuf, FolderErr> {
        let mut parts = path.split('/');
        let (a, b) = (parts.next().unwrap_or(""), parts.next());
        if parts.next().is_some() || !safe_name(a) || b.is_some_and(|b| !safe_name(b)) {
            return Err(FolderErr::Io("nome non valido".into()));
        }
        Ok(match b {
            Some(b) => self.root.join(a).join(b),
            None => self.root.join(a),
        })
    }

    fn read_items(&self, dir: &Path) -> Result<Vec<Item>, FolderErr> {
        let rd = match std::fs::read_dir(dir) {
            Ok(r) => r,
            Err(e) if e.kind() == std::io::ErrorKind::NotFound && dir != self.root => return Ok(Vec::new()),
            Err(e) if dir == self.root => return Err(FolderErr::Gone(e.to_string())),
            Err(e) => return Err(FolderErr::from_io(&e)),
        };
        let mut out = Vec::new();
        for entry in rd {
            let entry = entry.map_err(|e| FolderErr::from_io(&e))?;
            let Ok(meta) = entry.metadata() else { continue };
            if !meta.is_file() {
                continue;
            }
            let Ok(name) = entry.file_name().into_string() else { continue };
            let modified = meta
                .modified()
                .ok()
                .and_then(|t| t.duration_since(std::time::UNIX_EPOCH).ok())
                .map(|d| d.as_millis() as i64)
                .unwrap_or(0);
            out.push(Item { name, size: meta.len(), modified });
        }
        Ok(out)
    }

    /// File della cartella del backup (le sottocartelle no).
    pub fn list(&self) -> Result<Vec<Item>, FolderErr> {
        self.read_items(&self.root)
    }

    /// File di una sottocartella; una che non c'è = nessun file.
    pub fn list_dir(&self, dir: &str) -> Result<Vec<Item>, FolderErr> {
        if !safe_name(dir) {
            return Err(FolderErr::Io("nome non valido".into()));
        }
        self.read_items(&self.root.join(dir))
    }

    /// Scrive un file nella cartella del backup. Prima in un file temporaneo e poi lo rinomina,
    /// così un'app di sincronizzazione non vede mai un file a metà.
    pub fn upload(&self, name: &str, body: &[u8]) -> Result<(), FolderErr> {
        let path = self.path_of(name)?;
        self.write(&path, body)
    }

    /// Come [upload], dentro la sottocartella `dir` (creata se manca).
    pub fn upload_in(&self, dir: &str, name: &str, body: &[u8]) -> Result<(), FolderErr> {
        let path = self.path_of(&format!("{dir}/{name}"))?;
        std::fs::create_dir_all(path.parent().unwrap_or(&self.root)).map_err(|e| FolderErr::from_io(&e))?;
        self.write(&path, body)
    }

    fn write(&self, path: &Path, body: &[u8]) -> Result<(), FolderErr> {
        self.check()?;
        let tmp = path.with_extension("json.tmp");
        let r = std::fs::File::create(&tmp)
            .and_then(|mut f| f.write_all(body).and_then(|_| f.sync_all()))
            .and_then(|_| std::fs::rename(&tmp, path));
        if let Err(e) = r {
            let _ = std::fs::remove_file(&tmp);
            return Err(FolderErr::from_io(&e));
        }
        Ok(())
    }

    /// Legge un file: `nome` oppure `versions/nome`.
    pub fn download(&self, path: &str) -> Result<Vec<u8>, FolderErr> {
        let p = self.path_of(path)?;
        std::fs::read(&p).map_err(|e| FolderErr::from_io(&e))
    }

    /// Cancella un file; se non c'è già più va bene lo stesso.
    pub fn delete(&self, path: &str) -> Result<(), FolderErr> {
        let p = self.path_of(path)?;
        match std::fs::remove_file(&p) {
            Ok(()) => Ok(()),
            Err(e) if e.kind() == std::io::ErrorKind::NotFound => Ok(()),
            Err(e) => Err(FolderErr::from_io(&e)),
        }
    }
}
