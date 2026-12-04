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


def test_cors_only_for_allowed_origins(tmp_path):
    s = Settings(home=tmp_path / "home", reserve_bytes=0, max_upload_bytes=1024 * 1024)
    d = UnifiedDrive(s)
    c = TestClient(create_app(d, TOKEN, cors_origins=("app://unidrive",)),
                   base_url="http://127.0.0.1")
    pre = c.options("/api/ls", headers={"Origin": "app://unidrive",
                                        "Access-Control-Request-Method": "GET",
                                        "Access-Control-Request-Headers": "X-UniDrive-Token"})
    assert pre.status_code == 200
    assert pre.headers["access-control-allow-origin"] == "app://unidrive"
    r = c.get("/api/ls", headers={**H, "Origin": "app://unidrive"})
    assert r.headers["access-control-allow-origin"] == "app://unidrive"
    bad = c.options("/api/ls", headers={"Origin": "https://evil.example",
                                        "Access-Control-Request-Method": "GET"})
    assert "access-control-allow-origin" not in bad.headers


def test_bodyless_preflight_to_upload_gets_cors_headers(tmp_path):
    # A browser preflight carries no body and no Content-Length; it must not trip
    # the upload size check, or the renderer sees a CORS-blocked "network error".
    s = Settings(home=tmp_path / "home", reserve_bytes=0, max_upload_bytes=1024 * 1024)
    d = UnifiedDrive(s)
    c = TestClient(create_app(d, TOKEN, cors_origins=("app://unidrive",)),
                   base_url="http://127.0.0.1")
    pre = c.options("/api/upload", headers={"Origin": "app://unidrive",
                                            "Access-Control-Request-Method": "POST",
                                            "Access-Control-Request-Headers": "X-UniDrive-Token"})
    assert pre.status_code == 200
    assert pre.headers["access-control-allow-origin"] == "app://unidrive"


def test_shutdown_stops_server(client):
    class FakeServer:
        should_exit = False

    client.app.state.server = FakeServer()
    assert client.post("/api/shutdown", headers=H).json() == {"ok": True}
    assert client.app.state.server.should_exit is True
    assert client.post("/api/shutdown").status_code == 403


def test_sync_endpoint_runs_a_job(client):
    import time
    job = client.post("/api/sync", headers=H).json()
    for _ in range(100):
        job = client.get(f"/api/jobs/{job['id']}", headers=H).json()
        if job["status"] != "running":
            break
        time.sleep(0.05)
    assert job["status"] == "done" and job["result"]["added"] == 0


def test_pairing_endpoints(client, monkeypatch):
    from unidrive import secrets
    code = client.get("/api/pairing/code", headers=H).json()["code"]
    assert code.startswith("UD1-")
    assert client.get("/api/pairing/code").status_code == 403           # needs the token
    bad = client.post("/api/pairing/import", json={"code": "x" * 30}, headers=H)
    assert bad.status_code == 400 and "valid pairing code" in bad.json()["error"]
    # Importing the key this computer already has is accepted (here it comes from the env,
    # which the engine refuses to overwrite).
    r = client.post("/api/pairing/import", json={"code": code}, headers=H)
    assert r.status_code == 400 and "UNIDRIVE_MASTER_KEY" in r.json()["error"]
    monkeypatch.setattr(secrets, "import_key", lambda c, replace=False: None)
    assert client.post("/api/pairing/import", json={"code": code}, headers=H).json() == {
        "ok": True, "client_installed": False}


def test_device_pairing_endpoints(client):
    r = client.get("/api/pairing/requests", headers=H)
    assert r.status_code == 200 and r.json() == {"requests": []}
    assert client.get("/api/pairing/requests").status_code == 403
    assert client.post("/api/pairing/approve", json={"id": "nope", "code": "x"},
                       headers=H).status_code == 422           # ids are validated
    j = client.post("/api/pairing/join", json={"device_name": "Laptop"}, headers=H).json()
    assert len(j["id"]) == 32 and len(j["code"]) == 9
    assert client.get("/api/pairing/join/status", headers=H).json() == {"status": "waiting"}
    assert client.post("/api/pairing/join/cancel", headers=H).json() == {"ok": True}
    assert client.get("/api/pairing/join/status", headers=H).json() == {"status": "none"}


def test_key_backup_reminder(client):
    assert client.get("/api/pairing/backup", headers=H).json() == {
        "confirmed": False, "has_files": False}
    client.post("/api/upload", files={"file": ("a.txt", b"hi")}, data={"dir": "/"}, headers=H)
    assert client.get("/api/pairing/backup", headers=H).json()["has_files"] is True
    assert client.post("/api/pairing/backup/confirm", headers=H).json() == {"ok": True}
    assert client.get("/api/pairing/backup", headers=H).json()["confirmed"] is True


def test_devices_endpoint_is_read_only(client):
    r = client.get("/api/devices", headers=H).json()
    assert r["enabled"] is False and r["devices"] == []
    assert client.get("/api/devices").status_code == 403
    for path in ("/api/devices/unpair", "/api/devices/ack"):   # removing computers is not offered
        assert client.post(path, json={"id": "0" * 32}, headers=H).status_code in (404, 405)


def test_passphrase_endpoints(client):
    assert client.get("/api/passphrase").status_code == 403
    assert client.get("/api/passphrase", headers=H).json() == {"set": False, "found": 0}
    weak = client.post("/api/passphrase/set", json={"passphrase": "short"}, headers=H)
    assert weak.status_code == 400 and "too short" in weak.json()["error"]
    ok = client.post("/api/passphrase/set", json={"passphrase": "orange-walrus-kettle-seven"},
                     headers=H)
    assert ok.status_code == 200 and ok.json()["written"] == 2
    assert client.get("/api/passphrase", headers=H).json()["set"] is True
    bad = client.post("/api/passphrase/unlock", json={"passphrase": "not-the-right-phrase-1"},
                      headers=H)
    assert bad.status_code == 400 and "didn't work" in bad.json()["error"]
    assert client.get("/api/pairing/backup", headers=H).json()["confirmed"] is True
    assert client.post("/api/passphrase/remove", headers=H).json()["removed"] == 2


def test_upload_progress_reaches_total(client):
    body = b"x" * 700_000  # bigger than one drive, so it is split across both
    uid = "ab" * 8
    r = client.post("/api/upload", headers=H, data={"dir": "/", "upload_id": uid},
                    files={"file": ("big.bin", body, "application/octet-stream")})
    assert r.status_code == 200, r.text
    p = client.get(f"/api/upload/progress?id={uid}", headers=H).json()
    assert p == {"sent": len(body), "total": len(body)}
    # Unknown ids report nothing; malformed ids are rejected.
    assert client.get("/api/upload/progress?id=" + "cd" * 8, headers=H).json()["total"] == 0
    assert client.get("/api/upload/progress?id=../x", headers=H).status_code == 422
    r = client.post("/api/upload", headers=H, data={"dir": "/", "upload_id": "bad id"},
                    files={"file": ("a.bin", b"1", "application/octet-stream")})
    assert r.status_code == 400


def test_unexpected_error_is_readable_and_has_cors_headers(tmp_path, monkeypatch):
    """A crash inside an upload must reach the desktop app as a readable error, not as a
    bare 'network error' (which is what a response without CORS headers looks like)."""
    s = Settings(home=tmp_path / "home", reserve_bytes=0, max_upload_bytes=1024 * 1024)
    d = UnifiedDrive(s)
    d.accounts.add_local("drive-a", 512 * 1024)

    def boom(*a, **k):
        raise RuntimeError("kaboom")

    monkeypatch.setattr(d, "put", boom)
    c = TestClient(create_app(d, TOKEN, cors_origins=("app://unidrive",)),
                   base_url="http://127.0.0.1", raise_server_exceptions=False)
    r = c.post("/api/upload", headers={**H, "Origin": "app://unidrive"}, data={"dir": "/"},
               files={"file": ("a.bin", b"1", "application/octet-stream")})
    assert r.status_code == 500
    assert r.json()["error"]
    assert r.headers["access-control-allow-origin"] == "app://unidrive"


def test_search_finds_files_in_any_folder(client):
    client.post("/api/mkdir", json={"path": "/docs"}, headers=H)
    for d, n in (("/", "Budget_2026.xlsx"), ("/docs", "budget draft.txt"), ("/docs", "photo.png")):
        r = client.post("/api/upload", headers=H, data={"dir": d},
                        files={"file": (n, b"x", "application/octet-stream")})
        assert r.status_code == 200, r.text
    r = client.get("/api/search?q=BUDGET", headers=H).json()
    assert sorted(e["path"] for e in r["entries"]) == ["/Budget_2026.xlsx", "/docs/budget draft.txt"]
    assert client.get("/api/search?q=100%25", headers=H).json()["entries"] == []   # % is literal
    assert client.get("/api/search?q=%20", headers=H).json()["entries"] == []
    assert client.get("/api/search?q=nothing-like-this", headers=H).json()["entries"] == []


def test_download_progress_reaches_total(client):
    body = b"y" * 700_000  # split across both drives
    assert client.post("/api/upload", headers=H, data={"dir": "/"},
                       files={"file": ("big.bin", body, "application/octet-stream")}).status_code == 200
    did = "ef" * 8
    r = client.get(f"/api/download?path=/big.bin&download_id={did}", headers=H)
    assert r.status_code == 200 and r.content == body
    assert client.get(f"/api/download/progress?id={did}", headers=H).json() == {
        "sent": len(body), "total": len(body)}
    assert client.get("/api/download?path=/big.bin&download_id=bad", headers=H).status_code == 422


def test_cancel_stops_upload_and_leaves_nothing_behind(tmp_path):
    from unidrive.errors import Cancelled
    s = Settings(home=tmp_path / "home", reserve_bytes=0, max_upload_bytes=4 * 1024 * 1024)
    d = UnifiedDrive(s)
    d.accounts.add_local("a", 2 * 1024 * 1024)
    d.request_cancel()
    import io
    import pytest
    with pytest.raises(Cancelled):
        d.put("/x.bin", io.BytesIO(b"z" * 300_000), 300_000)
    assert d.ls("/") == []
    drive_dir = s.local_drives_dir
    assert not [p for p in drive_dir.rglob("*") if p.is_file()]


def test_transfers_endpoint_counts_active_transfers(client):
    assert client.get("/api/transfers", headers=H).json() == {"active": 0}
