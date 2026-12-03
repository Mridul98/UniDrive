"""The computers that share this pool.

Each computer registers itself (a random id, its name and platform) in the pool manifest
(manifest.py), so every computer can list the others. This is only a list: nothing here
signs a computer out or removes access. (To cut off a lost computer, remove UniDrive's access
in the Google account at myaccount.google.com/permissions.)
"""

from __future__ import annotations

import json
import os
import re
import socket
import sys
import time
import uuid

HEARTBEAT = 3600   # how often a computer refreshes its "last seen" time
_ID_RE = re.compile(r"^[0-9a-f]{32}$")


def clean_name(name: str) -> str:
    name = "".join(ch for ch in name if ch.isprintable()).strip()[:60]
    return name or "Computer"


def valid_entry(entry: object) -> bool:
    return (isinstance(entry, dict) and isinstance(entry.get("id"), str)
            and bool(_ID_RE.fullmatch(entry["id"])) and isinstance(entry.get("name"), str)
            and len(entry["name"]) <= 80 and isinstance(entry.get("platform"), str)
            and len(entry["platform"]) <= 20
            and all(isinstance(entry.get(k), (int, float))
                    for k in ("added_at", "last_seen", "updated")))


def _id_path(drive):
    return drive.settings.home / "device.json"


def this_device_id(drive) -> str:
    path = _id_path(drive)
    try:
        value = json.loads(path.read_text()).get("id", "")
        if _ID_RE.fullmatch(value):
            return value
    except (OSError, ValueError, AttributeError):
        pass
    drive.settings.ensure_home()
    value = uuid.uuid4().hex
    path.write_text(json.dumps({"id": value}))
    os.chmod(path, 0o600)
    return value


def touch_self(drive) -> None:
    """Make sure this computer is in the list and its 'last seen' time is recent."""
    me, now = this_device_id(drive), time.time()
    with drive.catalog.connect() as db:
        row = db.execute("SELECT removed, last_seen FROM devices WHERE id = ?", (me,)).fetchone()
        if row is None:
            db.execute("INSERT INTO devices (id, name, platform, added_at, last_seen, updated,"
                       " removed) VALUES (?, ?, ?, ?, ?, ?, 0)",
                       (me, clean_name(socket.gethostname()), sys.platform, now, now, now))
        elif not row["removed"] and now - row["last_seen"] > HEARTBEAT:
            db.execute("UPDATE devices SET last_seen = ?, updated = ? WHERE id = ?",
                       (now, now, me))


def entries(drive) -> dict[str, dict]:
    with drive.catalog.connect() as db:
        rows = db.execute("SELECT * FROM devices").fetchall()
    return {r["id"]: {"id": r["id"], "name": r["name"], "platform": r["platform"],
                      "added_at": r["added_at"], "last_seen": r["last_seen"],
                      "updated": r["updated"], "removed": bool(r["removed"])} for r in rows}


def merge_in(drive, merged: dict[str, dict]) -> None:
    """Adopt entries that are newer than ours."""
    mine = entries(drive)
    with drive.catalog.connect() as db:
        for dev_id, e in merged.items():
            if dev_id in mine and mine[dev_id]["updated"] >= e["updated"]:
                continue
            db.execute("INSERT OR REPLACE INTO devices (id, name, platform, added_at, last_seen,"
                       " updated, removed) VALUES (?, ?, ?, ?, ?, ?, ?)",
                       (dev_id, e["name"], e["platform"], e["added_at"], e["last_seen"],
                        e["updated"], int(bool(e.get("removed")))))


def listing(drive) -> list[dict]:
    me = this_device_id(drive)
    out = [{"id": e["id"], "name": e["name"], "platform": e["platform"],
            "added_at": e["added_at"], "last_seen": e["last_seen"], "this": e["id"] == me}
           for e in entries(drive).values() if not e["removed"]]
    return sorted(out, key=lambda d: (not d["this"], d["added_at"]))
