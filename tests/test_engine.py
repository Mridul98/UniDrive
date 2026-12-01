import io
import os

import pytest

from unidrive.config import Settings
from unidrive.engine import UnifiedDrive
from unidrive.errors import (AlreadyExists, DirectoryNotEmpty, IntegrityError,
                             InsufficientSpace, InvalidPath, NotFound)

KB = 1024


@pytest.fixture
def drive(tmp_path):
    s = Settings(home=tmp_path / "home", reserve_bytes=0, max_upload_bytes=10 * 1024 * KB)
    d = UnifiedDrive(s)
    d.accounts.add_local("drive-a", 100 * KB)
    d.accounts.add_local("drive-b", 60 * KB)
    d.accounts.add_local("drive-c", 40 * KB)
    return d


def put_bytes(d, path, data, **kw):
    return d.put(path, io.BytesIO(data), len(data), **kw)


def get_bytes(d, path):
    out = io.BytesIO()
    d.get(path, out)
    return out.getvalue()


def test_small_file_goes_to_drive_with_most_free_space(drive):
    e = put_bytes(drive, "/hello.txt", b"hi there")
    assert e.locations == ["drive-a"]
    assert get_bytes(drive, "/hello.txt") == b"hi there"


def test_file_larger_than_any_single_drive_is_split(drive):
    data = os.urandom(150 * KB)  # biggest drive is 100 KB
    e = put_bytes(drive, "/big.bin", data)
    assert len(e.locations) >= 2
    assert get_bytes(drive, "/big.bin") == data


def test_insufficient_pooled_space(drive):
    with pytest.raises(InsufficientSpace):
        put_bytes(drive, "/huge.bin", os.urandom(201 * KB))


def test_folders_move_rename_delete(drive):
    drive.mkdir("/docs/reports", parents=True)
    put_bytes(drive, "/docs/reports/q1.pdf", b"pdf")
    drive.mv("/docs/reports/q1.pdf", "/docs/q1-final.pdf")
    assert [e.name for e in drive.ls("/docs")] == ["reports", "q1-final.pdf"]
    drive.mv("/docs", "/archive")
    assert get_bytes(drive, "/archive/q1-final.pdf") == b"pdf"
    with pytest.raises(DirectoryNotEmpty):
        drive.rm("/archive")
    assert drive.rm("/archive", recursive=True) == 1
    assert drive.ls("/") == []
    # Space is actually released on the drives.
    assert drive.usage()["pool"]["used"] == 0


def test_cannot_move_folder_into_itself(drive):
    drive.mkdir("/a/b", parents=True)
    with pytest.raises(InvalidPath):
        drive.mv("/a", "/a/b")


def test_overwrite(drive):
    put_bytes(drive, "/f.txt", b"one")
    with pytest.raises(AlreadyExists):
        put_bytes(drive, "/f.txt", b"two")
    put_bytes(drive, "/f.txt", b"two", overwrite=True)
    assert get_bytes(drive, "/f.txt") == b"two"
    from unidrive.crypto import ciphertext_size
    assert drive.usage()["pool"]["used"] == ciphertext_size(3)  # old piece removed


@pytest.mark.parametrize("bad", ["/../etc", "/a/./b", "/x\x00y", "/" + "n" * 300, "/a\\b"])
def test_invalid_paths_rejected(drive, bad):
    with pytest.raises(InvalidPath):
        put_bytes(drive, bad, b"x")


def test_corruption_detected(drive):
    put_bytes(drive, "/f.txt", b"original")
    root = drive.settings.local_drives_dir
    victim = next(p for p in root.rglob("*") if p.is_file() and not p.name.endswith(".meta"))
    victim.write_bytes(b"tampered")
    with pytest.raises(IntegrityError):
        get_bytes(drive, "/f.txt")


def test_usage_by_type(drive):
    put_bytes(drive, "/a.jpg", b"x" * 1000)
    put_bytes(drive, "/b.mp4", b"x" * 3000)
    put_bytes(drive, "/c.pdf", b"x" * 500)
    u = drive.usage()
    by = {r["category"]: r["bytes"] for r in u["by_type"]}
    assert by == {"Images": 1000, "Videos": 3000, "Documents": 500}
    assert u["files"] == 3 and u["stored_bytes"] == 4500
    assert u["largest"][0]["path"] == "/b.mp4"


def test_drain_moves_files_off_a_drive(drive):
    data = os.urandom(150 * KB)
    put_bytes(drive, "/big.bin", data)
    a = drive.accounts.get("drive-a")
    drive.accounts.add_local("drive-d", 200 * KB)
    drive.drain("drive-a")
    assert "drive-a" not in drive.stat("/big.bin").locations
    assert get_bytes(drive, "/big.bin") == data
    drive.accounts.remove(a.id)


def test_rebuild_after_catalog_loss(tmp_path, drive):
    data = os.urandom(150 * KB)
    drive.mkdir("/photos")
    put_bytes(drive, "/photos/trip.jpg", data)
    # Simulate losing the catalog's file tree (accounts re-connected).
    with drive.catalog.connect() as db:
        db.execute("DELETE FROM chunks")
        db.execute("DELETE FROM nodes WHERE id != 'root'")
    assert drive.ls("/") == []
    assert drive.rebuild() == {"recovered": 1, "incomplete": 0}
    assert get_bytes(drive, "/photos/trip.jpg") == data


def test_missing_path(drive):
    with pytest.raises(NotFound):
        drive.ls("/nope")
