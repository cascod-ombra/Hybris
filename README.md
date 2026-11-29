# Hybris

Player musicale personale per **Android** e **Windows**, con YouTube Music come catalogo: ricerca, libreria, playlist, testi sincronizzati, download offline, shuffle intelligente e temi: Adattivo, che prende i colori dalla copertina del brano, poi Verde, Smeraldo, Indaco, Ciano e Ambra.

Le due app si parlano con **Connect**: dal telefono scegli il PC come uscita audio, e i brani che avvii sul telefono suonano sul PC mentre il telefono fa da telecomando.

## Struttura

| Cartella | Cosa contiene |
| --- | --- |
| [`android/`](android) | App Android: progetto Gradle (Kotlin, Jetpack Compose, Media3), minSdk 26, targetSdk 35 |
| [`windows/`](windows) | App Windows: progetto Cargo (Rust + Slint), portata dal codice Compose di Android |
| [`tools/`](tools) | Strumenti comuni: `innertube-config/` genera e firma `config.json` con i parametri InnerTube (pubblicato su Cloudflare Pages), `send-apk-telegram.sh` invia APK ed EXE su Telegram |

Le due app non condividono codice: ognuna si apre e si compila dalla sua cartella.

## Versioni

- Android: `1.xx(beta)`, in `android/app/build.gradle.kts` (`versionName`, `versionCode`).
- Windows: `0.xx(alpha)`, in `windows/src/main.rs` (`APP_VERSION`).

Connect deve avere lo stesso protocollo su tutte e due le app: quando cambia, vanno aggiornate insieme.
Le versioni pubblicate sono nelle [release](https://github.com/cascod-ombra/Hybris/releases), con l'APK, l'EXE zippato e il changelog.

## Compilare

**Android** (JDK 17):

```sh
cd android
./gradlew :app:assembleRelease
```

La firma usa `android/app/keystore/hybris.jks`, che non è nel repository. Le password vanno in `android/local.properties` (`hybris.storePass`, `hybris.keyPass`) oppure nelle variabili `HYBRIS_STORE_PASS` / `HYBRIS_KEY_PASS`.

**Windows** (Rust stable, target `x86_64-pc-windows-gnu`):

```sh
cd windows
cargo build --release
cargo test
```

L'icona dell'EXE (`assets/hybris.ico`) viene inserita da `build.rs`, senza strumenti esterni.

## Non nel repository

Keystore, `local.properties`, cartelle di build, `node_modules`, cache di wrangler, la chiave privata che firma `config.json` (in `%USERPROFILE%\.hybris`) e le immagini di riferimento in `design-ref/`.

Progetto personale. Il repository è pubblico ma non ha una licenza.
