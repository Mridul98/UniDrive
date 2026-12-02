import json
import os
import threading
import time

import pytest
from fastapi.testclient import TestClient

from unidrive.config import Settings
from unidrive.engine import UnifiedDrive
from unidrive.web.app import create_app

TOKEN = "k" * 64
H = {"X-UniDrive-Token": TOKEN}

GOOD_CLIENT = {"installed": {
    "client_id": "123456789012-abcdefghijklmnopqrstuvwxyz012345.apps.googleusercontent.com",
    "project_id": "unidrive-poc", "client_secret": "GOCSPX-not-a-real-secret-123",
    "auth_uri": "https://accounts.google.com/o/oauth2/auth",
    "token_uri": "https://oauth2.googleapis.com/token",
    "redirect_uris": ["http://localhost"]}}


@pytest.fixture
def env(tmp_path):
    s = Settings(home=tmp_path / "home", reserve_bytes=0, max_upload_bytes=1024 * 1024)
    d = UnifiedDrive(s)
    return d, TestClient(create_app(d, TOKEN), base_url="http://127.0.0.1")


def wait(client, job):
    for _ in range(100):
        if job["status"] != "running":
            return job
        time.sleep(0.05)
        job = client.get(f"/api/jobs/{job['id']}", headers=H).json()
    raise AssertionError("job did not finish")


def upload_client(client, payload):
    body = payload if isinstance(payload, bytes) else json.dumps(payload).encode()
    return client.post("/api/setup/client", headers=H,
                       files={"file": ("client.json", body, "application/json")})


def test_setup_state_and_valid_client_file(env):
    d, c = env
    assert c.get("/api/accounts", headers=H).json()["client_configured"] is False
    assert upload_client(c, GOOD_CLIENT).status_code == 200
    assert c.get("/api/accounts", headers=H).json()["client_configured"] is True
    saved = d.settings.client_secret_path
    if os.name != "nt":
        assert oct(saved.stat().st_mode & 0o777) == "0o600"


@pytest.mark.parametrize("payload, needle", [
    (b"not json", "isn't a Google OAuth client"),
    ({"web": GOOD_CLIENT["installed"]}, "Web application"),
    ({"installed": {**GOOD_CLIENT["installed"], "token_uri": "https://evil.example/token"}},
     "non-Google"),
    ({"installed": {**GOOD_CLIENT["installed"], "client_id": "nope"}}, "isn't a Google OAuth"),
])
def test_bad_client_files_rejected(env, payload, needle):
    _, c = env
    r = upload_client(c, payload)
    assert r.status_code == 400 and needle in r.json()["error"]


def test_client_file_size_limit(env):
    _, c = env
    assert upload_client(c, b"x" * (70 * 1024)).status_code == 413


def test_connect_requires_client_file(env):
    _, c = env
    r = c.post("/api/accounts/google", headers=H, json={})
    assert r.status_code == 400


def test_connect_runs_signin_in_background(env, monkeypatch):
    d, c = env
    upload_client(c, GOOD_CLIENT)
    seen = {}

    def fake_add_google(login_hint=None, timeout_seconds=None, cancel=None):
        seen.update(hint=login_hint, timeout=timeout_seconds)
        return d.accounts.add_local("someone@gmail.com", 1024 * 1024)

    monkeypatch.setattr(d.accounts, "add_google", fake_add_google)
    job = wait(c, c.post("/api/accounts/google", headers=H, json={}).json())
    assert job["status"] == "done" and job["result"]["label"] == "someone@gmail.com"
    assert seen == {"hint": None, "timeout": 300}

    # Reconnect pre-fills the account on Google's page.
    acct_id = job["result"]["id"]
    monkeypatch.setattr(d.accounts, "add_google",
                        lambda login_hint=None, timeout_seconds=None, cancel=None:
                        seen.update(hint=login_hint) or d.accounts.get(acct_id))
    wait(c, c.post("/api/accounts/google", headers=H, json={"account_id": acct_id}).json())
    assert seen["hint"] == "someone@gmail.com"


def test_signin_failure_is_reported(env, monkeypatch):
    d, c = env
    upload_client(c, GOOD_CLIENT)

    def boom(**_):
        from google.auth.exceptions import RefreshError
        raise RefreshError("denied")

    monkeypatch.setattr(d.accounts, "add_google", boom)
    job = wait(c, c.post("/api/accounts/google", headers=H, json={}).json())
    assert job["status"] == "error" and "cancelled, denied or timed out" in job["message"]


def test_signin_can_be_cancelled(env, monkeypatch):
    from unidrive.errors import SignInCancelled
    d, c = env
    upload_client(c, GOOD_CLIENT)
    woke = threading.Event()

    def slow_add_google(login_hint=None, timeout_seconds=None, cancel=None):
        cancel.wait(5)
        woke.set()
        raise SignInCancelled("Sign-in cancelled.")

    monkeypatch.setattr(d.accounts, "add_google", slow_add_google)
    job = c.post("/api/accounts/google", headers=H, json={}).json()
    r = c.post(f"/api/jobs/{job['id']}/cancel", headers=H)
    assert r.status_code == 200 and r.json()["status"] == "cancelled"
    assert woke.wait(5)
    time.sleep(0.2)
    # The worker's own exception must not overwrite the cancelled status.
    assert c.get(f"/api/jobs/{job['id']}", headers=H).json()["status"] == "cancelled"


def test_new_signin_replaces_stale_one(env, monkeypatch):
    from unidrive.errors import SignInCancelled
    d, c = env
    upload_client(c, GOOD_CLIENT)

    def slow(login_hint=None, timeout_seconds=None, cancel=None):
        cancel.wait(5)
        raise SignInCancelled("Sign-in cancelled.")

    def fast(login_hint=None, timeout_seconds=None, cancel=None):
        return d.accounts.add_local("second@gmail.com", 1024 * 1024)

    monkeypatch.setattr(d.accounts, "add_google", slow)
    stale = c.post("/api/accounts/google", headers=H, json={}).json()
    monkeypatch.setattr(d.accounts, "add_google", fast)
    job = wait(c, c.post("/api/accounts/google", headers=H, json={}).json())
    assert job["status"] == "done" and job["result"]["label"] == "second@gmail.com"
    assert job["id"] != stale["id"]
    time.sleep(0.2)
    assert c.get(f"/api/jobs/{stale['id']}", headers=H).json()["status"] == "cancelled"


def test_only_signin_jobs_are_cancellable(env):
    _, c = env
    r = c.post("/api/jobs/" + "0" * 32 + "/cancel", headers=H)
    assert r.status_code == 404


def test_pause_resume_and_remove_with_file_move(env):
    d, c = env
    a = d.accounts.add_local("a", 1024 * 1024)
    b = d.accounts.add_local("b", 512 * 1024)
    import io
    d.put("/x.bin", io.BytesIO(b"x" * 1000), 1000)
    assert d.stat("/x.bin").locations == ["a"]

    assert c.post(f"/api/accounts/{a.id}/pause", headers=H).status_code == 200
    accts = {x["label"]: x for x in c.get("/api/accounts", headers=H).json()["accounts"]}
    assert accts["a"]["enabled"] is False and accts["a"]["files"] == 1
    c.post(f"/api/accounts/{a.id}/resume", headers=H)

    accts = {x["label"]: x for x in c.get("/api/accounts", headers=H).json()["accounts"]}
    assert accts["a"]["only_here"] == 1 and accts["b"]["only_here"] == 0

    r = c.post(f"/api/accounts/{a.id}/remove", headers=H)
    assert r.status_code == 200 and r.json() == {"label": "a", "files": 1, "unavailable": 1}
    assert [x.label for x in d.accounts.list()] == ["b"]
    assert c.get("/api/ls?path=/", headers=H).json()["entries"] == []  # nothing moved to b
    with d.catalog.connect() as db:
        assert db.execute("SELECT COUNT(*) FROM chunks").fetchone()[0] == 0


def test_disconnect_last_account_is_allowed(env):
    d, c = env
    a = d.accounts.add_local("only", 1024 * 1024)
    import io
    d.put("/x.bin", io.BytesIO(b"x" * 10), 10)
    assert c.post(f"/api/accounts/{a.id}/remove", headers=H).status_code == 200
    assert d.accounts.list() == []


def test_ids_validated(env):
    _, c = env
    assert c.post("/api/accounts/../../x/pause", headers=H).status_code in (404, 422)
    assert c.post("/api/accounts/NOTHEX123456/pause", headers=H).status_code == 422
    assert c.get("/api/jobs/" + "0" * 32, headers=H).status_code == 404


def test_upload_to_chosen_accounts_and_change_locations(env):
    d, c = env
    a = d.accounts.add_local("a", 1024 * 1024)
    b = d.accounts.add_local("b", 512 * 1024)
    r = c.post("/api/upload", headers=H, data={"dir": "/", "targets": f"{a.id},{b.id}"},
               files={"file": ("pic.jpg", b"jpegdata", "image/jpeg")})
    assert r.status_code == 200, r.text
    assert r.json()["copies"] == [["a"], ["b"]]

    job = wait(c, c.post("/api/locations", headers=H,
                         json={"path": "/pic.jpg", "account_ids": [b.id]}).json())
    assert job["status"] == "done" and job["result"]["copies"] == [["b"]]
    assert c.get("/api/download?path=/pic.jpg", headers=H).content == b"jpegdata"


def test_placement_input_validated(env):
    d, c = env
    d.accounts.add_local("a", 1024 * 1024)
    r = c.post("/api/upload", headers=H, data={"dir": "/", "targets": "../../etc"},
               files={"file": ("x.txt", b"x", "text/plain")})
    assert r.status_code == 400
    assert c.post("/api/locations", headers=H,
                  json={"path": "/nope", "account_ids": []}).status_code == 422
