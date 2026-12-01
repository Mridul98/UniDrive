import io
import os
import sqlite3

import pytest

from unidrive.catalog import Catalog
from unidrive.config import Settings
from unidrive.engine import UnifiedDrive
from unidrive.errors import InsufficientSpace, InvalidPath, UniDriveError

KB = 1024


@pytest.fixture
def drive(tmp_path):
    d = UnifiedDrive(Settings(home=tmp_path / "home", reserve_bytes=0, max_upload_bytes=10 ** 7))
    for label, cap in (("a", 100), ("b", 60), ("c", 40)):
        d.accounts.add_local(label, cap * KB)
    return d


def put(d, path, data, **kw):
    return d.put(path, io.BytesIO(data), len(data), **kw)


def get(d, path):
    out = io.BytesIO()
    d.get(path, out)
    return out.getvalue()


def piece_files(d, label):
    root = d.settings.local_drives_dir / d.accounts.get(label).external_id
    return [p for p in root.iterdir() if not p.name.endswith(".meta")]


def test_upload_to_chosen_account(drive):
    e = put(drive, "/f.txt", b"hello", targets=["c"])
    assert e.copies == [["c"]]


def test_upload_to_multiple_accounts_keeps_a_copy_on_each(drive):
    data = os.urandom(10 * KB)
    e = put(drive, "/f.bin", data, targets=["b", "c"])
    assert e.copies == [["b"], ["c"]] and e.locations == ["b", "c"]
    assert get(drive, "/f.bin") == data
    assert len(piece_files(drive, "b")) == 1 and len(piece_files(drive, "c")) == 1
    assert drive.usage()["stored_bytes"] == 10 * KB  # logical size counted once


def test_download_falls_back_to_another_copy(drive):
    data = os.urandom(5 * KB)
    put(drive, "/f.bin", data, targets=["b", "c"])
    piece_files(drive, "b")[0].write_bytes(b"corrupted!")
    assert get(drive, "/f.bin") == data


def test_chosen_account_without_room(drive):
    with pytest.raises(InsufficientSpace, match="'c' doesn't have room"):
        put(drive, "/big.bin", os.urandom(50 * KB), targets=["c"])
    assert piece_files(drive, "c") == []  # nothing left behind


def test_paused_account_cannot_be_chosen(drive):
    drive.accounts.set_enabled("b", False)
    with pytest.raises(UniDriveError, match="paused"):
        put(drive, "/f.txt", b"x", targets=["b"])


def test_failed_second_copy_removes_first(drive):
    with pytest.raises(InsufficientSpace):
        put(drive, "/f.bin", os.urandom(50 * KB), targets=["a", "c"])
    assert piece_files(drive, "a") == []


def test_set_locations_add_move_and_remove_copies(drive):
    data = os.urandom(8 * KB)
    put(drive, "/f.bin", data)  # automatic → a
    assert drive.set_locations("/f.bin", ["a", "c"]).copies == [["a"], ["c"]]
    assert drive.set_locations("/f.bin", ["b"]).copies == [["b"]]
    assert piece_files(drive, "a") == [] and piece_files(drive, "c") == []
    assert get(drive, "/f.bin") == data
    with pytest.raises(InvalidPath):
        drive.set_locations("/f.bin", [])  # can't remove the last copy


def test_set_locations_turns_split_file_into_whole_copy(drive):
    drive.accounts.add_local("big", 300 * KB)
    data = os.urandom(150 * KB)
    drive.accounts.set_enabled("big", False)
    e = put(drive, "/split.bin", data)
    assert len(e.copies) == 1 and len(e.copies[0]) == 2
    drive.accounts.set_enabled("big", True)
    assert drive.set_locations("/split.bin", ["big"]).copies == [["big"]]
    assert get(drive, "/split.bin") == data


def test_drain_moves_copy_to_account_without_one(drive):
    data = os.urandom(5 * KB)
    put(drive, "/f.bin", data, targets=["a", "b"])
    drive.drain("a")
    assert sorted(map(tuple, drive.stat("/f.bin").copies)) == [("b",), ("c",)]
    assert get(drive, "/f.bin") == data


def test_drain_drops_copy_when_every_other_account_has_one(drive):
    data = os.urandom(5 * KB)
    put(drive, "/f.bin", data, targets=["a", "b", "c"])
    drive.drain("a")
    assert sorted(map(tuple, drive.stat("/f.bin").copies)) == [("b",), ("c",)]
    assert piece_files(drive, "a") == []


def test_rebuild_restores_all_copies(drive):
    data = os.urandom(5 * KB)
    put(drive, "/f.bin", data, targets=["b", "c"])
    with drive.catalog.connect() as db:
        db.execute("DELETE FROM chunks")
        db.execute("DELETE FROM nodes WHERE id != 'root'")
    assert drive.rebuild()["recovered"] == 1
    assert sorted(map(tuple, drive.stat("/f.bin").copies)) == [("b",), ("c",)]
    assert get(drive, "/f.bin") == data


def test_old_catalog_is_upgraded_with_backup(tmp_path):
    db_path = tmp_path / "catalog.db"
    db = sqlite3.connect(db_path)
    db.executescript("""
        CREATE TABLE accounts (id TEXT PRIMARY KEY, kind TEXT NOT NULL, label TEXT NOT NULL,
            external_id TEXT NOT NULL, secret BLOB, settings TEXT NOT NULL DEFAULT '{}',
            enabled INTEGER NOT NULL DEFAULT 1, created_at REAL NOT NULL);
        INSERT INTO accounts VALUES ('acc', 'local', 'a', 'x', NULL, '{}', 1, 0);
        CREATE TABLE nodes (id TEXT PRIMARY KEY, parent_id TEXT, name TEXT NOT NULL,
            is_dir INTEGER NOT NULL, size INTEGER NOT NULL DEFAULT 0, sha256 TEXT, mime TEXT,
            category TEXT, created_at REAL NOT NULL, modified_at REAL NOT NULL,
            UNIQUE (parent_id, name));
        CREATE TABLE chunks (node_id TEXT NOT NULL, idx INTEGER NOT NULL,
            account_id TEXT NOT NULL, remote_id TEXT NOT NULL, offset INTEGER NOT NULL,
            size INTEGER NOT NULL, sha256 TEXT NOT NULL, PRIMARY KEY (node_id, idx));
        CREATE INDEX chunks_account ON chunks(account_id);
        INSERT INTO nodes VALUES ('root', NULL, '', 1, 0, NULL, NULL, NULL, 0, 0);
        INSERT INTO nodes VALUES ('n1', 'root', 'f.txt', 0, 10, NULL, NULL, NULL, 0, 0);
        INSERT INTO chunks VALUES ('n1', 0, 'acc', 'r1', 0, 10, 'abc');
    """)
    db.commit()
    db.close()
    cat = Catalog(db_path)
    with cat.connect() as c:
        chunks = cat.chunks_for(c, "n1")
    assert len(chunks) == 1 and chunks[0].copy == 0 and chunks[0].remote_id == "r1"
    assert list(tmp_path.glob("catalog.db.bak-*"))
    Catalog(db_path)  # second open is a no-op


# ---- disconnect: nothing is moved; reconnecting brings files back -------------------
def reconnect(d, acct):
    """Simulate signing the same account in again (same kind + external id)."""
    new = d.accounts._insert(acct.kind, acct.label, acct.external_id, None, acct.settings)
    return d.restore_detached(new.id)


def test_disconnect_moves_nothing_and_reconnect_restores(drive):
    data = os.urandom(5 * KB)
    drive.mkdir("/docs")
    put(drive, "/docs/only-a.bin", data, targets=["a"])
    put(drive, "/both.bin", b"shared", targets=["a", "b"])
    a = drive.accounts.get("a")
    a_dir = drive.settings.local_drives_dir / a.external_id
    stored_on_a = sorted(a_dir.iterdir())

    r = drive.disconnect("a")
    assert r == {"label": "a", "files": 2, "unavailable": 1}
    assert len(piece_files(drive, "b")) == 1  # nothing was moved onto b
    assert sorted(a_dir.iterdir()) == stored_on_a  # nothing deleted on the account
    assert drive.stat("/both.bin").copies == [["b"]]
    with pytest.raises(Exception):
        drive.stat("/docs/only-a.bin")

    assert reconnect(drive, a) == {"restored": 2, "incomplete": 0}
    assert get(drive, "/docs/only-a.bin") == data
    assert sorted(map(tuple, drive.stat("/both.bin").copies)) == [("a",), ("b",)]
    assert nothing_detached(drive)


def nothing_detached(d):
    with d.catalog.connect() as db:
        return db.execute("SELECT COUNT(*) FROM detached").fetchone()[0] == 0


def test_deleted_files_are_not_resurrected_on_reconnect(drive):
    put(drive, "/f.bin", b"hello", targets=["a", "b"])
    a = drive.accounts.get("a")
    drive.disconnect("a")
    drive.rm("/f.bin")  # deleted on purpose while 'a' was away
    assert reconnect(drive, a)["restored"] == 0
    assert drive.ls("/") == []


def test_restored_file_keeps_new_file_at_same_path(drive):
    put(drive, "/f.txt", b"old", targets=["a"])
    a = drive.accounts.get("a")
    drive.disconnect("a")
    put(drive, "/f.txt", b"new one", targets=["b"])
    reconnect(drive, a)
    assert get(drive, "/f.txt") == b"new one"
    assert get(drive, "/f.txt (recovered)") == b"old"
