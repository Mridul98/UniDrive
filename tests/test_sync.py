"""Two computers (separate catalogs) sharing the same drives see each other's changes."""

import io
import os

import pytest

from unidrive.config import Settings
from unidrive.engine import UnifiedDrive
from unidrive.errors import NotFound

KB = 1024


def _machine(home, shared_drives=None):
    d = UnifiedDrive(Settings(home=home, reserve_bytes=0, max_upload_bytes=10 ** 7))
    if shared_drives is not None:
        d.settings.local_drives_dir.parent.mkdir(parents=True, exist_ok=True)
        os.symlink(shared_drives, d.settings.local_drives_dir)
    return d


@pytest.fixture
def pair(tmp_path):
    a = _machine(tmp_path / "A")
    for label, cap in (("one", 100), ("two", 100)):
        a.accounts.add_local(label, cap * KB)
    b = _machine(tmp_path / "B", a.settings.local_drives_dir)
    for acct in a.accounts.list():  # B signs in to the same drives
        b.accounts._insert("local", acct.label, acct.external_id, None, acct.settings)
    return a, b


def put(d, path, data, **kw):
    return d.put(path, io.BytesIO(data), len(data), **kw)


def get(d, path):
    out = io.BytesIO()
    d.get(path, out)
    return out.getvalue()


def names(d, path="/"):
    return sorted(e.name for e in d.ls(path))


def test_new_file_appears_on_the_other_computer(pair):
    a, b = pair
    data = os.urandom(5 * KB)
    a.mkdir("/docs")
    put(a, "/docs/f.bin", data)
    assert names(b) == []
    assert b.sync()["added"] == 1
    assert names(b, "/docs") == ["f.bin"] and get(b, "/docs/f.bin") == data
    assert b.sync()["added"] == 0  # nothing new the second time


def test_delete_propagates(pair):
    a, b = pair
    put(a, "/f.txt", b"hello")
    b.sync()
    a.rm("/f.txt")
    assert b.sync()["removed"] == 1
    with pytest.raises(NotFound):
        b.stat("/f.txt")


def test_rename_and_move_propagate_both_ways(pair):
    a, b = pair
    put(a, "/f.txt", b"hello")
    b.sync()
    a.mv("/f.txt", "/renamed.txt")
    assert b.sync()["moved"] == 1 and names(b) == ["renamed.txt"]
    b.mkdir("/sub")
    b.mv("/renamed.txt", "/sub/again.txt")
    assert a.sync()["moved"] == 1 and names(a, "/sub") == ["again.txt"]
    assert get(a, "/sub/again.txt") == b"hello"


def test_folder_move_propagates(pair):
    a, b = pair
    a.mkdir("/old")
    put(a, "/old/x.txt", b"x")
    put(a, "/old/y.txt", b"y")
    b.sync()
    a.mv("/old", "/new")
    b.sync()
    assert names(b, "/new") == ["x.txt", "y.txt"]


def test_overwrite_propagates(pair):
    a, b = pair
    put(a, "/f.txt", b"v1")
    b.sync()
    put(a, "/f.txt", b"version two", overwrite=True)
    b.sync()
    assert names(b) == ["f.txt"] and get(b, "/f.txt") == b"version two"


def test_extra_copy_added_elsewhere_is_picked_up(pair):
    a, b = pair
    put(a, "/f.bin", os.urandom(4 * KB), targets=["one"])
    b.sync()
    a.set_locations("/f.bin", ["one", "two"])
    assert b.sync()["copies_added"] == 1
    assert b.stat("/f.bin").copies == [["one"], ["two"]]


def test_unreachable_drive_keeps_its_files(pair, monkeypatch):
    a, b = pair
    put(a, "/f.txt", b"hello", targets=["two"])
    b.sync()
    two = b.accounts.backend(b.accounts.get("two").id)
    monkeypatch.setattr(two, "list_objects", lambda: (_ for _ in ()).throw(OSError("offline")))
    r = b.sync()
    assert r["unreachable"] == ["two"] and r["removed"] == 0
    assert names(b) == ["f.txt"]


def test_listing_that_suddenly_looks_empty_is_not_trusted(pair, monkeypatch):
    a, b = pair
    for i in range(25):
        put(a, f"/f{i}.txt", b"x", targets=["one"])
    b.sync()
    one = b.accounts.backend(b.accounts.get("one").id)
    monkeypatch.setattr(one, "list_objects", lambda: iter(()))
    r = b.sync()
    assert r["suspicious"] == ["one"] and r["removed"] == 0
    assert len(names(b)) == 25


def test_files_being_written_locally_are_left_alone(pair):
    a, b = pair
    put(a, "/f.txt", b"hello")
    b.sync()
    with b.catalog.connect() as db:
        nid = db.execute("SELECT id FROM nodes WHERE name='f.txt'").fetchone()["id"]
    a.rm("/f.txt")
    b._begin_node(nid)           # pretend B is in the middle of writing that file
    assert b.sync()["removed"] == 0 and names(b) == ["f.txt"]
    b._end_node(nid)
    assert b.sync()["removed"] == 1


def test_wrong_key_is_reported_not_silently_empty(pair, monkeypatch):
    from cryptography.fernet import Fernet
    a, b = pair
    put(a, "/f.txt", b"hello")
    monkeypatch.setenv("UNIDRIVE_MASTER_KEY", Fernet.generate_key().decode())
    r = b.sync()
    assert r["unreadable"] == 1 and r["added"] == 0


# ---------------------------------------------------------------- pool manifest
@pytest.fixture
def pool(tmp_path):
    """Computer A has two drives; B has just one of them and the same key."""
    a = _machine(tmp_path / "A")
    a.pool_manifest = True
    a.manifest_kinds = ("gdrive", "local")
    for label, cap in (("one", 100), ("two", 100)):
        a.accounts.add_local(label, cap * KB)
    b = _machine(tmp_path / "B", a.settings.local_drives_dir)
    b.pool_manifest = True
    b.manifest_kinds = ("gdrive", "local")
    one = a.accounts.get("one")
    b.accounts._insert("local", one.label, one.external_id, None, one.settings)
    return a, b


def test_one_connected_drive_brings_the_rest(pool):
    a, b = pool
    put(a, "/f.txt", b"hello", targets=["two"])        # lives on the drive B doesn't have yet
    a.sync()                                           # A publishes the manifest
    r = b.sync()
    assert r["accounts"]["connected"] == 1
    assert sorted(x.label for x in b.accounts.list()) == ["one", "two"]
    assert names(b) == ["f.txt"] and get(b, "/f.txt") == b"hello"   # found after connecting
    b.sync()                                           # publishes to the drive it just joined
    assert b.sync()["accounts"] == {"connected": 0, "disconnected": 0, "published": 0,
                                    "failed": []}


def test_disconnecting_on_one_computer_does_not_come_back(pool):
    a, b = pool
    a.sync()
    b.sync()
    assert len(b.accounts.list()) == 2
    a.disconnect("two")
    r = a.sync()
    assert [x.label for x in a.accounts.list()] == ["one"]      # not reconnected
    assert r["accounts"]["connected"] == 0
    assert b.sync()["accounts"]["disconnected"] == 1
    assert [x.label for x in b.accounts.list()] == ["one"]


def test_manifest_is_unreadable_without_the_key(pool, monkeypatch):
    from cryptography.fernet import Fernet
    a, b = pool
    a.sync()
    monkeypatch.setenv("UNIDRIVE_MASTER_KEY", Fernet.generate_key().decode())
    assert b.sync()["accounts"]["connected"] == 0     # a manifest we can't decrypt is ignored


def test_never_used_when_not_enabled(pool):
    a, b = pool
    a.sync()
    b.pool_manifest = False
    assert b.sync()["accounts"]["connected"] == 0
    assert [x.label for x in b.accounts.list()] == ["one"]


def test_manifest_entries_are_validated():
    from unidrive import manifest
    ok = {"kind": "gdrive", "external_id": "1234567890", "label": "a@b.c", "updated": 1.0,
          "removed": False, "creds": "{}", "folder_id": "f"}
    kinds = ("gdrive",)
    assert manifest._valid(ok, kinds)
    assert not manifest._valid({**ok, "kind": "local"}, kinds)             # kind not synced here
    assert not manifest._valid({**ok, "external_id": "../etc"}, kinds)
    assert not manifest._valid({**ok, "creds": 5}, kinds)
    assert not manifest._valid({**ok, "creds": "x" * 30000}, kinds)
    assert not manifest._valid({k: v for k, v in ok.items() if k != "updated"}, kinds)
    assert manifest._valid({**ok, "removed": True, "creds": None}, kinds)  # tombstones are tiny
    assert not manifest._valid("nope", kinds)


# ------------------------------------------------------------------ computers list
def _ids(d):
    return {c["id"]: c for c in d.computers()}


def test_computers_appear_on_each_other(pool):
    a, b = pool
    a.sync()
    b.sync()
    a.sync()
    assert len(a.computers()) == 2 and len(b.computers()) == 2
    assert [c["this"] for c in a.computers()] == [True, False]
    assert {c["id"] for c in a.computers()} == {c["id"] for c in b.computers()}
