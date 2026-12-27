<p align="center">
  <img src="assets/logo.png" width="120" alt="UniDrive logo">
</p>

<h1 align="center">UniDrive</h1>
<p align="center"><b>Many Google Drive accounts. One private drive. No server.</b></p>

---

## What is UniDrive?

Do you have several Google accounts, each with a little free space? UniDrive joins them into
**one big, private drive**. You upload, download, rename and move files in one place. UniDrive
decides which account holds each file, so you never have to keep track of which drive still has
room.

- **Private.** Everything is encrypted on your computer before it goes to Google. Anyone who
  looks inside one of your Google Drives sees only unreadable pieces.
- **No server.** Nothing is hosted for you and nothing runs in the cloud. Your own Google Drives
  are the only place your files live.
- **On your computers and your phone.** Desktop app for macOS and Windows, and an Android app.

![Files view](docs/screenshots/files.png)

![Storage view](docs/screenshots/storage.png)

<details>
<summary><b>See all features</b></summary>

- **One folder tree** across all your Google accounts, with drag-and-drop upload.
- **Automatic placement.** By default each new file goes to the account with the most free space.
- **Or choose yourself.** Use **Save to** to pick which account(s) new uploads go to, or the
  **Locations** action on any file. Picking several accounts keeps a **full copy on each**, so
  a file survives losing an account. Downloads automatically fall back to another copy.
- **Big files just work.** A file larger than any single account's free space is split across
  accounts automatically and put back together on download.
- **Storage insights.** Combined capacity, space used **by file type** (images, videos,
  documents, …), how full each account is, and your largest files.
- **Integrity checks.** Every stored piece is SHA-256 verified when downloaded.
- **Nothing is stuck on one computer.** The file list on each computer is only a cache: it is
  rebuilt from the drives, so losing a computer loses no files.
- **Live upload progress.** The bar first shows the file being read, then the real upload to
  your drives, so it only says *Done* when your file is safely stored.
- **Use it on several computers, no server.** The drives are the shared state: every computer
  sees every file. Add a computer or phone with Google sign-in and your pool's passphrase.
- **Several pools, one app.** Open more than one pool on a device, give each a name, and switch
  between them. Each pool has its own passphrase, which the app can keep locked on the device.
- **Desktop app.** Installable on macOS and Windows with its own built-in engine (no Python needed).
- **Encrypted pieces.** Every stored piece and its metadata is encrypted (AES-256-GCM), so
  whoever owns a Google account in the pool sees only unreadable pieces, never your files or
  file names.
- **Manage accounts in the app.** Connect, reconnect, pause or disconnect Google accounts from
  the Accounts tab. Disconnecting never moves or deletes files: they stay in that Google
  account and come back when you reconnect it.

</details>

**On this page:** [Get started](#get-started) · [Use it on your phone](#use-unidrive-on-your-phone-android) ·
[Use it on more than one computer](#use-unidrive-on-more-than-one-computer) ·
[Good to know](#good-to-know) · [Troubleshooting](#troubleshooting) ·
[Technical details](#technical-details-for-developers)

---

## Get started

Three steps, about 15 minutes the first time. You only do steps 1 and 2 once.

### Step 1: Install the app

Download the installer from the [Releases page](../../releases):

- **Mac (Apple Silicon):** `UniDrive-x.y.z-arm64.dmg`
- **Windows:** `UniDrive Setup x.y.z.exe`
- **Android:** `UniDrive-x.y.z.apk` (see [Use it on your phone](#use-unidrive-on-your-phone-android))

<details>
<summary><b>The first launch needs one extra click (the app is unsigned)</b></summary>

- **macOS:** drag UniDrive to Applications, then right-click it and choose **Open**. If macOS
  says the app is *damaged* or won't open, run `xattr -cr /Applications/UniDrive.app` in
  Terminal and open it again (this removes the "downloaded from the internet" flag).
- **Windows:** on the "Windows protected your PC" screen choose **More info → Run anyway**.

</details>

You'll need one or more Google accounts. Personal Gmail accounts work best: company Google
Workspace accounts may block apps that haven't been approved by an admin.

### Step 2: Set up Google sign-in (once)

UniDrive signs in to Google through a "sign-in client" that **you** create in your own Google
account. That way your accounts, quota and sign-in screen belong to you and nobody else controls
them. The app walks you through it:

**Open the Accounts tab and click *Start guided setup*.** It has five steps. Each step opens the
right Google page and gives you the exact values to copy. At the end you drop the downloaded file
into the app.

![Accounts tab with the Start guided setup button](docs/screenshots/desktop-accounts.png)

<details>
<summary><b>Show me the five steps</b></summary>

<p>
  <img src="docs/screenshots/desktop-guide-1.png" width="320" alt="Guided setup, step 1: create a project">
  <img src="docs/screenshots/desktop-guide-3.png" width="320" alt="Guided setup, step 3: consent screen values to copy">
</p>
<p>
  <img src="docs/screenshots/desktop-guide-4.png" width="320" alt="Guided setup, step 4: create the OAuth client">
  <img src="docs/screenshots/desktop-guide-5.png" width="320" alt="Guided setup, step 5: drop the downloaded file">
</p>

1. **Create a project** named `UniDrive` in the [Google Cloud console](https://console.cloud.google.com/).
2. **Turn on the Google Drive API** for that project. Wait 2–3 minutes for it to take effect.
3. **Set up the consent screen** (also called *Google Auth Platform*).
4. **Create the sign-in client** (type **Desktop app**) and download its JSON file.
5. **Give the file to UniDrive.** UniDrive checks it and keeps it private to you.

</details>

<details>
<summary><b>Prefer written instructions? Step by step in text</b></summary>

1. Open the [Google Cloud console](https://console.cloud.google.com/) and create a new
   project (e.g. `UniDrive`).
2. **Enable the Google Drive API:** *APIs & Services → Library →* search **Google Drive API**
   *→ Enable*. Wait 2–3 minutes for it to take effect.
3. **OAuth consent screen** (also called *Google Auth Platform*):
   - App name `UniDrive`, your email as support/contact, audience **External**.
   - *Data access / Scopes:* add `https://www.googleapis.com/auth/drive.file`.
   - *Audience → Test users:* add **every** Gmail address you'll connect.
4. **Create credentials:** *APIs & Services → Credentials → Create credentials → OAuth client ID*,
   type **Desktop app**. Click **Download JSON**.
5. In UniDrive open the **Accounts** tab and click **Upload client file**. UniDrive checks the
   file, accepting only Google's official sign-in servers, and stores it readable only by you.
   The file is git-ignored; never commit it.

   *(Terminal alternative: `uv run unidrive account set-client ~/Downloads/client_secret_….json`)*

</details>

> **Released apps already include the sign-in client,** so you only do this when building
> UniDrive yourself. See [Use it on more than one computer](#use-unidrive-on-more-than-one-computer).

### Step 3: Connect your Google accounts and use it

In the **Accounts** tab click **Connect Google account**. A Google sign-in tab opens: pick the
account (use **Use another account** for the 2nd, 3rd, …), click **Continue** on the
"Google hasn't verified this app" screen (expected for your own app), and approve. The account
appears in the list. Repeat for each account.

Then open the **Files** tab to upload and manage files, and **Storage** for the breakdown by
type and by account.

<details>
<summary><b>What the other buttons on the Accounts tab do</b></summary>

| Action | What it does |
|---|---|
| **Reconnect** | Sign in again (e.g. after the 7-day expiry). Google's page is pre-filled with that account |
| **Pause / Resume** | A paused account gets no new files; existing files stay readable |
| **Disconnect** | UniDrive stops using the account. Nothing is moved or deleted. Files that also have a copy on another account stay available; files stored only there leave UniDrive until you reconnect the account, which restores them |

*(Terminal alternative: `uv run unidrive account add-google`, once per account.)*

</details>

> **Sign-ins expire after 7 days at first.** While your Google app is in *Testing* mode, Google
> expires each account's sign-in after 7 days. The Accounts tab then shows **Sign-in expired**:
> click **Reconnect**. No files are lost. To stop it for good, click **Publish app** on the
> consent screen.

---

## Use UniDrive on your phone (Android)

UniDrive also runs on Android. It opens the same encrypted pool as the desktop app, so files you
add on one device show up on the other.

### Install

Download `UniDrive-<version>.apk` from the [latest release](../../releases/latest), open it on the
phone and allow "install unknown apps" for the browser or file manager you used. Updates install
over the old version as long as they are signed with the same key.

### Sign in on the phone

You sign in to **one** Google account. UniDrive finds the rest of your pool by itself, so you do
not sign in to each account.

1. Tap **Continue with Google** and choose one account from your pool.
2. Type the pool's **passphrase**. If that account has no pool yet, choose a passphrase instead and
   the phone starts a new pool.
3. Give the pool a name, and leave **Remember passphrase on this phone** on if you want the phone
   to keep it (locked with the phone's secure storage; showing it asks for your screen lock).

**More than one pool?** Tap the pool's name at the top of Files, or *Settings → Switch pool*, to
switch or **Add another pool**. Write each passphrase down: nobody can reset it.

---

## Use your files on an iPhone or any other phone or tablet

There's no iPhone app yet, but your computer can share your files with any phone or tablet on the
same Wi-Fi (or on your phone's hotspot). The computer keeps your key and does all the work. The
phone just opens a web page.

1. On the computer where UniDrive is set up, open a terminal in the UniDrive folder and run
   `uv run unidrive share`.
2. It prints an address like `https://192.168.1.20:8443/` and a **PIN**.
3. On the phone, open that address in the browser. It warns that the connection isn't trusted,
   because your computer made its own certificate. Check that the fingerprint shown matches the
   one in the terminal, then continue.
4. Type the PIN. Now you can browse, upload, download, rename, move and delete files.

Press `Ctrl+C` in the terminal to stop sharing. Everyone is signed out straight away.

<details>
<summary><b>How is this kept safe?</b></summary>

| | |
|---|---|
| **One PIN, one device** | The PIN is shown only on your computer and works once. After a device connects, a new PIN appears for the next one. Wrong guesses lock sign-in for a while, then retire the PIN. |
| **Encrypted connection** | Everything between the phone and the computer uses HTTPS. |
| **Files only** | A shared phone can't see or change your key, passphrase or Google accounts. Those stay on the computer. |
| **Sessions end** | A phone is signed out after an hour unused or after 12 hours, and when you stop sharing. |
| **Your network only** | Only share on a network you trust, such as your own Wi-Fi or hotspot, not a café or hotel network. |

To listen on one network only (for example your hotspot), use `--bind <address>`. The computer
must stay awake and running while you use it.

</details>

---

## Use UniDrive on more than one computer

Signing in to Google lets a new computer see your **encrypted** pieces, but not the **key** that
opens them. Your **passphrase** unlocks the key, and it is the only way in: there are no pairing
codes, QR codes or recovery codes.

1. Install UniDrive on the new computer and open it.
2. Click **Sign in with Google** and choose any one account from your pool.
3. Type the pool's passphrase. The rest of your accounts connect by themselves and your files
   appear after the first sync.

You choose the passphrase when you create a pool. If you used UniDrive before passphrases were
required, the app asks you to set one before you go on. Change it any time in *Settings → This
pool*.

> **Nobody can recover a forgotten passphrase.** If you forget it and lose every device that has
> the pool open, the files can't be opened by anyone, including us. Write it down somewhere safe,
> or let UniDrive remember it on your devices.

<details>
<summary><b>Several pools on one computer</b></summary>

Click the pool's name at the bottom of the sidebar to switch pools or **Add another pool**. Each
pool keeps its own file list and its own key in the computer's keychain, and has a name that only
this computer sees. *Settings → This pool* lets you rename it, change or show its passphrase, and
**forget** it on this computer (your files stay in Google Drive and open again with sign-in and the
passphrase). When a passphrase is saved, the passphrase box offers it by pool name, after Touch ID
or a confirmation.

</details>

<details>
<summary><b>How it works, and how computers stay in sync</b></summary>

No server is involved: the Google Drives themselves are the shared state. Syncing never deletes
anything from a drive, and a computer that can't reach a drive keeps what it knows about that
drive's files.

- **Sync.** Every computer reads the drives (every 60 s, or Refresh/F5) so new, renamed, moved
  and deleted files appear everywhere. `unidrive sync` does it by hand.
- **Passphrase.** A copy of your key is locked with the passphrase (scrypt + AES-256-GCM) and
  stored on your drives; your files are not re-encrypted when you change it. Use a long one:
  anyone who gets into a Google account could try to guess it offline. In a terminal:
  `unidrive passphrase set` and, on a new computer after `unidrive account add-google`,
  `unidrive passphrase unlock`.
- **Your other accounts** connect themselves from an encrypted *pool manifest* kept on the drives.
- **See your computers.** *Settings → This pool* lists every computer and phone using the pool.
  (To cut off a lost one, remove UniDrive's access at myaccount.google.com/permissions.)
- **Google client for everyone.** Organisations can put a Desktop-app `client_secret.json` at
  `desktop/resources/` (git-ignored) to ship it with the app, or set
  `UNIDRIVE_DEFAULT_CLIENT_FILE`; people then never create their own. Publish the OAuth consent
  screen ("In production") so sign-ins don't expire.

</details>

---

## Good to know

- **Manage your files through UniDrive, not the Google Drive website.** In Google Drive you'll
  only see one folder of randomly named pieces. Folders and file names exist only inside UniDrive.
- **UniDrive can only see what it created.** It uses Google's narrowest Drive permission
  (`drive.file`), so it never sees anything else in your Drive.
- **Lost passphrase = lost files.** Without the passphrase or a device that has the pool open,
  files can't be opened. Write the passphrase down.
- **One copy by default.** Automatically placed files have a single copy. For files you can't
  afford to lose, pick two or more accounts (*Save to* or *Locations*).
- **Google Docs, Sheets and Slides** created inside Google aren't pooled, only files uploaded
  via UniDrive.

<details>
<summary><b>Why do I need my own Google client?</b></summary>

| | |
|---|---|
| **You own it** | Your Google Cloud project, your consent screen, your quota. Nobody can disable it for you, and no one else sees your usage. |
| **Private** | The client only identifies the *app* to Google. Files are encrypted before upload and sign-ins stay on your computers. |
| **One client for all your computers** | UniDrive only sees files created through the same client, so every computer must use yours. Build it into the app (below) so every device has it. |
| **Testing mode** | While your Google app is in *Testing*, only addresses added as **Test users** (max 100) can sign in, and sign-ins expire every 7 days. Publish the app ("In production") to remove both. `drive.file` is a non-sensitive scope, so no security assessment is needed. |
| **Shipping an app with a client built in** | Organisations can still build their own installer with a client bundled in (`desktop/resources/client_secret.json` before `npm run dist`). Then anyone with that installer signs in through the organisation's client, which they own and are responsible for. |

</details>

---

## Troubleshooting

| Message | Fix |
|---|---|
| `Google sign-in isn't set up yet` | Finish *Step 2*: use **Start guided setup** or **Upload client file** in the Accounts tab |
| `Google Drive API has not been used in project …` | Enable the Drive API (guided setup step 2) and wait a few minutes |
| Browser shows `access_denied` / "access blocked" | Add that Gmail address under **Test users** (guided setup step 3) |
| Account shows **Sign-in expired** | Click **Reconnect** in the Accounts tab |
| `Google sign-in was cancelled, denied or timed out` | Click Connect again and finish within 5 minutes; check the account is a Test user |
| Desktop app: "could not start the UniDrive engine" | The engine wasn't bundled: run `scripts/build_server.py` first, then rebuild the installer |
| `No OS keychain is available` | Allow Keychain access when macOS asks; UniDrive won't store sign-ins unencrypted |
| `Not enough space` | All accounts together are full (after the per-account reserve); connect another account |

Still stuck? Open an issue on this repository.

---

# Technical details (for developers)

Everything above is enough to use UniDrive. The sections below are for people who want to run it
from source, build it, or understand how it works.

## How it works

```
   Desktop app / Web app / CLI          (on each of your computers)
          │
          ▼
   UniDrive engine ───► local cache      (folder tree; rebuilt from the drives at any time)
          │
   ┌──────┼──────────────┐
   ▼      ▼              ▼
 Google  Google   …   Google          the source of truth: each holds a "UniDrive storage
 acct 1  acct 2       acct N          (managed - do not edit)" folder of encrypted pieces,
                                      plus an encrypted account list
```

- **The drives are the source of truth.** Each stored piece carries its own encrypted
  description (path, size, checksum), so any computer with the key can read the drives and
  rebuild the whole folder tree. Computers sync with each other through the drives, never
  through a server. The local file list is only a cache (`unidrive sync`, or `rebuild`).
- **Same Google client everywhere.** UniDrive only sees files it created, so every computer
  must sign in through the same Google OAuth client, so ship it
  built into the app.
- Folders exist only in UniDrive's catalog. In Google Drive you'll just see one folder of
  randomly named pieces.
- UniDrive uses Google's narrowest Drive permission (`drive.file`): it can only see files it
  created, never anything else in your Drive.

## Security design

- **Least privilege:** `drive.file` scope, so UniDrive sees only files it created. Member
  sign-in asks only for the email address.
- **Encryption of stored data:** each piece is encrypted with AES-256-GCM in 1 MB segments,
  using a per-piece key derived (HKDF) from the master key; segment order and truncation are
  authenticated. Recovery metadata (path, size, checksum) is encrypted too. Anyone who opens
  one of your Google Drives sees only random bytes.
- **Sign-in:** Google OAuth with PKCE via a local loopback redirect. Refresh tokens are
  **encrypted at rest** (Fernet) with the key kept in the **macOS Keychain**, never next to the
  data. Short-lived access tokens are never stored.
- **Local state** in `~/.unidrive` is owner-only (folder `0700`, files `0600`).
- **Local mode is local-only:** bound to `127.0.0.1`, Host-header allow-list (blocks DNS
  rebinding), a random per-launch API token sent in a header (never in a URL), strict
  Content-Security-Policy, `no-store` caching, downloads always served as attachments.
- **Input handling:** file and folder names are validated against an allow-list and never
  reach the local filesystem or Drive (stored pieces get random names). All SQL is parameterized.

## Run from source

Requirements:

- macOS or Windows (the OS keychain protects sign-ins), Python 3.11+, and [uv](https://docs.astral.sh/uv/)
- Google Chrome or another browser
- One or more Google accounts (see the note under *Step 1*)

```bash
git clone <this repo>
cd UniDrive
uv sync
```

To run the desktop app from source: `cd desktop && npm install && npm run dev`.

### Try it with simulated drives (no Google setup)

Simulated drives are local folders with a size limit, which is handy for a quick demo.

```bash
UNIDRIVE_HOME=~/.unidrive-demo uv run unidrive account add-local work --capacity-mb 60
UNIDRIVE_HOME=~/.unidrive-demo uv run unidrive account add-local personal --capacity-mb 40
UNIDRIVE_HOME=~/.unidrive-demo uv run unidrive serve     # opens http://127.0.0.1:8765
```

## Command-line reference

| Command | What it does |
|---|---|
| `unidrive serve` | Start the web app (this computer only) |
| `unidrive share` | Share your files with a phone or tablet on the same network (HTTPS, one-time PIN) |
| `unidrive sync` | Read the drives now and update this computer's file list |
| `unidrive ls [/path]` | List a folder |
| `unidrive put FILE [/dest]` | Upload (`--overwrite` to replace; `--to ACCOUNT` one or more times to choose accounts) |
| `unidrive place PATH --to A [--to B]` | Keep one full copy of a file on each chosen account |
| `unidrive get /path [LOCAL]` | Download (verified before it's saved) |
| `unidrive mv SRC DST` | Move or rename |
| `unidrive rm PATH [-r]` | Delete from every drive |
| `unidrive mkdir PATH [-p]` | Create a folder |
| `unidrive usage` | Combined space and breakdown by file type |
| `unidrive account set-client FILE` | Install the Google OAuth client file |
| `unidrive account add-google` | Connect (or reconnect) a Google account |
| `unidrive account add-local LABEL` | Add a simulated drive for demos |
| `unidrive account list` | Show connected accounts and space |
| `unidrive account remove ACCT` | Disconnect an account (files stay there; reconnecting restores them) |
| `unidrive account drain ACCT` | Optional: move an account's files onto the other accounts first |
| `unidrive rebuild` | Recover the file list from the drives |
| `unidrive gc` | Retry cleanup of pieces whose deletion failed |

Prefix any command with `uv run` (or activate `.venv`).

### Settings (environment variables)

| Variable | Default | Meaning |
|---|---|---|
| `UNIDRIVE_HOME` | `~/.unidrive` | Where the catalog and settings live |
| `UNIDRIVE_RESERVE_MB` | `200` | Space always left free on each account so Gmail/Photos keep working |
| `UNIDRIVE_MAX_UPLOAD_MB` | `10240` | Largest upload accepted by the web app |

## Build the desktop app

The installer bundles the Python engine, so build the engine first, **on the OS you are
building for** (a Windows `.exe` must be built on Windows), and rebuild it after any Python change:

```bash
uv run --with pyinstaller python scripts/build_server.py     # creates dist-server/
cd desktop && npm install
npm run dist:mac        # macOS (Apple Silicon): desktop/release/UniDrive-x.y.z-arm64.dmg
npm run dist            # Windows: desktop/release/UniDrive Setup x.y.z.exe
```

Optional: put a Desktop-app `client_secret.json` in `desktop/resources/` (git-ignored) before
building to ship a built-in Google client. Installers are unsigned; signing needs an Apple
Developer account (macOS) or a code-signing certificate (Windows). Publish installers with
`gh release create` rather than committing them (they are over GitHub's 100 MB file limit).

### Releasing a new version

1. Change the `version` in `desktop/package.json` (for example `cd desktop && npm version minor --no-git-tag-version`), commit it and merge it to `main`.
2. GitHub then publishes a release tagged `v<version>` automatically and attaches the Windows,
   macOS and Android installers (the **Release** workflow). Nothing happens if that tag already
   exists.
3. Installed apps check GitHub for a newer release shortly after start and once a day, and show
   an **Update available** banner with a download link. **Settings → Check for updates** does it
   on demand. Users install the new version over the old one; updates are not automatic.

## Android app (developer notes)

The Android app lives in `android/` (Kotlin engine in `android/engine`, Jetpack Compose app in
`android/app`). The byte-level formats are in `spec/FORMATS.md`, and both engines are tested
against the same golden vectors and against each other's output (`./gradlew :engine:test` in
`android/`, then `uv run pytest`).

Its version is the desktop app's version (`desktop/package.json`), and a release builds a signed
`UniDrive-<version>.apk` next to the desktop installers. Signing needs the repository secrets
described at the top of `.github/workflows/android-installer.yml`.

## Testing

**Automated tests** (simulated drives, no Google needed):

```bash
uv run pytest
```

**Live end-to-end test** against your connected Google accounts. It only touches a
`/UniDrive-Test` folder and uses ~10 MB of random dummy files:

```bash
uv run python scripts/live_test.py run       # folders, uploads, placement, downloads,
                                             # rename/move, split across accounts,
                                             # pieces present in Drive, rebuild, usage
uv run python scripts/live_test.py copies    # copy on every account, then reduce to one
uv run python scripts/live_test.py cleanup   # deletes the test folder and verifies
                                             # nothing is left in Google Drive
```

The split test pretends each account has only 3 MB free, so a 5 MB file must be split; the
uploads and downloads themselves are real.

## Project layout

```
src/unidrive/
  engine.py          core: placement, splitting, CRUD, usage, drain, rebuild
  catalog.py         SQLite folder tree + piece locations
  accounts.py        connected accounts; builds a backend per account
  backends/gdrive.py Google Drive backend (OAuth, upload/download/delete)
  backends/local.py  simulated drive for demos and tests
  secrets.py         master key (OS keychain, or the UNIDRIVE_MASTER_KEY env var)
  crypto.py          encryption of stored pieces and their metadata
  paths.py           path/name validation
  categories.py      file-type buckets for the storage view
  jobs.py            background tasks (Google sign-in, moving files)
  cli.py             `unidrive` command
  manifest.py, keyslot.py, devices.py   multi-computer sync, passphrase
  web/app.py         web server + API (local only)
  web/static/        web app (HTML/CSS/JS, logo)
tests/               automated tests
scripts/live_test.py live test against real Google accounts
scripts/build_server.py  builds the bundled engine (dist-server/) for the desktop installer
desktop/             Electron + React desktop app (src/main, src/renderer, electron-builder.yml)
android/             Android app (engine/ Kotlin library, app/ Jetpack Compose UI)
spec/                byte-level formats and golden test vectors shared by both engines
```

## Known limitations

- Uploads stream through your computer (web uploads are buffered to a temp file first).
- Moving a large file between drives downloads and re-uploads the whole file, so it is slow.
- Desktop installers are unsigned, and the macOS build is Apple Silicon only.
- Empty folders and zero-byte files aren't restored by `rebuild`.
- If a file was split across accounts and one of them is disconnected, the pieces on the other
  accounts stay in place (so reconnecting restores the file) and still use their space.
