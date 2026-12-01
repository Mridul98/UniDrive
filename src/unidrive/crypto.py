"""Encryption of stored pieces and their metadata.

In a shared pool, a piece of one member's file may live in another member's Google
Drive. Every piece is therefore encrypted before it leaves UniDrive, so the account
owner only ever sees random bytes, and file names/paths are encrypted too.

Piece format (AES-256-GCM in fixed-size segments, so large pieces stream):

    MAGIC (4) | salt (16) | nonce prefix (7) | segment 0 | segment 1 | ...

    key       = HKDF-SHA256(master key, salt, "unidrive piece v1")
    segment i = AES-GCM(key, nonce = prefix | i (4 bytes) | last-flag (1 byte),
                        plaintext, associated data = header)

The segment counter and last-flag in the nonce mean segments can't be reordered,
dropped or truncated without the authentication check failing.
"""

from __future__ import annotations

import base64
import io
import os

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDF

from .errors import IntegrityError

MAGIC = b"UDE1"
SEGMENT = 1024 * 1024
TAG = 16
HEADER = len(MAGIC) + 16 + 7
_TEXT_PREFIX = "ude1:"


def _derive(master: bytes, salt: bytes, info: bytes) -> bytes:
    return HKDF(algorithm=hashes.SHA256(), length=32, salt=salt, info=info).derive(master)


def _segments(length: int) -> int:
    return max(1, -(-length // SEGMENT))


def ciphertext_size(length: int) -> int:
    return HEADER + length + _segments(length) * TAG


def _nonce(prefix: bytes, i: int, last: bool) -> bytes:
    return prefix + i.to_bytes(4, "big") + (b"\x01" if last else b"\x00")


class EncryptingReader(io.RawIOBase):
    """Seekable stream of the ciphertext of `src` (a seekable plaintext of `length` bytes).

    Encryption is deterministic for a given reader (fixed key and nonces), so a resumable
    upload that seeks back and re-reads gets identical bytes.
    """

    def __init__(self, src, length: int, master: bytes):
        salt, prefix = os.urandom(16), os.urandom(7)
        self._header = MAGIC + salt + prefix
        self._prefix = prefix
        self._aead = AESGCM(_derive(master, salt, b"unidrive piece v1"))
        self._src, self._len = src, length
        self._nseg = _segments(length)
        self.size = ciphertext_size(length)
        self._pos = 0
        self._cache: tuple[int, bytes] = (-1, b"")

    def readable(self) -> bool:
        return True

    def seekable(self) -> bool:
        return True

    def tell(self) -> int:
        return self._pos

    def seek(self, offset: int, whence: int = os.SEEK_SET) -> int:
        base = {os.SEEK_SET: 0, os.SEEK_CUR: self._pos, os.SEEK_END: self.size}[whence]
        if base + offset < 0:
            raise ValueError("negative seek position")
        self._pos = base + offset
        return self._pos

    def _segment(self, i: int) -> bytes:
        if self._cache[0] == i:
            return self._cache[1]
        start = i * SEGMENT
        want = min(SEGMENT, self._len - start)
        self._src.seek(start)
        buf = bytearray()
        while len(buf) < want:
            got = self._src.read(want - len(buf))
            if not got:
                raise IntegrityError("The file changed while it was being uploaded.")
            buf += got
        ct = self._aead.encrypt(_nonce(self._prefix, i, i == self._nseg - 1), bytes(buf),
                                self._header)
        self._cache = (i, ct)
        return ct

    def read(self, n: int = -1) -> bytes:
        if n is None or n < 0:
            n = self.size - self._pos
        out = bytearray()
        while n > 0 and self._pos < self.size:
            if self._pos < HEADER:
                chunk = self._header[self._pos:self._pos + n]
            else:
                rel = self._pos - HEADER
                i, off = divmod(rel, SEGMENT + TAG)
                chunk = self._segment(i)[off:off + n]
            out += chunk
            self._pos += len(chunk)
            n -= len(chunk)
        return bytes(out)

    def readinto(self, b) -> int:
        data = self.read(len(b))
        b[:len(data)] = data
        return len(data)


class DecryptingWriter(io.RawIOBase):
    """Accepts ciphertext via write() and writes verified plaintext to `out`.

    Call finish() at the end: it authenticates the final segment, so a truncated
    piece is rejected rather than silently accepted.
    """

    def __init__(self, out, master: bytes):
        self._out, self._master = out, master
        self._buf = bytearray()
        self._aead: AESGCM | None = None
        self._header = b""
        self._i = 0

    def writable(self) -> bool:
        return True

    def _open(self, last: bool, ct: bytes) -> None:
        try:
            pt = self._aead.decrypt(_nonce(self._header[20:], self._i, last), ct, self._header)
        except InvalidTag:
            raise IntegrityError("A stored piece failed its integrity check.") from None
        self._out.write(pt)
        self._i += 1

    def write(self, b) -> int:
        self._buf += b
        if self._aead is None and len(self._buf) >= HEADER:
            header = bytes(self._buf[:HEADER])
            if header[:4] != MAGIC:
                raise IntegrityError("A stored piece isn't in UniDrive's encrypted format.")
            self._header = header
            self._aead = AESGCM(_derive(self._master, header[4:20], b"unidrive piece v1"))
            del self._buf[:HEADER]
        # Keep at least one full segment buffered: we only know which is last at finish().
        while self._aead is not None and len(self._buf) > SEGMENT + TAG:
            self._open(False, bytes(self._buf[:SEGMENT + TAG]))
            del self._buf[:SEGMENT + TAG]
        return len(b)

    def finish(self) -> None:
        if self._aead is None or len(self._buf) < TAG:
            raise IntegrityError("A stored piece is incomplete.")
        self._open(True, bytes(self._buf))
        self._buf.clear()


def encrypt_text(master: bytes, text: str) -> str:
    """Encrypt short metadata (e.g. a piece's description) for storage on a drive."""
    nonce = os.urandom(12)
    key = _derive(master, b"", b"unidrive metadata v1")
    ct = AESGCM(key).encrypt(nonce, text.encode("utf-8"), None)
    return _TEXT_PREFIX + base64.urlsafe_b64encode(nonce + ct).decode("ascii")


def decrypt_text(master: bytes, value: str) -> str:
    """Inverse of encrypt_text. Plain (legacy, unencrypted) values are returned as is."""
    if not value.startswith(_TEXT_PREFIX):
        return value
    try:
        raw = base64.urlsafe_b64decode(value[len(_TEXT_PREFIX):].encode("ascii"))
        key = _derive(master, b"", b"unidrive metadata v1")
        return AESGCM(key).decrypt(raw[:12], raw[12:], None).decode("utf-8")
    except (ValueError, InvalidTag) as exc:
        raise IntegrityError("Stored metadata failed its integrity check.") from exc
