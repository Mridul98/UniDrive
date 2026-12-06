"""The Python engine reads a pool that the Kotlin engine wrote (android/engine, PoolEditor).

Run `./gradlew :engine:test` in android/ first; this test skips if its output is missing.
"""

import base64
import hashlib
import io
import json
from pathlib import Path

import pytest

from unidrive import crypto
from unidrive.backends.local import LocalBackend
from unidrive.engine import UnifiedDrive

OUT = Path(__file__).resolve().parent.parent / "android" / "engine" / "build" / "interop-out"
KEY = bytes(range(32))

pytestmark = pytest.mark.skipif(not (OUT / "expected.json").exists(),
                                reason="run ./gradlew :engine:test in android/ first")


def test_python_reads_what_kotlin_wrote():
    expected = json.loads((OUT / "expected.json").read_text())
    files: dict[str, dict[str, list]] = {}
    for drive in sorted(p for p in OUT.iterdir() if p.is_dir()):
        backend = LocalBackend(drive, 10**9)
        for obj in backend.list_objects():
            if obj.properties.get("ud_kind") == "manifest":
                continue
            meta = UnifiedDrive._piece_meta(KEY, drive.name, obj)
            assert meta is not None, f"Python could not read the note on {obj.remote_id}"
            out = io.BytesIO()
            w = crypto.DecryptingWriter(out, KEY)
            backend.download(obj.remote_id, w)
            w.finish()
            assert hashlib.sha256(out.getvalue()).hexdigest() == meta["sha"]
            assert len(out.getvalue()) == meta["len"]
            files.setdefault(meta["path"], {"size": meta["size"], "pieces": []})["pieces"].append(
                (meta["off"], out.getvalue()))
    assert set(files) == set(expected)
    for path, info in files.items():
        data = b"".join(b for _, b in sorted(info["pieces"]))
        digest, size = expected[path].split(":")
        assert len(data) == int(size) == info["size"], path
        assert hashlib.sha256(data).hexdigest() == digest, path


def test_python_reads_the_manifest_kotlin_wrote():
    from unidrive import devices, manifest

    kfp = manifest.key_fingerprint(KEY)
    for drive in sorted(p for p in OUT.iterdir() if p.is_dir()):
        backend = LocalBackend(drive, 10**9)
        found = [o for o in backend.list_objects() if o.properties.get("ud_kind") == "manifest"]
        assert len(found) == 1, f"{drive.name}: expected one manifest"
        assert found[0].properties["ud_kfp"] == kfp
        out = io.BytesIO()
        w = crypto.DecryptingWriter(out, KEY)
        backend.download(found[0].remote_id, w)
        w.finish()
        data = json.loads(out.getvalue())
        assert data["v"] == 1
        assert [a["external_id"] for a in data["accounts"]] == ["111", "222"]
        assert all(manifest._valid(a, ("gdrive",)) for a in data["accounts"])
        assert json.loads(data["accounts"][0]["creds"])["refresh_token"] == "refresh-x"
        assert [d["name"] for d in data["devices"]] == ["Test phone"]
        assert all(devices.valid_entry(d) for d in data["devices"])
