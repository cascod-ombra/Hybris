# OneDrive backup (paid add-on)

Automatic backup of playlists (with track order) and favourites to the user's own
personal OneDrive, on Windows and Android. It is unlocked by a one-time Lemon Squeezy
licence (one code, two devices). The free manual backup (Settings › Backup) is unchanged.

There is no Hybris server: the licence is checked directly against the Lemon Squeezy
License API, and the backup file goes directly from the device to Microsoft Graph.

## What the feature does

- **File:** one per device, in the OneDrive app folder (`Apps/Hybris`), named
  `hybris-<windows|android>-<id>.json`. Same format as the manual backup
  (`hybris-backup` v1), reduced to playlists and favourites, plus `kind: "onedrive"`
  and a `device` block. No audio, lyrics, play history or stats.
- **Save:** "Salva su OneDrive" on demand. Afterwards, saves run automatically 30 s
  after the last library change (switchable). Unchanged content is not uploaded again.
  On network or service errors the app retries after 5 minutes.
- **Restore:** "Ripristina da OneDrive" is explicit and additive. It reads the files of
  every device, newest first, and adds only what is missing. It never deletes anything.
  This is not two-way sync.
- **Licence:** activation uses up one of the 2 slots. "Disattiva" frees the slot. The
  licence is re-validated every 7 days. After 45 days without a successful check,
  auto-save pauses until the device is online again. Network and service errors are
  never reported as "invalid code".
- **Storage:**
  - Windows: the licence key and the refresh token are protected with DPAPI in
    `%APPDATA%\Hybris\cloud.json`.
  - Android: they are protected with an Android Keystore key in
    `files/cloud/state.json`.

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
    - Windows→Android restore from a file written by the Windows code, with the PC off.
- **Ignored tests (Windows) that call the real Lemon Squeezy:**

  ```powershell
  cargo test real_ -- --ignored
  ```

- **Tests that still need real accounts:**
  - Microsoft login, upload, list and download on a real personal OneDrive.
  - Activating a real purchased key on two devices, and the "limit reached" message on
    a third.
  - Deactivation freeing a slot.
  - An end-to-end Windows→Android restore through OneDrive.
