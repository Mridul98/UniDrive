"""Approving a new computer from one that already has the key (the drive is the mailbox)."""

import io
import json
import time

import pytest
from cryptography.fernet import Fernet

from unidrive import devicepair, secrets
from unidrive.config import Settings
from unidrive.engine import UnifiedDrive
from unidrive.errors import ConfigError, KeyConflict, NotFound, UniDriveError

KB = 1024


@pytest.fixture
def keychain(monkeypatch):
    store: dict = {}
    monkeypatch.delenv("UNIDRIVE_MASTER_KEY")
    monkeypatch.setattr(secrets.keyring, "get_password", lambda s, k: store.get((s, k)))
    monkeypatch.setattr(secrets.keyring, "set_password", lambda s, k, v: store.update({(s, k): v}))

    def use(key):  # "sit down at" the computer whose keychain holds `key`
        store[("unidrive", "token-encryption-key")] = key
        monkeypatch.setattr(secrets, "_keychain_key", None)
    return use


@pytest.fixture
def computers(tmp_path, keychain):
    key_a, key_b = Fernet.generate_key().decode(), Fernet.generate_key().decode()
    a = UnifiedDrive(Settings(home=tmp_path / "A", reserve_bytes=0, max_upload_bytes=10 ** 7))
    a.accounts.add_local("one", 100 * KB)
    b = UnifiedDrive(Settings(home=tmp_path / "B", reserve_bytes=0, max_upload_bytes=10 ** 7))
    import os
    one = a.accounts.get("one")
    a.accounts.backend(one.id)                       # creates the shared drive's folder
    os.symlink(a.settings.local_drives_dir, b.settings.local_drives_dir)
    b.accounts._insert("local", "one", one.external_id, None, one.settings)
    return a, b, keychain, key_a, key_b


def test_approval_moves_the_key_and_cleans_up(computers):
    a, b, use, key_a, key_b = computers
    use(key_a)
    a.put("/f.txt", io.BytesIO(b"secret"), 6)
    use(key_b)
    req = b.pair_request("Mridul's laptop")
    assert b.pair_check() == {"status": "waiting"}

    use(key_a)
    pending = a.pair_requests()
    assert [p["name"] for p in pending] == ["Mridul's laptop"]
    assert "code" not in pending[0]                      # the code is read off the new screen
    with pytest.raises(ConfigError):
        a.pair_approve(pending[0]["id"], "AAAA-AAAA")    # wrong code
    a.pair_approve(pending[0]["id"], req["code"].lower())
    assert a.pair_requests() == []

    use(key_b)
    assert b.pair_check() == {"status": "approved"}
    assert secrets.export_key() == key_a                 # B now holds A's key
    assert b.sync()["added"] == 1                        # and can read A's files
    out = io.BytesIO()
    b.get("/f.txt", out)
    assert out.getvalue() == b"secret"
    leftovers = [o for o in b.accounts.backend(b.accounts.get("one").id).list_objects()
                 if o.properties.get("ud_kind") in (devicepair.REQUEST, devicepair.RESPONSE)]
    assert leftovers == []


def test_the_key_never_appears_on_the_drive(computers):
    a, b, use, key_a, key_b = computers
    use(key_a)
    use(key_b)
    req = b.pair_request("B")
    use(key_a)
    a.pair_approve(a.pair_requests()[0]["id"], req["code"])
    root = a.settings.local_drives_dir
    blob = b"".join(p.read_bytes() for p in root.rglob("*") if p.is_file())
    raw = secrets.parse_pairing_code(key_a)
    assert key_a.encode() not in blob and raw.encode() not in blob
    assert secrets.pairing_code()[4:].replace("-", "").encode() not in blob


def test_deny_removes_the_request(computers):
    a, b, use, key_a, key_b = computers
    use(key_b)
    b.pair_request("B")
    use(key_a)
    a.pair_deny(a.pair_requests()[0]["id"])
    assert a.pair_requests() == []
    with pytest.raises(NotFound):
        a.pair_approve("0" * 32, "AAAA-AAAA")


def test_swapped_public_key_is_caught_by_the_code(computers):
    """Someone with access to the Google account replaces the request's public key."""
    from cryptography.hazmat.primitives.asymmetric.x25519 import X25519PrivateKey
    a, b, use, key_a, key_b = computers
    use(key_b)
    req = b.pair_request("B")
    drive_backend = a.accounts.backend(a.accounts.get("one").id)
    obj = next(drive_backend.list_objects({"ud_kind": devicepair.REQUEST}))
    evil = X25519PrivateKey.generate()
    data = json.loads(obj.description)
    data["pub"] = devicepair._b64(devicepair._pub_bytes(evil))
    drive_backend.update_description(obj.remote_id, json.dumps(data))
    use(key_a)
    with pytest.raises(ConfigError):                      # the code on B's screen doesn't match
        a.pair_approve(a.pair_requests()[0]["id"], req["code"])


def test_expired_requests_are_ignored_and_tidied(computers, monkeypatch):
    a, b, use, key_a, key_b = computers
    use(key_b)
    b.pair_request("B")
    use(key_a)
    real = time.time
    monkeypatch.setattr(time, "time", lambda: real() + devicepair.TTL_SECONDS + 5)
    assert a.pair_requests() == []
    monkeypatch.setattr(time, "time", real)
    assert a.pair_requests() == []                        # it was removed


def test_new_computer_with_files_must_confirm_before_replacing_its_key(computers):
    a, b, use, key_a, key_b = computers
    use(key_b)
    b.put("/mine.txt", io.BytesIO(b"x"), 1)               # stored under B's own key
    req = b.pair_request("B")
    use(key_a)
    a.pair_approve(a.pair_requests()[0]["id"], req["code"])
    use(key_b)
    with pytest.raises(KeyConflict):
        b.pair_check()
    assert secrets.export_key() == key_b                  # nothing changed
    assert b.pair_check(replace=True) == {"status": "approved"}


def test_a_response_for_someone_else_is_ignored(computers):
    a, b, use, key_a, key_b = computers
    use(key_b)
    b.pair_request("B")
    backend = b.accounts.backend(b.accounts.get("one").id)
    devicepair._put(backend, devicepair.RESPONSE, {"ud_for": b._pair_pending["id"]},
                    json.dumps({"epk": devicepair._b64(b"\x01" * 32), "n": "AAAA", "ct": "AAAA"}))
    assert b.pair_check() == {"status": "waiting"}
    assert secrets.export_key() == key_b


def test_cannot_request_without_a_signed_in_account(tmp_path, keychain):
    keychain(Fernet.generate_key().decode())
    d = UnifiedDrive(Settings(home=tmp_path / "x", reserve_bytes=0, max_upload_bytes=1))
    with pytest.raises(UniDriveError):
        d.pair_request("B")
