import pytest
from fastapi.testclient import TestClient

from unidrive.config import Settings
from unidrive.engine import UnifiedDrive
from unidrive.web.app import create_app

TOKEN = "t" * 64
H = {"X-UniDrive-Token": TOKEN}


@pytest.fixture
def client(tmp_path):
    s = Settings(home=tmp_path / "home", reserve_bytes=0, max_upload_bytes=1024 * 1024)
    d = UnifiedDrive(s)
    d.accounts.add_local("drive-a", 512 * 1024)
    d.accounts.add_local("drive-b", 512 * 1024)
    return TestClient(create_app(d, TOKEN), base_url="http://127.0.0.1")


def test_api_requires_token(client):
    assert client.get("/api/ls").status_code == 403
    assert client.get("/api/ls", headers={"X-UniDrive-Token": "wrong"}).status_code == 403
    assert client.get("/api/ls", headers=H).status_code == 200


def test_foreign_host_rejected(client):
    r = client.get("/", headers={"Host": "evil.example"})
    assert r.status_code == 400


def test_index_has_token_and_security_headers(client):
    r = client.get("/")
    assert TOKEN in r.text
    assert "script-src 'self'" in r.headers["content-security-policy"]
    assert r.headers["cache-control"] == "no-store"


def test_upload_list_download_move_delete(client):
    assert client.post("/api/mkdir", json={"path": "/docs"}, headers=H).status_code == 200
    r = client.post("/api/upload", headers=H, data={"dir": "/docs"},
                    files={"file": ("report.pdf", b"%PDF-1.4 hello", "application/pdf")})
    assert r.status_code == 200, r.text
    assert r.json()["category"] == "Documents"

    names = [e["name"] for e in client.get("/api/ls?path=/docs", headers=H).json()["entries"]]
    assert names == ["report.pdf"]

    r = client.get("/api/download?path=/docs/report.pdf", headers=H)
    assert r.content == b"%PDF-1.4 hello"
    assert r.headers["content-type"] == "application/octet-stream"
    assert "attachment" in r.headers["content-disposition"]

    # Duplicate upload is a conflict unless overwrite is requested.
    r = client.post("/api/upload", headers=H, data={"dir": "/docs"},
                    files={"file": ("report.pdf", b"v2", "application/pdf")})
    assert r.status_code == 409

    assert client.post("/api/move", headers=H,
                       json={"src": "/docs/report.pdf", "dst": "/final.pdf"}).status_code == 200
    assert client.post("/api/delete", headers=H,
                       json={"path": "/docs", "recursive": True}).json() == {"deleted_files": 0}
    usage = client.get("/api/usage", headers=H).json()
    assert usage["files"] == 1 and usage["by_type"][0]["category"] == "Documents"


def test_bad_filename_rejected(client):
    r = client.post("/api/upload", headers=H, data={"dir": "/"},
                    files={"file": ("..", b"x", "text/plain")})
    assert r.status_code == 400


def test_upload_size_limit(client):
    r = client.post("/api/upload", headers=H, data={"dir": "/"},
                    files={"file": ("big.bin", b"x" * (3 * 1024 * 1024), "application/octet-stream")})
    assert r.status_code == 413


def test_errors_are_generic_json(client):
    r = client.get("/api/ls?path=/missing", headers=H)
    assert r.status_code == 404 and "does not exist" in r.json()["error"]
