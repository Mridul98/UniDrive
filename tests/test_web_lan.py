import os
import stat

import pytest
from fastapi.testclient import TestClient

from unidrive.config import Settings
from unidrive.engine import UnifiedDrive
from unidrive.web import lan as lan_mode
from unidrive.web.app import LAN_COOKIE, create_app


class Clock:
    def __init__(self):
        self.now = 1000.0

    def __call__(self):
        return self.now


@pytest.fixture
def env(tmp_path):
    s = Settings(home=tmp_path / "home", reserve_bytes=0, max_upload_bytes=1024 * 1024)
    d = UnifiedDrive(s)
    d.accounts.add_local("drive-a", 512 * 1024)
    clock = Clock()
    pins: list[str] = []
    auth = lan_mode.LanAuth(["localhost", "192.168.1.20"], on_pin=pins.append, clock=clock)
    client = TestClient(create_app(d, lan=auth), base_url="https://localhost",
                        follow_redirects=False)
    return client, auth, pins, clock


def sign_in(client, pin):
    return client.post("/auth/pin", data={"pin": pin})


def signed_in(env):
    client, auth, pins, _ = env
    r = sign_in(client, lan_mode.format_pin(pins[-1]))
    assert r.status_code == 303
    page = client.get("/").text
    token = page.split('name="ud-token" content="')[1].split('"')[0]
    return {"X-UniDrive-Token": token}


def test_needs_pin_before_anything(env):
    client, *_ = env
    page = client.get("/")
    assert "Enter the PIN" in page.text
    assert client.get("/api/ls").status_code == 401
    assert client.get("/api/download?path=/x").status_code == 401


def test_pin_signs_in_and_files_work(env):
    client, *_ = env
    h = signed_in(env)
    assert client.get("/api/ls", headers=h).status_code == 200
    assert client.get("/api/me", headers=h).json()["mode"] == "lan"
    r = client.post("/api/upload", headers=h, data={"dir": "/"},
                    files={"file": ("a.txt", b"hello", "text/plain")})
    assert r.status_code == 200, r.text
    assert client.get("/api/download?path=/a.txt", headers=h).content == b"hello"


def test_cookie_flags(env):
    client, _, pins, _ = env
    r = sign_in(client, pins[-1])
    cookie = r.headers["set-cookie"].lower()
    assert LAN_COOKIE.lower() in cookie
    assert "httponly" in cookie and "secure" in cookie and "samesite=strict" in cookie


def test_pin_is_lenient_about_spacing_and_case(env):
    client, _, pins, _ = env
    assert sign_in(client, " " + pins[-1][:4].lower() + " - " + pins[-1][4:] + " ").status_code == 303


def test_csrf_token_required(env):
    client, *_ = env
    signed_in(env)
    assert client.get("/api/ls").status_code == 403
    assert client.get("/api/ls", headers={"X-UniDrive-Token": "wrong"}).status_code == 403


def test_pin_works_once(env):
    client, auth, pins, _ = env
    first = pins[-1]
    assert sign_in(client, first).status_code == 303
    assert pins[-1] != first                      # a fresh PIN for the next device
    other = TestClient(client.app, base_url="https://localhost", follow_redirects=False)
    assert sign_in(other, first).status_code == 401


def test_wrong_pin_gives_no_session(env):
    client, *_ = env
    r = sign_in(client, "AAAA-AAAA")
    assert r.status_code == 401
    assert "set-cookie" not in r.headers
    assert "didn&#x27;t work" in r.text   # the page escapes everything it prints


def test_lockout_grows_and_expires(env):
    client, auth, pins, clock = env
    for _ in range(lan_mode.LOCK_AFTER):
        assert sign_in(client, "AAAA-AAAA").status_code == 401
    # Locked: even the right PIN is refused for now.
    assert sign_in(client, pins[-1]).status_code == 429
    clock.now += 31
    assert sign_in(client, pins[-1]).status_code == 303


def test_pin_retired_after_many_wrong_guesses(env):
    client, auth, pins, clock = env
    original = pins[-1]
    for _ in range(lan_mode.RETIRE_AFTER):
        sign_in(client, "AAAA-AAAA")
        clock.now += lan_mode.MAX_LOCK_SECONDS + 1
    assert pins[-1] != original
    assert sign_in(client, original).status_code == 401


def test_sessions_expire(env):
    client, auth, pins, clock = env
    h = signed_in(env)
    assert client.get("/api/ls", headers=h).status_code == 200
    clock.now += lan_mode.SESSION_IDLE + 1
    assert client.get("/api/ls", headers=h).status_code == 401


def test_logout_ends_session(env):
    client, *_ = env
    h = signed_in(env)
    assert client.post("/api/logout", headers=h).status_code == 200
    assert client.get("/api/ls", headers=h).status_code == 401


@pytest.mark.parametrize("method,path", [
    ("GET", "/api/pairing/code"), ("POST", "/api/pairing/import"),
    ("GET", "/api/pairing/backup"), ("POST", "/api/pairing/approve"),
    ("GET", "/api/passphrase"), ("POST", "/api/passphrase/unlock"),
    ("POST", "/api/passphrase/set"), ("GET", "/api/devices"),
    ("POST", "/api/shutdown"), ("POST", "/api/setup/client"),
    ("GET", "/api/accounts"), ("POST", "/api/accounts/google"),
    ("POST", "/api/accounts/abcdef012345/remove"), ("POST", "/api/locations"),
    ("POST", "/api/sync"), ("GET", "/api/members"),
])
def test_keys_and_accounts_are_unreachable(env, method, path):
    client, *_ = env
    h = signed_in(env)
    assert client.request(method, path, headers=h).status_code == 404
    # Not even a sign-in is needed to learn they are absent.
    anon = TestClient(client.app, base_url="https://localhost")
    assert anon.request(method, path).status_code == 404


def test_every_allowed_route_exists_nothing_extra(env):
    client, *_ = env
    routes = {(m, r.path) for r in client.app.routes if hasattr(r, "methods")
              for m in r.methods if r.path.startswith("/api/")}
    assert lan_mode.ALLOWED <= routes
    for blocked in ("/api/pairing/code", "/api/passphrase", "/api/shutdown",
                    "/api/setup/client"):
        assert not any(p == blocked for _, p in routes)   # not even registered


def test_foreign_host_rejected(env):
    client, *_ = env
    assert client.get("/", headers={"Host": "evil.example"}).status_code == 400
    assert client.get("/", headers={"Host": "192.168.1.20:8443"}).status_code == 200


def test_security_headers(env):
    client, *_ = env
    r = client.get("/")
    assert r.headers["cache-control"] == "no-store"
    assert "script-src 'self'" in r.headers["content-security-policy"]


def test_pin_page_escapes_and_never_reflects_input(env):
    client, *_ = env
    r = sign_in(client, "<script>alert(1)</script>")
    assert "<script>alert" not in r.text


def test_lan_and_hosted_cannot_mix(tmp_path):
    d = UnifiedDrive(Settings(home=tmp_path / "h", reserve_bytes=0, max_upload_bytes=1024))
    with pytest.raises(ValueError):
        create_app(d, lan=lan_mode.LanAuth(["localhost"]), hosted=object())


# ---- certificate -----------------------------------------------------------------
def test_certificate_covers_addresses_and_key_is_private(tmp_path):
    cert, key, fp = lan_mode.ensure_certificate(tmp_path / "lan", ["192.168.1.20"],
                                                ["localhost", "mac.local"])
    assert stat.S_IMODE(os.stat(key).st_mode) == 0o600
    assert stat.S_IMODE(os.stat(tmp_path / "lan").st_mode) == 0o700
    assert len(fp.split(":")) == 32
    # Same addresses: reused, so a phone only has to accept it once.
    assert lan_mode.ensure_certificate(tmp_path / "lan", ["192.168.1.20"],
                                       ["localhost"])[2] == fp
    # A new address: replaced.
    assert lan_mode.ensure_certificate(tmp_path / "lan", ["10.0.0.5"], ["localhost"])[2] != fp


def test_local_addresses_are_not_loopback():
    for a in lan_mode.local_addresses():
        assert not a.startswith("127.")
