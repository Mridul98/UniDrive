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
