//! Aggiornamento dall'app: legge le GitHub Releases del repository pubblico (senza token),
//! sceglie la versione Windows più nuova di quella in uso, scarica l'EXE, ne controlla lo SHA-256
//! con il `digest` che GitHub dà per ogni file e sostituisce l'eseguibile, poi riavvia Hybris.
//!
//! Contratto delle release (vale anche per Android):
//! - tag `windows-<maggiore>.<minore>-alpha` (es. windows-0.06-alpha), pubblicata come pre-release;
//! - fra i file, l'EXE nudo `Hybris-<ver>.exe` (lo zip di sempre può restare accanto);
//! - nel testo, facoltativa, la riga nascosta `<!-- hybris-update: importante -->`: la versione
//!   si propone appena si apre l'app. Senza, compare solo "Installa nuova versione" in Impostazioni.

use std::io::{Read, Write};
use std::path::{Path, PathBuf};

use sha2::{Digest, Sha256};
use crate::i18n::tr;

pub const RELEASES_URL: &str = "https://api.github.com/repos/cascod-ombra/Hybris/releases?per_page=30";
const TAG_PREFIX: &str = "windows-";
/// Oltre questa misura un EXE di Hybris non ha senso (oggi è 24 MB).
const MAX_EXE: u64 = 200 * 1024 * 1024;

#[derive(Clone, Debug, PartialEq)]
pub struct Asset {
    pub name: String,
    pub url: String,
    pub size: u64,
    /// SHA-256 in esadecimale minuscolo (dal campo `digest` di GitHub).
    pub sha256: String,
}

#[derive(Clone, Debug, PartialEq)]
pub struct Update {
    /// Come la mostra l'app: "0.06(alpha)".
    pub version: String,
    pub key: (u32, u32, u32),
    pub important: bool,
    /// Note della release senza la riga nascosta.
    pub notes: String,
    pub page: String,
    /// L'EXE da installare; senza (release vecchie, solo zip) si apre la pagina della release.
    pub exe: Option<Asset>,
}

/// "0.05(alpha)", "0.05" o "windows-0.05-alpha" → (0, 5, 0). Il minore è un numero: "0.10" →
/// (0, 10, 0). Anche a tre numeri come Android 1.32.1: "0.12.1" → (0, 12, 1) (prima "12.1" non
/// si leggeva e la release veniva saltata senza dirlo).
pub fn version_key(s: &str) -> Option<(u32, u32, u32)> {
    let s = s.strip_prefix(TAG_PREFIX).unwrap_or(s);
    let end = s.find(|c: char| !(c.is_ascii_digit() || c == '.')).unwrap_or(s.len());
    let parts: Vec<&str> = s[..end].split('.').collect();
    if !(2..=3).contains(&parts.len()) {
        return None;
    }
    let patch = match parts.get(2) {
        Some(p) => p.parse().ok()?,
        None => 0,
    };
    Some((parts[0].parse().ok()?, parts[1].parse().ok()?, patch))
}

/// Il marcatore nascosto dice "importante"?
fn important(body: &str) -> bool {
    body.lines().any(|l| {
        let l = l.trim().to_ascii_lowercase();
        l.starts_with("<!--") && l.contains("hybris-update") && l.contains("importante")
    })
}

/// Note leggibili: senza commenti HTML, senza "#" dei titoli e "**" del grassetto.
pub fn plain_notes(body: &str) -> String {
    let mut out = Vec::new();
    for line in body.lines() {
        let t = line.trim_end();
        if t.trim_start().starts_with("<!--") {
            continue;
        }
        let t = t.trim_start_matches('#').trim_start();
        out.push(t.replace("**", "").replace('`', ""));
    }
    while out.last().is_some_and(|l| l.trim().is_empty()) {
        out.pop();
    }
    while out.first().is_some_and(|l| l.trim().is_empty()) {
        out.remove(0);
    }
    out.join("\n")
}

/// La release Windows più nuova di `current` (None se non ce n'è). Ignora bozze, tag di
/// Android, versioni illeggibili e, per l'EXE, file senza SHA-256 o di misura strana.
pub fn pick(json: &str, current: (u32, u32, u32)) -> Result<Option<Update>, String> {
    let v: serde_json::Value = serde_json::from_str(json).map_err(|e| tf!("risposta non valida: {e}"; e = e))?;
    let list = v.as_array().ok_or(tr("risposta non valida: non è un elenco"))?;
    let mut best: Option<Update> = None;
    for r in list {
        if r["draft"].as_bool() == Some(true) {
            continue;
        }
        let tag = r["tag_name"].as_str().unwrap_or_default();
        if !tag.starts_with(TAG_PREFIX) {
            continue;
        }
        let Some(key) = version_key(tag) else { continue };
        if key <= current || best.as_ref().is_some_and(|b| key <= b.key) {
            continue;
        }
        let exe = r["assets"].as_array().into_iter().flatten().find_map(|a| {
            let name = a["name"].as_str()?;
            let size = a["size"].as_u64()?;
            let sha = a["digest"].as_str()?.strip_prefix("sha256:")?.to_ascii_lowercase();
            let ok = name.to_ascii_lowercase().ends_with(".exe")
                && (1..=MAX_EXE).contains(&size)
                && sha.len() == 64
                && sha.bytes().all(|b| b.is_ascii_hexdigit());
            ok.then(|| Asset { name: name.to_string(), url: a["browser_download_url"].as_str().unwrap_or_default().to_string(), size, sha256: sha })
        });
        let body = r["body"].as_str().unwrap_or_default();
        let shown = tag.strip_prefix(TAG_PREFIX).unwrap_or(tag);
        let version = match shown.split_once('-') {
            Some((n, label)) => format!("{n}({label})"),
            None => shown.to_string(),
        };
        best = Some(Update {
            version,
            key,
            important: important(body),
            notes: plain_notes(body),
            page: r["html_url"].as_str().unwrap_or_default().to_string(),
            exe: exe.filter(|a| a.url.starts_with("https://")),
        });
    }
    Ok(best)
}

/// Versione in uso. Nelle build di debug HYBRIS_UPDATE_FAKE_VERSION la abbassa, per provare.
pub fn current_version() -> String {
    #[cfg(debug_assertions)]
    if let Ok(v) = std::env::var("HYBRIS_UPDATE_FAKE_VERSION") {
        return v;
    }
    crate::APP_VERSION.to_string()
}

/// Il controllo automatico: sempre nelle build release, nelle debug solo per le prove.
pub fn auto_check_enabled() -> bool {
    !cfg!(debug_assertions) || std::env::var_os("HYBRIS_UPDATE_FAKE_VERSION").is_some()
}

/// Chiede le release a GitHub. Gli errori (offline, limite di richieste) tornano come testo breve.
pub fn check(http: &ureq::Agent) -> Result<Option<Update>, String> {
    let current = version_key(&current_version()).ok_or(tr("versione dell'app illeggibile"))?;
    let mut r = http
        .get(RELEASES_URL)
        .header("Accept", "application/vnd.github+json")
        .header("X-GitHub-Api-Version", "2022-11-28")
        .header("User-Agent", &format!("Hybris-Windows/{}", crate::APP_VERSION))
        .call()
        .map_err(|e| format!("rete: {e}"))?;
    let status = r.status().as_u16();
    if status != 200 {
        return Err(tf!("GitHub ha risposto {status}"; status = status));
    }
    let body = r.body_mut().with_config().limit(4 * 1024 * 1024).read_to_string().map_err(|e| format!("lettura: {e}"))?;
    pick(&body, current)
}

pub fn sha256_hex(bytes: &[u8]) -> String {
    Sha256::digest(bytes).iter().map(|b| format!("{b:02x}")).collect()
}

/// Scarica l'EXE in `dir` (prima ".part", rinominato solo se lo SHA-256 torna).
/// `progress(letti, totale)` si chiama ogni ~256 KB; `cancel` acceso interrompe e cancella.
pub fn download(http: &ureq::Agent, a: &Asset, dir: &Path, cancel: &std::sync::atomic::AtomicBool, progress: impl Fn(u64, u64)) -> Result<PathBuf, String> {
    std::fs::create_dir_all(dir).map_err(|e| format!("cartella: {e}"))?;
    let safe: String = a.name.chars().map(|c| if c.is_ascii_alphanumeric() || ".-_()".contains(c) { c } else { '_' }).collect();
    let dest = dir.join(&safe);
    let part = dir.join(format!("{safe}.part"));
    // L'agente condiviso chiude ogni richiesta dopo 20 s: qui sono 24 MB, con una rete lenta
    // servono minuti. Resta un tetto di 15 minuti; prima si può sempre annullare.
    let mut r = http
        .get(&a.url)
        .header("User-Agent", &format!("Hybris-Windows/{}", crate::APP_VERSION))
        .config()
        .timeout_global(None)
        .timeout_recv_response(Some(std::time::Duration::from_secs(30)))
        .timeout_recv_body(Some(std::time::Duration::from_secs(15 * 60)))
        .build()
        .call()
        .map_err(|e| format!("rete: {e}"))?;
    if !r.status().is_success() {
        return Err(format!("download: HTTP {}", r.status().as_u16()));
    }
    let mut reader = r.body_mut().with_config().limit(MAX_EXE).reader();
    let mut file = std::fs::File::create(&part).map_err(|e| format!("file: {e}"))?;
    let mut hash = Sha256::new();
    let (mut got, mut last) = (0u64, 0u64);
    let mut buf = vec![0u8; 64 * 1024];
    loop {
        if cancel.load(std::sync::atomic::Ordering::Relaxed) {
            drop(file);
            let _ = std::fs::remove_file(&part);
            return Err("annullato".into());
        }
        let n = match reader.read(&mut buf) {
            Ok(n) => n,
            Err(e) => {
                drop(file);
                let _ = std::fs::remove_file(&part);
                return Err(tf!("download interrotto: {e}"; e = e));
            }
        };
        if n == 0 {
            break;
        }
        hash.update(&buf[..n]);
        if let Err(e) = file.write_all(&buf[..n]) {
            drop(file);
            let _ = std::fs::remove_file(&part);
            return Err(format!("scrittura: {e}"));
        }
        got += n as u64;
        if got - last >= 256 * 1024 {
            last = got;
            progress(got, a.size);
        }
    }
    drop(file);
    progress(got, a.size);
    let sha: String = hash.finalize().iter().map(|b| format!("{b:02x}")).collect();
    if got != a.size || sha != a.sha256 {
        let _ = std::fs::remove_file(&part);
        return Err(if got != a.size { tf!("file incompleto ({got} di {} byte)", a.size; got = got) } else { tr("il file scaricato non corrisponde (SHA-256 diverso): scartato").into() });
    }
    let _ = std::fs::remove_file(&dest);
    std::fs::rename(&part, &dest).map_err(|e| format!("rinomina: {e}"))?;
    Ok(dest)
}

/// Mette `new_exe` al posto di `current` (lo stesso percorso: collegamenti e barra delle
/// applicazioni continuano a funzionare). Quello in uso diventa "<nome>.old" (Windows permette
/// di rinominare un EXE aperto). Se la copia non riesce si rimette tutto com'era.
pub fn replace_exe(current: &Path, new_exe: &Path) -> Result<PathBuf, String> {
    let old = old_path(current);
    let _ = std::fs::remove_file(&old);
    std::fs::rename(current, &old).map_err(|e| tf!("non posso spostare l'EXE in uso ({e}); la cartella è scrivibile?"; e = e))?;
    if let Err(e) = std::fs::copy(new_exe, current) {
        let _ = std::fs::remove_file(current);
        let _ = std::fs::rename(&old, current);
        return Err(tf!("copia del nuovo EXE non riuscita: {e}"; e = e));
    }
    Ok(old)
}

pub fn old_path(exe: &Path) -> PathBuf {
    let mut s = exe.as_os_str().to_owned();
    s.push(".old");
    PathBuf::from(s)
}

/// Avvia la nuova versione appena questo processo è finito (così il controllo dell'istanza unica
/// non la chiude) e cancella l'EXE vecchio. Lo fa PowerShell, nascosto: funziona con qualunque
/// versione nuova, anche una che non sa niente di questo meccanismo.
pub fn relaunch_after_exit(exe: &Path, old: &Path) -> Result<(), String> {
    use std::os::windows::process::CommandExt;
    const CREATE_NO_WINDOW: u32 = 0x0800_0000;
    let q = |p: &Path| p.display().to_string().replace('\'', "''");
    let script = format!(
        "Wait-Process -Id {} -Timeout 60 -ErrorAction SilentlyContinue; Start-Process -FilePath '{}'; Start-Sleep -Seconds 3; Remove-Item -LiteralPath '{}' -Force -ErrorAction SilentlyContinue",
        std::process::id(),
        q(exe),
        q(old)
    );
    std::process::Command::new("powershell.exe")
        .args(["-NoProfile", "-NonInteractive", "-WindowStyle", "Hidden", "-Command", &script])
        .creation_flags(CREATE_NO_WINDOW)
        .spawn()
        .map(|_| ())
        .map_err(|e| format!("riavvio: {e}"))
}

/// All'avvio: toglie l'EXE vecchio rimasto da un aggiornamento (se PowerShell non ce l'ha fatta).
pub fn cleanup_old() {
    if let Ok(exe) = std::env::current_exe() {
        let _ = std::fs::remove_file(old_path(&exe));
    }
    let _ = std::fs::remove_dir_all(download_dir());
}

pub fn download_dir() -> PathBuf {
    std::env::temp_dir().join("hybris-update")
}

#[cfg(test)]
mod tests {
    use super::*;

    const SHA: &str = "9cce9a52073af6a6295a15d3be1341fe2a86191a3cd4a6e1a5c17706f579421c";

    fn rel(tag: &str, body: &str, assets: &str, draft: bool) -> String {
        format!(r#"{{"tag_name":"{tag}","draft":{draft},"prerelease":true,"html_url":"https://github.com/cascod-ombra/Hybris/releases/tag/{tag}","body":{},"assets":[{assets}]}}"#, serde_json::to_string(body).unwrap())
    }

    fn exe(name: &str, size: u64, digest: &str) -> String {
        format!(r#"{{"name":"{name}","size":{size},"digest":"{digest}","browser_download_url":"https://github.com/x/{name}"}}"#)
    }

    #[test]
    fn version_keys() {
        assert_eq!(version_key("0.05(alpha)"), Some((0, 5, 0)));
        assert_eq!(version_key("windows-0.06-alpha"), Some((0, 6, 0)));
        assert_eq!(version_key("0.10(alpha)"), Some((0, 10, 0)));
        assert!(version_key("0.10(alpha)") > version_key("0.09(alpha)"), "numeri, non testo");
        assert_eq!(version_key("1.2"), Some((1, 2, 0)));
        // Tre numeri, come Android 1.32.1.
        assert_eq!(version_key("windows-0.12.1-alpha"), Some((0, 12, 1)));
        assert_eq!(version_key("0.12.1(alpha)"), Some((0, 12, 1)));
        assert!(version_key("0.12.1(alpha)") > version_key("0.12(alpha)"));
        assert!(version_key("0.13(alpha)") > version_key("0.12.9(alpha)"));
        assert_eq!(version_key("0.12.1.4"), None);
        assert_eq!(version_key("0.12."), None);
        assert_eq!(version_key("alpha"), None);
        assert_eq!(version_key("windows-x.y-alpha"), None);
    }

    #[test]
    fn picks_newest_windows_release_only() {
        let json = format!(
            "[{},{},{},{},{}]",
            rel("android-1.30-beta", "", &exe("Hybris-1.30.apk", 10, &format!("sha256:{SHA}")), false),
            rel("windows-0.07-alpha", "bozza", &exe("Hybris-0.07.exe", 10, &format!("sha256:{SHA}")), true),
            rel("windows-0.06-alpha", "# Hybris per Windows 0.06(alpha)\n\n- **Novità**: `cache`\n<!-- hybris-update: importante -->\n", &exe("Hybris-0.06.alpha.exe", 24_000_000, &format!("sha256:{SHA}")), false),
            rel("windows-0.05-alpha", "", &exe("Hybris-0.05.alpha.exe", 10, &format!("sha256:{SHA}")), false),
            rel("windows-zz-alpha", "", "", false),
        );
        let u = pick(&json, (0, 5, 0)).unwrap().unwrap();
        assert_eq!(u.version, "0.06(alpha)");
        assert_eq!(u.key, (0, 6, 0));
        assert!(u.important);
        assert_eq!(u.notes, "Hybris per Windows 0.06(alpha)\n\n- Novità: cache");
        let a = u.exe.unwrap();
        assert_eq!((a.name.as_str(), a.size, a.sha256.as_str()), ("Hybris-0.06.alpha.exe", 24_000_000, SHA));
        assert_eq!(pick(&json, (0, 6, 0)).unwrap(), None, "già aggiornata");
        assert_eq!(pick(&json, (0, 9, 0)).unwrap(), None, "mai tornare indietro");
    }

    #[test]
    fn release_without_usable_exe_still_shows_but_cannot_install() {
        // Solo zip (come la 0.05), digest mancante o non SHA-256, misura 0: niente installazione.
        for assets in [
            exe("Hybris-0.06.alpha.zip", 10, &format!("sha256:{SHA}")),
            exe("Hybris-0.06.exe", 10, "md5:abc"),
            exe("Hybris-0.06.exe", 0, &format!("sha256:{SHA}")),
            exe("Hybris-0.06.exe", 10, "sha256:1234"),
        ] {
            let json = format!("[{}]", rel("windows-0.06-alpha", "note", &assets, false));
            let u = pick(&json, (0, 5, 0)).unwrap().unwrap();
            assert_eq!(u.exe, None, "{assets}");
            assert!(!u.important);
        }
        assert!(pick("non json", (0, 5, 0)).is_err());
        assert!(pick("{}", (0, 5, 0)).is_err());
        assert_eq!(pick("[]", (0, 5, 0)).unwrap(), None);
    }

    #[test]
    fn replace_exe_keeps_path_and_rolls_back() {
        let d = std::env::temp_dir().join(format!("hybris-update-test-{}", std::process::id()));
        let _ = std::fs::remove_dir_all(&d);
        std::fs::create_dir_all(&d).unwrap();
        let cur = d.join("Hybris-0.05(alpha).exe");
        let new = d.join("nuovo.exe");
        std::fs::write(&cur, b"vecchio").unwrap();
        std::fs::write(&new, b"nuovo").unwrap();
        let old = replace_exe(&cur, &new).unwrap();
        assert_eq!(std::fs::read(&cur).unwrap(), b"nuovo");
        assert_eq!(std::fs::read(&old).unwrap(), b"vecchio");
        assert!(old.to_string_lossy().ends_with(".exe.old"));
        // Nuovo EXE che non c'è: si torna a quello di prima.
        std::fs::remove_file(&old).unwrap();
        let err = replace_exe(&cur, &d.join("manca.exe"));
        assert!(err.is_err());
        assert_eq!(std::fs::read(&cur).unwrap(), b"nuovo", "rimesso al suo posto");
        assert_eq!(sha256_hex(b"abc"), "ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
        let _ = std::fs::remove_dir_all(&d);
    }
}
