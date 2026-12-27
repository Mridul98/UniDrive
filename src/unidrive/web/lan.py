"""Sharing UniDrive with a phone or tablet on the same network (`unidrive share`).

The computer keeps the key and does all the work; the other device is only a browser.

- HTTPS only, with a self-signed certificate made for this computer's addresses.
- Signing in takes a one-time PIN shown on this computer. A PIN works for one device;
  a fresh one is shown for the next. Wrong guesses lock sign-in for a growing delay, and
  too many wrong guesses retire the PIN.
- After sign-in the browser holds a random session id in an HttpOnly, Secure cookie. Only a
  hash is kept here, sessions expire, and everything is forgotten when sharing stops.
- Only an explicit list of file operations is reachable (see ALLOWED). The key, passphrase,
  passphrases, account management and shutdown are not.
"""

from __future__ import annotations

import datetime as dt
import hashlib
import hmac
import ipaddress
import logging
import os
import re
import secrets
import socket
import threading
import time
from dataclasses import dataclass
from pathlib import Path
from typing import Callable

log = logging.getLogger("unidrive.lan")
audit = logging.getLogger("unidrive.audit")

# No 0/O/1/I/L so a PIN is easy to read off a screen.
_PIN_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
PIN_LENGTH = 8
SESSION_TTL = 12 * 3600       # absolute lifetime
SESSION_IDLE = 3600           # unused for this long: signed out
MAX_SESSIONS = 5
LOCK_AFTER = 5                # wrong guesses before sign-in pauses
RETIRE_AFTER = 15             # wrong guesses before the PIN is replaced
MAX_LOCK_SECONDS = 15 * 60

# Every (method, path) a shared device may call. Anything else under /api is a 404, so
# new endpoints stay private until they are added here on purpose.
ALLOWED: frozenset[tuple[str, str]] = frozenset({
    ("GET", "/api/me"), ("POST", "/api/logout"),
    ("GET", "/api/ls"), ("GET", "/api/search"), ("GET", "/api/usage"),
    ("POST", "/api/mkdir"), ("POST", "/api/move"), ("POST", "/api/delete"),
    ("POST", "/api/upload"), ("GET", "/api/download"),
    ("GET", "/api/transfers"), ("GET", "/api/upload/progress"),
    ("GET", "/api/download/progress"),
})


def is_allowed(method: str, path: str) -> bool:
    return (method.upper(), path) in ALLOWED


def normalize_pin(text: str) -> str:
    return re.sub(r"[\s-]", "", text or "").upper()


def format_pin(pin: str) -> str:
    return f"{pin[:4]}-{pin[4:]}"


@dataclass
class LanSession:
    csrf: str
    created: float
    last_seen: float


class LanAuth:
    """One-time PINs and the sessions they open. Thread-safe, memory only."""

    def __init__(self, allowed_hosts: list[str], on_pin: Callable[[str], None] | None = None,
                 clock: Callable[[], float] = time.monotonic):
        self.allowed_hosts = allowed_hosts
        self._on_pin = on_pin or (lambda pin: None)
        self._clock = clock
        self._lock = threading.Lock()
        self._sessions: dict[str, LanSession] = {}   # sha256(session id) -> session
        self._failures = 0          # wrong guesses against the current PIN
        self._streak = 0            # wrong guesses since the last lock, drives the delay
        self._locked_until = 0.0
        self._pin = ""
        self._issue_pin()

    # ---- PIN ----------------------------------------------------------------
    def _issue_pin(self) -> None:
        self._pin = "".join(secrets.choice(_PIN_ALPHABET) for _ in range(PIN_LENGTH))
        self._failures = 0
        self._on_pin(self._pin)

    @property
    def pin(self) -> str:
        with self._lock:
            return self._pin

    def locked_for(self) -> int:
        with self._lock:
            return max(0, int(self._locked_until - self._clock() + 0.999))

    def sign_in(self, entered: str, client: str) -> tuple[str, LanSession] | None:
        """Return (session id, session) for the right PIN, else None (same answer either way)."""
        now = self._clock()
        with self._lock:
            if now < self._locked_until:
                audit.warning("event=lan_signin_blocked client=%s", client)
                return None
            guess = normalize_pin(entered)
            if len(guess) == PIN_LENGTH and hmac.compare_digest(guess.encode(), self._pin.encode()):
                sid = secrets.token_urlsafe(32)
                sess = LanSession(csrf=secrets.token_hex(32), created=now, last_seen=now)
                self._sessions[self._key(sid)] = sess
                self._trim(now)
                self._streak = 0
                self._issue_pin()   # one PIN, one device
                audit.info("event=lan_signin client=%s", client)
                return sid, sess
            self._failures += 1
            self._streak += 1
            audit.warning("event=lan_signin_failed client=%s failures=%d", client, self._failures)
            if self._failures >= RETIRE_AFTER:
                audit.warning("event=lan_pin_retired")
                self._issue_pin()
                self._streak = 0
                self._locked_until = now + 60
            elif self._streak >= LOCK_AFTER:
                over = self._streak - LOCK_AFTER
                self._locked_until = now + min(MAX_LOCK_SECONDS, 30 * 2 ** over)
            return None

    # ---- sessions -----------------------------------------------------------
    @staticmethod
    def _key(sid: str) -> str:
        return hashlib.sha256(sid.encode()).hexdigest()

    def _trim(self, now: float) -> None:
        for k in [k for k, s in self._sessions.items()
                  if now - s.created > SESSION_TTL or now - s.last_seen > SESSION_IDLE]:
            del self._sessions[k]
        while len(self._sessions) > MAX_SESSIONS:
            oldest = min(self._sessions, key=lambda k: self._sessions[k].created)
            del self._sessions[oldest]

    def session(self, sid: str | None) -> LanSession | None:
        if not sid:
            return None
        now = self._clock()
        with self._lock:
            sess = self._sessions.get(self._key(sid))
            if sess is None:
                return None
            if now - sess.created > SESSION_TTL or now - sess.last_seen > SESSION_IDLE:
                del self._sessions[self._key(sid)]
                return None
            sess.last_seen = now
            return sess

    def end(self, sid: str | None) -> None:
        if sid:
            with self._lock:
                self._sessions.pop(self._key(sid), None)

    def end_all(self) -> None:
        with self._lock:
            self._sessions.clear()


# ---- finding this computer on the network --------------------------------------
def local_addresses() -> list[str]:
    """This computer's IPv4 addresses on real networks (no packets are sent)."""
    found: set[str] = set()
    for target in ("10.255.255.255", "172.31.255.255", "192.168.255.255", "8.8.8.8"):
        try:
            with socket.socket(socket.AF_INET, socket.SOCK_DGRAM) as s:
                s.connect((target, 9))
                found.add(s.getsockname()[0])
        except OSError:
            pass
    try:
        for info in socket.getaddrinfo(socket.gethostname(), None, socket.AF_INET):
            found.add(str(info[4][0]))
    except OSError:
        pass
    return sorted(a for a in found
                  if not ipaddress.ip_address(a).is_loopback
                  and not ipaddress.ip_address(a).is_unspecified
                  and not ipaddress.ip_address(a).is_link_local)


def host_names() -> list[str]:
    name = socket.gethostname().strip().lower()
    names = ["localhost"]
    if name and re.fullmatch(r"[a-z0-9.-]{1,253}", name):
        names.append(name)
        if "." not in name:
            names.append(f"{name}.local")
    return names


# ---- the certificate ------------------------------------------------------------
def _san_values(cert) -> set[str]:
    from cryptography import x509
    try:
        san = cert.extensions.get_extension_for_class(x509.SubjectAlternativeName).value
    except x509.ExtensionNotFound:
        return set()
    return {str(v) for v in san.get_values_for_type(x509.DNSName)} | \
           {str(v) for v in san.get_values_for_type(x509.IPAddress)}


def ensure_certificate(directory: Path, addresses: list[str],
                       names: list[str]) -> tuple[Path, Path, str]:
    """A self-signed certificate that covers these addresses, kept in `directory`.

    Reused while it still covers them (so a phone only has to accept it once), and replaced
    when this computer's address changes or it is about to expire. Returns the certificate
    path, the private key path and the certificate's SHA-256 fingerprint.
    """
    from cryptography import x509
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.asymmetric import ec
    from cryptography.x509.oid import NameOID

    directory.mkdir(mode=0o700, parents=True, exist_ok=True)
    os.chmod(directory, 0o700)
    cert_path, key_path = directory / "lan-cert.pem", directory / "lan-key.pem"
    wanted = set(addresses) | set(names)

    if cert_path.exists() and key_path.exists():
        try:
            cert = x509.load_pem_x509_certificate(cert_path.read_bytes())
            fresh = cert.not_valid_after_utc > dt.datetime.now(dt.timezone.utc) + dt.timedelta(days=30)
            if fresh and wanted <= _san_values(cert):
                return cert_path, key_path, _fingerprint(cert)
        except ValueError:
            pass  # unreadable: make a new one

    key = ec.generate_private_key(ec.SECP256R1())
    subject = x509.Name([x509.NameAttribute(NameOID.COMMON_NAME, "UniDrive on this computer")])
    alt = [x509.DNSName(n) for n in names] + [x509.IPAddress(ipaddress.ip_address(a))
                                              for a in addresses]
    now = dt.datetime.now(dt.timezone.utc)
    cert = (x509.CertificateBuilder().subject_name(subject).issuer_name(subject)
            .public_key(key.public_key()).serial_number(x509.random_serial_number())
            .not_valid_before(now - dt.timedelta(minutes=5))
            .not_valid_after(now + dt.timedelta(days=365))
            .add_extension(x509.SubjectAlternativeName(alt), critical=False)
            .add_extension(x509.BasicConstraints(ca=False, path_length=None), critical=True)
            .add_extension(x509.ExtendedKeyUsage([x509.oid.ExtendedKeyUsageOID.SERVER_AUTH]),
                           critical=False)
            .sign(key, hashes.SHA256()))

    _write_private(key_path, key.private_bytes(
        serialization.Encoding.PEM, serialization.PrivateFormat.PKCS8,
        serialization.NoEncryption()))
    cert_path.write_bytes(cert.public_bytes(serialization.Encoding.PEM))
    return cert_path, key_path, _fingerprint(cert)


def _fingerprint(cert) -> str:
    from cryptography.hazmat.primitives import hashes
    digest = cert.fingerprint(hashes.SHA256()).hex().upper()
    return ":".join(digest[i:i + 2] for i in range(0, len(digest), 2))


def _write_private(path: Path, data: bytes) -> None:
    tmp = path.with_suffix(".tmp")
    fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
    with os.fdopen(fd, "wb") as f:
        f.write(data)
    os.replace(tmp, path)
    os.chmod(path, 0o600)
