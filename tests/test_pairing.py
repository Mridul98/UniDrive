import pytest
from cryptography.fernet import Fernet

from unidrive import secrets
from unidrive.errors import ConfigError, KeyConflict


def test_pairing_code_round_trips(master_key):
    code = secrets.pairing_code()
    assert code.startswith("UD1-") and master_key not in code
    assert secrets.parse_pairing_code(code) == master_key
    # Typing it in lower case, with spaces or line breaks, still works; so does the raw key.
    assert secrets.parse_pairing_code(" " + code.lower().replace("-", " - ") + "\n") == master_key
    assert secrets.parse_pairing_code(master_key) == master_key


@pytest.mark.parametrize("bad", ["", "hello", "UD1-AAAA-BBBB", "UD1-" + "!" * 52])
def test_bad_codes_are_rejected(bad):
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
    assert secrets.pairing_code().startswith("UD1-")


def test_import_refused_when_key_comes_from_environment(master_key):
    with pytest.raises(ConfigError):
        secrets.import_key(Fernet.generate_key().decode())


CLIENT = ("123456789012-abcdefghij0123456789abcdefghij01.apps.googleusercontent.com",
          "GOCSPX-exampleexampleexample1234")


def test_code_with_google_client_round_trips_and_detects_typos(master_key):
    code = secrets.pairing_code(CLIENT)
    assert code.startswith("UD2-") and CLIENT[1] not in code
    p = secrets.parse_pairing(code)
    assert (p.key, p.client_id, p.client_secret) == (master_key, *CLIENT)
    assert secrets.parse_pairing_code(code) == master_key
    swapped = code[:20] + ("A" if code[20] != "A" else "B") + code[21:]
    with pytest.raises(ConfigError):
        secrets.parse_pairing(swapped)                 # one wrong character
    with pytest.raises(ConfigError):
        secrets.parse_pairing(code[:-8])               # cut short


def test_apply_pairing_installs_the_google_client(tmp_path, keychain):
    import json
    from unidrive.config import Settings
    from unidrive.engine import UnifiedDrive
    a = UnifiedDrive(Settings(home=tmp_path / "a", reserve_bytes=0, max_upload_bytes=1))
    a.accounts.set_client_secret(json.dumps({"installed": {
        "client_id": CLIENT[0], "client_secret": CLIENT[1]}}).encode())
    code = a.pairing_code()
    assert code.startswith("UD2-")

    b = UnifiedDrive(Settings(home=tmp_path / "b", reserve_bytes=0, max_upload_bytes=1))
    assert not b.accounts.client_configured()
    other = Fernet.generate_key().decode()
    secrets.import_key(other, replace=True)           # b starts with a different key
    assert b.apply_pairing(code, replace=True) is True
    assert b.accounts.client_configured()
    assert secrets.export_key() == secrets.parse_pairing_code(code)
    assert oct(b.settings.client_secret_path.stat().st_mode & 0o777) == "0o600"


def test_a_code_with_a_bad_client_changes_nothing(tmp_path, keychain):
    from unidrive.config import Settings
    from unidrive.engine import UnifiedDrive
    b = UnifiedDrive(Settings(home=tmp_path / "b", reserve_bytes=0, max_upload_bytes=1))
    before = secrets.export_key()
    code = secrets.pairing_code(("not-a-client-id", "short"))
    with pytest.raises(ConfigError):
        b.apply_pairing(code, replace=True)
    assert secrets.export_key() == before


def test_bundled_google_client_is_used_when_none_installed(tmp_path, monkeypatch):
    import json
    from unidrive.config import Settings
    from unidrive.engine import UnifiedDrive
    bundled = tmp_path / "bundled.json"
    bundled.write_text(json.dumps({"installed": {"client_id": CLIENT[0],
                                                 "client_secret": CLIENT[1]}}))
    monkeypatch.setenv("UNIDRIVE_DEFAULT_CLIENT_FILE", str(bundled))
    d = UnifiedDrive(Settings(home=tmp_path / "h", reserve_bytes=0, max_upload_bytes=1))
    assert d.accounts.client_configured()
    assert d.settings.client_path == bundled
    assert d.pairing_code().startswith("UD1-")     # the other computer has it built in too
    d.accounts.set_client_secret(bundled.read_bytes())  # an installed one takes precedence
    assert d.settings.client_path == d.settings.client_secret_path
    assert d.pairing_code().startswith("UD2-")


def test_switching_keys_keeps_saved_google_sign_ins_working(tmp_path, keychain):
    import json
    from unidrive.config import Settings
    from unidrive.engine import UnifiedDrive
    d = UnifiedDrive(Settings(home=tmp_path / "h", reserve_bytes=0, max_upload_bytes=1))
    d.accounts._insert("gdrive", "x@example.com", "ext1", secrets.encrypt('{"refresh_token":"r"}'),
                       {"folder_id": "f"})
    assert not d.has_stored_files()
    new = Fernet.generate_key().decode()
    d.apply_pairing(new, replace=True)
    with d.catalog.connect() as db:
        blob = db.execute("SELECT secret FROM accounts").fetchone()["secret"]
    assert json.loads(secrets.decrypt(blob)) == {"refresh_token": "r"}   # new key opens it
    assert secrets.export_key() == new
