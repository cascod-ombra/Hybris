//! Operazioni complete (da eseguire fuori dal thread dell'interfaccia): scegliere la cartella,
//! salvare il file di questo PC con la copia del giorno (e pulire quelle vecchie), elencare e
//! leggere le copie di tutti i dispositivi.

use super::file::{self, Decoded, Device, Prefs, VERSIONS_DIR};
use super::folder::{Folder, FolderErr, Item};
use crate::backup::BackupSnapshot;
use crate::timeutil::Date;

/// File più grandi di così non si leggono (un backup vero resta molto sotto).
const MAX_FILE: u64 = 32 * 1024 * 1024;

/// Dove e come salvare: questo dispositivo, il giorno della copia e se pulire le copie vecchie
/// (solo al primo salvataggio riuscito di un giorno).
#[derive(Clone, Debug)]
pub struct Target {
    pub platform: String,
    pub device_id: String,
    pub today: Date,
    pub prune: bool,
}

#[derive(Debug, Default, PartialEq)]
pub struct Uploaded {
    /// Copie giornaliere cancellate perché più vecchie di 30 giorni.
    pub pruned: Vec<String>,
    /// Pulizia non riuscita (il salvataggio resta riuscito; si riprova il giorno dopo).
    pub prune_error: Option<String>,
}

/// Ultima copia, copia del giorno e, se chiesto, pulizia delle copie vecchie di questo dispositivo.
pub fn upload(folder: &Folder, t: &Target, reduced: &BackupSnapshot, device: &Device, prefs: &Prefs) -> Result<Uploaded, FolderErr> {
    let body = file::encode(reduced, device, prefs);
    folder.upload(&file::file_name(&t.platform, &t.device_id), &body)?;
    folder.upload_in(VERSIONS_DIR, &file::version_name(&t.platform, &t.device_id, t.today), &body)?;
    let mut up = Uploaded::default();
    if t.prune {
        match prune(folder, t) {
            Ok(v) => up.pruned = v,
            Err((done, e)) => {
                up.pruned = done;
                up.prune_error = Some(format!("{e:?}"));
            }
        }
    }
    Ok(up)
}

fn prune(folder: &Folder, t: &Target) -> Result<Vec<String>, (Vec<String>, FolderErr)> {
    let names: Vec<String> = folder.list_dir(VERSIONS_DIR).map_err(|e| (Vec::new(), e))?.into_iter().map(|i| i.name).collect();
    let mut done = Vec::new();
    for n in file::to_prune(&names, &t.platform, &t.device_id, t.today) {
        if let Err(e) = folder.delete(&format!("{VERSIONS_DIR}/{n}")) {
            return Err((done, e));
        }
        done.push(n);
    }
    Ok(done)
}

/// Una copia nella cartella: l'ultima di un dispositivo (`day` None) o quella di un giorno.
#[derive(Clone, Debug, PartialEq)]
pub struct CopyInfo {
    /// Percorso nella cartella del backup (`nome` o `versions/nome`).
    pub path: String,
    pub platform: String,
    pub id: String,
    pub day: Option<Date>,
    /// Ultima modifica del file, in millisecondi dal 1970 (0 = sconosciuta).
    pub modified: i64,
}

impl CopyInfo {
    pub fn is_latest(&self) -> bool {
        self.day.is_none()
    }
}

fn latest_copy(i: &Item) -> Option<CopyInfo> {
    if !file::is_backup_name(&i.name) || i.size > MAX_FILE || file::parse_version(&i.name).is_some() {
        return None;
    }
    let core = i.name.strip_prefix(file::PREFIX)?.strip_suffix(".json")?;
    let (platform, id) = core.split_once('-').unwrap_or((core, ""));
    Some(CopyInfo { path: i.name.clone(), platform: platform.into(), id: id.into(), day: None, modified: i.modified })
}

fn day_copy(i: &Item) -> Option<CopyInfo> {
    if i.size > MAX_FILE {
        return None;
    }
    let v = file::parse_version(&i.name)?;
    Some(CopyInfo { path: format!("{VERSIONS_DIR}/{}", i.name), platform: v.platform, id: v.id, day: Some(v.day), modified: i.modified })
}

/// Tutte le copie: prima l'ultima di ogni dispositivo (la più recente per prima), poi quelle
/// giornaliere dal giorno più recente.
pub fn copies(folder: &Folder, with_days: bool) -> Result<Vec<CopyInfo>, FolderErr> {
    let mut latest: Vec<CopyInfo> = folder.list()?.iter().filter_map(latest_copy).collect();
    latest.sort_by(|a, b| b.modified.cmp(&a.modified));
    if with_days {
        let mut days: Vec<CopyInfo> = folder.list_dir(VERSIONS_DIR)?.iter().filter_map(day_copy).collect();
        days.sort_by(|a, b| b.day.cmp(&a.day).then_with(|| b.modified.cmp(&a.modified)));
        latest.extend(days);
    }
    Ok(latest)
}

/// La copia da proporre alla prima scelta della cartella: l'ultima copia più recente di un altro dispositivo.
pub fn first_restore_candidate<'a>(copies: &'a [CopyInfo], own_file: &str) -> Option<&'a CopyInfo> {
    copies.iter().filter(|c| c.is_latest() && c.path != own_file).max_by_key(|c| c.modified)
}

/// Un backup letto (o l'errore di quel file, che non ferma gli altri).
pub struct Fetched {
    pub name: String,
    pub data: Result<Decoded, String>,
}

/// Legge le copie indicate, nell'ordine dato. Cartella sparita ferma tutto.
pub fn fetch(folder: &Folder, paths: &[String]) -> Result<Vec<Fetched>, FolderErr> {
    let mut out = Vec::new();
    for p in paths {
        let data = match folder.download(p) {
            Ok(b) => file::decode(&b),
            Err(e @ FolderErr::Gone(_)) => return Err(e),
            Err(e) => Err(e.message()),
        };
        out.push(Fetched { name: p.clone(), data });
    }
    Ok(out)
}

/// L'ultima copia di tutti i dispositivi, la più recente per prima.
pub fn fetch_all(folder: &Folder) -> Result<Vec<Fetched>, FolderErr> {
    let paths: Vec<String> = copies(folder, false)?.into_iter().map(|c| c.path).collect();
    fetch(folder, &paths)
}
