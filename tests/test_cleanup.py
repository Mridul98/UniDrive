"""Leftovers from interrupted transfers are cleaned up."""

import io
import os
import time

from unidrive.config import Settings
from unidrive.engine import UnifiedDrive


def _drive(tmp_path):
    s = Settings(home=tmp_path / "home", reserve_bytes=0, max_upload_bytes=4 * 1024 * 1024)
    d = UnifiedDrive(s)
    d.accounts.add_local("a", 200 * 1024)
    d.accounts.add_local("b", 200 * 1024)
    return d, s


def test_startup_removes_half_finished_downloads(tmp_path):
    d, s = _drive(tmp_path)
    (s.home / "dl-abc123").write_bytes(b"half a file")
    (s.home / "keep.txt").write_bytes(b"not a download")
    assert d.cleanup_temp() == 1
    assert not (s.home / "dl-abc123").exists() and (s.home / "keep.txt").exists()


def _forget_file_but_keep_one_piece(d, s):
    """Mimic an upload cut short: a file split over both drives, with one piece lost and the
    file never recorded."""
    d.put("/big.bin", io.BytesIO(b"q" * 300_000), 300_000)  # too big for one drive: split
    pieces = [p for p in s.local_drives_dir.rglob("*")
              if p.is_file() and p.suffix != ".meta"]
    assert len(pieces) == 2
    victim, survivor = pieces
    victim.unlink()
    victim.with_suffix(".meta").unlink()
    with d.catalog.connect() as db:
        db.execute("DELETE FROM chunks")
        db.execute("DELETE FROM nodes WHERE parent_id IS NOT NULL")
    return survivor


def test_old_unfinished_upload_pieces_are_removed_by_sync(tmp_path):
    d, s = _drive(tmp_path)
    survivor = _forget_file_but_keep_one_piece(d, s)
    long_ago = time.time() - 3 * 24 * 3600
    os.utime(survivor, (long_ago, long_ago))
    res = d.sync()
    assert res["cleaned"] == 1
    assert not survivor.exists()


def test_recent_unfinished_upload_pieces_are_kept(tmp_path):
    d, s = _drive(tmp_path)
    survivor = _forget_file_but_keep_one_piece(d, s)  # just created: maybe another computer
    res = d.sync()
    assert res["cleaned"] == 0
    assert survivor.exists()
