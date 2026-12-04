"""Registry of the physical storage accounts that make up the unified drive."""

from __future__ import annotations

import json
import re
import time
import uuid
from dataclasses import dataclass

from . import secrets
from .backends.base import StorageBackend
from .backends.local import LocalBackend
from .catalog import Catalog
from .config import Settings
from .errors import AlreadyExists, NotFound, UniDriveError

_LABEL_RE = re.compile(r"^[\w .@+-]{1,64}$")


@dataclass(frozen=True)
class Account:
    id: str
    kind: str
    label: str
    external_id: str
    settings: dict
    enabled: bool
    owner: str | None = None  # member who connected it (hosted mode)


class AccountRegistry:
    def __init__(self, catalog: Catalog, settings: Settings):
        self.catalog = catalog
        self.settings = settings
        self._backends: dict[str, StorageBackend] = {}

    # ---- queries -----------------------------------------------------------
    def list(self, enabled_only: bool = False) -> list[Account]:
        q = "SELECT * FROM accounts" + (" WHERE enabled = 1" if enabled_only else "")
        with self.catalog.connect() as db:
            rows = db.execute(q + " ORDER BY created_at").fetchall()
        return [Account(r["id"], r["kind"], r["label"], r["external_id"],
                        json.loads(r["settings"]), bool(r["enabled"]), r["owner"])
                for r in rows]

    def get(self, account_id: str) -> Account:
        for a in self.list():
            if a.id == account_id or a.label == account_id:
                return a
        raise NotFound(f"No account '{account_id}'.")

    def backend(self, account_id: str) -> StorageBackend:
        if account_id not in self._backends:
            self._backends[account_id] = self._build_backend(self.get(account_id))
        return self._backends[account_id]

    def _build_backend(self, acct: Account) -> StorageBackend:
        if acct.kind == "local":
            root = self.settings.local_drives_dir / acct.external_id
            return LocalBackend(root, int(acct.settings["capacity"]))
        if acct.kind == "gdrive":
            from .backends import gdrive
            with self.catalog.connect() as db:
                blob = db.execute("SELECT secret FROM accounts WHERE id = ?",
                                  (acct.id,)).fetchone()["secret"]
            creds = gdrive.credentials_from_json(secrets.decrypt(blob))
            def remember(folder_id: str, acct_id: str = acct.id) -> None:
                # UniDrive's folder was recreated (it was deleted on the Drive website).
                with self.catalog.connect() as db:
                    row = db.execute("SELECT settings FROM accounts WHERE id = ?",
                                     (acct_id,)).fetchone()
                    if row:
                        db.execute("UPDATE accounts SET settings = ? WHERE id = ?", (
                            json.dumps({**json.loads(row["settings"]), "folder_id": folder_id}),
                            acct_id))

            return gdrive.GDriveBackend(creds, acct.settings["folder_id"], remember)
        raise UniDriveError(f"Unknown account kind '{acct.kind}'.")

    # ---- mutations ---------------------------------------------------------
    def _insert(self, kind: str, label: str, external_id: str, secret: bytes | None,
                settings: dict, owner: str | None = None) -> Account:
        if not _LABEL_RE.fullmatch(label):
            raise UniDriveError("Account label may use letters, digits, space, . @ + - _ "
                                "(max 64 chars).")
        acct_id = uuid.uuid4().hex[:12]
        with self.catalog.connect() as db:
            exists = db.execute("SELECT 1 FROM accounts WHERE kind = ? AND external_id = ?",
                                (kind, external_id)).fetchone()
            if exists:
                raise AlreadyExists(f"Account '{label}' is already connected.")
            db.execute(
                "INSERT INTO accounts (id, kind, label, external_id, secret, settings, created_at,"
                " owner) VALUES (?, ?, ?, ?, ?, ?, ?, ?)",
                (acct_id, kind, label, external_id, secret, json.dumps(settings), time.time(),
                 owner))
        return self.get(acct_id)

    def add_local(self, label: str, capacity_bytes: int, owner: str | None = None) -> Account:
        if capacity_bytes <= 0:
            raise UniDriveError("Capacity must be positive.")
        return self._insert("local", label, uuid.uuid4().hex, None,
                            {"capacity": capacity_bytes}, owner)

    def client_configured(self) -> bool:
        from .backends import gdrive
        try:
            gdrive.load_client_config(self.settings.client_path)
            return True
        except UniDriveError:
            return False

    def set_client_secret(self, raw: bytes) -> None:
        """Validate and install the Google OAuth client file (owner-only, atomic)."""
        import os
        import tempfile
        from .backends import gdrive
        config = gdrive.validate_client_config(raw)
        self.settings.ensure_home()
        fd, tmp = tempfile.mkstemp(dir=self.settings.home, prefix=".client-")
        try:
            with os.fdopen(fd, "w") as f:
                json.dump(config, f)
            os.chmod(tmp, 0o600)
            os.replace(tmp, self.settings.client_secret_path)
        except BaseException:
            try:
                os.unlink(tmp)
            except OSError:
                pass
            raise

    def add_google(self, login_hint: str | None = None,
                   timeout_seconds: int | None = None,
                   cancel: "threading.Event | None" = None) -> Account:
        """Local mode: sign in through a browser on this computer."""
        from .backends import gdrive
        self.settings.ensure_home()
        creds = gdrive.authorize(self.settings.client_path, login_hint=login_hint,
                                 timeout_seconds=timeout_seconds, cancel=cancel)
        return self.register_google(creds)

    def register_google(self, creds, owner: str | None = None) -> Account:
        """Add (or re-authorize) a Google account from fresh OAuth credentials."""
        from .backends import gdrive
        external_id, email = gdrive.whoami(creds)
        secret = secrets.encrypt(gdrive.credentials_to_json(creds))
        now = time.time()
        with self.catalog.connect() as db:
            row = db.execute("SELECT id, settings FROM accounts WHERE kind = 'gdrive' AND"
                             " external_id = ?", (external_id,)).fetchone()
            if row:
                # Already connected: this is a re-login (e.g. expired token). Swap the token.
                settings = {**json.loads(row["settings"]), "creds_ts": now}
                db.execute("UPDATE accounts SET secret = ?, settings = ? WHERE id = ?",
                           (secret, json.dumps(settings), row["id"]))
            db.execute("DELETE FROM account_tombstones WHERE kind = 'gdrive' AND external_id = ?",
                       (external_id,))
        if row:
            self._backends.pop(row["id"], None)
            return self.get(row["id"])
        folder_id = gdrive.find_or_create_app_folder(creds)
        return self._insert("gdrive", email, external_id, secret,
                            {"folder_id": folder_id, "creds_ts": now}, owner)

    def set_enabled(self, account_id: str, enabled: bool) -> None:
        acct = self.get(account_id)
        with self.catalog.connect() as db:
            db.execute("UPDATE accounts SET enabled = ? WHERE id = ?", (int(enabled), acct.id))

    def forget_all_backends(self) -> None:
        self._backends.clear()

    def forget_backend(self, account_id: str) -> None:
        self._backends.pop(account_id, None)

    def remove(self, account_id: str) -> None:
        acct = self.get(account_id)
        with self.catalog.connect() as db:
            n = db.execute("SELECT COUNT(*) FROM chunks WHERE account_id = ?",
                           (acct.id,)).fetchone()[0]
            if n:
                raise UniDriveError(
                    f"'{acct.label}' still holds {n} file piece(s). Drain it first so its "
                    "files move to the other drives.")
            db.execute("DELETE FROM accounts WHERE id = ?", (acct.id,))
        self._backends.pop(acct.id, None)
