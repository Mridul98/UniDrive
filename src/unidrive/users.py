"""Members, sign-in sessions and pending Google sign-ins (hosted mode).

- Only invited email addresses can sign in. Admins (from UNIDRIVE_ADMIN_EMAILS, plus
  anyone an admin promotes) can invite and remove members.
- Session ids and OAuth state values are random 256-bit tokens. Only their SHA-256
  hashes are stored, so a leaked catalog can't be used to hijack a session.
"""

from __future__ import annotations

import hashlib
import hmac
import re
import secrets
import time
from dataclasses import dataclass

from .catalog import Catalog
from .errors import NotFound, UniDriveError

SESSION_TTL = 7 * 24 * 3600        # absolute lifetime
SESSION_IDLE = 24 * 3600           # signed out after a day without use
OAUTH_STATE_TTL = 10 * 60

_EMAIL_RE = re.compile(r"^[a-z0-9._%+-]{1,64}@[a-z0-9-]{1,63}(\.[a-z0-9-]{1,63})+$")

_SCHEMA = """
CREATE TABLE IF NOT EXISTS members (
    email       TEXT PRIMARY KEY,
    role        TEXT NOT NULL CHECK (role IN ('admin', 'member')),
    invited_by  TEXT,
    created_at  REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS sessions (
    id_hash     TEXT PRIMARY KEY,
    email       TEXT NOT NULL REFERENCES members(email) ON DELETE CASCADE,
    csrf        TEXT NOT NULL,
    created_at  REAL NOT NULL,
    last_seen   REAL NOT NULL
);
CREATE TABLE IF NOT EXISTS oauth_states (
    state_hash  TEXT PRIMARY KEY,
    nonce_hash  TEXT NOT NULL,     -- bound to a cookie in the browser that started it
    verifier    TEXT NOT NULL,     -- PKCE code verifier
    purpose     TEXT NOT NULL CHECK (purpose IN ('login', 'drive')),
    email       TEXT,              -- signed-in member (purpose = drive)
    created_at  REAL NOT NULL
);
"""


def _h(token: str) -> str:
    return hashlib.sha256(token.encode("utf-8")).hexdigest()


def normalize_email(raw: str) -> str:
    email = (raw or "").strip().lower()
    if len(email) > 254 or not _EMAIL_RE.fullmatch(email):
        raise UniDriveError("That doesn't look like a valid email address.")
    return email


@dataclass(frozen=True)
class Member:
    email: str
    role: str
    invited_by: str | None
    created_at: float

    @property
    def is_admin(self) -> bool:
        return self.role == "admin"


@dataclass(frozen=True)
class Session:
    email: str
    csrf: str
    member: Member


@dataclass(frozen=True)
class PendingOAuth:
    purpose: str
    verifier: str
    email: str | None


class Users:
    def __init__(self, catalog: Catalog, admin_emails: list[str] | tuple[str, ...] = ()):
        self.catalog = catalog
        with catalog.connect() as db:
            db.executescript(_SCHEMA)
            now = time.time()
            for raw in admin_emails:
                email = normalize_email(raw)
                db.execute("INSERT INTO members (email, role, invited_by, created_at)"
                           " VALUES (?, 'admin', NULL, ?)"
                           " ON CONFLICT(email) DO UPDATE SET role = 'admin'", (email, now))
        self._bootstrap = {normalize_email(e) for e in admin_emails}

    # ---- members -----------------------------------------------------------
    def get(self, email: str) -> Member | None:
        with self.catalog.connect() as db:
            r = db.execute("SELECT * FROM members WHERE email = ?", (email,)).fetchone()
        return Member(r["email"], r["role"], r["invited_by"], r["created_at"]) if r else None

    def list(self) -> list[Member]:
        with self.catalog.connect() as db:
            rows = db.execute("SELECT * FROM members ORDER BY role, email").fetchall()
        return [Member(r["email"], r["role"], r["invited_by"], r["created_at"]) for r in rows]

    def invite(self, raw_email: str, by: str) -> Member:
        email = normalize_email(raw_email)
        with self.catalog.connect() as db:
            if db.execute("SELECT 1 FROM members WHERE email = ?", (email,)).fetchone():
                raise UniDriveError(f"{email} is already a member.")
            db.execute("INSERT INTO members (email, role, invited_by, created_at)"
                       " VALUES (?, 'member', ?, ?)", (email, by, time.time()))
        return self.get(email)

    def remove(self, raw_email: str) -> None:
        email = normalize_email(raw_email)
        if email in self._bootstrap:
            raise UniDriveError("This admin is set in the server configuration "
                                "(UNIDRIVE_ADMIN_EMAILS) and can't be removed here.")
        with self.catalog.connect() as db:
            if not db.execute("SELECT 1 FROM members WHERE email = ?", (email,)).fetchone():
                raise NotFound(f"{email} isn't a member.")
            db.execute("DELETE FROM sessions WHERE email = ?", (email,))
            db.execute("DELETE FROM oauth_states WHERE email = ?", (email,))
            db.execute("DELETE FROM members WHERE email = ?", (email,))

    # ---- sessions ----------------------------------------------------------
    def create_session(self, email: str) -> tuple[str, str]:
        """Returns (session id for the cookie, CSRF token for the page)."""
        sid, csrf = secrets.token_urlsafe(32), secrets.token_urlsafe(32)
        now = time.time()
        with self.catalog.connect() as db:
            db.execute("DELETE FROM sessions WHERE created_at < ? OR last_seen < ?",
                       (now - SESSION_TTL, now - SESSION_IDLE))
            db.execute("INSERT INTO sessions VALUES (?, ?, ?, ?, ?)",
                       (_h(sid), email, csrf, now, now))
        return sid, csrf

    def session(self, sid: str | None) -> Session | None:
        if not sid or len(sid) > 128:
            return None
        now = time.time()
        with self.catalog.connect() as db:
            r = db.execute(
                "SELECT s.email, s.csrf, s.created_at, s.last_seen, m.role, m.invited_by,"
                " m.created_at AS m_created FROM sessions s JOIN members m ON m.email = s.email"
                " WHERE s.id_hash = ?", (_h(sid),)).fetchone()
            if r is None:
                return None
            if r["created_at"] < now - SESSION_TTL or r["last_seen"] < now - SESSION_IDLE:
                db.execute("DELETE FROM sessions WHERE id_hash = ?", (_h(sid),))
                return None
            if now - r["last_seen"] > 60:
                db.execute("UPDATE sessions SET last_seen = ? WHERE id_hash = ?",
                           (now, _h(sid)))
        return Session(r["email"], r["csrf"],
                       Member(r["email"], r["role"], r["invited_by"], r["m_created"]))

    def end_session(self, sid: str | None) -> None:
        if sid:
            with self.catalog.connect() as db:
                db.execute("DELETE FROM sessions WHERE id_hash = ?", (_h(sid),))

    # ---- pending Google sign-ins ------------------------------------------
    def begin_oauth(self, purpose: str, verifier: str,
                    email: str | None = None) -> tuple[str, str]:
        """Returns (state for Google, nonce for a browser cookie)."""
        state, nonce = secrets.token_urlsafe(32), secrets.token_urlsafe(32)
        now = time.time()
        with self.catalog.connect() as db:
            db.execute("DELETE FROM oauth_states WHERE created_at < ?", (now - OAUTH_STATE_TTL,))
            db.execute("INSERT INTO oauth_states VALUES (?, ?, ?, ?, ?, ?)",
                       (_h(state), _h(nonce), verifier, purpose, email, now))
        return state, nonce

    def finish_oauth(self, state: str | None, nonce: str | None) -> PendingOAuth | None:
        """Single use: the state is consumed whether or not it matches."""
        if not state or not nonce or len(state) > 128 or len(nonce) > 128:
            return None
        with self.catalog.connect() as db:
            r = db.execute("SELECT * FROM oauth_states WHERE state_hash = ?",
                           (_h(state),)).fetchone()
            if r is None:
                return None
            db.execute("DELETE FROM oauth_states WHERE state_hash = ?", (_h(state),))
        if r["created_at"] < time.time() - OAUTH_STATE_TTL:
            return None
        # The browser finishing the sign-in must be the one that started it.
        if not hmac.compare_digest(r["nonce_hash"], _h(nonce)):
            return None
        return PendingOAuth(r["purpose"], r["verifier"], r["email"])
