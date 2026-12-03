"""Pool manifest: sign in to one Google account and the rest of your pool connects itself.

An encrypted list of the pool's accounts (with the sign-ins needed to use them) is kept in
UniDrive's folder on every connected Google account. A new computer that has the key and
one signed-in account reads it and connects the others; accounts added or disconnected on
one computer reach the others on their next sync.

The manifest is AES-256-GCM encrypted with a key derived from the master key (crypto.py),
so reading or forging it needs that key. It is only used on your own computers (never in
the shared-server mode), and each entry is validated before it is trusted.
"""

from __future__ import annotations

import hashlib
import io
import json
import logging
import re

from . import crypto, devices, secrets
from .errors import UniDriveError

log = logging.getLogger("unidrive")

KIND = "manifest"
MAX_BYTES = 1024 * 1024
_EXT_RE = re.compile(r"^[\w.@+:-]{1,128}$")
_TEXT_FIELDS = ("kind", "external_id", "label")


def key_fingerprint(master: bytes) -> str:
    """Public label for which key wrote a manifest (a hash; reveals nothing about the key)."""
    return hashlib.sha256(b"unidrive key fingerprint v1" + master).hexdigest()[:16]


def _valid(entry: object, kinds: tuple[str, ...]) -> bool:
    """Accept only well-formed entries for account kinds this computer syncs."""
    if not isinstance(entry, dict):
        return False
    if not all(isinstance(entry.get(k), str) for k in _TEXT_FIELDS):
        return False
    if entry["kind"] not in kinds or not _EXT_RE.fullmatch(entry["external_id"]):
        return False
    if not isinstance(entry.get("updated"), (int, float)):
        return False
    if entry.get("removed"):
        return True
    if entry["kind"] == "gdrive":
        return isinstance(entry.get("creds"), str) and isinstance(entry.get("folder_id"), str) \
            and len(entry["creds"]) < 20000
    return isinstance(entry.get("settings"), dict)


def _read(drive, aid: str, rid: str, size: int,
          master: bytes) -> tuple[dict[str, dict], dict[str, dict]] | None:
    if size > MAX_BYTES:
        return None
    out = io.BytesIO()
    writer = crypto.DecryptingWriter(out, master)
    try:
        drive.accounts.backend(aid).download(rid, writer)
        writer.finish()
        data = json.loads(out.getvalue().decode("utf-8"))
    except (UniDriveError, ValueError, OSError):
        return None
    except Exception:
        log.warning("Manifest on %s could not be read", aid, exc_info=True)
        return None
    if not isinstance(data, dict) or data.get("v") != 1 or not isinstance(data.get("accounts"), list):
        return None
    accts = {e["external_id"]: e for e in data["accounts"] if _valid(e, drive.manifest_kinds)}
    devs = {e["id"]: e for e in data.get("devices", []) if devices.valid_entry(e)}
    return accts, devs


def local_entries(drive) -> dict[str, dict]:
    """This computer's view: connected accounts plus the ones disconnected on purpose."""
    entries: dict[str, dict] = {}
    with drive.catalog.connect() as db:
        gone = db.execute("SELECT kind, external_id, removed_at FROM account_tombstones"
                          ).fetchall()
        secret_rows = {r["id"]: r["secret"] for r in db.execute(
            "SELECT id, secret FROM accounts")}
    for a in drive.accounts.list():
        if a.kind not in drive.manifest_kinds:
            continue
        entry = {"kind": a.kind, "external_id": a.external_id, "label": a.label,
                 "updated": float(a.settings.get("creds_ts", 0.0)), "removed": False}
        if a.kind == "gdrive":
            try:
                entry["creds"] = secrets.decrypt(secret_rows[a.id])
            except UniDriveError:
                continue  # can't share a sign-in we can't read
            entry["folder_id"] = a.settings.get("folder_id", "")
        else:
            entry["settings"] = a.settings
        entries[a.external_id] = entry
    for r in gone:
        if r["kind"] in drive.manifest_kinds and r["external_id"] not in entries:
            entries[r["external_id"]] = {"kind": r["kind"], "external_id": r["external_id"],
                                         "label": "", "updated": r["removed_at"],
                                         "removed": True}
    return entries


def _same(a: dict, b: dict) -> bool:
    return json.dumps(a, sort_keys=True) == json.dumps(b, sort_keys=True)


def reconcile(drive, listed: dict[str, set[str]], manifests: list[tuple[str, str, int, str]],
              progress=lambda m: None) -> dict:
    """Connect/disconnect accounts to match the newest manifest, then publish ours.

    Returns {"connected": n, "disconnected": n, "published": n, "failed": [labels]}.
    """
    res = {"connected": 0, "disconnected": 0, "published": 0, "failed": []}
    master = secrets.master_key()
    remote: dict[str, dict[str, dict]] = {}          # account id -> its manifest's accounts
    remote_devs: dict[str, dict[str, dict]] = {}     # account id -> its manifest's computers
    kfp = key_fingerprint(master)
    # Manifests written under another key (e.g. a computer that hasn't paired yet) are
    # neither read nor touched.
    manifests = [m for m in manifests if m[3] == kfp]
    for aid, rid, size, _ in manifests:
        got = _read(drive, aid, rid, size, master)
        if got is not None:
            remote.setdefault(aid, {}).update(got[0])
            remote_devs.setdefault(aid, {}).update(got[1])

    # The computers list: register ourselves, adopt newer entries, and notice if we were removed.
    devices.touch_self(drive)
    merged_devs: dict[str, dict] = {}
    for source in [*remote_devs.values(), devices.entries(drive)]:
        for dev_id, e in source.items():
            if dev_id not in merged_devs or e["updated"] > merged_devs[dev_id]["updated"]:
                merged_devs[dev_id] = e
    devices.merge_in(drive, merged_devs)
    local = local_entries(drive)
    merged: dict[str, dict] = {}
    for source in [*remote.values(), local]:
        for ext, entry in source.items():
            if ext not in merged or entry["updated"] > merged[ext]["updated"]:
                merged[ext] = entry

    by_ext = {a.external_id: a for a in drive.accounts.list() if a.kind in drive.manifest_kinds}
    for ext, entry in merged.items():
        acct = by_ext.get(ext)
        if entry.get("removed"):
            if acct is not None and entry["updated"] > float(acct.settings.get("creds_ts", 0.0)):
                drive.disconnect(acct.id)
                res["disconnected"] += 1
            continue
        if acct is None:
            progress(f"Connecting {entry['label']}…")
            try:
                _connect(drive, entry)
                res["connected"] += 1
            except Exception:
                log.warning("Pool manifest: could not connect %s", entry["label"],
                            exc_info=True)
                res["failed"].append(entry["label"])
        elif entry["kind"] == "gdrive" and entry["updated"] > float(
                acct.settings.get("creds_ts", 0.0)) and entry.get("creds") != (
                local.get(ext) or {}).get("creds"):
            _adopt_creds(drive, acct, entry)

    # Publish: every reachable drive should hold exactly the merged manifest.
    final = local_entries(drive)
    for ext, entry in merged.items():
        if ext not in final or entry["updated"] > final[ext]["updated"]:
            final[ext] = entry
    payload = sorted(final.values(), key=lambda e: e["external_id"])
    device_payload = sorted(devices.entries(drive).values(), key=lambda e: e["id"])
    want = {"a": {e["external_id"]: e for e in payload},
            "d": {e["id"]: e for e in device_payload}}
    for acct in drive.accounts.list():
        if acct.id not in listed:
            continue
        have = [(rid, size) for aid, rid, size, _ in manifests if aid == acct.id]
        current = remote.get(acct.id)
        if current is not None and len(have) == 1 and _same(
                {"a": current, "d": remote_devs.get(acct.id, {})}, want):
            continue
        try:
            _publish(drive, acct.id, payload, device_payload, [rid for rid, _ in have],
                     master, kfp)
            res["published"] += 1
        except Exception:
            log.warning("Pool manifest: could not write to %s", acct.label, exc_info=True)
    return res


def _connect(drive, entry: dict) -> None:
    from .backends import gdrive
    if entry["kind"] == "gdrive":
        creds = gdrive.credentials_from_json(entry["creds"])
        acct = drive.accounts.register_google(creds)
        if acct.external_id != entry["external_id"]:
            drive.accounts.remove(acct.id)
            raise UniDriveError("Sign-in belongs to a different Google account.")
        with drive.catalog.connect() as db:
            db.execute("UPDATE accounts SET settings = ? WHERE id = ?", (json.dumps(
                {**acct.settings, "creds_ts": entry["updated"]}), acct.id))
    else:
        drive.accounts._insert(entry["kind"], entry["label"], entry["external_id"], None,
                               entry["settings"])


def _adopt_creds(drive, acct, entry: dict) -> None:
    """Another computer signed in again more recently: use its fresh sign-in."""
    with drive.catalog.connect() as db:
        db.execute("UPDATE accounts SET secret = ?, settings = ? WHERE id = ?",
                   (secrets.encrypt(entry["creds"]),
                    json.dumps({**acct.settings, "creds_ts": entry["updated"]}), acct.id))
    drive.accounts.forget_backend(acct.id)


def _publish(drive, aid: str, entries: list[dict], device_entries: list[dict],
             old: list[str], master: bytes, kfp: str) -> None:
    body = json.dumps({"v": 1, "accounts": entries, "devices": device_entries},
                      separators=(",", ":")).encode("utf-8")
    reader = crypto.EncryptingReader(io.BytesIO(body), len(body), master)
    backend = drive.accounts.backend(aid)
    backend.upload(reader, reader.size, {"ud_kind": KIND, "ud_enc": "1", "ud_kfp": kfp}, "")
    for rid in old:  # only after the new one is safely stored
        try:
            backend.delete(rid)
        except Exception:
            log.warning("Pool manifest: old copy not removed", exc_info=True)
