"""Write the Google sign-in client that ships inside the desktop app.

Reads UNIDRIVE_GOOGLE_CLIENT_ID / UNIDRIVE_GOOGLE_CLIENT_SECRET (the same repository secrets
the Android build uses) and writes desktop/resources/client_secret.json, which
electron-builder packs into the app. The file is git-ignored and never printed.

It is a Desktop-type client: installed apps can't keep its secret, and Google relies on PKCE
and the loopback redirect instead, so shipping it is expected.
"""

from __future__ import annotations

import json
import os
import re
import sys
from pathlib import Path

OUT = Path(__file__).resolve().parent.parent / "desktop" / "resources" / "client_secret.json"


def main() -> int:
    cid = os.environ.get("UNIDRIVE_GOOGLE_CLIENT_ID", "").strip()
    secret = os.environ.get("UNIDRIVE_GOOGLE_CLIENT_SECRET", "").strip()
    required = "--required" in sys.argv[1:]
    if not cid or not secret:
        print("No Google client secrets set: the app will ask people to add their own client.")
        return 1 if required else 0
    if not re.fullmatch(r"[0-9]+-[a-z0-9]+\.apps\.googleusercontent\.com", cid):
        print("UNIDRIVE_GOOGLE_CLIENT_ID doesn't look like a Google client id.")
        return 1
    body = {"installed": {
        "client_id": cid,
        "client_secret": secret,
        "auth_uri": "https://accounts.google.com/o/oauth2/auth",
        "token_uri": "https://oauth2.googleapis.com/token",
        "redirect_uris": ["http://localhost"],
    }}
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps(body), encoding="utf-8")
    print(f"Wrote the built-in Google client to {OUT.relative_to(OUT.parents[2])}.")
    return 0


if __name__ == "__main__":
    sys.exit(main())
