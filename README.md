# Hybris

Hybris is a free and open-source music player for **Android** and **Windows** that uses YouTube Music as its catalogue: search, library, playlists, synced lyrics, offline listening, smart shuffle, listening stats and eight themes, dark and light (two of them take their colours from the cover of the song that is playing), with an option to follow the system's day and night mode.

The two apps talk to each other with **Connect**: from the phone you pick the PC as the audio output, the songs you start on the phone play on the PC, and the phone becomes the remote control.

The apps are in Italian.

> Hybris is an independent project. It is not affiliated with, endorsed by or sponsored by YouTube, Google, Spotify, Apple or any other company mentioned here; their names are used only to say which services the app works with.

## Download

Ready-made builds are on the [Releases](https://github.com/cascod-ombra/Hybris/releases) page (older ones are marked as pre-releases):

- **Android** (8.0 or newer): download `Hybris-<version>.beta.apk` and install it. Android will ask you to allow installs from the browser or file manager you used.
- **Windows** (10 or 11, 64-bit): download `Hybris-<version>.alpha.zip`, extract it anywhere and run the `.exe`. It needs no installer. The EXE is not code-signed, so Windows SmartScreen may warn you the first time.

Connect needs the same protocol version on both sides: when a release changes it, its notes say so, and both apps have to be updated.

## Repository layout

| Folder | Contents |
| --- | --- |
| [`android/`](android) | Android app: Gradle project (Kotlin, Jetpack Compose, Media3), minSdk 26, targetSdk 35 |
| [`windows/`](windows) | Windows app: Cargo project (Rust + Slint), ported screen by screen from the Android Compose code |
| [`tools/`](tools) | Maintainer tools: `innertube-config/` builds and signs the InnerTube client parameters the apps download, `send-apk-telegram.sh` sends builds to a Telegram chat |

The two apps share no code: each one is opened and built from its own folder.

## Building

**Android** (JDK 17, Android SDK):

```sh
cd android
./gradlew :app:assembleDebug
```

Release builds are signed with a key that is not in the repository (`android/app/keystore/hybris.jks`, passwords in `android/local.properties` or in `HYBRIS_STORE_PASS` / `HYBRIS_KEY_PASS`). To make your own release build, use your own keystore at that path.

**Windows** (Rust stable, `x86_64-pc-windows-gnu` toolchain):

```sh
cd windows
cargo build --release
cargo test
```

`build.rs` embeds the EXE icon (`assets/hybris.ico`) without external tools.

Versions: Android `1.xx(beta)` in `android/app/build.gradle.kts`, Windows `0.xx(alpha)` in `windows/src/main.rs` (`APP_VERSION`).

## Licence

Copyright (C) 2026 cascod-ombra.

Hybris is free software: you can redistribute it and/or modify it under the terms of the **GNU General Public License, version 3 or (at your option) any later version**, as published by the Free Software Foundation. It is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY; without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE. See [`LICENSE`](LICENSE) for the full text.

Hybris uses third-party software, each part under its own licence:

- Android: AndroidX, Jetpack Compose, Media3, Room, DataStore, Ktor, OkHttp, Coil, Haze, kotlinx (Apache-2.0), [NewPipe Extractor](https://github.com/TeamNewPipe/NewPipeExtractor) (GPL-3.0-or-later), Rhino (MPL-2.0), jsoup and others. Full list and texts: [`android/app/src/main/assets/THIRD_PARTY_LICENSES.txt`](android/app/src/main/assets/THIRD_PARTY_LICENSES.txt), also bundled in the APK.
- Windows: [Slint](https://slint.dev) (used under GPL-3.0-only), Symphonia (MPL-2.0), ureq, image and about 330 other Rust crates (mostly MIT / Apache-2.0), and the [Inter](https://github.com/rsms/inter) font (SIL Open Font License 1.1). Full list and texts: [`windows/THIRD_PARTY_LICENSES.txt`](windows/THIRD_PARTY_LICENSES.txt).

Music, covers and lyrics shown by the app belong to their respective owners; the app downloads them from the services the user listens to and does not ship any of them. Synced lyrics come from [LRCLIB](https://lrclib.net).

## Not in the repository

Signing keys, `local.properties`, build folders, `node_modules`, the wrangler cache, the private key that signs the InnerTube config (kept outside the repository) and the reference screenshots of other apps (`design-ref/`).

---

## In italiano

Hybris è un player musicale libero e open source per Android e Windows, con YouTube Music come catalogo. Le versioni pronte sono nelle [release](https://github.com/cascod-ombra/Hybris/releases). Il codice è distribuito con la licenza GNU GPL versione 3 o successiva ([`LICENSE`](LICENSE)); le licenze dei componenti di terze parti sono nei file `THIRD_PARTY_LICENSES.txt` indicati sopra. Hybris non è affiliato a YouTube, Google, Spotify, Apple né ad altre aziende citate.
