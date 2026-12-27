"""The key-text format still used inside key slots (pairing codes are no longer shown)."""

import pytest
from cryptography.fernet import Fernet

from unidrive import secrets
from unidrive.errors import ConfigError, KeyConflict


def test_key_text_is_accepted_raw_or_in_the_old_code_form(master_key):
    assert secrets.parse_pairing_code(master_key) == master_key
    old = "UD1-" + secrets._group(secrets.master_key())
    assert secrets.parse_pairing_code(" " + old.lower().replace("-", " - ") + "\n") == master_key


@pytest.mark.parametrize("bad", ["", "hello", "UD1-AAAA-BBBB", "UD1-" + "!" * 52])
def test_bad_keys_are_rejected(bad):
    with pytest.raises(ConfigError):
        secrets.parse_pairing_code(bad)


@pytest.fixture
def keychain(monkeypatch):
    store: dict = {}
    monkeypatch.delenv("UNIDRIVE_MASTER_KEY")
    monkeypatch.setattr(secrets, "_keychain_key", None)
    monkeypatch.setattr(secrets.keyring, "get_password", lambda s, k: store.get((s, k)))
    monkeypatch.setattr(secrets.keyring, "set_password", lambda s, k, v: store.update({(s, k): v}))
    return store


def test_import_stores_key_and_refuses_to_replace_silently(keychain):
    mine = secrets.export_key()          # this computer's own key, created on first use
    other = Fernet.generate_key().decode()
    with pytest.raises(KeyConflict):
        secrets.import_key(other)
    assert secrets.export_key() == mine
    secrets.import_key(other, replace=True)
    assert secrets.export_key() == other


def test_import_refused_when_key_comes_from_environment(master_key):
    with pytest.raises(ConfigError):
        secrets.import_key(Fernet.generate_key().decode())


def test_bundled_google_client_is_used_when_none_installed(tmp_path, monkeypatch):
    import json
    from unidrive.config import Settings
    from unidrive.engine import UnifiedDrive
    client = ("123456789012-abcdefghij0123456789abcdefghij01.apps.googleusercontent.com",
              "GOCSPX-exampleexampleexample1234")
    bundled = tmp_path / "bundled.json"
    bundled.write_text(json.dumps({"installed": {"client_id": client[0],
                                                 "client_secret": client[1]}}))
    monkeypatch.setenv("UNIDRIVE_DEFAULT_CLIENT_FILE", str(bundled))
    d = UnifiedDrive(Settings(home=tmp_path / "h", reserve_bytes=0, max_upload_bytes=1))
    assert d.accounts.client_configured()
    assert d.settings.client_path == bundled
    d.accounts.set_client_secret(bundled.read_bytes())  # an installed one takes precedence
    assert d.settings.client_path == d.settings.client_secret_path


def test_switching_keys_keeps_saved_google_sign_ins_working(tmp_path, keychain):
    import json
    from unidrive.config import Settings
    from unidrive.engine import UnifiedDrive
    d = UnifiedDrive(Settings(home=tmp_path / "h", reserve_bytes=0, max_upload_bytes=1))
    d.accounts._insert("gdrive", "x@example.com", "ext1", secrets.encrypt('{"refresh_token":"r"}'),
                       {"folder_id": "f"})
    assert not d.has_stored_files()
    new = Fernet.generate_key().decode()
    d.adopt_key(new, replace=True)
    with d.catalog.connect() as db:
        blob = db.execute("SELECT secret FROM accounts").fetchone()["secret"]
    assert json.loads(secrets.decrypt(blob)) == {"refresh_token": "r"}   # new key opens it
    assert secrets.export_key() == new


def test_unencrypted_pieces_do_not_count_as_this_computers_files(tmp_path, keychain):
    # A new computer lists a pool's old unencrypted files as soon as it signs in. They must
    # not make it look like a pool that already has its own key (it would ask for a new
    # passphrase instead of the existing one).
    from unidrive.config import Settings
    from unidrive.engine import UnifiedDrive
    d = UnifiedDrive(Settings(home=tmp_path / "h", reserve_bytes=0, max_upload_bytes=1))
    d.accounts._insert("gdrive", "x@example.com", "ext1", secrets.encrypt("{}"), {"folder_id": "f"})
    with d.catalog.connect() as db:
        aid = db.execute("SELECT id FROM accounts").fetchone()["id"]
        db.execute("INSERT INTO nodes (id, parent_id, name, is_dir, created_at, modified_at) "
                   "VALUES ('n1', NULL, 'old.png', 0, 0, 0)")
        db.execute("INSERT INTO chunks (node_id, idx, account_id, remote_id, offset, size, sha256,"
                   " enc) VALUES ('n1', 0, ?, 'r1', 0, 1, 'h', 0)", (aid,))
    assert not d.has_stored_files()
    with d.catalog.connect() as db:
        db.execute("UPDATE chunks SET enc = 1")
    assert d.has_stored_files()
