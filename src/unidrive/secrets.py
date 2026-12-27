"""The master key: encrypts OAuth tokens and stored pieces.

Where the key lives:
- On your own computer: the OS keychain (macOS Keychain / Windows Credential Manager /
  Secret Service), never next to the encrypted data.
- On a server: the UNIDRIVE_MASTER_KEY environment variable, injected from the hosting
  platform's secret manager. Losing this key means losing access to every stored file,
  so back it up somewhere safe.

Tokens are encrypted with Fernet (AES-128-CBC + HMAC-SHA256); pieces use keys derived
from the same master key (see crypto.py).
"""

from __future__ import annotations

import base64
import hashlib
import json
import os
import re
import threading
from dataclasses import dataclass

import keyring
from cryptography.fernet import Fernet, InvalidToken
from keyring.errors import KeyringError

from .errors import ConfigError, KeyConflict

_SERVICE = "unidrive"
_KEY_NAME = "token-encryption-key"
ENV_VAR = "UNIDRIVE_MASTER_KEY"
POOL_VAR = "UNIDRIVE_POOL_ID"   # set by the desktop app when this device has several pools
_POOL_ID = re.compile(r"[a-z0-9]{8,32}")


def key_name() -> str:
    """The keychain entry for this pool's key. Each pool on a device has its own entry; the
    first (and older installs) use the plain name, so nothing moves on upgrade."""
    pool = os.environ.get(POOL_VAR, "")
    if not pool:
        return _KEY_NAME
    if not _POOL_ID.fullmatch(pool):
        raise ConfigError(f"{POOL_VAR} must be 8-32 lowercase letters or digits.")
    return f"{_KEY_NAME}:{pool}"

_lock = threading.Lock()
_keychain_key: str | None = None


def generate_key() -> str:
    return Fernet.generate_key().decode("ascii")


def _key_string() -> str:
    global _keychain_key
    env = os.environ.get(ENV_VAR)
    if env:
        try:
            Fernet(env.encode("ascii"))
        except (ValueError, UnicodeEncodeError):
            raise ConfigError(f"{ENV_VAR} is not a valid key. Create one with "
                              "`unidrive generate-key`.") from None
        return env
    with _lock:
        if _keychain_key is None:
            try:
                key = keyring.get_password(_SERVICE, key_name())
                if key is None:
                    key = generate_key()
                    keyring.set_password(_SERVICE, key_name(), key)
            except KeyringError as exc:
                # Refuse to fall back to plaintext storage.
                raise ConfigError(
                    "No OS keychain is available to protect Google tokens. "
                    f"UniDrive will not store tokens unencrypted (set {ENV_VAR} on a server)."
                ) from exc
            _keychain_key = key
        return _keychain_key


_PAIR_PREFIX = "UD1-"      # key only
_PAIR_PREFIX_V2 = "UD2-"   # key + the Google sign-in client, with a checksum


@dataclass(frozen=True)
class Pairing:
    key: str
    client_id: str | None = None
    client_secret: str | None = None


def export_key() -> str:
    """The master key as text, for locking into a key slot. Handle with care."""
    return _key_string()


def _group(raw: bytes) -> str:
    text = base64.b32encode(raw).decode("ascii").rstrip("=")
    return "-".join(text[i:i + 4] for i in range(0, len(text), 4))


def _ungroup(body: str) -> bytes:
    body = body.replace("-", "").upper()
    return base64.b32decode(body + "=" * (-len(body) % 8))


def parse_pairing(code: str) -> Pairing:
    """Read a pairing code (UD1-/UD2-…) or a raw key. Raises ConfigError if it is invalid."""
    bad = ConfigError("That is not a valid pairing code. Check it and try again.")
    text = "".join(code.split())
    client_id = client_secret = None
    try:
        upper = text.upper()
        if upper.startswith(_PAIR_PREFIX):
            text = base64.urlsafe_b64encode(_ungroup(text[len(_PAIR_PREFIX):])).decode("ascii")
        elif upper.startswith(_PAIR_PREFIX_V2):
            raw = _ungroup(text[len(_PAIR_PREFIX_V2):])
            body, check = raw[:-4], raw[-4:]
            if len(body) <= 32 or hashlib.sha256(body).digest()[:4] != check:
                raise bad  # a mistyped or truncated code
            extra = json.loads(body[32:].decode("utf-8"))
            client_id, client_secret = extra["i"], extra["s"]
            if not (isinstance(client_id, str) and isinstance(client_secret, str)):
                raise bad
            text = base64.urlsafe_b64encode(body[:32]).decode("ascii")
        Fernet(text.encode("ascii"))
    except ConfigError:
        raise
    except (ValueError, UnicodeError, TypeError, KeyError):
        raise bad from None
    return Pairing(text, client_id, client_secret)


def parse_pairing_code(code: str) -> str:
    """Just the key from a pairing code (or raw key). Raises ConfigError."""
    return parse_pairing(code).key


def import_key(key: str, replace: bool = False) -> None:
    """Store a master key exported from another computer in this computer's OS keychain."""
    key = parse_pairing_code(key)
    if os.environ.get(ENV_VAR):
        raise ConfigError(f"{ENV_VAR} is set; unset it to use the keychain instead.")
    global _keychain_key
    with _lock:
        try:
            current = keyring.get_password(_SERVICE, key_name())
            if current is not None and current != key and not replace:
                raise KeyConflict(
                    "This computer already stores files under a different key. Replacing the "
                    "key makes those files unreadable here. Re-run with --replace to continue.")
            keyring.set_password(_SERVICE, key_name(), key)
        except KeyringError as exc:
            raise ConfigError("No OS keychain is available to store the key.") from exc
        _keychain_key = key


def forget_key() -> None:
    """Remove this pool's key from the keychain (forgetting the pool on this device only).
    The pool stays in Google Drive and opens again with its passphrase."""
    global _keychain_key
    if os.environ.get(ENV_VAR):
        return  # the key isn't in the keychain here; never touch an entry we didn't use
    with _lock:
        try:
            if keyring.get_password(_SERVICE, key_name()) is not None:
                keyring.delete_password(_SERVICE, key_name())
        except KeyringError as exc:
            raise ConfigError("Couldn't remove the key from the keychain.") from exc
        _keychain_key = None


def master_key() -> bytes:
    """32 bytes of key material for deriving piece/metadata keys."""
    return base64.urlsafe_b64decode(_key_string().encode("ascii"))


def master_key_of(key: str) -> bytes:
    """The key material inside an exported key (for fingerprinting a key we don't hold)."""
    return base64.urlsafe_b64decode(key.encode("ascii"))


def _fernet() -> Fernet:
    return Fernet(_key_string().encode("ascii"))


def encrypt(plaintext: str) -> bytes:
    return _fernet().encrypt(plaintext.encode("utf-8"))


def decrypt(ciphertext: bytes) -> str:
    try:
        return _fernet().decrypt(ciphertext).decode("utf-8")
    except InvalidToken as exc:
        raise ConfigError(
            "Stored Google credentials could not be decrypted (the master key changed?). "
            "Reconnect the account."
        ) from exc
