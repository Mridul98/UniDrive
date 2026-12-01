"""SQLite catalog: the virtual folder tree and where each file's bytes live.

All queries are parameterized. One connection per operation keeps it safe to use
from the web server's worker threads.
"""

from __future__ import annotations

import os
import sqlite3
import time
from contextlib import contextmanager
from dataclasses import dataclass
from pathlib import Path
from typing import Iterator

ROOT_ID = "root"

_SCHEMA = """
CREATE TABLE IF NOT EXISTS accounts (
    id          TEXT PRIMARY KEY,
    kind        TEXT NOT NULL CHECK (kind IN ('gdrive', 'local')),
    label       TEXT NOT NULL,
    external_id TEXT NOT NULL,
    secret      BLOB,                       -- Fernet-encrypted credentials (gdrive)
    settings    TEXT NOT NULL DEFAULT '{}', -- JSON, non-secret
    enabled     INTEGER NOT NULL DEFAULT 1,
    created_at  REAL NOT NULL,
    UNIQUE (kind, external_id)
);

CREATE TABLE IF NOT EXISTS nodes (
    id          TEXT PRIMARY KEY,
    parent_id   TEXT REFERENCES nodes(id),
    name        TEXT NOT NULL,
    is_dir      INTEGER NOT NULL,
    size        INTEGER NOT NULL DEFAULT 0,
    sha256      TEXT,
    mime        TEXT,
    category    TEXT,
    created_at  REAL NOT NULL,
    modified_at REAL NOT NULL,
    UNIQUE (parent_id, name)
);

CREATE TABLE IF NOT EXISTS chunks (
    node_id     TEXT NOT NULL REFERENCES nodes(id) ON DELETE CASCADE,
    idx         INTEGER NOT NULL,
    account_id  TEXT NOT NULL REFERENCES accounts(id),
    remote_id   TEXT NOT NULL,
    offset      INTEGER NOT NULL,
    size        INTEGER NOT NULL,
    sha256      TEXT NOT NULL,
    PRIMARY KEY (node_id, idx)
);
CREATE INDEX IF NOT EXISTS chunks_account ON chunks(account_id);

-- Remote objects that should be deleted but could not be yet (retry with `gc`).
CREATE TABLE IF NOT EXISTS orphans (
    account_id  TEXT NOT NULL,
    remote_id   TEXT NOT NULL,
    queued_at   REAL NOT NULL,
    PRIMARY KEY (account_id, remote_id)
);
"""


@dataclass(frozen=True)
class Node:
    id: str
    parent_id: str | None
    name: str
    is_dir: bool
    size: int
    sha256: str | None
    mime: str | None
    category: str | None
    created_at: float
    modified_at: float

    @classmethod
    def from_row(cls, r: sqlite3.Row) -> "Node":
        return cls(r["id"], r["parent_id"], r["name"], bool(r["is_dir"]), r["size"],
                   r["sha256"], r["mime"], r["category"], r["created_at"], r["modified_at"])


@dataclass(frozen=True)
class Chunk:
    node_id: str
    idx: int
    account_id: str
    remote_id: str
    offset: int
    size: int
    sha256: str


class Catalog:
    def __init__(self, path: Path):
        self.path = path
        new = not path.exists()
        with self.connect() as db:
            db.executescript(_SCHEMA)
            now = time.time()
            db.execute(
                "INSERT OR IGNORE INTO nodes (id, parent_id, name, is_dir, created_at, modified_at)"
                " VALUES (?, NULL, '', 1, ?, ?)", (ROOT_ID, now, now))
        if new:
            os.chmod(path, 0o600)

    @contextmanager
    def connect(self) -> Iterator[sqlite3.Connection]:
        db = sqlite3.connect(self.path, timeout=30)
        db.row_factory = sqlite3.Row
        db.execute("PRAGMA foreign_keys = ON")
        db.execute("PRAGMA journal_mode = WAL")
        try:
            with db:  # commit on success, roll back on exception
                yield db
        finally:
            db.close()

    # ---- nodes -------------------------------------------------------------
    def child(self, db: sqlite3.Connection, parent_id: str, name: str) -> Node | None:
        r = db.execute("SELECT * FROM nodes WHERE parent_id = ? AND name = ?",
                       (parent_id, name)).fetchone()
        return Node.from_row(r) if r else None

    def get(self, db: sqlite3.Connection, node_id: str) -> Node | None:
        r = db.execute("SELECT * FROM nodes WHERE id = ?", (node_id,)).fetchone()
        return Node.from_row(r) if r else None

    def children(self, db: sqlite3.Connection, parent_id: str) -> list[Node]:
        rows = db.execute(
            "SELECT * FROM nodes WHERE parent_id = ? ORDER BY is_dir DESC, name COLLATE NOCASE",
            (parent_id,)).fetchall()
        return [Node.from_row(r) for r in rows]

    def subtree_ids(self, db: sqlite3.Connection, node_id: str) -> list[str]:
        rows = db.execute(
            """WITH RECURSIVE t(id) AS (
                   SELECT ? UNION ALL SELECT n.id FROM nodes n JOIN t ON n.parent_id = t.id)
               SELECT id FROM t""", (node_id,)).fetchall()
        return [r["id"] for r in rows]

    def subtree_size(self, db: sqlite3.Connection, node_id: str) -> int:
        ids = self.subtree_ids(db, node_id)
        total = 0
        for i in range(0, len(ids), 500):
            batch = ids[i:i + 500]
            q = "SELECT COALESCE(SUM(size), 0) FROM nodes WHERE is_dir = 0 AND id IN (%s)" % (
                ",".join("?" * len(batch)))
            total += db.execute(q, batch).fetchone()[0]
        return total

    def path_of(self, db: sqlite3.Connection, node_id: str) -> list[str]:
        parts: list[str] = []
        cur = self.get(db, node_id)
        while cur is not None and cur.id != ROOT_ID:
            parts.append(cur.name)
            cur = self.get(db, cur.parent_id) if cur.parent_id else None
        return list(reversed(parts))

    # ---- chunks ------------------------------------------------------------
    def chunks_for(self, db: sqlite3.Connection, node_id: str) -> list[Chunk]:
        rows = db.execute("SELECT * FROM chunks WHERE node_id = ? ORDER BY idx",
                          (node_id,)).fetchall()
        return [Chunk(**dict(r)) for r in rows]

    def chunks_on_account(self, db: sqlite3.Connection, account_id: str) -> list[Chunk]:
        rows = db.execute("SELECT * FROM chunks WHERE account_id = ?", (account_id,)).fetchall()
        return [Chunk(**dict(r)) for r in rows]

    def insert_chunk(self, db: sqlite3.Connection, c: Chunk) -> None:
        db.execute(
            "INSERT INTO chunks (node_id, idx, account_id, remote_id, offset, size, sha256)"
            " VALUES (?, ?, ?, ?, ?, ?, ?)",
            (c.node_id, c.idx, c.account_id, c.remote_id, c.offset, c.size, c.sha256))

    # ---- orphans -----------------------------------------------------------
    def queue_orphan(self, account_id: str, remote_id: str) -> None:
        with self.connect() as db:
            db.execute("INSERT OR IGNORE INTO orphans VALUES (?, ?, ?)",
                       (account_id, remote_id, time.time()))

    def orphans(self) -> list[tuple[str, str]]:
        with self.connect() as db:
            return [(r["account_id"], r["remote_id"])
                    for r in db.execute("SELECT account_id, remote_id FROM orphans")]

    def clear_orphan(self, account_id: str, remote_id: str) -> None:
        with self.connect() as db:
            db.execute("DELETE FROM orphans WHERE account_id = ? AND remote_id = ?",
                       (account_id, remote_id))
