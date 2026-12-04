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
from contextlib import contextmanager
from functools import wraps
from dataclasses import asdict, dataclass, field
from typing import BinaryIO

from . import crypto, devicepair, devices, keyslot, manifest, paths, secrets
from .accounts import AccountRegistry
from .catalog import ROOT_ID, Catalog, Chunk, Node
from .categories import category_for, mime_for
from .config import Settings
from .errors import (AlreadyExists, AuthExpired, Cancelled, DirectoryNotEmpty, IntegrityError, InsufficientSpace,
                     InvalidPath, IsADirectory, NoAccounts, NotADirectory, NotFound,
                     UniDriveError)

log = logging.getLogger("unidrive")

_HASH_BUF = 1024 * 1024


def _human(n: float) -> str:
    for unit in ("B", "KB", "MB", "GB", "TB"):
        if n < 1024 or unit == "TB":
            return f"{n:.0f} {unit}" if unit == "B" else f"{n:.1f} {unit}"
        n /= 1024
    return str(n)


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
    # One entry per copy of the file; each lists the account(s) holding that copy's pieces.
    copies: list[list[str]] = field(default_factory=list)

    def to_dict(self) -> dict:
        return asdict(self)


class FileSlice(io.RawIOBase):
    """Read-only, seekable window [start, start+length) over a seekable file."""

    def __init__(self, f: BinaryIO, start: int, length: int):
        self._f, self._start, self._len, self._pos = f, start, length, 0
        self.watch = None  # optional callback(position) after each read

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
        if self.watch is not None:
            self.watch(self._pos)
        return len(data)


class _HashingWriter(io.RawIOBase):
    def __init__(self, out: BinaryIO, on_write=None):
        self._out, self.sha, self.count = out, hashlib.sha256(), 0
        self._on_write = on_write  # optional callback(bytes written so far in this piece)

    def writable(self) -> bool:
        return True

    def write(self, b) -> int:
        self.sha.update(b)
        self.count += len(b)
        if self._on_write is not None:
            self._on_write(self.count)
        return self._out.write(b)


def _maintenance(fn):
    """Mark a long catalog+drive operation so a background sync doesn't interleave with it."""
    @wraps(fn)
    def wrapper(self, *a, **kw):
        with self._maint():
            return fn(self, *a, **kw)
    return wrapper


_NODE_ID_CHARS = frozenset("0123456789abcdef")
_DEFER_SECONDS = 300      # wait this long before treating a same-path clash as a real conflict
_ABANDONED_SECONDS = 24 * 3600   # an unfinished upload older than this is considered abandoned
_PRUNE_GUARD = 20         # never drop this many files (and over half) from one drive in one sync


class UnifiedDrive:
    def __init__(self, settings: Settings, pool_manifest: bool = False):
        settings.ensure_home()
        self.settings = settings
        self.catalog = Catalog(settings.db_path)
        self.accounts = AccountRegistry(self.catalog, settings)
        self._plan_lock = threading.Lock()
        self._cancel = threading.Event()   # set when the app is closing: transfers stop
        self._inflight: dict[str, int] = defaultdict(int)  # bytes reserved by running uploads
        # Bookkeeping so sync() never races a local write (see sync()).
        self._guard = threading.Lock()
        self._sync_lock = threading.Lock()
        self._busy: set[str] = set()              # node ids being uploaded right now
        self._touched: dict[str, float] = {}      # node id -> monotonic time of last local write
        self._active_maint = 0
        self._maint_epoch = 0
        self._deferred: dict[str, float] = {}     # node id -> first time its path was taken
        # Share the account list between this person's own computers (never when hosted).
        self.pool_manifest = pool_manifest
        self.manifest_kinds: tuple[str, ...] = ("gdrive",)
        self._pair_pending: dict | None = None    # this computer's open pairing request

    @contextmanager
    def _maint(self):
        with self._guard:
            self._active_maint += 1
            self._maint_epoch += 1
        try:
            yield
        finally:
            with self._guard:
                self._active_maint -= 1
                self._maint_epoch += 1

    def _begin_node(self, *ids: str) -> None:
        with self._guard:
            self._busy.update(ids)
            now = time.monotonic()
            for i in ids:
                self._touched[i] = now

    def _end_node(self, *ids: str) -> None:
        with self._guard:
            self._busy.difference_update(ids)
            now = time.monotonic()
            for i in ids:
                self._touched[i] = now
            if len(self._touched) > 5000:  # only recent entries matter to a running sync
                cutoff = now - 3600
                self._touched = {k: v for k, v in self._touched.items() if v >= cutoff}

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
        copies = []
        for chunks in self.catalog.copies_for(db, node.id).values():
            copies.append(list(dict.fromkeys(labels.get(c.account_id, c.account_id)
                                             for c in chunks)))
        locs = sorted({label for copy in copies for label in copy})
        return Entry(paths.join(parts), node.name, False, node.size, node.modified_at,
                     node.category, node.mime, locs, copies)

    def _delete_remote(self, chunks: list[Chunk]) -> None:
        for c in chunks:
            try:
                self.accounts.backend(c.account_id).delete(c.remote_id)
            except Exception:
                log.warning("Could not delete a remote piece on account %s; queued for gc",
                            c.account_id, exc_info=True)
                self.catalog.queue_orphan(c.account_id, c.remote_id)

    # ---------------------------------------------------------------- placement
    def request_cancel(self) -> None:
        """Stop every running upload and download (the app is closing). Uploads remove the
        pieces they had already stored, the same cleanup as for any failed upload."""
        self._cancel.set()

    def _check_cancel(self) -> None:
        if self._cancel.is_set():
            raise Cancelled("The transfer was cancelled because UniDrive is closing.")

    def cleanup_temp(self) -> int:
        """Delete half-finished download files left behind by an earlier run."""
        n = 0
        for p in self.settings.home.glob("dl-*"):
            try:
                if p.is_file():
                    p.unlink()
                    n += 1
            except OSError:
                log.warning("Could not remove leftover %s", p.name)
        return n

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

    def _plan(self, size: int, exclude: frozenset[str] | set[str] = frozenset()
              ) -> list[tuple[str, int, int]]:
        """Automatic placement: return [(account_id, offset, length)] and reserve that space."""
        if size == 0:
            return []
        free = {aid: f for aid, f in self._free_space().items() if aid not in exclude}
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

    def _plan_on(self, account_id: str, size: int) -> list[tuple[str, int, int]]:
        """Manual placement: a whole copy on one chosen account. Reserves the space."""
        acct = self.accounts.get(account_id)
        if not acct.enabled:
            raise UniDriveError(f"'{acct.label}' is paused. Resume it to store files there.")
        if size == 0:
            return []
        try:
            free = self.accounts.backend(acct.id).quota().free(self.settings.reserve_bytes)
        except UniDriveError:
            raise
        except Exception:
            log.warning("Account %s unreachable", acct.label, exc_info=True)
            raise InsufficientSpace(f"'{acct.label}' can't be reached right now.")
        with self._plan_lock:
            avail = free - self._inflight[acct.id]
            if avail < size:
                raise InsufficientSpace(
                    f"'{acct.label}' doesn't have room for this file "
                    f"({_human(max(0, avail))} free, {_human(size)} needed).")
            self._inflight[acct.id] += size
        return [(acct.id, 0, size)]

    def _release(self, plan: list[tuple[str, int, int]]) -> None:
        with self._plan_lock:
            for aid, _, length in plan:
                self._inflight[aid] -= length

    def _upload_pieces(self, src: BinaryIO, plan, node_id: str, logical_path: str,
                       size: int, copy: int = 0, pts: float = 0.0,
                       progress=None) -> tuple[list[Chunk], str]:
        """Upload each planned slice of `src`. On failure, removes what was uploaded."""
        whole = hashlib.sha256()
        uploaded: list[Chunk] = []
        master = secrets.master_key()
        try:
            for idx, (aid, off, length) in enumerate(plan):
                piece = hashlib.sha256()
                sl = FileSlice(src, off, length)
                while buf := sl.read(_HASH_BUF):
                    self._check_cancel()
                    piece.update(buf)
                    whole.update(buf)
                sha = piece.hexdigest()
                # Called as the drive reads the piece: stop if the app is closing, and report
                # the bytes handed over so far (never going backwards on a retry).
                base = copy * size + off

                def watch(pos: int, base: int = base) -> None:
                    self._check_cancel()
                    if progress is not None:
                        progress(base + pos)

                sl.watch = watch
                # Pieces and their recovery metadata are encrypted: the account holding
                # them may belong to another member of the pool.
                props = {"ud_node": node_id, "ud_copy": str(copy), "ud_off": str(off),
                         "ud_len": str(length), "ud_enc": "1"}
                description = self._piece_description(master, logical_path, size, sha, pts)
                reader = crypto.EncryptingReader(sl, length, master)
                rid = self.accounts.backend(aid).upload(reader, reader.size, props, description)
                uploaded.append(Chunk(node_id, idx, aid, rid, off, length, sha, copy, 1))
        except BaseException:
            self._delete_remote(uploaded)
            raise
        return uploaded, whole.hexdigest()

    @staticmethod
    def _piece_description(master: bytes, logical_path: str, size: int, sha: str,
                           pts: float = 0.0) -> str:
        # `pts` = when this path was last set; lets other computers tell a newer
        # rename from an older one when they sync.
        return crypto.encrypt_text(master, json.dumps(
            {"path": logical_path, "size": size, "sha": sha, "pts": pts}))

    @staticmethod
    def _piece_meta(master: bytes, aid: str, obj) -> dict | None:
        """Decode a remote piece's recovery metadata (encrypted or legacy plain)."""
        try:
            desc = json.loads(crypto.decrypt_text(master, obj.description))
            props = obj.properties
            return {"path": str(desc["path"]), "size": int(desc["size"]),
                    "copy": props.get("ud_copy", "0"), "off": int(props["ud_off"]),
                    "len": int(props["ud_len"]), "sha": str(desc.get("sha") or props["ud_sha"]),
                    "enc": 1 if props.get("ud_enc") == "1" else 0,
                    "pts": float(desc.get("pts") or 0.0),
                    "aid": aid, "rid": obj.remote_id, "created": obj.created}
        except (ValueError, KeyError, TypeError, UniDriveError):
            return None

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

    def search(self, query: str, limit: int = 200) -> list[Entry]:
        """Files and folders anywhere in the drive whose name contains `query` (any case)."""
        needle = query.strip().lower()
        if not needle:
            return []
        like = "%" + needle.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%"
        labels = self._labels()
        with self.catalog.connect() as db:
            rows = db.execute(
                "SELECT id FROM nodes WHERE parent_id IS NOT NULL AND lower(name) LIKE ? "
                "ESCAPE '\\' ORDER BY is_dir DESC, lower(name) LIMIT ?", (like, limit)).fetchall()
            out = []
            for r in rows:
                node = self.catalog.get(db, r["id"])
                if node is None:
                    continue
                parts = self.catalog.path_of(db, node.id)
                out.append(self._entry(db, node, parts, labels))
            return out

    def stat(self, path: str) -> Entry:
        parts = paths.split(path)
        with self.catalog.connect() as db:
            return self._entry(db, self._require(db, parts), parts, self._labels())

    def get(self, path: str, out: BinaryIO, progress=None) -> Entry:
        """Write the file's bytes to `out`, verifying every piece's checksum.

        Callers should write to a temporary location and only keep it on success.
        `progress(done, total)` is called as bytes arrive from the drives.
        """
        parts = paths.split(path)
        with self.catalog.connect() as db:
            node = self._require(db, parts)
            if node.is_dir:
                raise IsADirectory(f"'{paths.join(parts)}' is a folder.")
            copies = self.catalog.copies_for(db, node.id)
            entry = self._entry(db, node, parts, self._labels())
        if node.size == 0:
            return entry
        if not copies:
            raise IntegrityError(f"'{entry.path}' is incomplete.")
        # Try each copy in turn: if one account is unreachable or a piece is damaged,
        # fall back to the next copy.
        start = out.tell() if out.seekable() else None
        last_error: BaseException | None = None
        for chunks in copies.values():
            try:
                self._download_copy(chunks, out, entry.path, node.size, progress)
                return entry
            except Cancelled:
                raise
            except Exception as exc:
                last_error = exc
                log.warning("A copy of %s failed; trying another copy if available", entry.path,
                            exc_info=True)
                if start is None:
                    break
                out.seek(start)
                out.truncate()
        assert last_error is not None
        raise last_error

    def _download_copy(self, chunks: list[Chunk], out: BinaryIO, logical: str,
                       size: int, progress=None) -> None:
        total = 0
        master = secrets.master_key() if any(c.enc for c in chunks) else b""
        for c in chunks:
            base = total
            def on_write(n: int, base: int = base) -> None:
                self._check_cancel()
                if progress is not None:
                    progress(min(base + n, size), size)

            w = _HashingWriter(out, on_write)
            if c.enc:
                dw = crypto.DecryptingWriter(w, master)
                self.accounts.backend(c.account_id).download(c.remote_id, dw)
                dw.finish()
            else:
                self.accounts.backend(c.account_id).download(c.remote_id, w)
            if w.count != c.size or w.sha.hexdigest() != c.sha256:
                raise IntegrityError(f"A piece of '{logical}' is corrupted on one drive.")
            total += w.count
        if total != size:
            raise IntegrityError(f"'{logical}' is incomplete.")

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

    def put(self, dest: str, src: BinaryIO, size: int, overwrite: bool = False,
            targets: list[str] | None = None, progress=None) -> Entry:
        """`progress(done, total)` is called as bytes are uploaded to the drives."""
        node_id = uuid.uuid4().hex
        self._begin_node(node_id)
        try:
            return self._put(node_id, dest, src, size, overwrite, targets, progress)
        finally:
            self._end_node(node_id)

    def _put(self, node_id: str, dest: str, src: BinaryIO, size: int, overwrite: bool,
             targets: list[str] | None, progress=None) -> Entry:
        """Store `size` bytes from seekable `src` at logical path `dest`.

        `targets=None` places the file automatically. Otherwise it is a list of account
        ids/labels, and a full copy of the file is stored on each of them.
        """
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

        pts = time.time()
        if targets:
            plans: list = []
            try:
                for t in dict.fromkeys(targets):
                    plans.append(self._plan_on(t, size))
            except BaseException:
                for p in plans:
                    self._release(p)
                raise
        else:
            plans = [self._plan(size)]
        chunks: list[Chunk] = []
        sha = hashlib.sha256(b"").hexdigest()
        total = size * len(plans)
        report = None if progress is None else (lambda done: progress(min(done, total), total))
        try:
            for copy_no, plan in enumerate(plans):
                pieces, sha = self._upload_pieces(src, plan, node_id, logical, size, copy_no,
                                                  pts, report)
                chunks += pieces
        except BaseException:
            self._delete_remote(chunks)
            raise
        finally:
            for p in plans:
                self._release(p)

        old_chunks: list[Chunk] = []
        try:
            with self.catalog.connect() as db:
                parent = self._require_dir(db, parts[:-1])
                existing = self.catalog.child(db, parent.id, parts[-1])
                if existing and (existing.is_dir or not overwrite):
                    raise AlreadyExists(f"'{logical}' was created by someone else meanwhile.")
                if existing:
                    self._begin_node(existing.id)  # its pieces linger until deleted below
                    old_chunks = self.catalog.chunks_for(db, existing.id)
                    db.execute("DELETE FROM nodes WHERE id = ?", (existing.id,))
                    db.execute("DELETE FROM detached WHERE node_id = ?", (existing.id,))
                now = time.time()
                db.execute(
                    "INSERT INTO nodes (id, parent_id, name, is_dir, size, sha256, mime, category,"
                    " created_at, modified_at, path_ts) VALUES (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, ?)",
                    (node_id, parent.id, parts[-1], size, sha, mime_for(parts[-1]),
                     category_for(parts[-1]), now, now, pts))
                for c in chunks:
                    self.catalog.insert_chunk(db, c)
        except BaseException:
            self._delete_remote(chunks)
            raise
        self._delete_remote(old_chunks)
        if old_chunks:
            self._end_node(old_chunks[0].node_id)
        return self.stat(logical)

    @_maintenance
    def set_locations(self, path: str, accounts: list[str],
                      progress=lambda msg: None) -> Entry:
        """Keep exactly one full copy of the file on each of `accounts` (ids or labels).

        Copies already on a chosen account are kept, new ones are uploaded, and copies
        elsewhere (including split copies) are removed once the new copies are safe.
        """
        parts = paths.split(path)
        targets = list(dict.fromkeys(self.accounts.get(a).id for a in accounts))
        if not targets:
            raise InvalidPath("Choose at least one account.")
        with self.catalog.connect() as db:
            node = self._require(db, parts)
            if node.is_dir:
                raise IsADirectory("Choose a file, not a folder.")
            copies = self.catalog.copies_for(db, node.id)
        logical = paths.join(parts)
        if node.size == 0:
            raise InvalidPath("Empty files don't take up space on any account.")

        whole: dict[str, int] = {}
        for copy_no, chunks in copies.items():
            holders = {c.account_id for c in chunks}
            if len(holders) == 1:
                whole.setdefault(holders.pop(), copy_no)
        keep = {whole[t] for t in targets if t in whole}
        to_add = [t for t in targets if t not in whole]
        drop = [copy_no for copy_no in copies if copy_no not in keep]

        new_chunks: list[Chunk] = []
        if to_add:
            with tempfile.TemporaryFile(dir=self.settings.home) as tmp:
                progress("Reading the file…")
                self.get(logical, tmp)
                next_copy = max(copies, default=-1) + 1
                try:
                    for t in to_add:
                        progress(f"Copying to {self.accounts.get(t).label}…")
                        plan = self._plan_on(t, node.size)
                        try:
                            pieces, _ = self._upload_pieces(tmp, plan, node.id, logical,
                                                            node.size, next_copy,
                                                            node.path_ts)
                        finally:
                            self._release(plan)
                        new_chunks += pieces
                        next_copy += 1
                except BaseException:
                    self._delete_remote(new_chunks)
                    raise

        removed: list[Chunk] = []
        try:
            with self.catalog.connect() as db:
                if self.catalog.get(db, node.id) is None:
                    raise NotFound(f"'{logical}' was deleted meanwhile.")
                for c in new_chunks:
                    self.catalog.insert_chunk(db, c)
                for copy_no in drop:
                    removed += copies[copy_no]
                    db.execute("DELETE FROM chunks WHERE node_id = ? AND copy = ?",
                               (node.id, copy_no))
        except BaseException:
            self._delete_remote(new_chunks)
            raise
        self._delete_remote(removed)
        return self.stat(logical)

    @_maintenance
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
            pts = time.time()
            db.execute(
                "UPDATE nodes SET parent_id = ?, name = ?, modified_at = ?,"
                " mime = CASE is_dir WHEN 1 THEN NULL ELSE ? END,"
                " category = CASE is_dir WHEN 1 THEN NULL ELSE ? END WHERE id = ?",
                (new_parent.id, new_name, pts, mime_for(new_name),
                 category_for(new_name), node.id))
            moved = []
            master = secrets.master_key()
            for nid in self.catalog.subtree_ids(db, node.id):
                db.execute("UPDATE nodes SET path_ts = ? WHERE id = ?", (pts, nid))
                new_path = paths.join(self.catalog.path_of(db, nid))
                size = self.catalog.get(db, nid).size
                for c in self.catalog.chunks_for(db, nid):
                    desc = (self._piece_description(master, new_path, size, c.sha256, pts)
                            if c.enc else json.dumps({"path": new_path, "size": size}))
                    moved.append((c, desc))
        # Best effort: keep remote recovery metadata in sync with the new path.
        for c, desc in moved:
            try:
                self.accounts.backend(c.account_id).update_description(c.remote_id, desc)
            except Exception:
                log.warning("Could not update recovery metadata after move", exc_info=True)
        return self.stat(paths.join(d_parts))

    @_maintenance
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
                # Deleted on purpose: don't bring it back if an old account reconnects.
                db.execute("DELETE FROM detached WHERE node_id = ?", (nid,))
        # Catalog first, then remote: the catalog never points at missing data.
        self._delete_remote(chunks)
        return files

    # --------------------------------------------------------------- insights
    def usage(self) -> dict:
        labels = self._labels()
        drives = []
        for a in self.accounts.list():
            info = {"id": a.id, "label": a.label, "kind": a.kind, "enabled": a.enabled,
                    "owner": a.owner,
                    "status": "ok", "message": "", "total": None, "used": None, "free": None}
            try:
                q = self.accounts.backend(a.id).quota()
                info.update(total=q.total, used=q.used,
                            free=None if q.total is None else q.free(self.settings.reserve_bytes))
            except AuthExpired as exc:
                info.update(status="auth_expired", message=str(exc))
            except UniDriveError as exc:
                info.update(status="error", message=str(exc))
            except Exception:
                log.warning("Quota lookup failed for %s", a.label, exc_info=True)
                info.update(status="unreachable", message="Could not reach this account right now.")
            drives.append(info)

        with self.catalog.connect() as db:
            by_type = [dict(r) for r in db.execute(
                "SELECT COALESCE(category, 'Other') AS category, COUNT(*) AS files,"
                " SUM(size) AS bytes FROM nodes WHERE is_dir = 0"
                " GROUP BY 1 ORDER BY bytes DESC")]
            files_per_drive = {r[0]: r[1] for r in db.execute(
                "SELECT account_id, COUNT(DISTINCT node_id) FROM chunks GROUP BY 1")}
            # Files with no complete copy elsewhere (every copy touches this account).
            only_here = {r[0]: r[1] for r in db.execute(
                "SELECT c.account_id, COUNT(DISTINCT c.node_id) FROM chunks c"
                " WHERE NOT EXISTS (SELECT 1 FROM chunks o WHERE o.node_id = c.node_id"
                "   AND NOT EXISTS (SELECT 1 FROM chunks x WHERE x.node_id = o.node_id"
                "     AND x.copy = o.copy AND x.account_id = c.account_id))"
                " GROUP BY 1")}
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
            d["files"] = files_per_drive.get(d["id"], 0)
            d["only_here"] = only_here.get(d["id"], 0)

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
    @_maintenance
    def drain(self, account: str, progress=lambda msg: None) -> int:
        """Move every copy off `account` onto the other drives, then leave it paused.

        A copy moves to an account that doesn't already hold another copy of the same file.
        If there's no such account but the file has other copies, this copy is dropped.
        """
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
                copies = self.catalog.copies_for(db, nid)
            for copy_no, chunks in copies.items():
                if not any(c.account_id == acct.id for c in chunks):
                    continue
                progress(f"Moving {logical}")
                others = {c.account_id for n, cs in copies.items() if n != copy_no for c in cs}
                with tempfile.TemporaryFile(dir=self.settings.home) as tmp:
                    self._download_copy(chunks, tmp, logical, node.size)
                    try:
                        plan = self._plan(node.size, exclude=others | {acct.id})
                    except (InsufficientSpace, NoAccounts):
                        if len(copies) > 1:
                            progress(f"Other accounts already hold {logical}; dropping this copy")
                            with self.catalog.connect() as db:
                                db.execute("DELETE FROM chunks WHERE node_id = ? AND copy = ?",
                                           (nid, copy_no))
                            self._delete_remote(chunks)
                            continue
                        raise
                    try:
                        pieces, _ = self._upload_pieces(tmp, plan, nid, logical, node.size,
                                                        copy_no, node.path_ts)
                    finally:
                        self._release(plan)
                try:
                    with self.catalog.connect() as db:
                        db.execute("DELETE FROM chunks WHERE node_id = ? AND copy = ?",
                                   (nid, copy_no))
                        for c in pieces:
                            self.catalog.insert_chunk(db, c)
                except BaseException:
                    self._delete_remote(pieces)
                    raise
                self._delete_remote(chunks)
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

    # -------------------------------------------------- disconnect / restore
    @_maintenance
    def disconnect(self, account: str) -> dict:
        """Stop using an account without moving or deleting anything.

        Copies on the account are dropped from the catalog; files with another copy stay
        available, the rest leave the file list. Nothing is deleted from any drive, so
        reconnecting the same account later restores them (see `restore_detached`).
        """
        acct = self.accounts.get(account)
        now = time.time()
        files = unavailable = 0
        with self.catalog.connect() as db:  # one transaction: all or nothing
            node_ids = sorted({c.node_id for c in self.catalog.chunks_on_account(db, acct.id)})
            for nid in node_ids:
                node = self.catalog.get(db, nid)
                copies = self.catalog.copies_for(db, nid)
                gone = [n for n, cs in copies.items() if any(c.account_id == acct.id for c in cs)]
                db.execute(
                    "INSERT OR REPLACE INTO detached (kind, external_id, node_id, path, size,"
                    " detached_at) VALUES (?, ?, ?, ?, ?, ?)",
                    (acct.kind, acct.external_id, nid,
                     paths.join(self.catalog.path_of(db, nid)), node.size, now))
                db.executemany("DELETE FROM chunks WHERE node_id = ? AND copy = ?",
                               [(nid, n) for n in gone])
                files += 1
                if len(gone) == len(copies):
                    db.execute("DELETE FROM nodes WHERE id = ?", (nid,))
                    unavailable += 1
            db.execute("DELETE FROM accounts WHERE id = ?", (acct.id,))
            db.execute("INSERT OR REPLACE INTO account_tombstones (kind, external_id, removed_at)"
                       " VALUES (?, ?, ?)", (acct.kind, acct.external_id, now))
        self.accounts.forget_backend(acct.id)
        return {"label": acct.label, "files": files, "unavailable": unavailable}

    @_maintenance
    def restore_detached(self, account: str, progress=lambda msg: None) -> dict:
        """After reconnecting an account, bring back the files it held when disconnected."""
        acct = self.accounts.get(account)
        with self.catalog.connect() as db:
            wanted = {r["node_id"]: (r["path"], r["size"]) for r in db.execute(
                "SELECT node_id, path, size FROM detached WHERE kind = ? AND external_id = ?",
                (acct.kind, acct.external_id))}
        if not wanted:
            return {"restored": 0, "incomplete": 0}
        progress(f"Restoring {len(wanted)} file(s) from {acct.label}…")
        groups = self._scan_remote(wanted.keys())
        restored = incomplete = 0
        for nid, (path, size) in wanted.items():
            complete = self._complete_copies(groups.get(nid, []), size)
            with self.catalog.connect() as db:
                node = self.catalog.get(db, nid)
                if node is not None and not node.is_dir:
                    # Still in UniDrive (it had another copy): re-attach the copies we lack.
                    tracked = {(c.account_id, c.remote_id)
                               for c in self.catalog.chunks_for(db, nid)}
                    complete = [cp for cp in complete
                                if not any((p[3], p[4]) in tracked for p in cp)]
                    if node.size == size and complete:
                        nxt = max(self.catalog.copies_for(db, nid), default=-1) + 1
                        self._insert_copies(db, nid, complete, nxt)
                        restored += 1
                elif complete:
                    self._recreate(db, nid, paths.split(path), size, complete)
                    restored += 1
                else:
                    incomplete += 1
                    continue
                db.execute("DELETE FROM detached WHERE kind = ? AND external_id = ? AND"
                           " node_id = ?", (acct.kind, acct.external_id, nid))
        return {"restored": restored, "incomplete": incomplete}

    def _scan_remote(self, only=None) -> dict[str, list[dict]]:
        """Group every UniDrive piece on the connected drives by file (node) id."""
        master = secrets.master_key()
        groups: dict[str, list[dict]] = defaultdict(list)
        for a in self.accounts.list():
            for obj in self.accounts.backend(a.id).list_objects():
                nid = obj.properties.get("ud_node", "")
                if len(nid) == 32 and all(ch in "0123456789abcdef" for ch in nid) and (
                        only is None or nid in only):
                    meta = self._piece_meta(master, a.id, obj)
                    if meta is not None:
                        groups[nid].append(meta)
        return groups

    @staticmethod
    def _complete_copies(items: list[dict], size: int) -> list[list[tuple]]:
        """Return the copies whose pieces exactly cover bytes 0..size, ordered by offset."""
        by_copy: dict[str, list] = defaultdict(list)
        for m in items:
            by_copy[m["copy"]].append((m["off"], m["len"], m["sha"], m["aid"], m["rid"],
                                       m["enc"]))
        complete = []
        for pieces in by_copy.values():
            pieces.sort()
            expected = 0
            for off, ln, *_ in pieces:
                if off != expected:
                    break
                expected += ln
            if expected == size and size > 0:
                complete.append(pieces)
        return complete

    def _insert_copies(self, db, nid: str, copies: list[list[tuple]], first_copy: int) -> None:
        for k, pieces in enumerate(copies):
            for i, (off, ln, sha, aid, rid, enc) in enumerate(pieces):
                self.catalog.insert_chunk(db, Chunk(nid, i, aid, rid, off, ln, sha,
                                                    first_copy + k, enc))

    def _ensure_dirs(self, db, parts: list[str]) -> Node:
        """Return the folder at `parts`, creating any that are missing."""
        parent = self.catalog.get(db, ROOT_ID)
        for name in parts:
            child = self.catalog.child(db, parent.id, name)
            if child is None:
                child_id, now = uuid.uuid4().hex, time.time()
                db.execute("INSERT INTO nodes (id, parent_id, name, is_dir, created_at,"
                           " modified_at) VALUES (?, ?, ?, 1, ?, ?)",
                           (child_id, parent.id, name, now, now))
                child = self.catalog.get(db, child_id)
            elif not child.is_dir:
                raise NotADirectory(f"'{name}' is a file.")
            parent = child
        return parent

    def _free_name(self, db, parent: Node, name: str, suffix: str,
                   own_id: str | None = None) -> str:
        while (other := self.catalog.child(db, parent.id, name)) is not None and (
                other.id != own_id):
            name = paths.validate_name(f"{name} ({suffix})")
        return name

    def _recreate(self, db, nid: str, parts: list[str], size: int,
                  copies: list[list[tuple]], pts: float = 0.0,
                  suffix: str = "recovered") -> None:
        """Put a recovered file back at its old path (renamed if that name is taken)."""
        parent = self._ensure_dirs(db, parts[:-1])
        name = self._free_name(db, parent, parts[-1], suffix)
        now = time.time()
        db.execute(
            "INSERT INTO nodes (id, parent_id, name, is_dir, size, sha256, mime, category,"
            " created_at, modified_at, path_ts) VALUES (?, ?, ?, 0, ?, NULL, ?, ?, ?, ?, ?)",
            (nid, parent.id, name, size, mime_for(name), category_for(name), now, now, pts))
        self._insert_copies(db, nid, copies, 0)

    @_maintenance
    def rebuild(self) -> dict:
        """Recover files that exist on the drives but are missing from the catalog."""
        with self.catalog.connect() as db:
            known = {r[0] for r in db.execute("SELECT DISTINCT node_id FROM chunks")}
        recovered = incomplete = 0
        for nid, items in self._scan_remote().items():
            if nid in known:
                continue
            try:
                parts = paths.split(items[0]["path"])
                size = items[0]["size"]
            except UniDriveError:
                incomplete += 1
                continue
            complete = self._complete_copies(items, size)
            if not parts or not complete:
                incomplete += 1
                continue
            try:
                with self.catalog.connect() as db:
                    self._recreate(db, nid, parts, size, complete,
                                   max(m["pts"] for m in items))
            except UniDriveError:
                incomplete += 1
                continue
            recovered += 1
        return {"recovered": recovered, "incomplete": incomplete}

    # ---------------------------------------------------------------- pairing
    def pairing_code(self) -> str:
        """Code for another computer: this computer's key plus its Google sign-in client."""
        from .backends import gdrive
        client = None
        try:
            c = gdrive.load_client_config(self.settings.client_secret_path)["installed"]
            client = (c["client_id"], c["client_secret"])
        except UniDriveError:
            pass  # no client set up here yet: the code carries the key only
        return secrets.pairing_code(client)

    # New computer asks; a computer that already has the key approves (see devicepair.py).
    def pair_request(self, device_name: str) -> dict:
        return devicepair.start_request(self, device_name)

    def pair_check(self, replace: bool = False) -> dict:
        return devicepair.check_response(self, replace)

    def pair_cancel(self) -> None:
        devicepair.cancel_request(self)

    def pair_requests(self) -> list[dict]:
        return devicepair.list_requests(self)

    def pair_approve(self, request_id: str, typed_code: str) -> None:
        devicepair.approve(self, request_id, typed_code)

    def pair_deny(self, request_id: str) -> None:
        devicepair.deny(self, request_id)

    @property
    def _backup_flag(self):
        return self.settings.home / ".key-backup-confirmed"

    def key_backup_status(self) -> dict:
        """Should the app remind this person to save their recovery code?"""
        return {"confirmed": self._backup_flag.exists(), "has_files": self.has_stored_files()}

    def confirm_key_backup(self) -> None:
        self.settings.ensure_home()
        self._backup_flag.write_text("saved\n")
        os.chmod(self._backup_flag, 0o600)

    # Passphrase: open your files on a new computer after signing in to Google (keyslot.py).
    def passphrase_status(self) -> dict:
        return keyslot.status(self)

    def set_passphrase(self, passphrase: str) -> int:
        return keyslot.set_passphrase(self, passphrase)

    def unlock_with_passphrase(self, passphrase: str) -> None:
        keyslot.unlock(self, passphrase)

    def remove_passphrase(self) -> int:
        return keyslot.remove(self)

    def computers(self) -> list[dict]:
        if self.pool_manifest:
            devices.touch_self(self)
        return devices.listing(self)

    def has_stored_files(self) -> bool:
        """True if this computer's file list has pieces encrypted with its current key."""
        with self.catalog.connect() as db:
            return db.execute("SELECT 1 FROM chunks LIMIT 1").fetchone() is not None

    def _swap_key(self, code: str, replace: bool) -> None:
        """Adopt the key in `code`. Google sign-ins saved on this computer are encrypted with
        the old key, so they are re-encrypted with the new one (no need to sign in again)."""
        with self.catalog.connect() as db:
            rows = db.execute("SELECT id, secret FROM accounts WHERE secret IS NOT NULL"
                              ).fetchall()
        plain: dict[str, str] = {}
        for r in rows:
            try:
                plain[r["id"]] = secrets.decrypt(r["secret"])
            except UniDriveError:
                pass  # was already unreadable; leave it for a reconnect
        old_fp = manifest.key_fingerprint(secrets.master_key())
        secrets.import_key(code, replace=replace)
        changed = manifest.key_fingerprint(secrets.master_key()) != old_fp
        with self.catalog.connect() as db:
            for aid, text in plain.items():
                db.execute("UPDATE accounts SET secret = ? WHERE id = ?",
                           (secrets.encrypt(text), aid))
        self.accounts.forget_all_backends()
        if changed:
            self._drop_manifests(old_fp)  # ours, written before we had the shared key

    def _drop_manifests(self, key_fp: str) -> None:
        for a in self.accounts.list():
            try:
                for obj in self.accounts.backend(a.id).list_objects(
                        {"ud_kind": manifest.KIND, "ud_kfp": key_fp}):
                    self.accounts.backend(a.id).delete(obj.remote_id)
            except Exception:
                log.warning("Could not remove an old pool manifest", exc_info=True)

    def apply_pairing(self, code: str, replace: bool = False) -> bool:
        """Adopt another computer's key (and Google sign-in client, if the code has one).

        Returns True if a Google sign-in client was installed.
        """
        import json as _json
        from .backends import gdrive
        pairing = secrets.parse_pairing(code)
        raw = None
        if pairing.client_id:
            raw = _json.dumps({"installed": {
                "client_id": pairing.client_id, "client_secret": pairing.client_secret}}).encode()
            gdrive.validate_client_config(raw)  # refuse a bad client before changing the key
        self._swap_key(code, replace)
        if raw is not None:
            self.accounts.set_client_secret(raw)
        return raw is not None

    # ------------------------------------------------------------------- sync
    def sync(self, progress=lambda msg: None) -> dict:
        """Make this computer's file list match what is stored on the drives.

        The drives are the source of truth: every piece carries its (encrypted) path, so
        files uploaded, renamed, moved or deleted from another computer show up here.
        Nothing is ever deleted from a drive by a sync; it only changes the local file list
        (and re-pushes a newer local rename that never reached the drives).
        """
        if not self._sync_lock.acquire(blocking=False):
            return {"skipped": "A sync is already running."}
        try:
            return self._sync(progress)
        finally:
            self._sync_lock.release()

    def _scan_all(self, progress) -> tuple[dict[str, list[dict]], dict[str, set[str]],
                                           list[str], int, list[tuple[str, str, int, str]]]:
        """List every drive. Returns (pieces by file, object ids per drive, unreachable
        drive labels, number of UniDrive pieces that couldn't be decrypted, pool manifests
        as (account id, object id, size))."""
        master = secrets.master_key()
        groups: dict[str, list[dict]] = defaultdict(list)
        listed: dict[str, set[str]] = {}
        unreachable: list[str] = []
        manifests: list[tuple[str, str, int, str]] = []
        unreadable = 0
        for a in self.accounts.list():
            progress(f"Reading {a.label}…")
            ids: set[str] = set()
            try:
                for obj in self.accounts.backend(a.id).list_objects():
                    ids.add(obj.remote_id)
                    if obj.properties.get("ud_kind") == "manifest":
                        manifests.append((a.id, obj.remote_id, obj.size,
                                          obj.properties.get("ud_kfp", "")))
                        continue
                    nid = obj.properties.get("ud_node", "")
                    if len(nid) != 32 or not set(nid) <= _NODE_ID_CHARS:
                        continue
                    meta = self._piece_meta(master, a.id, obj)
                    if meta is None:
                        unreadable += 1
                    else:
                        groups[nid].append(meta)
            except Exception:
                log.warning("Sync: could not read account %s", a.label, exc_info=True)
                unreachable.append(a.label)
                continue
            listed[a.id] = ids
        return groups, listed, unreachable, unreadable, manifests

    def _sync(self, progress) -> dict:
        with self._guard:
            epoch = self._maint_epoch
            started = time.monotonic()
        groups, listed, unreachable, unreadable, manifests = self._scan_all(progress)
        accounts_changed = {"connected": 0, "disconnected": 0, "published": 0, "failed": []}
        if self.pool_manifest:
            try:
                accounts_changed = manifest.reconcile(self, listed, manifests, progress)
            except Exception:
                log.warning("Sync: pool manifest step failed", exc_info=True)
            try:
                keyslot.replicate(self)   # a drive added later gets the passphrase slot too
            except Exception:
                log.warning("Sync: key slot replication failed", exc_info=True)
            if accounts_changed["connected"] or accounts_changed["disconnected"]:
                # The set of drives changed: read them all again.
                with self._guard:  # changing accounts bumped the counters; start afresh
                    epoch = self._maint_epoch
                    started = time.monotonic()
                groups, listed, unreachable, unreadable, manifests = self._scan_all(progress)
        res = {"accounts": accounts_changed, "added": 0, "removed": 0, "moved": 0, "copies_added": 0, "deferred": 0,
               "unreachable": unreachable, "unreadable": unreadable, "suspicious": [],
               "skipped": None, "cleaned": 0}
        stale_push: list[tuple[str, str, str]] = []   # (account id, remote id, description)
        leftovers: list[tuple[str, str]] = []         # pieces of uploads that never finished
        master = secrets.master_key()
        labels = self._labels()

        with self._guard:
            if self._active_maint or self._maint_epoch != epoch:
                res["skipped"] = "Files were being changed; try again in a moment."
                return res

            def hold(nid: str) -> bool:
                return nid in self._busy or self._touched.get(nid, 0.0) >= started

            with self.catalog.connect() as db:
                orphans = {(r["account_id"], r["remote_id"])
                           for r in db.execute("SELECT account_id, remote_id FROM orphans")}
                by_node: dict[str, list[Chunk]] = defaultdict(list)
                for r in db.execute("SELECT * FROM chunks"):
                    by_node[r["node_id"]].append(Chunk(**dict(r)))

                # Drives that suddenly lost most of their pieces are more likely a listing
                # problem than a mass deletion: don't prune them.
                prune: set[str] = set(listed)
                for aid, ids in listed.items():
                    mine = [c for cs in by_node.values() for c in cs if c.account_id == aid]
                    lost = [c for c in mine if c.remote_id not in ids]
                    if len(lost) >= _PRUNE_GUARD and len(lost) * 2 > len(mine):
                        prune.discard(aid)
                        res["suspicious"].append(labels.get(aid, aid))

                # 1. Files deleted (or copies removed) from other computers.
                for nid, chunks in by_node.items():
                    if hold(nid):
                        continue
                    broken = {c.copy for c in chunks if c.account_id in prune
                              and c.remote_id not in listed[c.account_id]}
                    if not broken:
                        continue
                    db.executemany("DELETE FROM chunks WHERE node_id = ? AND copy = ?",
                                   [(nid, n) for n in broken])
                    by_node[nid] = [c for c in chunks if c.copy not in broken]
                    if not by_node[nid]:
                        db.execute("DELETE FROM nodes WHERE id = ?", (nid,))
                        db.execute("DELETE FROM detached WHERE node_id = ?", (nid,))
                        res["removed"] += 1
                for nid in [n for n, cs in by_node.items() if not cs]:
                    del by_node[nid]

                # 2. Files added, renamed or given new copies on other computers.
                for nid, items in groups.items():
                    if hold(nid):
                        continue
                    items = [m for m in items if (m["aid"], m["rid"]) not in orphans]
                    if not items:
                        continue
                    try:
                        parts = paths.split(items[0]["path"])
                    except UniDriveError:
                        continue
                    size = items[0]["size"]
                    rpts = max(m["pts"] for m in items)
                    complete = self._complete_copies(items, size)
                    node = self.catalog.get(db, nid)
                    try:
                        if node is None:
                            if not complete and items and all(
                                    m["created"] and time.time() - m["created"] > _ABANDONED_SECONDS
                                    for m in items):
                                # An upload that was cut short long ago and never finished.
                                leftovers.extend((m["aid"], m["rid"]) for m in items)
                            if not complete or not parts:
                                continue
                            taken = self._resolve(db, parts) is not None
                            if taken:
                                first = self._deferred.setdefault(nid, time.monotonic())
                                if time.monotonic() - first < _DEFER_SECONDS:
                                    res["deferred"] += 1  # likely an overwrite still in flight
                                    continue
                            self._recreate(db, nid, parts, size, complete, rpts, "conflict")
                            self._deferred.pop(nid, None)
                            res["added"] += 1
                            continue
                        if node.is_dir:
                            continue
                        # A copy that another computer added (e.g. "store on more drives").
                        tracked = {(c.account_id, c.remote_id) for c in by_node.get(nid, [])}
                        fresh = [cp for cp in complete
                                 if not any((p[3], p[4]) in tracked for p in cp)]
                        if fresh and node.size == size:
                            nxt = max((c.copy for c in by_node.get(nid, [])), default=-1) + 1
                            self._insert_copies(db, nid, fresh, nxt)
                            res["copies_added"] += len(fresh)
                        # A rename/move: the newer change wins.
                        local = paths.join(self.catalog.path_of(db, nid))
                        if paths.join(parts) != local:
                            if rpts > node.path_ts:
                                parent = self._ensure_dirs(db, parts[:-1])
                                name = self._free_name(db, parent, parts[-1], "conflict",
                                                       own_id=nid)
                                db.execute(
                                    "UPDATE nodes SET parent_id = ?, name = ?, path_ts = ?,"
                                    " mime = ?, category = ? WHERE id = ?",
                                    (parent.id, name, rpts, mime_for(name),
                                     category_for(name), nid))
                                res["moved"] += 1
                            elif rpts < node.path_ts:
                                for m in items:
                                    if m["path"] != local and m["pts"] < node.path_ts:
                                        stale_push.append((m["aid"], m["rid"],
                                                           self._piece_description(
                                                               master, local, size, m["sha"],
                                                               node.path_ts)))
                    except UniDriveError:
                        log.warning("Sync: could not apply a change for %s", nid, exc_info=True)

        # Free the space taken by uploads that were interrupted long ago (best effort).
        cleaned = 0
        for aid, rid in leftovers:
            try:
                self.accounts.backend(aid).delete(rid)
                cleaned += 1
            except Exception:
                log.warning("Sync: could not remove a leftover piece", exc_info=True)
        res["cleaned"] = cleaned

        # A local rename that never reached the drives: push it (best effort, no lock held).
        for aid, rid, desc in stale_push:
            try:
                self.accounts.backend(aid).update_description(rid, desc)
            except Exception:
                log.warning("Sync: could not update a piece's description", exc_info=True)
        return res
