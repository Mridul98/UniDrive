"""Live end-to-end test of UniDrive against the real connected Google accounts.

Only touches /UniDrive-Test inside UniDrive. Usage: live_test.py run | copies | cleanup
"""

import hashlib
import io
import os
import sys

from unidrive.backends.base import Quota
from unidrive.config import load_settings
from unidrive.engine import UnifiedDrive
from unidrive.errors import AlreadyExists

T = "/UniDrive-Test"
MB = 1024 * 1024
results = []


def check(name, ok, detail=""):
    results.append(ok)
    print(f"[{'PASS' if ok else 'FAIL'}] {name}" + (f" — {detail}" if detail else ""), flush=True)


def fetch(d, path):
    out = io.BytesIO()
    d.get(path, out)
    return out.getvalue()


def sha(b):
    return hashlib.sha256(b).hexdigest()


def remote_pieces(d):
    """{account label: set of node ids} for pieces actually present in each Google Drive."""
    found = {}
    for a in d.accounts.list():
        found[a.label] = {o.properties.get("ud_node") for o in d.accounts.backend(a.id).list_objects()}
    return found


def test_node_ids(d):
    with d.catalog.connect() as db:
        root = d._resolve(db, [T.strip("/")])
        if root is None:
            return set()
        return {n for n in d.catalog.subtree_ids(db, root.id)
                if not d.catalog.get(db, n).is_dir}


def run(d):
    labels = [a.label for a in d.accounts.list()]
    print("Accounts:", ", ".join(labels))
    try:
        d.stat(T)
        print(f"{T} already exists from an earlier run; remove it first with `cleanup`.")
        sys.exit(1)
    except Exception:
        pass

    # 1. folders
    d.mkdir(T + "/Photos", parents=True)
    check("1. Create folders", [e.name for e in d.ls(T)] == ["Photos"])

    # 2. uploads + placement
    files = {"Photos/beach.jpg": 1 * MB, "report.pdf": MB // 2, "demo.mp4": 2 * MB,
             "backup.zip": 1 * MB}
    data = {k: os.urandom(v) for k, v in files.items()}
    free = {a.label: d.accounts.backend(a.id).quota().free(d.settings.reserve_bytes)
            for a in d.accounts.list()}
    most_free = max(free, key=free.get)
    for rel, b in data.items():
        e = d.put(f"{T}/{rel}", io.BytesIO(b), len(b))
        check(f"2. Upload {rel} ({len(b) / MB:.1f} MB)", e.locations == [most_free],
              f"stored on {', '.join(e.locations)}")

    # 3. download + verify
    for rel, b in data.items():
        check(f"3. Download {rel} matches original", sha(fetch(d, f"{T}/{rel}")) == sha(b))

    # 4. rename, move, duplicate
    d.mv(f"{T}/report.pdf", f"{T}/Q3-report.pdf")
    names = [e.name for e in d.ls(T)]
    check("4a. Rename report.pdf → Q3-report.pdf", "Q3-report.pdf" in names and "report.pdf" not in names)
    d.mv(f"{T}/backup.zip", f"{T}/Photos")
    check("4b. Move backup.zip into Photos",
          "backup.zip" in [e.name for e in d.ls(T + "/Photos")]
          and sha(fetch(d, f"{T}/Photos/backup.zip")) == sha(data["backup.zip"]))
    try:
        d.put(f"{T}/demo.mp4", io.BytesIO(b"x"), 1)
        check("4c. Duplicate upload refused", False)
    except AlreadyExists:
        check("4c. Duplicate upload refused", True)

    # 5. split across both accounts (pretend each has only 3 MB free)
    original = d.accounts.backend
    def capped(account_id):
        be = original(account_id)
        class Capped:
            def __getattr__(self, n):
                return getattr(be, n)
            def quota(self):
                q = be.quota()
                return Quota(total=q.used + d.settings.reserve_bytes + 3 * MB, used=q.used)
        return Capped()
    d.accounts.backend = capped
    try:
        big = os.urandom(5 * MB)
        e = d.put(f"{T}/raw-footage.mov", io.BytesIO(big), len(big))
    finally:
        d.accounts.backend = original
    check("5a. 5 MB file split across accounts", len(e.locations) == 2,
          f"stored on {' + '.join(e.locations)}")
    check("5b. Split file downloads intact", sha(fetch(d, f"{T}/raw-footage.mov")) == sha(big))

    # 6. pieces really in Google Drive
    ids = test_node_ids(d)
    present = remote_pieces(d)
    on_drive = set().union(*present.values())
    check("6. All test files present in Google Drive", ids <= on_drive,
          "; ".join(f"{lbl}: {len(present[lbl] & ids)} piece(s)" for lbl in present))

    # 7. rebuild after losing a catalog entry
    with d.catalog.connect() as db:
        node = d._resolve(db, [T.strip("/"), "demo.mp4"])
        db.execute("DELETE FROM nodes WHERE id = ?", (node.id,))  # chunks cascade
    gone = "demo.mp4" not in [x.name for x in d.ls(T)]
    r = d.rebuild()
    back = sha(fetch(d, f"{T}/demo.mp4")) == sha(data["demo.mp4"])
    check("7. Rebuild recovers a lost file from Drive", gone and r["recovered"] == 1 and back,
          f"rebuild result {r}")

    # 8. usage
    u = d.usage()
    by = {r["category"]: r["bytes"] for r in u["by_type"]}
    check("8. Storage breakdown by type",
          by.get("Videos") == 7 * MB and by.get("Images") == MB and by.get("Archives") == MB
          and by.get("Documents") == MB // 2,
          ", ".join(f"{k} {v / MB:.1f} MB" for k, v in by.items()))


def cleanup(d):
    ids = test_node_ids(d)
    n = d.rm(T, recursive=True)
    check(f"9a. Delete {T}", n == len(ids), f"{n} file(s) deleted")
    present = remote_pieces(d)
    left = ids & set().union(*present.values())
    check("9b. No test pieces left in Google Drive", not left, f"{len(left)} left")
    ok, failed = d.gc()
    check("9c. No pending cleanup", failed == 0)


def copies(d):
    """Store a file on every account as copies, then reduce to one copy, then clean up."""
    accts = [a for a in d.accounts.list() if a.enabled]
    if len(accts) < 2:
        print("Needs at least 2 connected accounts.")
        sys.exit(1)
    d.mkdir(T, parents=True) if not _exists(d, T) else None
    data = os.urandom(1 * MB)
    e = d.put(f"{T}/copies.bin", io.BytesIO(data), len(data), targets=[a.id for a in accts])
    check("C1. Upload with a copy on every account", len(e.copies) == len(accts),
          " | ".join(" + ".join(c) for c in e.copies))
    nid = test_node_ids(d)
    present = remote_pieces(d)
    check("C2. Each account really holds a copy in Google Drive",
          all(nid & present[a.label] for a in accts))
    check("C3. Download matches original", sha(fetch(d, f"{T}/copies.bin")) == sha(data))
    keep = accts[-1]
    e = d.set_locations(f"{T}/copies.bin", [keep.id])
    present = remote_pieces(d)
    check("C4. Locations: keep only one copy", e.copies == [[keep.label]]
          and all(not (nid & present[a.label]) for a in accts if a.id != keep.id),
          f"now on {keep.label}")
    check("C5. Still downloads intact", sha(fetch(d, f"{T}/copies.bin")) == sha(data))


def _exists(d, path):
    try:
        d.stat(path)
        return True
    except Exception:
        return False


if __name__ == "__main__":
    drive = UnifiedDrive(load_settings())
    {"run": run, "cleanup": cleanup, "copies": copies}[sys.argv[1]](drive)
    print(f"\n{sum(results)}/{len(results)} checks passed")
    sys.exit(0 if all(results) else 1)
