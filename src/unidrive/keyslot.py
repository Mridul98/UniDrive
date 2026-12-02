"""Open your files on a new computer with a passphrase: sign in to Google, type it, done.

Your encryption key never changes. A *key slot* is a copy of it locked with a key derived
from your passphrase (scrypt, then AES-256-GCM), stored in UniDrive's folder on each
connected Google account. A new computer that signs in to one account finds the slot and
unlocks it with the passphrase. Changing the passphrase only replaces the slot.

Because the slot sits in your Drive, anyone who gets into a Google account can try guessing
the passphrase offline. That is why the passphrase must be long, the derivation is
deliberately slow and memory-hungry, and slot settings read back from a drive are checked
before use (a planted slot can't make this computer burn memory). Without the passphrase
the other ways in (approval from another computer, a saved pairing code) still work.
"""

from __future__ import annotations

import base64
import io
import json
import logging
import os
import time
import unicodedata

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.scrypt import Scrypt

from . import manifest, secrets
from .errors import ConfigError, UniDriveError

log = logging.getLogger("unidrive")

KIND = "keyslot"
MIN_LENGTH = 14
_N = 2 ** 18            # scrypt cost for new slots (~256 MB, about half a second)
_ALLOWED_N = {2 ** 16, 2 ** 17, 2 ** 18}
_R, _P = 8, 1
_MAX_BYTES = 4096
_COMMON = ("password", "qwerty", "letmein", "123456", "unidrive", "iloveyou")
_failures = {"count": 0}


def _b64(raw: bytes) -> str:
    return base64.b64encode(raw).decode("ascii")


def _unb64(text: str) -> bytes:
    return base64.b64decode(text.encode("ascii"), validate=True)


def _norm(passphrase: str) -> str:
    """Same text whichever way the keyboard produced it, minus stray spaces at the ends."""
    return unicodedata.normalize("NFKC", passphrase).strip()


def check_passphrase(passphrase: str) -> None:
    """Refuse passphrases that are too easy to guess. Raises ConfigError with advice."""
    advice = ("Use at least 14 characters. Four or five unrelated words you choose yourself "
              "work well.")
    p = _norm(passphrase)
    if len(p) < MIN_LENGTH or len(set(p.lower())) < 6:
        raise ConfigError(f"That passphrase is too short or too repetitive. {advice}")
    if p.isdigit() or any(word in p.lower() for word in _COMMON):
        raise ConfigError(f"That passphrase is too easy to guess. {advice}")


def _wrap_key(passphrase: str, salt: bytes, n: int) -> bytes:
    return Scrypt(salt=salt, length=32, n=n, r=_R, p=_P).derive(passphrase.encode("utf-8"))


def _aad(kfp: str, n: int) -> bytes:
    return f"unidrive keyslot v1|{kfp}|scrypt|{n}|{_R}|{_P}".encode("ascii")


def make_slot(passphrase: str, key: str, kfp: str) -> bytes:
    """Lock `key` (the Fernet key text) with the passphrase. Returns the slot's JSON bytes."""
    salt, nonce = os.urandom(16), os.urandom(12)
    sealed = AESGCM(_wrap_key(passphrase, salt, _N)).encrypt(
        nonce, key.encode("ascii"), _aad(kfp, _N))
    return json.dumps({"v": 1, "kdf": "scrypt", "n": _N, "r": _R, "p": _P, "kfp": kfp,
                       "salt": _b64(salt), "nonce": _b64(nonce), "ct": _b64(sealed)},
                      separators=(",", ":")).encode("utf-8")


def open_slot(raw: bytes, passphrase: str) -> str | None:
    """The key inside a slot, or None if this isn't a usable slot or the passphrase is wrong."""
    try:
        if len(raw) > _MAX_BYTES:
            return None
        slot = json.loads(raw.decode("utf-8"))
        if (slot["v"], slot["kdf"], slot["r"], slot["p"]) != (1, "scrypt", _R, _P):
            return None
        n, kfp = slot["n"], slot["kfp"]
        if n not in _ALLOWED_N or not isinstance(kfp, str) or len(kfp) != 16:
            return None  # refuse settings that would make us spend lots of memory
        key = AESGCM(_wrap_key(passphrase, _unb64(slot["salt"]), n)).decrypt(
            _unb64(slot["nonce"]), _unb64(slot["ct"]), _aad(kfp, n)).decode("ascii")
        secrets.parse_pairing(key)                   # must be a real key
        if manifest.key_fingerprint(secrets.master_key_of(key)) != kfp:
            return None
        return key
    except (InvalidTag, KeyError, TypeError, ValueError, UnicodeError, ConfigError):
        return None


def _flag(drive):
    return drive.settings.home / ".passphrase-set"


def _put(drive, aid: str, raw: bytes, kfp: str) -> str:
    return drive.accounts.backend(aid).upload(io.BytesIO(raw), len(raw),
                                              {"ud_kind": KIND, "ud_kfp": kfp}, "")


def _slots(drive, kfp: str | None = None):
    """Yield (account id, object) for every key slot on the connected drives."""
    only = {"ud_kind": KIND, **({"ud_kfp": kfp} if kfp else {})}
    for a in drive.accounts.list():
        try:
            for obj in drive.accounts.backend(a.id).list_objects(only):
                yield a.id, obj
        except Exception:
            log.warning("Key slot: could not read %s", a.label, exc_info=True)


def _download(drive, aid: str, obj) -> bytes | None:
    if obj.size > _MAX_BYTES:
        return None
    out = io.BytesIO()
    try:
        drive.accounts.backend(aid).download(obj.remote_id, out)
    except Exception:
        return None
    return out.getvalue()


# ------------------------------------------------------------------ public actions
def set_passphrase(drive, passphrase: str) -> int:
    """Create or replace the slot on every reachable drive. Returns how many were written."""
    check_passphrase(passphrase)
    passphrase = _norm(passphrase)
    if not drive.accounts.list():
        raise UniDriveError("Connect a Google account first.")
    key = secrets.export_key()
    kfp = manifest.key_fingerprint(secrets.master_key())
    raw = make_slot(passphrase, key, kfp)
    old = list(_slots(drive, kfp))
    written = 0
    for a in drive.accounts.list():
        try:
            _put(drive, a.id, raw, kfp)
            written += 1
        except Exception:
            log.warning("Key slot: could not write to %s", a.label, exc_info=True)
    if not written:
        raise UniDriveError("Couldn't reach your Google accounts. Try again.")
    for aid, obj in old:  # only after the new slot is safely stored
        try:
            drive.accounts.backend(aid).delete(obj.remote_id)
        except Exception:
            log.warning("Key slot: old copy not removed", exc_info=True)
    drive.settings.ensure_home()
    _flag(drive).write_text("set\n")
    os.chmod(_flag(drive), 0o600)
    drive.confirm_key_backup()  # a passphrase counts as a backup of the key
    _failures["count"] = 0
    return written


def status(drive) -> dict:
    """{"set": a slot for this computer's key exists, "found": slots on the drives}."""
    kfp = manifest.key_fingerprint(secrets.master_key())
    mine = sum(1 for _ in _slots(drive, kfp))
    return {"set": mine > 0, "found": sum(1 for _ in _slots(drive))}


def unlock(drive, passphrase: str) -> None:
    """New computer: open a slot found on the connected drives and adopt its key."""
    passphrase = _norm(passphrase)
    if _failures["count"] >= 3:
        time.sleep(min(2 ** (_failures["count"] - 2), 30))  # slow down guessing
    for aid, obj in _slots(drive):
        raw = _download(drive, aid, obj)
        key = open_slot(raw, passphrase) if raw is not None else None
        if key is not None:
            _failures["count"] = 0
            drive.apply_pairing(key, replace=not drive.has_stored_files())
            return
    _failures["count"] += 1
    raise ConfigError("That passphrase didn't work. Check it and try again.")


def remove(drive) -> int:
    """Delete the slots (the passphrase stops working). Other ways in are unaffected."""
    removed = 0
    for aid, obj in list(_slots(drive)):
        try:
            drive.accounts.backend(aid).delete(obj.remote_id)
            removed += 1
        except Exception:
            log.warning("Key slot: could not remove one", exc_info=True)
    _flag(drive).unlink(missing_ok=True)
    return removed


def replicate(drive) -> None:
    """Keep a copy of this key's slot on every connected drive (e.g. one added later)."""
    kfp = manifest.key_fingerprint(secrets.master_key())
    have: dict[str, object] = {}
    for aid, obj in _slots(drive, kfp):
        have.setdefault(aid, obj)
    if not have or len(have) == len(drive.accounts.list()):
        return
    aid, obj = next(iter(have.items()))
    raw = _download(drive, aid, obj)
    if raw is None:
        return
    for a in drive.accounts.list():
        if a.id in have:
            continue
        try:
            _put(drive, a.id, raw, kfp)
        except Exception:
            log.warning("Key slot: could not copy to %s", a.label, exc_info=True)
