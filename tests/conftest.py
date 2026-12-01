import pytest
from cryptography.fernet import Fernet

_TEST_KEY = Fernet.generate_key().decode()


@pytest.fixture(autouse=True)
def master_key(monkeypatch):
    # Never touch the real OS keychain from tests.
    monkeypatch.setenv("UNIDRIVE_MASTER_KEY", _TEST_KEY)
    return _TEST_KEY
