"""Add a computer by approving it from one you already use (no code to copy).

The Google Drive that both computers can reach is the mailbox, so no server is needed:

1. The new computer signs in to one Google account, makes a throw-away X25519 key pair and
   leaves a *request* (its public key and a device name) in UniDrive's folder there.
2. A computer that already has the key sees the request and shows its verification code.
   The person types the code shown on the new computer, which proves both sides hold the
   same public key (someone with access to the Google account can't swap it unnoticed:
   the codes would differ, and a code is 40 bits so it can't be ground out in real time).
3. On approval, that computer derives a shared secret (X25519 + HKDF-SHA256) and leaves a
   *response* containing the pairing code encrypted with AES-256-GCM.
4. The new computer decrypts it with its private key (which never leaves its memory),
   adopts the key, and both objects are deleted.

Requests expire after 15 minutes. The key itself never appears on the drive unencrypted.
"""

from __future__ import annotations

import base64
import hashlib
import hmac
import io
import json
import logging
import os
import re
import time
import uuid

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric.x25519 import X25519PrivateKey, X25519PublicKey
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDF
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat

from .errors import ConfigError, NotFound, UniDriveError

log = logging.getLogger("unidrive")

REQUEST = "pairreq"
RESPONSE = "pairresp"
TTL_SECONDS = 15 * 60
_ID_RE = re.compile(r"^[0-9a-f]{32}$")
_INFO = b"unidrive device pairing v1"
_PLACEHOLDER = b"UD"  # drives don't like empty files; the data lives in the properties


def _b64(raw: bytes) -> str:
    return base64.urlsafe_b64encode(raw).decode("ascii")


def _unb64(text: str) -> bytes:
    return base64.urlsafe_b64decode(text.encode("ascii"))


def verification_code(pub: bytes) -> str:
    """Short code both screens show, derived from the new computer's public key."""
    digest = hashlib.sha256(b"unidrive pairing code v1" + pub).digest()[:5]
    text = base64.b32encode(digest).decode("ascii")
    return f"{text[:4]}-{text[4:]}"


def _clean_name(name: str) -> str:
    name = "".join(ch for ch in name if ch.isprintable()).strip()[:60]
    return name or "New computer"


def _derive(shared: bytes, request_id: str) -> bytes:
    return HKDF(algorithm=hashes.SHA256(), length=32, salt=None,
                info=_INFO + request_id.encode("ascii")).derive(shared)


def _pub_bytes(key: X25519PrivateKey) -> bytes:
    return key.public_key().public_bytes(Encoding.Raw, PublicFormat.Raw)


def _put(backend, kind: str, props: dict[str, str], description: str) -> str:
    return backend.upload(io.BytesIO(_PLACEHOLDER), len(_PLACEHOLDER),
                          {"ud_kind": kind, **props}, description)


# ----------------------------------------------------------------- new computer
def start_request(drive, device_name: str) -> dict:
    """Leave a pairing request on every connected account. Returns {id, code}."""
    accounts = drive.accounts.list()
    if not accounts:
        raise UniDriveError("Sign in to a Google account first.")
    cancel_request(drive)
    private = X25519PrivateKey.generate()
    pub = _pub_bytes(private)
    rid = uuid.uuid4().hex
    description = json.dumps({"pub": _b64(pub), "name": _clean_name(device_name),
                              "ts": time.time()})
    posted: list[tuple[str, str]] = []
    for a in accounts:
        try:
            posted.append((a.id, _put(drive.accounts.backend(a.id), REQUEST,
                                      {"ud_rid": rid}, description)))
        except Exception:
            log.warning("Pairing: could not post a request on %s", a.label, exc_info=True)
    if not posted:
        raise UniDriveError("Could not reach your Google account. Try again.")
    drive._pair_pending = {"id": rid, "private": private, "posted": posted,
                           "started": time.time()}
    return {"id": rid, "code": verification_code(pub)}


def check_response(drive, replace: bool = False) -> dict:
    """Has the other computer approved? Returns {"status": "waiting"|"approved"|"expired"}.

    On approval this adopts the key (raises KeyConflict if this computer already stores
    files under a different key and `replace` is False).
    """
    pending = getattr(drive, "_pair_pending", None)
    if not pending:
        return {"status": "none"}
    if time.time() - pending["started"] > TTL_SECONDS:
        cancel_request(drive)
        return {"status": "expired"}
    for a in drive.accounts.list():
        try:
            found = list(drive.accounts.backend(a.id).list_objects(
                {"ud_kind": RESPONSE, "ud_for": pending["id"]}))
        except Exception:
            continue
        for obj in found:
            code = _open_response(pending, obj.description)
            if code is None:
                continue
            # A computer that stored nothing has nothing its old key protects.
            drive.apply_pairing(code, replace=replace or not drive.has_stored_files())
            _delete(drive, [(a.id, obj.remote_id)])
            cancel_request(drive)
            return {"status": "approved"}
    return {"status": "waiting"}


def _open_response(pending: dict, description: str) -> str | None:
    try:
        data = json.loads(description)
        epk = X25519PublicKey.from_public_bytes(_unb64(data["epk"]))
        key = _derive(pending["private"].exchange(epk), pending["id"])
        return AESGCM(key).decrypt(_unb64(data["n"]), _unb64(data["ct"]),
                                   pending["id"].encode("ascii")).decode("utf-8")
    except (ValueError, KeyError, TypeError, InvalidTag):
        return None  # not for us, or tampered with


def cancel_request(drive) -> None:
    pending = getattr(drive, "_pair_pending", None)
    drive._pair_pending = None
    if pending:
        _delete(drive, pending["posted"])


# -------------------------------------------------------- computer that approves
def list_requests(drive) -> list[dict]:
    """Pending requests from new computers: {id, name, account_id, remote_id}.

    The verification code is deliberately not included: the person must read it off the
    new computer's screen and type it in.
    """
    found: dict[str, dict] = {}
    now = time.time()
    for a in drive.accounts.list():
        try:
            objs = list(drive.accounts.backend(a.id).list_objects({"ud_kind": REQUEST}))
        except Exception:
            continue
        for obj in objs:
            req = _parse_request(obj)
            if req is None or not (0 <= now - req["ts"] <= TTL_SECONDS):
                if req is not None and now - req["ts"] > TTL_SECONDS:
                    _delete(drive, [(a.id, obj.remote_id)])  # tidy up stale requests
                continue
            found.setdefault(req["id"], {**req, "account_id": a.id, "remote_id": obj.remote_id})
    return [{"id": r["id"], "name": r["name"], "account_id": r["account_id"],
             "remote_id": r["remote_id"]} for r in found.values()]


def _parse_request(obj) -> dict | None:
    rid = obj.properties.get("ud_rid", "")
    try:
        data = json.loads(obj.description)
        pub = _unb64(data["pub"])
        X25519PublicKey.from_public_bytes(pub)
        return {"id": rid, "pub": pub, "name": _clean_name(str(data["name"])),
                "ts": float(data["ts"])} if _ID_RE.fullmatch(rid) else None
    except (ValueError, KeyError, TypeError):
        return None


def approve(drive, request_id: str, typed_code: str) -> None:
    """Approve a request after the person typed the code shown on the new computer."""
    if not _ID_RE.fullmatch(request_id):
        raise NotFound("That request is no longer available.")
    for a in drive.accounts.list():
        try:
            objs = list(drive.accounts.backend(a.id).list_objects(
                {"ud_kind": REQUEST, "ud_rid": request_id}))
        except Exception:
            continue
        for obj in objs:
            req = _parse_request(obj)
            if req is None or time.time() - req["ts"] > TTL_SECONDS:
                continue
            typed = "".join(typed_code.split()).replace("-", "").upper()
            expected = verification_code(req["pub"]).replace("-", "")
            if not hmac.compare_digest(typed.encode(), expected.encode()):
                raise ConfigError("That code doesn't match the one on the new computer. "
                                  "If you didn't start this, choose Deny.")
            ephemeral = X25519PrivateKey.generate()
            key = _derive(ephemeral.exchange(X25519PublicKey.from_public_bytes(req["pub"])),
                          request_id)
            nonce = os.urandom(12)
            sealed = AESGCM(key).encrypt(nonce, drive.pairing_code().encode("utf-8"),
                                         request_id.encode("ascii"))
            _put(drive.accounts.backend(a.id), RESPONSE, {"ud_for": request_id},
                 json.dumps({"epk": _b64(_pub_bytes(ephemeral)), "n": _b64(nonce),
                             "ct": _b64(sealed)}))
            _delete(drive, [(a.id, obj.remote_id)])
            return
    raise NotFound("That request is no longer available.")


def deny(drive, request_id: str) -> None:
    if not _ID_RE.fullmatch(request_id):
        return
    for a in drive.accounts.list():
        try:
            objs = list(drive.accounts.backend(a.id).list_objects(
                {"ud_kind": REQUEST, "ud_rid": request_id}))
        except Exception:
            continue
        _delete(drive, [(a.id, o.remote_id) for o in objs])


def _delete(drive, items: list[tuple[str, str]]) -> None:
    for aid, rid in items:
        try:
            drive.accounts.backend(aid).delete(rid)
        except Exception:
            log.warning("Pairing: could not remove a mailbox object", exc_info=True)
