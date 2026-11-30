use std::path::PathBuf;

fn main() {
    let po = translations_po();
    slint_build::compile_with_config(
        "ui/app.slint",
        slint_build::CompilerConfiguration::new().with_style("fluent-dark".into()).with_bundled_translations(po),
    )
    .expect("compilazione dell'interfaccia Slint");
    icon_resource();
}

/// Traduzioni dei testi `@tr("ui" => …)` dei file .slint: gli stessi cataloghi JSON del resto
/// dell'app (i18n/<lingua>.json in cima al progetto), riscritti come .po di gettext in OUT_DIR,
/// nella forma che vuole Slint: <cartella>/<lingua>/LC_MESSAGES/hybris.po, contesto "ui".
fn translations_po() -> PathBuf {
    let root = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").unwrap()).join("..").join("i18n");
    let out = PathBuf::from(std::env::var("OUT_DIR").unwrap()).join("po");
    for lang in ["en", "fr", "es"] {
        let src = root.join(format!("{lang}.json"));
        println!("cargo:rerun-if-changed={}", src.display());
        let json = std::fs::read_to_string(&src).unwrap_or_else(|e| panic!("{}: {e}", src.display()));
        let map: std::collections::BTreeMap<String, String> =
            serde_json::from_str(&json).unwrap_or_else(|e| panic!("{}: {e}", src.display()));
        let mut po = format!("msgid \"\"\nmsgstr \"\"\n\"Content-Type: text/plain; charset=UTF-8\\n\"\n\"Language: {lang}\\n\"\n");
        for (k, v) in map.iter().filter(|(_, v)| !v.is_empty()) {
            po.push_str(&format!("\nmsgctxt \"ui\"\nmsgid \"{}\"\nmsgstr \"{}\"\n", po_escape(k), po_escape(v)));
        }
        let dir = out.join(lang).join("LC_MESSAGES");
        std::fs::create_dir_all(&dir).unwrap();
        std::fs::write(dir.join("hybris.po"), po).unwrap();
    }
    out
}

fn po_escape(s: &str) -> String {
    s.replace('\\', "\\\\").replace('"', "\\\"").replace('\n', "\\n").replace('\t', "\\t")
}

/// Icona dell'eseguibile (Esplora file, collegamenti, barra delle applicazioni prima che la
/// finestra imposti la sua). Fino alla 0.04 serviva windres, che su questo PC non c'è: l'EXE
/// usciva senza icona. Ora l'oggetto COFF con la sezione .rsrc si scrive qui, senza strumenti.
fn icon_resource() {
    println!("cargo:rerun-if-changed=assets/hybris.ico");
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() != Ok("windows") {
        return;
    }
    // Macchina e tipo di rilocazione ADDR32NB (RVA senza base) per l'architettura di arrivo.
    let (machine, addr32nb) = match std::env::var("CARGO_CFG_TARGET_ARCH").as_deref() {
        Ok("x86_64") => (0x8664u16, 3u16),
        Ok("aarch64") => (0xAA64, 2),
        Ok("x86") => (0x014C, 7),
        other => panic!("icona: architettura non gestita {other:?}"),
    };
    let ico_path = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").unwrap()).join("assets").join("hybris.ico");
    let ico = std::fs::read(&ico_path).expect("assets/hybris.ico");
    let obj = icon_coff(&ico, machine, addr32nb).expect("assets/hybris.ico non è un'icona valida");
    let out = PathBuf::from(std::env::var("OUT_DIR").unwrap()).join("hybris_icon.o");
    std::fs::write(&out, obj).unwrap();
    println!("cargo:rustc-link-arg-bins={}", out.display());
}

fn u16_at(b: &[u8], i: usize) -> Option<u16> {
    Some(u16::from_le_bytes(b.get(i..i + 2)?.try_into().ok()?))
}

fn u32_at(b: &[u8], i: usize) -> Option<u32> {
    Some(u32::from_le_bytes(b.get(i..i + 4)?.try_into().ok()?))
}

/// Oggetto COFF con RT_ICON (un'immagine per ogni misura del .ico, id 1..n) e RT_GROUP_ICON id 1,
/// come lo scrive windres: albero tipo → id → lingua, voci dati con RVA rilocate (ADDR32NB).
fn icon_coff(ico: &[u8], machine: u16, addr32nb: u16) -> Option<Vec<u8>> {
    const RT_ICON: u32 = 3;
    const RT_GROUP_ICON: u32 = 14;
    const LANG: u32 = 0x0409;
    if u16_at(ico, 0)? != 0 || u16_at(ico, 2)? != 1 {
        return None;
    }
    let n = u16_at(ico, 4)? as usize;
    if n == 0 {
        return None;
    }
    let mut images: Vec<&[u8]> = Vec::new();
    let mut group = Vec::new();
    group.extend_from_slice(&[0, 0, 1, 0]);
    group.extend_from_slice(&(n as u16).to_le_bytes());
    for i in 0..n {
        let e = 6 + 16 * i;
        let size = u32_at(ico, e + 8)? as usize;
        let off = u32_at(ico, e + 12)? as usize;
        images.push(ico.get(off..off + size)?);
        // GRPICONDIRENTRY: i primi 12 byte come nel .ico, poi l'id della risorsa RT_ICON.
        group.extend_from_slice(ico.get(e..e + 12)?);
        group.extend_from_slice(&((i + 1) as u16).to_le_bytes());
    }
    // Tutte le risorse in ordine: prima le icone (id 1..n), poi il gruppo.
    let mut leaves: Vec<(u32, u32, &[u8])> = images.iter().enumerate().map(|(i, d)| (RT_ICON, i as u32 + 1, *d)).collect();
    leaves.push((RT_GROUP_ICON, 1, &group));

    let dir = |named: u16, ids: u16| -> Vec<u8> {
        let mut v = vec![0u8; 12];
        v.extend_from_slice(&named.to_le_bytes());
        v.extend_from_slice(&ids.to_le_bytes());
        v
    };
    let entry = |id: u32, off: u32| -> Vec<u8> {
        let mut v = id.to_le_bytes().to_vec();
        v.extend_from_slice(&off.to_le_bytes());
        v
    };
    const SUB: u32 = 0x8000_0000;
    let root_at = 0u32;
    let l2_icon_at = root_at + 16 + 2 * 8;
    let l2_group_at = l2_icon_at + 16 + n as u32 * 8;
    let l3_at = l2_group_at + 16 + 8;
    let l3_size = 16 + 8;
    let data_entries_at = l3_at + leaves.len() as u32 * l3_size;
    let mut data_at = data_entries_at + leaves.len() as u32 * 16;

    let mut sec = Vec::new();
    sec.extend(dir(0, 2));
    sec.extend(entry(RT_ICON, SUB | l2_icon_at));
    sec.extend(entry(RT_GROUP_ICON, SUB | l2_group_at));
    sec.extend(dir(0, n as u16));
    for i in 0..n {
        sec.extend(entry(i as u32 + 1, SUB | (l3_at + i as u32 * l3_size)));
    }
    sec.extend(dir(0, 1));
    sec.extend(entry(1, SUB | (l3_at + n as u32 * l3_size)));
    for i in 0..leaves.len() {
        sec.extend(dir(0, 1));
        sec.extend(entry(LANG, data_entries_at + i as u32 * 16));
    }
    debug_assert_eq!(sec.len() as u32, data_entries_at);
    let mut relocs = Vec::new();
    let mut offsets = Vec::new();
    for (_, _, d) in &leaves {
        data_at = (data_at + 7) & !7;
        offsets.push(data_at);
        data_at += d.len() as u32;
    }
    for (i, (_, _, d)) in leaves.iter().enumerate() {
        relocs.push(sec.len() as u32);
        sec.extend_from_slice(&offsets[i].to_le_bytes());
        sec.extend_from_slice(&(d.len() as u32).to_le_bytes());
        sec.extend_from_slice(&[0u8; 8]);
    }
    for (i, (_, _, d)) in leaves.iter().enumerate() {
        sec.resize(offsets[i] as usize, 0);
        sec.extend_from_slice(d);
    }
    sec.resize((sec.len() + 7) & !7, 0);

    // File COFF: intestazione, una sezione .rsrc, dati, rilocazioni, simbolo della sezione.
    let raw_at = 20 + 40u32;
    let reloc_at = raw_at + sec.len() as u32;
    let sym_at = reloc_at + relocs.len() as u32 * 10;
    let mut o = Vec::new();
    o.extend_from_slice(&machine.to_le_bytes());
    o.extend_from_slice(&1u16.to_le_bytes());
    o.extend_from_slice(&0u32.to_le_bytes());
    o.extend_from_slice(&sym_at.to_le_bytes());
    o.extend_from_slice(&1u32.to_le_bytes());
    o.extend_from_slice(&0u16.to_le_bytes());
    o.extend_from_slice(&0u16.to_le_bytes());
    o.extend_from_slice(b".rsrc\0\0\0");
    o.extend_from_slice(&0u32.to_le_bytes());
    o.extend_from_slice(&0u32.to_le_bytes());
    o.extend_from_slice(&(sec.len() as u32).to_le_bytes());
    o.extend_from_slice(&raw_at.to_le_bytes());
    o.extend_from_slice(&reloc_at.to_le_bytes());
    o.extend_from_slice(&0u32.to_le_bytes());
    o.extend_from_slice(&(relocs.len() as u16).to_le_bytes());
    o.extend_from_slice(&0u16.to_le_bytes());
    // Dati inizializzati, sola lettura, allineamento 4.
    o.extend_from_slice(&0x4030_0040u32.to_le_bytes());
    o.extend_from_slice(&sec);
    for r in &relocs {
        o.extend_from_slice(&r.to_le_bytes());
        o.extend_from_slice(&0u32.to_le_bytes());
        o.extend_from_slice(&addr32nb.to_le_bytes());
    }
    o.extend_from_slice(b".rsrc\0\0\0");
    o.extend_from_slice(&0u32.to_le_bytes());
    o.extend_from_slice(&1i16.to_le_bytes());
    o.extend_from_slice(&0u16.to_le_bytes());
    o.push(3);
    o.push(0);
    o.extend_from_slice(&4u32.to_le_bytes());
    Some(o)
}
