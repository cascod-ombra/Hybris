use std::path::PathBuf;
use std::process::Command;

fn main() {
    slint_build::compile_with_config(
        "ui/app.slint",
        slint_build::CompilerConfiguration::new().with_style("fluent-dark".into()),
    )
    .expect("compilazione dell'interfaccia Slint");
    icon_resource();
}

/// Icona dell'eseguibile (Esplora file, collegamenti, barra delle applicazioni prima che la
/// finestra imposti la sua): risorsa compilata con windres e passata al linker.
fn icon_resource() {
    println!("cargo:rerun-if-changed=assets/hybris.ico");
    if std::env::var("CARGO_CFG_TARGET_OS").as_deref() != Ok("windows") {
        return;
    }
    let out = PathBuf::from(std::env::var("OUT_DIR").unwrap());
    let ico = PathBuf::from(std::env::var("CARGO_MANIFEST_DIR").unwrap()).join("assets").join("hybris.ico");
    let rc = out.join("hybris.rc");
    let obj = out.join("hybris_icon.o");
    std::fs::write(&rc, format!("1 ICON \"{}\"\n", ico.display().to_string().replace('\\', "/"))).unwrap();
    let ok = Command::new("windres").arg(&rc).arg("-O").arg("coff").arg("-o").arg(&obj).status().map(|s| s.success()).unwrap_or(false);
    if ok {
        println!("cargo:rustc-link-arg-bins={}", obj.display());
    } else {
        println!("cargo:warning=windres non trovato o fallito: l'eseguibile resta senza icona");
    }
}
