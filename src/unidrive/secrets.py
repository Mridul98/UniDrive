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
import os
import threading

import keyring
from cryptography.fernet import Fernet, InvalidToken
from keyring.errors import KeyringError

from .errors import ConfigError, KeyConflict

_SERVICE = "unidrive"
_KEY_NAME = "token-encryption-key"
ENV_VAR = "UNIDRIVE_MASTER_KEY"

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
                key = keyring.get_password(_SERVICE, _KEY_NAME)
                if key is None:
                    key = generate_key()
                    keyring.set_password(_SERVICE, _KEY_NAME, key)
            except KeyringError as exc:
                # Refuse to fall back to plaintext storage.
                raise ConfigError(
                    "No OS keychain is available to protect Google tokens. "
                    f"UniDrive will not store tokens unencrypted (set {ENV_VAR} on a server)."
                ) from exc
            _keychain_key = key
        return _keychain_key


_PAIR_PREFIX = "UD1-"


def export_key() -> str:
    """The master key as text, for moving to another computer. Handle with care."""
    return _key_string()


def pairing_code() -> str:
    """The master key as a readable code (UD1-ABCD-EFGH-…) to type on another computer."""
    raw = base64.urlsafe_b64decode(_key_string().encode("ascii"))
    text = base64.b32encode(raw).decode("ascii").rstrip("=")
    return _PAIR_PREFIX + "-".join(text[i:i + 4] for i in range(0, len(text), 4))


def parse_pairing_code(code: str) -> str:
    """Accept a pairing code (UD1-…) or a raw key and return the key. Raises ConfigError."""
    text = "".join(code.split())
    try:
        if text.upper().startswith(_PAIR_PREFIX):
            body = text[len(_PAIR_PREFIX):].replace("-", "").upper()
            raw = base64.b32decode(body + "=" * (-len(body) % 8))
            text = base64.urlsafe_b64encode(raw).decode("ascii")
        Fernet(text.encode("ascii"))
    except (ValueError, UnicodeEncodeError, TypeError):
        raise ConfigError("That is not a valid pairing code. Check it and try again.") from None
    return text


def import_key(key: str, replace: bool = False) -> None:
    """Store a master key exported from another computer in this computer's OS keychain."""
    key = parse_pairing_code(key)
    if os.environ.get(ENV_VAR):
        raise ConfigError(f"{ENV_VAR} is set; unset it to use the keychain instead.")
    global _keychain_key
    with _lock:
        try:
            current = keyring.get_password(_SERVICE, _KEY_NAME)
            if current is not None and current != key and not replace:
                raise KeyConflict(
                    "This computer already has a different key. Importing replaces it, and "
                    "Google accounts connected here would need to be reconnected. "
                    "Re-run with --replace to continue.")
            keyring.set_password(_SERVICE, _KEY_NAME, key)
        except KeyringError as exc:
            raise ConfigError("No OS keychain is available to store the key.") from exc
        _keychain_key = key


def master_key() -> bytes:
    """32 bytes of key material for deriving piece/metadata keys."""
    return base64.urlsafe_b64decode(_key_string().encode("ascii"))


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
