<p align="center">
  <img src="assets/logo.svg" width="88" alt="UniDrive logo">
</p>

<h1 align="center">UniDrive</h1>
<p align="center"><b>Many Google Drive accounts. One drive.</b><br>
Proof of concept</p>

---

UniDrive pools several Google Drive accounts into **one drive**, as a desktop app (macOS and
Windows) or in your browser.
Upload, download, rename, move and delete files as if everything lived in one place, with
no logging into each account and no manual bookkeeping of which drive still has space.

**There is no server.** Your Google Drives are the only shared state. Install UniDrive on any
computer, unlock it with your key (or passphrase), and every file is there. Nothing runs in
the cloud and nothing is hosted for you.

![Files view](docs/screenshots/files.png)

![Storage view](docs/screenshots/storage.png)

## Features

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
  rebuilt from the drives (`unidrive sync`, or `rebuild`), so losing a computer loses no files.
- **Optional: share it with others (hosted mode).** If you do want a server, run UniDrive on one
  and invite people by email. This is the only mode that needs hosting; everything else is serverless.
- **Live upload progress.** The bar first shows the file being read, then the real upload to
  your drives, so it only says *Done* when your file is safely stored.
- **Use it on several computers, no server.** The drives are the shared state: every computer
  sees every file. Add a computer with a passphrase, a pairing code, or by approving it from
  another computer (see *Using more than one computer*).
- **Desktop app.** Installable on macOS and Windows with its own built-in engine (no Python needed).
- **Encrypted pieces.** Every stored piece and its metadata is encrypted (AES-256-GCM), so
  whoever owns a Google account in the pool sees only unreadable pieces, never your files or
  file names.
- **Manage accounts in the app.** Connect, reconnect, pause or disconnect Google accounts from
  the Accounts tab. Disconnecting never moves or deletes files: they stay in that Google
  account and come back when you reconnect it.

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
  through a server.
- **Same Google client everywhere.** UniDrive only sees files it created, so every computer
  must sign in through the same Google OAuth client. The pairing code carries it, or ship it
  built into the app.
- Folders exist only in UniDrive's catalog. In Google Drive you'll just see one folder of
  randomly named pieces. **Manage files through UniDrive, not the Drive website.**
- UniDrive uses Google's narrowest Drive permission (`drive.file`): it can only see files it
  created, never anything else in your Drive.

---

## Getting started

### Install the desktop app

Download the installer from the [Releases page](../../releases): `UniDrive-x.y.z-arm64.dmg`
for Apple Silicon Macs, or the Windows `UniDrive Setup x.y.z.exe` when one is attached.
The app is **unsigned**, so the first launch needs one extra step:

- **macOS:** drag UniDrive to Applications, then right-click it and choose **Open** (or run
  `xattr -cr /Applications/UniDrive.app`).
- **Windows:** on the "Windows protected your PC" screen choose **More info → Run anyway**.

Then connect your Google accounts (Step 2 below). If you're the one building the app for
others, see *Build the desktop app*.

### Requirements (to run from source)

- macOS or Windows (the OS keychain protects sign-ins), Python 3.11+, and [uv](https://docs.astral.sh/uv/)
- Google Chrome or another browser
- One or more Google accounts. Personal Gmail accounts work best: company Google Workspace
  accounts may block apps that haven't been approved by an admin.

```bash
git clone <this repo>
cd unified_storage_system
uv sync
```

To run the desktop app from source: `cd desktop && npm install && npm run dev`.

### Try it first with simulated drives (no Google setup)

Simulated drives are local folders with a size limit, which is handy for a quick demo.

```bash
UNIDRIVE_HOME=~/.unidrive-demo uv run unidrive account add-local work --capacity-mb 60
UNIDRIVE_HOME=~/.unidrive-demo uv run unidrive account add-local personal --capacity-mb 40
UNIDRIVE_HOME=~/.unidrive-demo uv run unidrive serve     # opens http://127.0.0.1:8765
```

### Step 1: Google Cloud setup (one time, ~10 minutes)

This registers UniDrive with Google so your accounts can grant it access.

1. Open the [Google Cloud console](https://console.cloud.google.com/) and create a new
   project (e.g. `UniDrive POC`).
2. **Enable the Google Drive API:** *APIs & Services → Library →* search **Google Drive API**
   *→ Enable*. Wait 2–3 minutes for it to take effect.
3. **OAuth consent screen** (also called *Google Auth Platform*):
   - App name `UniDrive POC`, your email as support/contact, audience **External**.
   - *Data access / Scopes:* add `https://www.googleapis.com/auth/drive.file`.
   - *Audience → Test users:* add **every** Gmail address you'll connect.
4. **Create credentials:** *APIs & Services → Credentials → Create credentials → OAuth client ID*,
   type **Desktop app**. Click **Download JSON**.
5. Start UniDrive (`uv run unidrive serve`), open the **Accounts** tab and click
   **Upload client file**. UniDrive checks the file, accepting only Google's official sign-in
   servers, and stores it readable only by you. The file is git-ignored; never commit it.

   *(Terminal alternative: `uv run unidrive account set-client ~/Downloads/client_secret_….json`)*

### Step 2: Connect your Google accounts

In the **Accounts** tab click **Connect Google account**. A Google sign-in tab opens: pick
the account (use **Use another account** for the 2nd, 3rd, …), click **Continue** on the
"Google hasn't verified this app" screen (expected for your own test app), and approve.
The account appears in the list. Repeat for each account.

From the Accounts tab you can also:

| Action | What it does |
|---|---|
| **Reconnect** | Sign in again (e.g. after the 7-day expiry). Google's page is pre-filled with that account |
| **Pause / Resume** | A paused account gets no new files; existing files stay readable |
| **Disconnect** | UniDrive stops using the account. Nothing is moved or deleted. Files that also have a copy on another account stay available; files stored only there leave UniDrive until you reconnect the account, which restores them |

*(Terminal alternative: `uv run unidrive account add-google`, once per account.)*

### Step 3: Use it

Open the **Files** tab to upload and manage files, and **Storage** for the breakdown by type
and by account.

> **7-day sign-in expiry:** while the Google app is in *Testing* mode, Google expires each
> account's sign-in after 7 days. The Accounts tab then shows **Sign-in expired**: click
> **Reconnect**. No files are lost.
> To avoid this, click **Publish app** on the consent screen.

---

## Optional: run it as a shared server (hosted mode)

Most people don't need this: the desktop app already works across all your computers without
a server. Hosted mode is for a team that wants one web address, with sign-in by invitation.
In it UniDrive runs on a server and several people use it from their browsers:

- **Members sign in with Google.** Only invited email addresses get in. Admins (set in the
  server configuration) invite and remove people in the **Members** tab.
- **One shared drive.** Every member sees and edits the same folder tree.
- **Everyone can add storage.** In **Accounts**, each member connects their own Google
  account(s). Members can pause or disconnect only the accounts *they* added; admins can
  manage all of them. Removing a member disconnects their accounts (files stay in them).

### 1. Google Cloud: a "Web application" client

Use the same Google Cloud project as before (Drive API enabled):

1. *Credentials → Create credentials → OAuth client ID*, type **Web application**.
   Under **Authorized redirect URIs** add `https://YOUR-DOMAIN/auth/callback`. Download the JSON.
2. *OAuth consent screen → Data access:* make sure these scopes are listed: `openid`,
   `…/auth/userinfo.email` and `…/auth/drive.file`.
3. *Audience:* while the app is in **Testing**, add **every member's Gmail and every Gmail
   they'll connect** as a Test user (Google allows up to 100), and sign-ins expire after 7 days.
   To let anyone you invite join without that step, **publish** the app. `drive.file` is
   one of Google's non-sensitive scopes, so publishing doesn't need a security assessment;
   Google may still review the app's name and logo.

### 2. Configuration

| Variable | Example | Meaning |
|---|---|---|
| `UNIDRIVE_PUBLIC_URL` | `https://drive.example.com` | The site's address (must be `https://`) |
| `UNIDRIVE_ADMIN_EMAILS` | `you@gmail.com` | Comma-separated admins; always allowed in |
| `UNIDRIVE_GOOGLE_CLIENT_FILE` | `/secrets/client.json` | The Web application JSON from step 1 |
| `UNIDRIVE_MASTER_KEY` | *(from `unidrive generate-key`)* | Encrypts sign-ins and every stored piece |
| `PORT` | `8080` | Port to listen on behind the platform's HTTPS |
| `FORWARDED_ALLOW_IPS` | `127.0.0.1` | Address of the HTTPS proxy in front of UniDrive |

> **Back up the master key** somewhere safe (e.g. a password manager). Without it, the
> files stored in the pool can't be decrypted. Keep it and the client file in the hosting
> platform's secret manager, never in the repo or the image.

### 3. Deploy

```bash
docker build -t unidrive .
docker run -d --name unidrive -p 127.0.0.1:8080:8080 \
  -v unidrive-data:/data \
  -v /path/to/client.json:/secrets/client.json:ro \
  -e UNIDRIVE_PUBLIC_URL=https://drive.example.com \
  -e UNIDRIVE_ADMIN_EMAILS=you@gmail.com \
  -e UNIDRIVE_GOOGLE_CLIENT_FILE=/secrets/client.json \
  -e UNIDRIVE_MASTER_KEY="$(cat master.key)" \
  unidrive
```

Put an HTTPS reverse proxy in front (e.g. Caddy: `drive.example.com { reverse_proxy 127.0.0.1:8080 }`).
Requirements for any host: **HTTPS**, a **persistent disk** mounted at `/data` (the
catalog is a SQLite file), and **exactly one running instance**. A small VM, or a platform
with persistent volumes, fits; scale-to-zero platforms without a disk (e.g. plain Cloud Run)
do not.

---

## Command-line reference

| Command | What it does |
|---|---|
| `unidrive serve` | Start the web app (this computer only) |
| `unidrive sync` | Read the drives now and update this computer's file list |
| `unidrive serve --hosted` | Start as a shared server (optional, see *hosted mode*) |
| `unidrive generate-key` | Create a master key for a hosted server |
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

### Using more than one computer

No server is involved: the Google Drives themselves are the shared state. Syncing never
deletes anything from a drive, and a computer that can't reach a drive keeps what it knows
about that drive's files.

- **Sync.** Every computer reads the drives (every 60 s, or Refresh/F5) so new, renamed, moved
  and deleted files appear everywhere. `unidrive sync` does it by hand.
- **Passphrase (easiest on a new computer).** *Settings → Set passphrase* locks a copy of your key
  with a passphrase (scrypt + AES-256-GCM) and stores it on your drives; your files are not
  re-encrypted. On a new computer, sign in to Google, open *Settings → Pair this computer* and
  type the passphrase. Use a long one (14+ characters): anyone who gets into a Google account
  could try to guess it offline. A forgotten passphrase can't be recovered, but the other ways in
  below still work.
- **Add a computer.** On the new computer connect one Google account, then open
  *Settings → Pair this computer → Ask my other computer*. The other computer shows
  "wants to join"; type the code shown on the new screen to approve. The key travels
  encrypted through the drive (X25519 + AES-256-GCM). The rest of your accounts connect
  themselves from an encrypted *pool manifest* kept on the drives.
- **Without the other computer.** *Pair another computer → Show code* gives a pairing code
  (`UD1-…`, or `UD2-…` when it also carries your own Google client). Paste it on the new
  computer, or use `unidrive key export` / `unidrive key import`.
- **See your computers.** *Settings → Your other computers* lists every computer using your
  files. (Removing a computer isn't offered yet. To cut off a lost one, remove UniDrive's access
  at myaccount.google.com/permissions.)
- **Back up the code.** If every computer is lost and the code isn't saved, the files can't be
  opened. The app reminds you until you confirm you saved it.
- **Google client.** Put a Desktop-app `client_secret.json` at `desktop/resources/` (git-ignored)
  to ship it with the app, or set `UNIDRIVE_DEFAULT_CLIENT_FILE`; people then never create
  their own. Publish the OAuth consent screen ("In production") so sign-ins don't expire.

### Build the desktop app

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

### Settings

| Variable | Default | Meaning |
|---|---|---|
| `UNIDRIVE_HOME` | `~/.unidrive` | Where the catalog and settings live |
| `UNIDRIVE_RESERVE_MB` | `200` | Space always left free on each account so Gmail/Photos keep working |
| `UNIDRIVE_MAX_UPLOAD_MB` | `10240` | Largest upload accepted by the web app |

---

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

---

## Troubleshooting

| Message | Fix |
|---|---|
| `Google sign-in isn't set up yet` | Upload the client file in the Accounts tab (Step 1.5) |
| `Google Drive API has not been used in project …` | Enable the Drive API (Step 1.2) and wait a few minutes |
| Browser shows `access_denied` / "access blocked" | Add that Gmail address under **Test users** (Step 1.3) |
| Account shows **Sign-in expired** | Click **Reconnect** in the Accounts tab |
| `Google sign-in was cancelled, denied or timed out` | Click Connect again and finish within 5 minutes; check the account is a Test user |
| Desktop app: "could not start the UniDrive engine" | The engine wasn't bundled: run `scripts/build_server.py` first, then rebuild the installer |
| `No OS keychain is available` | Allow Keychain access when macOS asks; UniDrive won't store sign-ins unencrypted |
| `Not enough space` | All accounts together are full (after the per-account reserve); connect another account |

---

## Security design

- **Least privilege:** `drive.file` scope, so UniDrive sees only files it created. Member
  sign-in asks only for the email address.
- **Encryption of stored data:** each piece is encrypted with AES-256-GCM in 1 MB segments,
  using a per-piece key derived (HKDF) from the master key; segment order and truncation are
  authenticated. Recovery metadata (path, size, checksum) is encrypted too. A pool member
  who opens their Google Drive sees only random bytes.
- **Hosted sign-in:** Google OAuth with PKCE and a single-use `state` bound to the browser
  that started it; the ID token is verified and must carry a verified email. Sessions are
  random 256-bit ids in an `HttpOnly`, `Secure`, `SameSite=Lax`, `__Host-` cookie (only a
  hash is stored), with 24 h idle and 7-day absolute expiry. Every API call also needs a
  per-session CSRF token. Sign-in endpoints are rate limited, HSTS is on, and the Host
  header is checked. Members can only change the accounts they added; only admins manage
  members. Sign-ins, invitations, connects/disconnects and deletions are written to an
  audit log (`unidrive.audit`).
- **Sign-in:** Google OAuth with PKCE via a local loopback redirect. Refresh tokens are
  **encrypted at rest** (Fernet) with the key kept in the **macOS Keychain**, never next to the
  data. Short-lived access tokens are never stored.
- **Local state** in `~/.unidrive` is owner-only (folder `0700`, files `0600`).
- **Local mode is local-only:** bound to `127.0.0.1`, Host-header allow-list (blocks DNS
  rebinding), a random per-launch API token sent in a header (never in a URL), strict
  Content-Security-Policy, `no-store` caching, downloads always served as attachments.
- **Input handling:** file and folder names are validated against an allow-list and never
  reach the local filesystem or Drive (stored pieces get random names). All SQL is parameterized.

## Project layout

```
src/unidrive/
  engine.py          core: placement, splitting, CRUD, usage, drain, rebuild
  catalog.py         SQLite folder tree + piece locations
  accounts.py        connected accounts; builds a backend per account
  backends/gdrive.py Google Drive backend (OAuth, upload/download/delete)
  backends/local.py  simulated drive for demos and tests
  secrets.py         master key (OS keychain locally, env var on a server)
  crypto.py          encryption of stored pieces and their metadata
  users.py           members, sessions and Google sign-in state (hosted mode)
  paths.py           path/name validation
  categories.py      file-type buckets for the storage view
  jobs.py            background tasks (Google sign-in, moving files)
  cli.py             `unidrive` command
  manifest.py, devicepair.py, keyslot.py, devices.py   multi-computer sync, pairing, passphrase
  web/app.py         web server + API (local and hosted modes)
  web/static/        web app (HTML/CSS/JS, logo)
tests/               automated tests
scripts/live_test.py live test against real Google accounts
scripts/build_server.py  builds the bundled engine (dist-server/) for the desktop installer
desktop/             Electron + React desktop app (src/main, src/renderer, electron-builder.yml)
```

## Limitations and next steps

- **One server instance (hosted mode only).** The catalog is a SQLite file, so hosted mode runs
  as a single instance with a persistent disk. The serverless desktop mode has no such limit.
- **Lost key = lost files.** Without the key, passphrase or a computer that has it, files can't
  be opened. Back up your pairing code (the app reminds you).
- Everyone in a hosted pool has full access to all files (one shared drive); there are no
  per-folder permissions yet.
- **Copies are opt-in.** Automatically placed files have a single copy; choose two or more
  accounts (Save to / Locations) for files you can't afford to lose.
- Uploads stream through your computer (web uploads are buffered to a temp file first).
- Moving a large file between drives downloads and re-uploads the whole file, so it is slow.
- Desktop installers are unsigned, and the macOS build is Apple Silicon only.
- Google Docs/Sheets/Slides created inside Google aren't pooled, only files uploaded via UniDrive.
- Empty folders and zero-byte files aren't restored by `rebuild`.
- If a file was split across accounts and one of them is disconnected, the pieces on the other
  accounts stay in place (so reconnecting restores the file) and still use their space.
