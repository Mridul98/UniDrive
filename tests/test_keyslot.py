"""Open files on a new computer with a passphrase (key slot kept on the drives)."""

import io
import json
import os

import pytest
from cryptography.fernet import Fernet

from unidrive import keyslot, manifest, secrets
from unidrive.config import Settings
from unidrive.engine import UnifiedDrive
from unidrive.errors import ConfigError, UniDriveError

KB = 1024
GOOD = "lantern-orbit-velvet-quarry"


@pytest.fixture(autouse=True)
def fast_kdf(monkeypatch):
    monkeypatch.setattr(keyslot, "_N", 2 ** 16)       # same code path, quicker tests
    keyslot._failures["count"] = 0


@pytest.fixture
def keychain(monkeypatch):
    store: dict = {}
    monkeypatch.delenv("UNIDRIVE_MASTER_KEY")
    monkeypatch.setattr(secrets.keyring, "get_password", lambda s, k: store.get((s, k)))
    monkeypatch.setattr(secrets.keyring, "set_password", lambda s, k, v: store.update({(s, k): v}))
    monkeypatch.setattr(secrets.keyring, "delete_password", lambda s, k: store.pop((s, k)))

    def use(key):
        store[("unidrive", "token-encryption-key")] = key
        monkeypatch.setattr(secrets, "_keychain_key", None)
    return use


@pytest.fixture
def computers(tmp_path, keychain):
    key_a, key_b = Fernet.generate_key().decode(), Fernet.generate_key().decode()
    a = UnifiedDrive(Settings(home=tmp_path / "A", reserve_bytes=0, max_upload_bytes=10 ** 7))
    a.accounts.add_local("one", 100 * KB)
    one = a.accounts.get("one")
    a.accounts.backend(one.id)
    b = UnifiedDrive(Settings(home=tmp_path / "B", reserve_bytes=0, max_upload_bytes=10 ** 7))
    os.symlink(a.settings.local_drives_dir, b.settings.local_drives_dir)
    b.accounts._insert("local", "one", one.external_id, None, one.settings)
    return a, b, keychain, key_a, key_b


def test_new_computer_opens_the_files_with_the_passphrase(computers):
    a, b, use, key_a, key_b = computers
    use(key_a)
    a.put("/f.txt", io.BytesIO(b"secret"), 6)
    assert a.passphrase_status() == {"set": False, "found": 0}
    a.set_passphrase(GOOD)
    assert a.passphrase_status() == {"set": True, "found": 1}

    use(key_b)                                         # the new computer has its own key
    assert b.passphrase_status()["found"] == 1         # it can see a slot exists
    b.unlock_with_passphrase("  " + GOOD + " ")        # stray spaces don't matter
    assert secrets.export_key() == key_a
    assert b.sync()["added"] == 1
    out = io.BytesIO()
    b.get("/f.txt", out)
    assert out.getvalue() == b"secret"


def test_wrong_passphrase_fails_and_changes_nothing(computers):
    a, b, use, key_a, key_b = computers
    use(key_a)
    a.set_passphrase(GOOD)
    use(key_b)
    with pytest.raises(ConfigError, match="didn't work"):
        b.unlock_with_passphrase("a-completely-different-phrase")
    assert secrets.export_key() == key_b


def test_the_key_is_not_readable_from_the_slot_without_the_passphrase(computers):
    a, b, use, key_a, key_b = computers
    use(key_a)
    a.set_passphrase(GOOD)
    blob = b"".join(p.read_bytes() for p in a.settings.local_drives_dir.rglob("*") if p.is_file())
    raw = secrets.master_key_of(key_a)
    assert key_a.encode() not in blob and raw not in blob and GOOD.encode() not in blob


@pytest.mark.parametrize("bad", ["short", "aaaaaaaaaaaaaaaa", "12345678901234567",
                                 "mypassword-is-here-now", "                "])
def test_weak_passphrases_are_refused(computers, bad):
    a, b, use, key_a, key_b = computers
    use(key_a)
    with pytest.raises(ConfigError):
        a.set_passphrase(bad)
    assert a.passphrase_status()["set"] is False


def test_changing_the_passphrase_replaces_the_slot(computers):
    a, b, use, key_a, key_b = computers
    use(key_a)
    a.set_passphrase(GOOD)
    a.set_passphrase("another-long-passphrase-2")
    assert a.passphrase_status()["found"] == 1          # replaced, not piled up
    use(key_b)
    with pytest.raises(ConfigError):
        b.unlock_with_passphrase(GOOD)                  # the old one no longer works
    b.unlock_with_passphrase("another-long-passphrase-2")
    assert secrets.export_key() == key_a


def test_removing_the_passphrase(computers):
    a, b, use, key_a, key_b = computers
    use(key_a)
    a.set_passphrase(GOOD)
    assert keyslot.remove(a) == 1
    assert a.passphrase_status() == {"set": False, "found": 0}


def test_pool_state_tells_the_app_what_to_ask_for(computers):
    a, b, use, key_a, key_b = computers
    use(key_a)
    assert a.pool_state() == {"accounts": 1, "passphrase_set": False, "slots_found": 0,
                              "has_files": False}          # new pool: choose a passphrase
    a.put("/f.txt", io.BytesIO(b"secret"), 6)
    assert a.pool_state()["has_files"]                     # files but no passphrase: must set one
    a.set_passphrase(GOOD)
    assert a.pool_state()["passphrase_set"]
    use(key_b)
    s = b.pool_state()
    assert (s["passphrase_set"], s["slots_found"]) == (False, 1)   # existing pool: unlock


def test_forgetting_a_pool_on_this_device_keeps_it_on_the_drives(computers):
    a, b, use, key_a, key_b = computers
    use(key_a)
    a.put("/f.txt", io.BytesIO(b"secret"), 6)
    a.set_passphrase(GOOD)
    a.forget_here()
    assert not (a.settings.home / "catalog.db").exists()
    assert secrets.keyring.get_password("unidrive", "token-encryption-key") is None
    use(key_b)
    b.unlock_with_passphrase(GOOD)                         # still opens elsewhere
    assert secrets.export_key() == key_a


def test_start_over_only_before_the_pool_is_open(computers):
    from unidrive.errors import UniDriveError
    a, b, use, key_a, key_b = computers
    use(key_a)
    a.put("/f.txt", io.BytesIO(b"secret"), 6)
    a.set_passphrase(GOOD)
    with pytest.raises(UniDriveError, match="already open"):  # A has the pool open
        a.start_over()
    assert (a.settings.home / "catalog.db").exists()

    use(key_b)                                             # B: signed in, passphrase not typed
    b.start_over()
    assert not (b.settings.home / "catalog.db").exists()
    assert secrets.keyring.get_password("unidrive", "token-encryption-key") is None
    use(key_a)
    assert a.passphrase_status()["found"] == 1             # nothing in the drives changed


def test_each_pool_on_a_device_has_its_own_keychain_entry(monkeypatch):
    monkeypatch.delenv("UNIDRIVE_POOL_ID", raising=False)
    assert secrets.key_name() == "token-encryption-key"
    monkeypatch.setenv("UNIDRIVE_POOL_ID", "familyphotos")
    assert secrets.key_name() == "token-encryption-key:familyphotos"
    monkeypatch.setenv("UNIDRIVE_POOL_ID", "../evil")
    with pytest.raises(ConfigError):
        secrets.key_name()


def test_a_planted_slot_with_extreme_settings_is_ignored_not_run():
    slot = json.loads(keyslot.make_slot(GOOD, Fernet.generate_key().decode(), "0" * 16))
    slot["n"] = 2 ** 26                                  # would need many GB of memory
    assert keyslot.open_slot(json.dumps(slot).encode(), GOOD) is None
    assert keyslot.open_slot(b"not json", GOOD) is None
    assert keyslot.open_slot(b"x" * 10000, GOOD) is None


def test_a_slot_for_a_different_key_is_rejected(computers):
    a, b, use, key_a, key_b = computers
    wrong_fp = "f" * 16                                  # slot claims another key's fingerprint
    raw = keyslot.make_slot(GOOD, key_a, wrong_fp)
    assert keyslot.open_slot(raw, GOOD) is None


def test_repeated_wrong_guesses_get_slower(computers, monkeypatch):
    a, b, use, key_a, key_b = computers
    use(key_a)
    a.set_passphrase(GOOD)
    use(key_b)
    waits = []
    monkeypatch.setattr(keyslot.time, "sleep", lambda s: waits.append(s))
    for _ in range(5):
        with pytest.raises(ConfigError):
            b.unlock_with_passphrase("nope-nope-nope-nope")
    assert waits and waits == sorted(waits) and waits[-1] > waits[0]


def test_a_drive_added_later_gets_the_slot(computers):
    a, b, use, key_a, key_b = computers
    use(key_a)
    a.pool_manifest = True
    a.set_passphrase(GOOD)
    a.accounts.add_local("two", 100 * KB)
    a.sync()
    two = a.accounts.get("two")
    only_two = list(a.accounts.backend(two.id).list_objects({"ud_kind": keyslot.KIND}))
    assert len(only_two) == 1


def test_needs_a_connected_account(tmp_path, keychain):
    keychain(Fernet.generate_key().decode())
    d = UnifiedDrive(Settings(home=tmp_path / "x", reserve_bytes=0, max_upload_bytes=1))
    with pytest.raises(UniDriveError):
        d.set_passphrase(GOOD)


def test_coverage_shows_each_account_and_fix_copies_the_missing_slot(tmp_path, keychain):
    from unidrive.errors import UniDriveError
    keychain(Fernet.generate_key().decode())
    d = UnifiedDrive(Settings(home=tmp_path / "C", reserve_bytes=0, max_upload_bytes=10 ** 7))
    d.accounts.add_local("one", 100 * KB)
    with pytest.raises(UniDriveError, match="no passphrase yet"):
        d.fix_passphrase_coverage()                       # nothing to copy yet
    d.set_passphrase(GOOD)
    d.accounts.add_local("two", 100 * KB)                 # added later: no slot there
    states = {a["label"]: a["state"] for a in d.passphrase_coverage()}
    assert states == {"one": "ok", "two": "missing"}
    fixed = {a["label"]: a["state"] for a in d.fix_passphrase_coverage()}
    assert fixed == {"one": "ok", "two": "ok"}
    two = d.accounts.get("two")
    slots = list(d.accounts.backend(two.id).list_objects({"ud_kind": "keyslot"}))
    assert len(slots) == 1                                # one exact copy, opens with the passphrase
    out = io.BytesIO()
    d.accounts.backend(two.id).download(slots[0].remote_id, out)
    assert keyslot.open_slot(out.getvalue(), GOOD) == secrets.export_key()
    assert len(d.fix_passphrase_coverage()) == 2          # running it again changes nothing
    assert len(list(d.accounts.backend(two.id).list_objects({"ud_kind": "keyslot"}))) == 1


def test_coverage_reports_an_expired_sign_in(tmp_path, keychain, monkeypatch):
    from unidrive.errors import AuthExpired
    keychain(Fernet.generate_key().decode())
    d = UnifiedDrive(Settings(home=tmp_path / "D", reserve_bytes=0, max_upload_bytes=10 ** 7))
    d.accounts.add_local("one", 100 * KB)
    d.set_passphrase(GOOD)
    d.accounts.add_local("two", 100 * KB)
    two = d.accounts.get("two")
    real = d.accounts.backend

    def backend(aid):
        if aid == two.id:
            raise AuthExpired("expired")
        return real(aid)
    monkeypatch.setattr(d.accounts, "backend", backend)
    assert {a["label"]: a["state"] for a in d.fix_passphrase_coverage()} == {"one": "ok", "two": "signin"}
