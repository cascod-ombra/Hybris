# OneDrive backup (paid add-on)

Automatic backup of playlists (with track order), favourites, play history and the main
settings to the user's own personal OneDrive, on Windows and Android, with one copy per
day kept for 30 days. It is unlocked by a one-time Lemon Squeezy licence (one code, two
devices). The licence also unlocks the supporter colours (see below). The free manual
backup (Settings › Backup) is unchanged.

There is no Hybris server: the licence is checked directly against the Lemon Squeezy
License API, and the backup files go directly from the device to Microsoft Graph.

## What the feature does

- **Files:** in the OneDrive app folder (`Apps/Hybris`), see "File format on OneDrive"
  below:
  - one latest copy per device;
  - one copy per day per device in `versions/`, kept for 30 days.
- **Save:** "Salva su OneDrive" on demand. With auto-save on (switchable):
  - a save runs 30 s after the last change to playlists or favourites; unchanged
    content is not uploaded again;
  - the first time the app runs on a new day, a save runs even if nothing changed, so
    every day of use has its copy (and its play history);
  - on network or service errors the app retries after 5 minutes.
- **Versions:** each save also writes the copy of the day (the last save of the day
  wins). After the first save of a day, the device deletes its own daily copies older
  than 30 days. A device never deletes or overwrites another device's files.
- **Selective restore:** "Ripristina da OneDrive" asks two things:
  - which copy: "the latest copy of every device" (the default) or one daily copy (date
    and device);
  - what to restore: playlists, favourites, play history, settings (all on by default).

  Restore is additive: it adds only what is missing and never deletes anything. This is
  not two-way sync.
- **Restore on a new device:** right after OneDrive is linked for the first time on a
  device, if the folder holds a backup of another device, the app offers to restore the
  newest one (everything). The offer is made once per device; the answer can be "not
  now", and the normal restore stays available.
- **Licence:** activation uses up one of the 2 slots. "Disattiva" frees the slot. The
  licence is re-validated every 7 days. After 45 days without a successful check,
  auto-save pauses until the device is online again. After 90 days without a successful
  check the licence expires: OneDrive functions and supporter colours are suspended as
  without a licence, but the code stays saved and the licence comes back by itself at the
  next successful check ("Ricontrolla ora" checks right away). Network and service errors are
  never reported as "invalid code". Every OneDrive function (save, versions, restore)
  needs the licence.
- **Supporter colours:** three extra app colours, Corallo, Lavanda and Ghiaccio, are
  shown in Settings › Aspetto with a lock and can be chosen only with an active licence
  (also "to be re-checked", not with none or expired). Adattivo and the other colours stay free.
  If the licence goes away, the app shows Adattivo but keeps the saved choice, so the
  colour comes back when the licence is activated again. These colours are for the app
  only, not for the launcher icon.
- **Storage:**
  - Windows: the licence key and the refresh token are protected with DPAPI in
    `%APPDATA%\Hybris\cloud.json`.
  - Android: they are protected with an Android Keystore key in
    `files/cloud/state.json`.

## File format on OneDrive

Windows (`windows/src/cloud/file.rs`) and Android (`data/cloud/CloudFile.kt`) write and
read exactly this format. A file written by one platform is restored by the other.

### Paths

```
Apps/Hybris/
  hybris-<platform>-<id>.json                 latest copy of a device
  versions/
    hybris-<platform>-<id>-<YYYY-MM-DD>.json  copy of that day
```

- `<platform>` is `windows` or `android`.
- `<id>` is the first 12 hex characters (lower case) of the random device id. It says
  nothing about the device.
- `<YYYY-MM-DD>` is the device's local date of the save.
- Older app versions only read the top folder, so they ignore `versions/`.

### Content

The latest copy and the daily copy of a save are the same bytes: a manual backup
(`format: "hybris-backup"`, `version: 1`, UTF-8 JSON) with these parts.

| Key | Content |
|---|---|
| `tracks` | The tracks that are in a playlist or are favourites: id, title, artist, duration, covers, `favorite`, `favoriteAt`, `lastPlayedAt`. |
| `playlists` | All playlists with name, source, dates and the ordered `trackIds`. |
| `plays` | Play history: the 10,000 most recent plays (`startedAt`, listened time, completed or skipped…), oldest first. |
| `tags`, `lyrics`, `followed` | Always empty. |
| `kind` | `"onedrive"`. |
| `device` | `{ "platform", "id", "name" }`. `name` is the PC or phone name shown in the restore list. |
| `settings` | `{ "theme": "<key>", "audioQuality": "HIGH" \| "DATA_SAVER" }`. Theme keys are the same on both platforms (`adattivo`, `verde`, `emerald`, `indigo`, `cyan`, `amber`, `corallo`, `lavanda`, `ghiaccio`). Unknown keys and values are ignored. |

Readers ignore unknown keys. Files without `plays` or `settings` (written before daily
copies existed) restore as before.

### Daily copies and clean-up

1. Upload the latest copy: `PUT approot:/<latest name>:/content`.
2. Upload the same bytes as the copy of the day:
   `PUT approot:/versions/<day name>:/content`. If OneDrive answers 404 because
   `versions` does not exist yet, create it
   (`POST approot/children` with `{"name":"versions","folder":{},
   "@microsoft.graph.conflictBehavior":"fail"}`; 409 means it already exists) and
   retry once.
3. Only after the first successful save of a day (the state remembers the last day
   saved):
   - list `approot:/versions:/children`, following `@odata.nextLink`;
   - delete (`DELETE approot:/versions/<name>:`) the files of **this device** whose
     date is older than 30 days. "Kept" means a date from today − 29 days to today, so
     at most 30 copies. Dates in the future (wrong clock) are kept. Names that don't
     parse and other devices' files are never touched.

   A failed clean-up is only logged: it does not make the save fail, and it runs again
   the next day.

### Selective restore

Restoring a copy with a set of parts means first reducing the copy, then running the
usual additive import plan of the manual backup:

- without **playlists**: `playlists` is emptied;
- without **favourites**: every track gets `favorite = false`, `favoriteAt = 0`;
- without **play history**: `plays` is emptied and every track gets `lastPlayedAt = 0`;
- `tracks` keeps only the tracks that are in a kept playlist, or are favourites when
  favourites are kept. A track is never added to the library only because it was played.
  So restoring only the play history brings back the plays, but does not update the
  `lastPlayedAt` of tracks already on the device.
- **settings** (if chosen and present): the theme key and the audio quality are applied
  if the key is known.

"The latest copy of every device" applies each device's latest copy, newest first. The
settings come only from the newest file that has them.

## Build configuration (no secrets)

All values are public identifiers: a Microsoft *public client* has no secret, and the
Lemon Squeezy License API needs no API key. They are still kept out of the repository,
so that forks don't impersonate the official build. If any of them is empty, the page
shows "Non disponibile" and the rest of the app works as usual.

| Value | Windows (env var at `cargo build`) | Android (`-P`, env var or `local.properties`) |
|---|---|---|
| Microsoft application (client) ID | `HYBRIS_MS_CLIENT_ID` | `hybris.msClientId` / `HYBRIS_MS_CLIENT_ID` |
| Lemon Squeezy store ID | `HYBRIS_LS_STORE_ID` | `hybris.lsStoreId` / `HYBRIS_LS_STORE_ID` |
| Lemon Squeezy product ID | `HYBRIS_LS_PRODUCT_ID` | `hybris.lsProductId` / `HYBRIS_LS_PRODUCT_ID` |
| Lemon Squeezy variant ID (optional, `0` = any) | `HYBRIS_LS_VARIANT_ID` | `hybris.lsVariantId` / `HYBRIS_LS_VARIANT_ID` |
| Buy page URL (optional, shows "Acquista") | `HYBRIS_LS_BUY_URL` | `hybris.lsBuyUrl` / `HYBRIS_LS_BUY_URL` |

Windows (PowerShell):

```powershell
$env:HYBRIS_MS_CLIENT_ID = "<client id>"; $env:HYBRIS_LS_STORE_ID = "<store>"; $env:HYBRIS_LS_PRODUCT_ID = "<product>"; $env:HYBRIS_LS_VARIANT_ID = "<variant>"
cargo build --release
```

Android: add the `hybris.*` lines to `android/local.properties` (not tracked by git), or
pass `-Phybris.msClientId=... -Phybris.lsStoreId=...` to Gradle.

## Microsoft Entra (Azure) app registration

1. Go to <https://entra.microsoft.com>, then App registrations, then **New registration**.
2. Fill in the registration:
   - Name: `Hybris`.
   - Supported account types: **Personal Microsoft accounts only**.
   - Redirect URI: leave it empty for now.
3. Open **Authentication**, then **Add a platform**, then **Mobile and desktop
   applications**, and add both redirect URIs:
   - `http://localhost` (Windows; the app listens on a random local port, and
     Microsoft accepts any port for `localhost`);
   - `com.hybris.app://onedrive-auth` (Android).
4. Still in **Authentication**, set **Allow public client flows** to **Yes**. Do not
   create a client secret or a certificate.
5. Open **API permissions**, then **Add a permission**, then **Microsoft Graph**, then
   **Delegated**, and add:
   - `Files.ReadWrite.AppFolder`;
   - `offline_access`.

   Remove `User.Read` if you don't need it; the app does not use it.
6. Copy the **Application (client) ID** from Overview into `HYBRIS_MS_CLIENT_ID`.
7. Optional: under **Branding & properties**, set the publisher domain and the privacy
   and terms URLs. Without a verified publisher, the consent screen shows "unverified",
   which is normal for personal accounts.

## Lemon Squeezy product

1. Create the store if you don't have one, and complete the payout and tax settings.
2. Create a product:
   - Name: "Hybris – Backup OneDrive".
   - Single payment of **9,90 €**.
3. In the product, turn on **Generate license keys**:
   - Activation limit: **2**.
   - Length: unlimited (no expiry).
4. Copy the IDs into the build configuration:
   - The **store ID** is in Settings › Stores.
   - The **product ID** and **variant ID** are in the product URL or the API.
5. Optional: put the product's checkout or share URL into `HYBRIS_LS_BUY_URL`.
6. The licence key is sent to the buyer in the receipt email and is shown in "My Orders".
   The app checks `store_id`, `product_id` and `variant_id`. A key from another
   product is refused and released at once.

## GPL note

Hybris is GPL. The licence check only gates the official builds and the identifiers
above; it is not a technical protection. Anyone may build Hybris without the check, or
with their own Microsoft and Lemon Squeezy identifiers. What is being sold is the
convenience of the official, configured builds and the support behind them.

## Tests

- **Unit tests:**
  - Windows: `cargo test cloud`.
  - Android: `CloudBackupTest`.
  - Both cover these cases with mocked HTTP:
    - valid, wrong, wrong-product and over-limit codes;
    - network loss, service errors and token renewal;
    - unlink and revoked access;
    - auto-save debounce;
    - Windows→Android restore from a file written by the Windows code, with the PC off;
    - daily copy names, 30-day rotation (month, year and leap-day boundaries, future
      dates, other devices), creating the `versions` folder, paging, a failed clean-up;
    - selective restore of every part, alone and together, and repeating it;
    - premium colours falling back to Adattivo without a licence.
- **Ignored tests (Windows) that call the real Lemon Squeezy:**

  ```powershell
  cargo test real_ -- --ignored
  ```

- **Tests that still need real accounts:**
  - Microsoft login, upload, list and download on a real personal OneDrive, including
    creating `versions/`, listing it with `@odata.nextLink` and deleting old copies.
  - Activating a real purchased key on two devices, and the "limit reached" message on
    a third.
  - Deactivation freeing a slot.
  - An end-to-end Windows→Android restore through OneDrive.
