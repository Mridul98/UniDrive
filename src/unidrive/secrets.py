"""Encryption of OAuth tokens at rest.

Tokens are encrypted with Fernet (AES-128-CBC + HMAC-SHA256). The key lives in the
OS keychain (macOS Keychain / Windows Credential Manager / Secret Service), never
next to the encrypted data in the catalog.
"""

from __future__ import annotations

import keyring
from cryptography.fernet import Fernet, InvalidToken
from keyring.errors import KeyringError

from .errors import ConfigError

_SERVICE = "unidrive"
_KEY_NAME = "token-encryption-key"


def _fernet() -> Fernet:
    try:
        key = keyring.get_password(_SERVICE, _KEY_NAME)
        if key is None:
            key = Fernet.generate_key().decode("ascii")
            keyring.set_password(_SERVICE, _KEY_NAME, key)
    except KeyringError as exc:
        # Refuse to fall back to plaintext token storage.
        raise ConfigError(
            "No OS keychain is available to protect Google tokens. "
            "UniDrive will not store tokens unencrypted."
        ) from exc
    return Fernet(key.encode("ascii"))


def encrypt(plaintext: str) -> bytes:
    return _fernet().encrypt(plaintext.encode("utf-8"))


def decrypt(ciphertext: bytes) -> str:
    try:
        return _fernet().decrypt(ciphertext).decode("utf-8")
    except InvalidToken as exc:
        raise ConfigError(
            "Stored Google credentials could not be decrypted (keychain key changed?). "
            "Re-add the account."
        ) from exc
