<p align="center">
  <img src="assets/logo.svg" width="88" alt="UniDrive logo">
</p>

<h1 align="center">UniDrive</h1>
<p align="center"><b>Many Google Drive accounts. One drive.</b><br>
Proof of concept</p>

---

UniDrive pools several Google Drive accounts into **one drive** with a simple web app.
Upload, download, rename, move and delete files as if everything lived in one place, with
no logging into each account and no manual bookkeeping of which drive still has space.

![Files view](docs/screenshots/files.png)

![Storage view](docs/screenshots/storage.png)

## Features

- **One folder tree** across all your Google accounts, with drag-and-drop upload.
- **Automatic placement.** Each new file goes to the account with the most free space.
- **Big files just work.** A file larger than any single account's free space is split across
  accounts automatically and put back together on download.
- **Storage insights.** Combined capacity, space used **by file type** (images, videos,
  documents, …), how full each account is, and your largest files.
- **Integrity checks.** Every stored piece is SHA-256 verified when downloaded.
- **Recoverable.** If the local file list is lost, `unidrive rebuild` restores it from the drives.
- **Retire an account safely.** `unidrive account drain` moves its files to the other accounts.

## How it works

```
   Web app  /  CLI
          │
          ▼
   UniDrive engine ───► catalog.db   (folder tree + where each file's pieces live)
          │
   ┌──────┼──────────────┐
   ▼      ▼              ▼
 Google  Google   …   Google          each holds a "UniDrive storage (managed - do not edit)"
 acct 1  acct 2       acct N          folder of randomly named pieces
```

- Folders exist only in UniDrive's catalog. In Google Drive you'll just see one folder of
  randomly named pieces. **Manage files through UniDrive, not the Drive website.**
- UniDrive uses Google's narrowest Drive permission (`drive.file`): it can only see files it
  created, never anything else in your Drive.

---

## Getting started

### Requirements

- macOS (uses the Keychain to protect sign-ins), Python 3.11+, and [uv](https://docs.astral.sh/uv/)
- Google Chrome or another browser
- One or more Google accounts. Personal Gmail accounts work best: company Google Workspace
  accounts may block apps that haven't been approved by an admin.

```bash
git clone <this repo>
cd unified_storage_system
uv sync
```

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
5. Put the file in place and restrict it:
   ```bash
   mkdir -p ~/.unidrive && chmod 700 ~/.unidrive
   mv ~/Downloads/client_secret_*.json ~/.unidrive/client_secret.json
   chmod 600 ~/.unidrive/client_secret.json
   ```
   This file is git-ignored. Never commit it.

### Step 2: Connect your Google accounts

Run once **per account**:

```bash
uv run unidrive account add-google
```

A browser tab opens. Pick the account (use **Use another account** for the 2nd, 3rd, …),
click **Continue** on the "Google hasn't verified this app" screen (expected for your own
test app), and approve. Then check:

```bash
uv run unidrive account list
```

### Step 3: Open the app

```bash
uv run unidrive serve        # http://127.0.0.1:8765, Ctrl+C to stop
```

> **7-day sign-in expiry:** while the Google app is in *Testing* mode, Google expires each
> account's sign-in after 7 days. When an account shows as unreachable, run
> `uv run unidrive account add-google` again for it. It reconnects in place, and no files are lost.
> To avoid this, click **Publish app** on the consent screen.

---

## Command-line reference

| Command | What it does |
|---|---|
| `unidrive serve` | Start the web app (this computer only) |
| `unidrive ls [/path]` | List a folder |
| `unidrive put FILE [/dest]` | Upload (`--overwrite` to replace) |
| `unidrive get /path [LOCAL]` | Download (verified before it's saved) |
| `unidrive mv SRC DST` | Move or rename |
| `unidrive rm PATH [-r]` | Delete from every drive |
| `unidrive mkdir PATH [-p]` | Create a folder |
| `unidrive usage` | Combined space and breakdown by file type |
| `unidrive account add-google` | Connect (or reconnect) a Google account |
| `unidrive account add-local LABEL` | Add a simulated drive for demos |
| `unidrive account list` | Show connected accounts and space |
| `unidrive account drain ACCT` | Move an account's files onto the other accounts |
| `unidrive account remove ACCT` | Disconnect a drained account |
| `unidrive rebuild` | Recover the file list from the drives |
| `unidrive gc` | Retry cleanup of pieces whose deletion failed |

Prefix any command with `uv run` (or activate `.venv`).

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
uv run python scripts/live_test.py cleanup   # deletes the test folder and verifies
                                             # nothing is left in Google Drive
```

The split test pretends each account has only 3 MB free, so a 5 MB file must be split; the
uploads and downloads themselves are real.

---

## Troubleshooting

| Message | Fix |
|---|---|
| `OAuth client file not found` | Save the downloaded JSON as `~/.unidrive/client_secret.json` (Step 1.5) |
| `Google Drive API has not been used in project …` | Enable the Drive API (Step 1.2) and wait a few minutes |
| Browser shows `access_denied` / "access blocked" | Add that Gmail address under **Test users** (Step 1.3) |
| Account shows as unreachable, or `Google sign-in failed or expired` | Re-run `uv run unidrive account add-google` for that account |
| `No OS keychain is available` | Allow Keychain access when macOS asks; UniDrive won't store sign-ins unencrypted |
| `Not enough space` | All accounts together are full (after the per-account reserve); connect another account |

---

## Security design

- **Least privilege:** `drive.file` scope, so UniDrive sees only files it created.
- **Sign-in:** Google OAuth with PKCE via a local loopback redirect. Refresh tokens are
  **encrypted at rest** (Fernet) with the key kept in the **macOS Keychain**, never next to the
  data. Short-lived access tokens are never stored.
- **Local state** in `~/.unidrive` is owner-only (folder `0700`, files `0600`).
- **Web app is local-only:** bound to `127.0.0.1`, Host-header allow-list (blocks DNS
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
  secrets.py         token encryption (key in OS keychain)
  paths.py           path/name validation
  categories.py      file-type buckets for the storage view
  cli.py             `unidrive` command
  web/app.py         local web server + API
  web/static/        web app (HTML/CSS/JS, logo)
tests/               automated tests
scripts/live_test.py live test against real Google accounts
```

## Limitations and next steps

- **Single user, single machine.** The catalog is a local SQLite file. A team version would
  move it to a hosted database with company sign-in (SSO).
- **No redundancy yet.** Each piece lives on one account; losing an account loses its pieces.
  Next step: optional replication (each piece on two accounts).
- Uploads stream through your computer (web uploads are buffered to a temp file first).
- Google Docs/Sheets/Slides created inside Google aren't pooled, only files uploaded via UniDrive.
- Empty folders and zero-byte files aren't restored by `rebuild`.
