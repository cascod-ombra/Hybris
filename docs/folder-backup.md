# Backup to a folder

Automatic backup of playlists (with track order), favourites, play history and the main
settings to **a folder the user chooses**, on Windows and Android, with one copy per day
kept for 30 days. It is free for everyone: Hybris has no paid tier. The manual backup
(Settings › Backup) is unchanged.

There is no Hybris server, no account and no build configuration. If the chosen folder is
synced by the user's cloud app (Google Drive, OneDrive, Dropbox, Syncthing…), that app moves
the files between devices. Hybris only reads and writes files in the folder.

This replaces the earlier OneDrive backup (Microsoft login, licence). The file format did
not change, so files written by that version are still read; the `kind: "onedrive"` constant
is kept for that reason.

## What the feature does

- **Choose the folder:**
  - Windows: the folder dialog (`win::pick_folder_with`). The path is remembered in
    `%APPDATA%\Hybris\cloud.json`.
  - Android: the system folder picker (`OpenDocumentTree`). The permission is kept with
    `takePersistableUriPermission` and the URI is remembered in `files/cloud/state.json`.
  - Nothing is created in the folder until the first save. A folder that cannot be read is
    not remembered.
- **Files:** see "File format" below: one latest copy per device and one copy per day per
  device in `versions/`, kept for 30 days.
- **Save:** "Salva ora" on demand. With auto-save on (switchable):
  - a save runs 30 s after the last change to playlists or favourites; unchanged content is
    not written again;
  - the first time the app runs on a new day, a save runs even if nothing changed, so every
    day of use has its copy (and its play history);
  - after a temporary error (`Io`) the app retries after 5 minutes.
- **Versions:** each save also writes the copy of the day (the last save of the day wins).
  After the first save of a day, the device deletes its own daily copies older than 30 days,
  but never fewer than the 30 newest. A device never deletes or overwrites another device's
  files.
- **Selective restore:** "Ripristina" asks which copy (the latest copy of every device, or
  one daily copy) and what to restore (playlists, favourites, play history, settings).
  Restore is additive: it adds only what is missing and never deletes anything. This is not
  two-way sync.
- **Restore on a new device:** right after the folder is chosen for the first time on a
  device, if it holds a backup of another device, the app offers to restore the newest one
  (everything). The offer is made once per device.
- **Errors:**
  - `Gone`: the folder no longer exists or is not readable. The app forgets it and says so;
    the user chooses it again.
  - `Full`: no space left. Reported, no automatic retry.
  - `Io`: any other write error. Reported and retried after 5 minutes.

## File format

Windows (`windows/src/cloud/file.rs`) and Android (`data/cloud/CloudFile.kt`) write and read
exactly this format. A file written by one platform is restored by the other.

```
<chosen folder>/
  hybris-<platform>-<id>.json                 latest copy of a device
  versions/
    hybris-<platform>-<id>-<YYYY-MM-DD>.json  copy of that day
```

- `<platform>` is `windows` or `android`.
- `<id>` is the first 12 hex characters (lower case) of the random device id. It says
  nothing about the device.
- `<YYYY-MM-DD>` is the device's local date of the save.
- File names are restricted to letters, digits, `-` and `.`, with no path parts.

The latest copy and the daily copy of a save are the same bytes: a manual backup
(`format: "hybris-backup"`, `version: 1`, UTF-8 JSON) with these parts.

| Key | Content |
|---|---|
| `tracks` | The tracks that are in a playlist or are favourites: id, title, artist, duration, covers, `favorite`, `favoriteAt`, `lastPlayedAt`. |
| `playlists` | All playlists with name, source, dates and the ordered `trackIds`. |
| `plays` | Play history: the 10,000 most recent plays, oldest first. |
| `tags`, `lyrics`, `followed` | Always empty. |
| `kind` | `"onedrive"` (kept for compatibility). |
| `device` | `{ "platform", "id", "name" }`. `name` is the PC or phone name shown in the restore list. |
| `settings` | `{ "theme": "<key>", "audioQuality": "HIGH" \| "DATA_SAVER", "hiddenHomeSections": ["recent", "trendsLocal"] }`. Unknown keys and values are ignored. |

Readers ignore unknown keys. Files without `plays` or `settings` restore as before.

### How a save writes

- Windows (`cloud/folder.rs`): write `<name>.tmp`, flush, then rename over the target, so a
  sync app never sees half a file. `versions/` is created when needed.
- Android (`data/cloud/FolderTarget.kt`): Storage Access Framework. The file is opened with
  mode `"wt"` so that a shorter file does not keep old bytes at the end.

### Selective restore

Restoring a copy with a set of parts means first reducing the copy, then running the usual
additive import plan of the manual backup:

- without **playlists**: `playlists` is emptied;
- without **favourites**: every track gets `favorite = false`, `favoriteAt = 0`;
- without **play history**: `plays` is emptied and every track gets `lastPlayedAt = 0`;
- `tracks` keeps only the tracks that are in a kept playlist, or are favourites when
  favourites are kept. A track is never added only because it was played;
- **settings** (if chosen and present): apply known theme and audio quality values.
  `hiddenHomeSections` replaces the hidden set only when present. An empty array restores
  all sections. IDs in Home order are `shortcuts`, `wrapped`, `recent`, `mixes` (Windows),
  `upcoming`, `releases`, `trendsLocal`, `trendsGlobal`, `playlists`. Unknown IDs survive
  round trips, including Windows mixes on Android.

"The latest copy of every device" applies each device's latest copy, newest first. The
settings come only from the newest file that has them.

## Start with the PC and desktop shortcut (Windows)

Not part of the backup, but added together with it (`windows/src/startup.rs`):

- **Settings › Avvio:** turns on or off a value named `Hybris` in
  `HKCU\Software\Microsoft\Windows\CurrentVersion\Run`, set to `"<exe>" --avvio`. No
  administrator rights. With `--avvio` the window opens minimized.
- **Desktop shortcut:** Hybris is one EXE with no installer, so the shortcut `Hybris.lnk`
  is created on the first launch (via PowerShell and `WScript.Shell`, in the user's real
  Desktop folder, even when it is redirected). It is tried once; if the user deletes it, it
  is not created again. Builds run from a cargo `target` folder never create it.

## Tests

- **Unit tests:**
  - Windows: `cargo test cloud` and `cargo test startup`. They use real temporary folders
    (no mocks): save, overwrite, rotation (including fewer than 30 copies, other devices'
    files), a missing folder, odd names, listing, restore, selective restore, old state
    files. `startup` checks the registry round trip with a private value name and a real
    `.lnk` read back through Windows.
  - Android: `CloudBackupTest`, with an in-memory target: restore from a file written by the
    Windows code, auto-save debounce, error handling, daily copy and rotation, first-choice
    offer, partial restore.
- **Not covered by automated tests:**
  - The Android folder picker and `FolderTarget` on a real device or emulator, with a real
    cloud-provider folder (some providers do not support `"wt"` or listing).
  - The Windows folder dialog and the full auto-save timing in the window.
  - A real sign-in with `--avvio` (that Windows starts the app minimized at logon).
