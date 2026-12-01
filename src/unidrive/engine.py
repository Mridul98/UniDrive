"""The unified drive: one folder tree on top of many storage accounts.

Placement: a new file goes whole to the account with the most free space. If no
single account can hold it, it is split into pieces across accounts. Every piece
is SHA-256 checked on download.

Every remote piece also carries enough metadata (node id, offset, checksum, logical
path) to rebuild the catalog from the drives if the local catalog is ever lost.
"""

from __future__ import annotations

import hashlib
import io
import json
import logging
import os
import tempfile
import threading
import time
import uuid
from collections import defaultdict
from dataclasses import asdict, dataclass, field
from typing import BinaryIO

from . import paths
from .accounts import AccountRegistry
from .catalog import ROOT_ID, Catalog, Chunk, Node
from .categories import category_for, mime_for
from .config import Settings
from .errors import (AlreadyExists, DirectoryNotEmpty, IntegrityError, InsufficientSpace,
                     InvalidPath, IsADirectory, NoAccounts, NotADirectory, NotFound,
                     UniDriveError)

log = logging.getLogger("unidrive")

_HASH_BUF = 1024 * 1024


@dataclass
class Entry:
    path: str
    name: str
    is_dir: bool
    size: int
    modified_at: float
    category: str | None = None
    mime: str | None = None
    locations: list[str] = field(default_factory=list)

    def to_dict(self) -> dict:
        return asdict(self)


class FileSlice(io.RawIOBase):
    """Read-only, seekable window [start, start+length) over a seekable file."""

    def __init__(self, f: BinaryIO, start: int, length: int):
        self._f, self._start, self._len, self._pos = f, start, length, 0

    def readable(self) -> bool:
        return True

    def seekable(self) -> bool:
        return True

    def tell(self) -> int:
        return self._pos

    def seek(self, offset: int, whence: int = os.SEEK_SET) -> int:
        base = {os.SEEK_SET: 0, os.SEEK_CUR: self._pos, os.SEEK_END: self._len}[whence]
        if base + offset < 0:
            raise ValueError("negative seek position")
        self._pos = base + offset
        return self._pos

    def readinto(self, b) -> int:
        n = min(len(b), self._len - self._pos)
        if n <= 0:
            return 0
        self._f.seek(self._start + self._pos)
        data = self._f.read(n)
        b[:len(data)] = data
        self._pos += len(data)
        return len(data)


class _HashingWriter(io.RawIOBase):
    def __init__(self, out: BinaryIO):
        self._out, self.sha, self.count = out, hashlib.sha256(), 0

    def writable(self) -> bool:
        return True

    def write(self, b) -> int:
        self.sha.update(b)
        self.count += len(b)
        return self._out.write(b)


class UnifiedDrive:
    def __init__(self, settings: Settings):
        settings.ensure_home()
        self.settings = settings
        self.catalog = Catalog(settings.db_path)
        self.accounts = AccountRegistry(self.catalog, settings)
        self._plan_lock = threading.Lock()
        self._inflight: dict[str, int] = defaultdict(int)  # bytes reserved by running uploads

    # ------------------------------------------------------------------ helpers
    def _resolve(self, db, parts: list[str]) -> Node | None:
        node = self.catalog.get(db, ROOT_ID)
        for name in parts:
            if node is None or not node.is_dir:
                return None
            node = self.catalog.child(db, node.id, name)
        return node

    def _require(self, db, parts: list[str]) -> Node:
        node = self._resolve(db, parts)
        if node is None:
            raise NotFound(f"'{paths.join(parts)}' does not exist.")
        return node

    def _require_dir(self, db, parts: list[str]) -> Node:
        node = self._require(db, parts)
        if not node.is_dir:
            raise NotADirectory(f"'{paths.join(parts)}' is not a folder.")
        return node

    def _labels(self) -> dict[str, str]:
        return {a.id: a.label for a in self.accounts.list()}

    def _entry(self, db, node: Node, parts: list[str], labels: dict[str, str]) -> Entry:
        if node.is_dir:
            return Entry(paths.join(parts), node.name or "/", True,
                         self.catalog.subtree_size(db, node.id), node.modified_at)
        locs = sorted({labels.get(c.account_id, c.account_id)
                       for c in self.catalog.chunks_for(db, node.id)})
        return Entry(paths.join(parts), node.name, False, node.size, node.modified_at,
                     node.category, node.mime, locs)

    def _delete_remote(self, chunks: list[Chunk]) -> None:
        for c in chunks:
            try:
                self.accounts.backend(c.account_id).delete(c.remote_id)
            except Exception:
                log.warning("Could not delete a remote piece on account %s; queued for gc",
                            c.account_id, exc_info=True)
                self.catalog.queue_orphan(c.account_id, c.remote_id)

    # ---------------------------------------------------------------- placement
    def _free_space(self) -> dict[str, float]:
        accts = self.accounts.list(enabled_only=True)
        if not accts:
            raise NoAccounts("No storage accounts are connected yet.")
        free: dict[str, float] = {}
        for a in accts:
            try:
                free[a.id] = self.accounts.backend(a.id).quota().free(self.settings.reserve_bytes)
            except UniDriveError:
                raise
            except Exception:
                log.warning("Account %s is unreachable; skipping it for placement",
                            a.label, exc_info=True)
        return free

    def _plan(self, size: int) -> list[tuple[str, int, int]]:
        """Return [(account_id, offset, length)] and reserve that space."""
        if size == 0:
            return []
        free = self._free_space()
        with self._plan_lock:
            avail = {aid: f - self._inflight[aid] for aid, f in free.items()}
            if not avail:
                raise InsufficientSpace("No storage account is reachable right now.")
            best = max(avail, key=avail.get)
            if avail[best] >= size:
                plan = [(best, 0, size)]
            else:
                pooled = sum(max(0.0, v) for v in avail.values())
                if pooled < size:
                    raise InsufficientSpace(
                        f"Not enough space: file needs {size:,} bytes, all drives together "
                        f"have {int(pooled):,} bytes free.")
                plan, off = [], 0
                for aid in sorted(avail, key=avail.get, reverse=True):
                    take = int(min(avail[aid], size - off))
                    if take > 0:
                        plan.append((aid, off, take))
                        off += take
                    if off >= size:
                        break
            for aid, _, length in plan:
                self._inflight[aid] += length
            return plan

    def _release(self, plan: list[tuple[str, int, int]]) -> None:
        with self._plan_lock:
            for aid, _, length in plan:
                self._inflight[aid] -= length

    def _upload_pieces(self, src: BinaryIO, plan, node_id: str, logical_path: str,
                       size: int) -> tuple[list[Chunk], str]:
        """Upload each planned slice of `src`. On failure, removes what was uploaded."""
        whole = hashlib.sha256()
        uploaded: list[Chunk] = []
        description = json.dumps({"path": logical_path, "size": size})
        try:
            for idx, (aid, off, length) in enumerate(plan):
                piece = hashlib.sha256()
                sl = FileSlice(src, off, length)
                while buf := sl.read(_HASH_BUF):
                    piece.update(buf)
                    whole.update(buf)
                sha = piece.hexdigest()
                sl.seek(0)
                props = {"ud_node": node_id, "ud_off": str(off), "ud_len": str(length),
                         "ud_sha": sha}
                rid = self.accounts.backend(aid).upload(sl, length, props, description)
                uploaded.append(Chunk(node_id, idx, aid, rid, off, length, sha))
        except BaseException:
            self._delete_remote(uploaded)
            raise
        return uploaded, whole.hexdigest()

    # ------------------------------------------------------------------- reads
    def ls(self, path: str = "/") -> list[Entry]:
        parts = paths.split(path)
        labels = self._labels()
        with self.catalog.connect() as db:
            node = self._require(db, parts)
            if not node.is_dir:
                return [self._entry(db, node, parts, labels)]
            return [self._entry(db, c, parts + [c.name], labels)
                    for c in self.catalog.children(db, node.id)]

    def stat(self, path: str) -> Entry:
        parts = paths.split(path)
        with self.catalog.connect() as db:
            return self._entry(db, self._require(db, parts), parts, self._labels())

    def get(self, path: str, out: BinaryIO) -> Entry:
        """Write the file's bytes to `out`, verifying every piece's checksum.

        Callers should write to a temporary location and only keep it on success.
        """
        parts = paths.split(path)
        with self.catalog.connect() as db:
            node = self._require(db, parts)
            if node.is_dir:
                raise IsADirectory(f"'{paths.join(parts)}' is a folder.")
            chunks = self.catalog.chunks_for(db, node.id)
            entry = self._entry(db, node, parts, self._labels())
        total = 0
        for c in chunks:
            w = _HashingWriter(out)
            self.accounts.backend(c.account_id).download(c.remote_id, w)
            if w.count != c.size or w.sha.hexdigest() != c.sha256:
                raise IntegrityError(f"A piece of '{entry.path}' is corrupted on one drive.")
            total += w.count
        if total != node.size:
            raise IntegrityError(f"'{entry.path}' is incomplete.")
        return entry

    # ------------------------------------------------------------------ writes
    def mkdir(self, path: str, parents: bool = False) -> Entry:
        parts = paths.split(path)
        if not parts:
            raise AlreadyExists("The root folder already exists.")
        now = time.time()
        with self.catalog.connect() as db:
            node = self.catalog.get(db, ROOT_ID)
            for i, name in enumerate(parts):
                child = self.catalog.child(db, node.id, name)
                last = i == len(parts) - 1
                if child is None:
                    if not last and not parents:
                        raise NotFound(f"'{paths.join(parts[:i + 1])}' does not exist.")
                    child_id = uuid.uuid4().hex
                    db.execute("INSERT INTO nodes (id, parent_id, name, is_dir, created_at,"
                               " modified_at) VALUES (?, ?, ?, 1, ?, ?)",
                               (child_id, node.id, name, now, now))
                    child = self.catalog.get(db, child_id)
                elif not child.is_dir:
                    raise NotADirectory(f"'{paths.join(parts[:i + 1])}' is a file.")
                elif last and not parents:
                    raise AlreadyExists(f"'{paths.join(parts)}' already exists.")
                node = child
            return self._entry(db, node, parts, {})

    def put(self, dest: str, src: BinaryIO, size: int, overwrite: bool = False) -> Entry:
        """Store `size` bytes from seekable `src` at logical path `dest`."""
        parts = paths.split(dest)
        if not parts:
            raise InvalidPath("Choose a file name.")
        if size < 0:
            raise InvalidPath("Invalid size.")
        logical = paths.join(parts)
        with self.catalog.connect() as db:
            self._require_dir(db, parts[:-1])
            existing = self._resolve(db, parts)
            if existing and existing.is_dir:
                raise IsADirectory(f"'{logical}' is a folder.")
            if existing and not overwrite:
                raise AlreadyExists(f"'{logical}' already exists.")

        node_id = uuid.uuid4().hex
        plan = self._plan(size)
        try:
            chunks, sha = self._upload_pieces(src, plan, node_id, logical, size)
        finally:
            self._release(plan)

        old_chunks: list[Chunk] = []
        try:
            with self.catalog.connect() as db:
                parent = self._require_dir(db, parts[:-1])
                existing = self.catalog.child(db, parent.id, parts[-1])
                if existing and (existing.is_dir or not overwrite):
                    raise AlreadyExists(f"'{logical}' was created by someone else meanwhile.")
                if existing:
                    old_chunks = self.catalog.chunks_for(db, existing.id)
                    db.execute("DELETE FROM nodes WHERE id = ?", (existing.id,))
                now = time.time()
                db.execute(
                    "INSERT INTO nodes (id, parent_id, name, is_dir, size, sha256, mime, category,"
                    " created_at, modified_at) VALUES (?, ?, ?, 0, ?, ?, ?, ?, ?, ?)",
                    (node_id, parent.id, parts[-1], size, sha, mime_for(parts[-1]),
                     category_for(parts[-1]), now, now))
                for c in chunks:
                    self.catalog.insert_chunk(db, c)
        except BaseException:
            self._delete_remote(chunks)
            raise
        self._delete_remote(old_chunks)
        return self.stat(logical)

    def mv(self, src: str, dst: str) -> Entry:
        s_parts, d_parts = paths.split(src), paths.split(dst)
        if not s_parts:
            raise InvalidPath("The root folder cannot be moved.")
        with self.catalog.connect() as db:
            node = self._require(db, s_parts)
            target = self._resolve(db, d_parts)
            if target is not None and target.is_dir:
                new_parent, new_name = target, node.name
                d_parts = d_parts + [node.name]
            else:
                if not d_parts:
                    raise InvalidPath("Invalid destination.")
                new_parent, new_name = self._require_dir(db, d_parts[:-1]), d_parts[-1]
            if new_parent.id == node.parent_id and new_name == node.name:
                return self._entry(db, node, s_parts, self._labels())
            if self.catalog.child(db, new_parent.id, new_name) is not None:
                raise AlreadyExists(f"'{paths.join(d_parts)}' already exists.")
            # Refuse to move a folder into itself or one of its own sub-folders.
            cur: Node | None = new_parent
            while cur is not None:
                if cur.id == node.id:
                    raise InvalidPath("A folder cannot be moved inside itself.")
                cur = self.catalog.get(db, cur.parent_id) if cur.parent_id else None
            db.execute(
                "UPDATE nodes SET parent_id = ?, name = ?, modified_at = ?,"
                " mime = CASE is_dir WHEN 1 THEN NULL ELSE ? END,"
                " category = CASE is_dir WHEN 1 THEN NULL ELSE ? END WHERE id = ?",
                (new_parent.id, new_name, time.time(), mime_for(new_name),
                 category_for(new_name), node.id))
            moved = []
            for nid in self.catalog.subtree_ids(db, node.id):
                desc = json.dumps({"path": paths.join(self.catalog.path_of(db, nid)),
                                   "size": self.catalog.get(db, nid).size})
                moved += [(c, desc) for c in self.catalog.chunks_for(db, nid)]
        # Best effort: keep remote recovery metadata in sync with the new path.
        for c, desc in moved:
            try:
                self.accounts.backend(c.account_id).update_description(c.remote_id, desc)
            except Exception:
                log.warning("Could not update recovery metadata after move", exc_info=True)
        return self.stat(paths.join(d_parts))

    def rm(self, path: str, recursive: bool = False) -> int:
        """Delete a file or folder. Returns the number of files removed."""
        parts = paths.split(path)
        if not parts:
            raise InvalidPath("The root folder cannot be deleted.")
        with self.catalog.connect() as db:
            node = self._require(db, parts)
            ids = self.catalog.subtree_ids(db, node.id)
            if node.is_dir and len(ids) > 1 and not recursive:
                raise DirectoryNotEmpty(f"'{paths.join(parts)}' is not empty.")
            chunks = [c for nid in ids for c in self.catalog.chunks_for(db, nid)]
            files = sum(1 for nid in ids if not self.catalog.get(db, nid).is_dir)
            for nid in reversed(ids):  # children before parents
                db.execute("DELETE FROM nodes WHERE id = ?", (nid,))
        # Catalog first, then remote: the catalog never points at missing data.
        self._delete_remote(chunks)
        return files

    # --------------------------------------------------------------- insights
    def usage(self) -> dict:
        labels = self._labels()
        drives = []
        for a in self.accounts.list():
            info = {"id": a.id, "label": a.label, "kind": a.kind, "enabled": a.enabled,
                    "status": "ok", "total": None, "used": None, "free": None}
            try:
                q = self.accounts.backend(a.id).quota()
                info.update(total=q.total, used=q.used,
                            free=None if q.total is None else q.free(self.settings.reserve_bytes))
            except UniDriveError as exc:
                info["status"] = str(exc)
            except Exception:
                log.warning("Quota lookup failed for %s", a.label, exc_info=True)
                info["status"] = "unreachable"
            drives.append(info)

        with self.catalog.connect() as db:
            by_type = [dict(r) for r in db.execute(
                "SELECT COALESCE(category, 'Other') AS category, COUNT(*) AS files,"
                " SUM(size) AS bytes FROM nodes WHERE is_dir = 0"
                " GROUP BY 1 ORDER BY bytes DESC")]
            per_drive_rows = db.execute(
                "SELECT c.account_id, COALESCE(n.category, 'Other') AS category,"
                " SUM(c.size) AS bytes FROM chunks c JOIN nodes n ON n.id = c.node_id"
                " GROUP BY 1, 2").fetchall()
            largest_rows = db.execute(
                "SELECT id, size, category FROM nodes WHERE is_dir = 0"
                " ORDER BY size DESC LIMIT 10").fetchall()
            largest = [{"path": paths.join(self.catalog.path_of(db, r["id"])),
                        "size": r["size"], "category": r["category"]} for r in largest_rows]
            totals = db.execute("SELECT COUNT(*) AS files, COALESCE(SUM(size), 0) AS bytes"
                                " FROM nodes WHERE is_dir = 0").fetchone()

        per_drive: dict[str, dict[str, int]] = defaultdict(dict)
        for r in per_drive_rows:
            per_drive[r["account_id"]][r["category"]] = r["bytes"]
        for d in drives:
            d["by_type"] = per_drive.get(d["id"], {})
            d["unidrive_bytes"] = sum(d["by_type"].values())

        ok = [d for d in drives if d["status"] == "ok" and d["enabled"]]
        unlimited = any(d["total"] is None for d in ok)
        return {
            "files": totals["files"],
            "stored_bytes": totals["bytes"],
            "pool": {
                "total": None if unlimited else sum(d["total"] for d in ok),
                "used": sum(d["used"] for d in ok),
                "free": None if unlimited else sum(d["free"] for d in ok),
            },
            "drives": drives,
            "by_type": by_type,
            "largest": largest,
            "labels": labels,
        }

    # ------------------------------------------------------------ maintenance
    def drain(self, account: str, progress=lambda msg: None) -> int:
        """Move every piece off `account` onto the other drives, then disable it."""
        acct = self.accounts.get(account)
        self.accounts.set_enabled(acct.id, False)
        with self.catalog.connect() as db:
            node_ids = sorted({c.node_id for c in self.catalog.chunks_on_account(db, acct.id)})
        moved = 0
        for nid in node_ids:
            with self.catalog.connect() as db:
                node = self.catalog.get(db, nid)
                if node is None:
                    continue
                logical = paths.join(self.catalog.path_of(db, nid))
                old = self.catalog.chunks_for(db, nid)
            progress(f"Moving {logical}")
            new_chunks, retired = [], []
            for c in old:
                if c.account_id != acct.id:
                    new_chunks.append(c)
                    continue
                with tempfile.TemporaryFile(dir=self.settings.home) as tmp:
                    w = _HashingWriter(tmp)
                    self.accounts.backend(c.account_id).download(c.remote_id, w)
                    if w.sha.hexdigest() != c.sha256:
                        raise IntegrityError(f"A piece of '{logical}' is corrupted; not moved.")
                    plan = [(aid, c.offset + off, ln) for aid, off, ln in self._plan(c.size)]
                    try:
                        # Offsets in the plan are absolute; slice the temp file relative to c.
                        pieces = []
                        for aid, off, ln in plan:
                            sl = FileSlice(tmp, off - c.offset, ln)
                            sha = hashlib.sha256()
                            while buf := sl.read(_HASH_BUF):
                                sha.update(buf)
                            sl.seek(0)
                            props = {"ud_node": nid, "ud_off": str(off), "ud_len": str(ln),
                                     "ud_sha": sha.hexdigest()}
                            desc = json.dumps({"path": logical, "size": node.size})
                            try:
                                rid = self.accounts.backend(aid).upload(sl, ln, props, desc)
                            except BaseException:
                                self._delete_remote(pieces)
                                raise
                            pieces.append(Chunk(nid, -1, aid, rid, off, ln, sha.hexdigest()))
                    finally:
                        self._release([(aid, 0, ln) for aid, _, ln in plan])
                new_chunks.extend(pieces)
                retired.append(c)
            new_chunks.sort(key=lambda c: c.offset)
            with self.catalog.connect() as db:
                db.execute("DELETE FROM chunks WHERE node_id = ?", (nid,))
                for i, c in enumerate(new_chunks):
                    self.catalog.insert_chunk(db, Chunk(nid, i, c.account_id, c.remote_id,
                                                        c.offset, c.size, c.sha256))
            self._delete_remote(retired)
            moved += 1
        return moved

    def gc(self) -> tuple[int, int]:
        """Retry deleting remote pieces that previously failed to delete."""
        ok = failed = 0
        for aid, rid in self.catalog.orphans():
            try:
                self.accounts.backend(aid).delete(rid)
                self.catalog.clear_orphan(aid, rid)
                ok += 1
            except Exception:
                log.warning("gc: delete still failing on account %s", aid, exc_info=True)
                failed += 1
        return ok, failed

    def rebuild(self) -> dict:
        """Recover files that exist on the drives but are missing from the catalog."""
        with self.catalog.connect() as db:
            known = {r[0] for r in db.execute("SELECT DISTINCT node_id FROM chunks")}
        groups: dict[str, list[tuple[str, object]]] = defaultdict(list)
        for a in self.accounts.list():
            for obj in self.accounts.backend(a.id).list_objects():
                nid = obj.properties.get("ud_node", "")
                if len(nid) == 32 and all(ch in "0123456789abcdef" for ch in nid):
                    groups[nid].append((a.id, obj))

        recovered = incomplete = 0
        for nid, items in groups.items():
            if nid in known:
                continue
            try:
                desc = json.loads(items[0][1].description)
                parts = paths.split(str(desc["path"]))
                size = int(desc["size"])
                pieces = sorted(
                    (int(o.properties["ud_off"]), int(o.properties["ud_len"]),
                     o.properties["ud_sha"], aid, o.remote_id) for aid, o in items)
            except (ValueError, KeyError, TypeError, UniDriveError):
                incomplete += 1
                continue
            expected = 0
            for off, ln, *_ in pieces:
                if off != expected:
                    break
                expected += ln
            if not parts or expected != size:
                incomplete += 1
                continue
            if len(parts) > 1:
                self.mkdir(paths.join(parts[:-1]), parents=True)
            with self.catalog.connect() as db:
                parent = self._require_dir(db, parts[:-1])
                name = parts[-1]
                while self.catalog.child(db, parent.id, name) is not None:
                    name = paths.validate_name(f"{name} (recovered)")
                now = time.time()
                whole = None  # whole-file hash is not stored remotely; pieces are verified
                db.execute(
                    "INSERT INTO nodes (id, parent_id, name, is_dir, size, sha256, mime, category,"
                    " created_at, modified_at) VALUES (?, ?, ?, 0, ?, ?, ?, ?, ?, ?)",
                    (nid, parent.id, name, size, whole, mime_for(name), category_for(name),
                     now, now))
                for i, (off, ln, sha, aid, rid) in enumerate(pieces):
                    self.catalog.insert_chunk(db, Chunk(nid, i, aid, rid, off, ln, sha))
            recovered += 1
        return {"recovered": recovered, "incomplete": incomplete}
