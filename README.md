<p align="center">
  <img src="assets/logo.jpg" width="120" alt="UniDrive logo">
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
  sees every file. Add a computer with a passphrase, a pairing code, or by approving it from
  another computer.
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

> **Other computers and your phone don't repeat this.** The pairing code from your first computer
> carries the sign-in client, so a new device just scans or pastes it. See
> [Use it on more than one computer](#use-unidrive-on-more-than-one-computer).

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

<p>
  <img src="docs/screenshots/android-signin.png" width="200" alt="Android sign-in screen with Scan QR code">
  <img src="docs/screenshots/android-guide-1.png" width="200" alt="Google setup, step 1">
  <img src="docs/screenshots/android-guide-3.png" width="200" alt="Google setup, step 3">
</p>

### Install

Download `UniDrive-<version>.apk` from the [latest release](../../releases/latest), open it on the
phone and allow "install unknown apps" for the browser or file manager you used. Updates install
over the old version as long as they are signed with the same key.

### Sign in on the phone

You sign in to **one** Google account. UniDrive finds the rest of your pool by itself, so you do
not sign in to each account.

1. **On a computer where UniDrive is set up**, open **Settings → Pair another computer** and tap
   **Show code**. A QR code appears next to the pairing code.
2. **On the phone**, tap **Scan QR code** and point the camera at it. (Scanning uses Google Play
   services and needs no camera permission. Without Play services, copy the code, send it to the
   phone and tap **Or paste from clipboard**.)
3. Tap **Sign in with Google** and choose one account from your pool.

The pairing code unlocks all your files, so show it only to your own devices, and hide it again
when you are done.

**Starting from scratch?** You don't need a computer first. On the sign-in screen tap **New to
UniDrive? Create a new pool**, enter your Google client (or follow the walkthrough to make one),
choose a passphrase and sign in to one Google account. The phone makes your key, locks it with the
passphrase, and sets up the pool. Later you can add more Google accounts, and open the same pool on
another phone or computer with that passphrase. Write the passphrase down: nobody can reset it. If
the Google account already has a pool, the app tells you to open it instead of creating a second one.

<details>
<summary><b>No computer set up yet? Create the Google sign-in client on the phone</b></summary>

A pairing code already carries your Google sign-in client. If you start from a passphrase on a
phone and have no client yet, tap **Use my passphrase instead**, then **I don't have a client yet**.
The app walks you through the same five steps as the desktop app, opening each Google page and
giving you the exact values to copy:

| Step | What you do |
| --- | --- |
| 1. Create a project | Open Google Cloud and create a project named `UniDrive`. |
| 2. Turn on the Drive API | Enable the Google Drive API for that project. |
| 3. Set up the consent screen | App name `UniDrive`, your own email, audience **External** (or **Internal** for a company Workspace), the `drive.file` scope, and your Gmail addresses as test users. |
| 4. Create the sign-in client | Create an OAuth client of type **Desktop app** and download its JSON. |
| 5. Give the file to UniDrive | Choose the downloaded `client_secret….json`. The app checks it and fills in your client ID and secret. |

<p>
  <img src="docs/screenshots/android-guide-3.png" width="200" alt="Step 3: consent screen values to copy">
  <img src="docs/screenshots/android-guide-4.png" width="200" alt="Step 4: create the OAuth client">
  <img src="docs/screenshots/android-guide-5.png" width="200" alt="Step 5: choose the downloaded file">
</p>

Only a **Desktop app** client works. The app refuses a Web application client and any file that
points sign-in at a non-Google server. While the Google app is in Testing mode, sign-ins expire
after 7 days; tap **Publish app** under Audience in Google Auth Platform to stop that.

</details>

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
| **Files only** | A shared phone can't see or change your key, passphrase, pairing codes or Google accounts. Those stay on the computer. |
| **Sessions end** | A phone is signed out after an hour unused or after 12 hours, and when you stop sharing. |
| **Your network only** | Only share on a network you trust, such as your own Wi-Fi or hotspot, not a café or hotel network. |

To listen on one network only (for example your hotspot), use `--bind <address>`. The computer
must stay awake and running while you use it.

</details>

---

## Use UniDrive on more than one computer

Signing in to Google lets a new computer see your **encrypted** pieces, but not the **key** that
opens them. *Pairing* is the safe way to hand that key to a new computer. Pick whichever way is
easiest:

| Way | How | Good for |
|---|---|---|
| **Ask my other computer** | On the new computer connect one Google account, then open *Settings → Pair this computer → Ask my other computer*. The other computer shows "wants to join"; type the code shown on the new screen to approve. | Having both computers in front of you |
| **Scan or paste a code** | On a computer that already works, open *Settings → Pair another computer → Show code*. Paste the code on the new computer, or scan the QR code with the [Android app](#sign-in-on-the-phone). | Phones, or when the old computer isn't handy to approve |
| **Passphrase** | Set one once in *Settings → Set passphrase*. On the new computer open *Settings → Pair this computer* and type it. | The easiest on a new computer, if you choose a long one (14+ characters) |

<img src="docs/screenshots/desktop-pair-qr.png" width="360" alt="Pair another computer: pairing code and QR code">

> **Treat the pairing code like a password.** It unlocks every file you store with UniDrive, and a
> `UD2-…` code also contains your Google sign-in client secret. Share it only with your own
> devices, and never in chat, email or tickets.
>
> **Back it up.** If every computer is lost and you saved neither the code nor a passphrase, the
> files can't be opened by anyone, including us. The app reminds you until you confirm you saved it.

<details>
<summary><b>Why is pairing needed? Some everyday examples</b></summary>

| Scenario | What happens |
|---|---|
| **You get a new laptop.** You sign in to Google there. | It sees the pool's encrypted pieces but can't open them, so you see no files yet. Pair it (approve from your old computer, enter your passphrase, or paste your code) and every file appears. |
| **Someone gets into one of your Google accounts** (stolen password, or you shared the account). | They see only random-looking pieces with unreadable names. Without the key they can't read or even list your files. This is the protection pairing gives you. |
| **Your only computer is stolen or broken.** | Install UniDrive on a new computer, sign in, and unlock with your passphrase or your saved pairing code. Nothing was stored only on the old computer, so no file is lost. |
| **You never set a passphrase or saved a code, and every computer is lost.** | The files can't be opened by anyone, including us. That's why the app reminds you to back up your code until you confirm. |
| **A new computer has no Google client file.** | A `UD2-…` pairing code carries the Google client too, so the new computer needs no setup. |

</details>

<details>
<summary><b>More about each way, and how computers stay in sync</b></summary>

No server is involved: the Google Drives themselves are the shared state. Syncing never deletes
anything from a drive, and a computer that can't reach a drive keeps what it knows about that
drive's files.

- **Sync.** Every computer reads the drives (every 60 s, or Refresh/F5) so new, renamed, moved
  and deleted files appear everywhere. `unidrive sync` does it by hand.
- **Passphrase.** *Settings → Set passphrase* locks a copy of your key with a passphrase
  (scrypt + AES-256-GCM) and stores it on your drives; your files are not re-encrypted. Use a long
  one: anyone who gets into a Google account could try to guess it offline. A forgotten
  passphrase can't be recovered, but the other ways in still work.
- **Ask my other computer.** The key travels encrypted through the drive (X25519 + AES-256-GCM).
  The rest of your accounts connect themselves from an encrypted *pool manifest* kept on the
  drives.
- **Code.** `UD1-…` carries the key; `UD2-…` also carries your own Google client. You can also
  use `unidrive key export` / `unidrive key import`. The QR code is drawn only while the code is
  shown.
- **See your computers.** *Settings → Your other computers* lists every computer using your
  files. (Removing a computer isn't offered yet. To cut off a lost one, remove UniDrive's access
  at myaccount.google.com/permissions.)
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
- **Lost key = lost files.** Without the key, a passphrase, or a computer that has it, files
  can't be opened. Back up your pairing code.
- **One copy by default.** Automatically placed files have a single copy. For files you can't
  afford to lose, pick two or more accounts (*Save to* or *Locations*).
- **Google Docs, Sheets and Slides** created inside Google aren't pooled, only files uploaded
  via UniDrive.

<details>
<summary><b>How does UniDrive keep my files private?</b></summary>

| | |
|---|---|
| **Encrypted before upload** | Every file is scrambled on your device before it leaves it. Google only ever stores random-looking pieces. File names, folders and sizes are hidden too. |
| **One key, yours** | A single master key protects everything. It never leaves your devices unprotected. Without it, nobody can read your files, including Google and us. |
| **Your passphrase guards the key** | The passphrase (at least 14 characters) is deliberately slow to guess. On Android the key is kept in the phone's secure storage. |
| **Sign in once** | Your account list is stored encrypted in your drives. That's why one sign-in on a new device connects the rest, and only someone with your key can read that list. |
| **Adding a device** | A pairing code or QR carries the key to your other device. Treat it like a password and show it only while pairing. |
| **Narrow Google access** | UniDrive can only see files it created, never the rest of your Drive. |

**What it can't protect you from:** losing both your passphrase and your recovery code (your files
can't be recovered), or someone getting hold of your pairing code or an unlocked device that
has your key. UniDrive hasn't been independently security-audited.

Want the details? See [Security design](#security-design).

</details>

<details>
<summary><b>Why do I need my own Google client?</b></summary>

| | |
|---|---|
| **You own it** | Your Google Cloud project, your consent screen, your quota. Nobody can disable it for you, and no one else sees your usage. |
| **Private** | The client only identifies the *app* to Google. Files are encrypted before upload and sign-ins stay on your computers. |
| **One client for all your computers** | UniDrive only sees files created through the same client, so every computer must use yours. The pairing code carries it, so you set it up once. |
| **Testing mode** | While your Google app is in *Testing*, only addresses added as **Test users** (max 100) can sign in, and sign-ins expire every 7 days. Publish the app ("In production") to remove both. `drive.file` is a non-sensitive scope, so no security assessment is needed. |
| **Treat the code like a password** | A `UD2-…` code contains your key and your client secret. Share it only with your own computers. |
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
  must sign in through the same Google OAuth client. The pairing code carries it, or ship it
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
git clone https://github.com/Mridul98/UniDrive.git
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
  manifest.py, devicepair.py, keyslot.py, devices.py   multi-computer sync, pairing, passphrase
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
