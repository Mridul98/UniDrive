"""Hosted mode: Google sign-in, invitations, sessions/CSRF and per-member permissions."""
import io
import re
from urllib.parse import parse_qs, urlsplit

import pytest
from fastapi.testclient import TestClient

from unidrive.config import HostedConfig, Settings
from unidrive.engine import UnifiedDrive
from unidrive.users import Users
from unidrive.web.app import Hosted, create_app

ADMIN, MEMBER, STRANGER = "admin@gmail.com", "friend@gmail.com", "stranger@gmail.com"
BASE = "https://unidrive.example"


class FakeGoogle:
    """Stands in for Google: whoever 'signs in' is decided by the test."""

    def __init__(self):
        self.email = None

    def new_verifier(self):
        return "v" * 64

    def auth_url(self, purpose, state, verifier, login_hint=None):
        return f"https://accounts.google.com/o/oauth2/auth?state={state}&purpose={purpose}"

    def exchange(self, purpose, code, verifier):
        assert verifier == "v" * 64
        return {"purpose": purpose, "email": self.email}

    def verified_email(self, creds):
        return creds["email"]


@pytest.fixture
def env(tmp_path):
    d = UnifiedDrive(Settings(home=tmp_path / "h", reserve_bytes=0, max_upload_bytes=10 ** 6))
    cfg = HostedConfig(BASE, (ADMIN,), tmp_path / "unused.json")
    google = FakeGoogle()
    hosted = Hosted(cfg, Users(d.catalog, cfg.admin_emails), google)
    app = create_app(d, hosted=hosted)

    # Connecting a drive normally talks to Google Drive; simulate with a local drive.
    def register_google(creds, owner=None):
        return d.accounts.add_local(f"drive-of-{owner}", 10 ** 6, owner=owner)
    d.accounts.register_google = register_google

    def browser():
        return TestClient(app, base_url=BASE, follow_redirects=False)
    return d, google, browser


def state_of(location):
    return parse_qs(urlsplit(location).query)["state"][0]


def sign_in(google, c, email):
    google.email = email
    r = c.get("/auth/login")
    assert r.status_code == 303 and r.headers["location"].startswith("https://accounts.google.com/")
    return c.get(f"/auth/callback?state={state_of(r.headers['location'])}&code=abc")


def csrf(c):
    page = c.get("/").text
    m = re.search(r'name="ud-token" content="([^"]+)"', page)
    assert m, "not signed in"
    return {"X-UniDrive-Token": m.group(1)}


def test_only_invited_people_get_in(env):
    _, google, browser = env
    c = browser()
    r = sign_in(google, c, STRANGER)
    assert r.headers["location"] == "/?m=not_invited"
    assert "Sign in with Google" in c.get("/").text
    assert c.get("/api/ls").status_code == 401

    a = browser()
    assert sign_in(google, a, ADMIN).headers["location"] == "/"
    assert a.get("/api/me", headers=csrf(a)).json() == {"mode": "hosted", "email": ADMIN,
                                                         "role": "admin"}


def test_session_cookie_is_locked_down(env):
    _, google, browser = env
    r = sign_in(google, browser(), ADMIN)
    cookie = next(c for c in r.headers.get_list("set-cookie")
                  if c.startswith("__Host-unidrive_session="))
    for flag in ("HttpOnly", "Secure", "SameSite=lax", "Path=/"):
        assert flag.lower() in cookie.lower()


def test_api_needs_csrf_token(env):
    _, google, browser = env
    c = browser()
    sign_in(google, c, ADMIN)
    assert c.get("/api/ls").status_code == 403
    assert c.get("/api/ls", headers={"X-UniDrive-Token": "wrong"}).status_code == 403
    assert c.get("/api/ls", headers=csrf(c)).status_code == 200


def test_signin_must_finish_in_the_browser_that_started_it(env):
    _, google, browser = env
    victim, attacker = browser(), browser()
    google.email = ADMIN
    loc = attacker.get("/auth/login").headers["location"]
    # The attacker lures the victim to the callback with the attacker's state.
    r = victim.get(f"/auth/callback?state={state_of(loc)}&code=abc")
    assert r.headers["location"] == "/?m=expired"
    # The real owner can still finish it, but only once.
    assert attacker.get(f"/auth/callback?state={state_of(loc)}&code=abc").headers[
        "location"] == "/"
    assert attacker.get(f"/auth/callback?state={state_of(loc)}&code=abc").headers[
        "location"] == "/?m=expired"


def test_cancelled_signin(env):
    _, google, browser = env
    c = browser()
    loc = c.get("/auth/login").headers["location"]
    r = c.get(f"/auth/callback?state={state_of(loc)}&error=access_denied")
    assert r.headers["location"] == "/?m=cancelled"


def test_invite_then_member_shares_the_drive_but_cannot_admin(env):
    d, google, browser = env
    admin = browser()
    sign_in(google, admin, ADMIN)
    assert admin.post("/api/members", headers=csrf(admin), json={"email": " Friend@Gmail.com "}
                      ).json()["email"] == MEMBER
    assert admin.post("/api/members", headers=csrf(admin),
                      json={"email": "not-an-email"}).status_code == 400

    d.accounts.add_local("pool", 10 ** 6, owner=ADMIN)
    admin.post("/api/upload", headers=csrf(admin), data={"dir": "/"},
               files={"file": ("plan.txt", b"shared plan", "text/plain")})

    friend = browser()
    sign_in(google, friend, MEMBER)
    names = [e["name"] for e in friend.get("/api/ls", headers=csrf(friend)).json()["entries"]]
    assert names == ["plan.txt"]  # one shared folder tree
    assert friend.get("/api/download?path=/plan.txt", headers=csrf(friend)).content == b"shared plan"
    assert friend.post("/api/members", headers=csrf(friend),
                       json={"email": STRANGER}).status_code == 403


def test_members_manage_only_their_own_drives(env):
    d, google, browser = env
    d_users = Users(d.catalog)
    d_users.invite(MEMBER, by=ADMIN)
    admins_drive = d.accounts.add_local("admins", 10 ** 6, owner=ADMIN)

    friend = browser()
    sign_in(google, friend, MEMBER)
    h = csrf(friend)
    accts = friend.get("/api/accounts", headers=h).json()["accounts"]
    assert accts[0]["can_manage"] is False and accts[0]["owner"] == ADMIN
    assert friend.post(f"/api/accounts/{admins_drive.id}/pause", headers=h).status_code == 403
    assert friend.post(f"/api/accounts/{admins_drive.id}/remove", headers=h).status_code == 403

    # Connect their own Google Drive through the redirect flow.
    google.email = MEMBER
    r = friend.post("/api/accounts/google", headers=h, json={})
    loc = r.json()["redirect"]
    assert loc.startswith("https://accounts.google.com/")
    back = friend.get(f"/auth/callback?state={state_of(loc)}&code=xyz")
    assert back.headers["location"] == "/?m=connected&n=0#accounts"
    mine = [a for a in d.accounts.list() if a.owner == MEMBER]
    assert len(mine) == 1
    assert friend.post(f"/api/accounts/{mine[0].id}/pause", headers=h).status_code == 200


def test_drive_connect_cannot_be_finished_by_another_member(env):
    d, google, browser = env
    Users(d.catalog).invite(MEMBER, by=ADMIN)
    admin, friend = browser(), browser()
    sign_in(google, admin, ADMIN)
    sign_in(google, friend, MEMBER)
    loc = friend.post("/api/accounts/google", headers=csrf(friend), json={}).json()["redirect"]
    # Admin's browser lacks the friend's sign-in cookie: refused.
    assert admin.get(f"/auth/callback?state={state_of(loc)}&code=x").headers[
        "location"].startswith("/?m=expired")
    assert d.accounts.list() == []


def test_removing_a_member_signs_them_out_and_disconnects_their_drives(env):
    d, google, browser = env
    Users(d.catalog).invite(MEMBER, by=ADMIN)
    friend = browser()
    sign_in(google, friend, MEMBER)
    h_friend = csrf(friend)
    d.accounts.add_local("friends", 10 ** 6, owner=MEMBER)
    d.put("/only-on-friends.txt", io.BytesIO(b"hi"), 2)

    admin = browser()
    sign_in(google, admin, ADMIN)
    r = admin.post("/api/members/remove", headers=csrf(admin), json={"email": MEMBER})
    assert r.json() == {"email": MEMBER, "disconnected": ["friends"], "unavailable": 1}
    assert friend.get("/api/ls", headers=h_friend).status_code == 401
    assert admin.post("/api/members/remove", headers=csrf(admin),
                      json={"email": ADMIN}).status_code == 400  # not yourself


def test_signout(env):
    _, google, browser = env
    c = browser()
    sign_in(google, c, ADMIN)
    h = csrf(c)
    assert c.post("/api/logout", headers=h).status_code == 200
    assert c.get("/api/ls", headers=h).status_code == 401


def test_wrong_host_and_local_only_routes(env):
    _, google, browser = env
    c = browser()
    assert c.get("/", headers={"host": "evil.example"}).status_code == 400
    sign_in(google, c, ADMIN)
    assert c.post("/api/setup/client", headers=csrf(c),
                  files={"file": ("c.json", b"{}", "application/json")}).status_code in (404, 405)


def test_login_page_never_reflects_input(env):
    _, _, browser = env
    page = browser().get("/?m=<script>alert(1)</script>").text
    assert "<script>alert" not in page
    assert "been invited to this UniDrive" in browser().get("/?m=not_invited").text
    assert browser().get("/").headers["strict-transport-security"]


WEB_CLIENT = {"web": {
    "client_id": "123456789012-abcdefghijklmnopqrstuvwxyz012345.apps.googleusercontent.com",
    "client_secret": "GOCSPX-not-a-real-secret-123", "project_id": "p",
    "auth_uri": "https://accounts.google.com/o/oauth2/auth",
    "token_uri": "https://oauth2.googleapis.com/token",
    "redirect_uris": ["https://unidrive.example/auth/callback"]}}


def test_real_google_urls_use_pkce_and_minimal_scopes():
    import json
    from unidrive.backends import gdrive
    cfg = gdrive.validate_client_config(json.dumps(WEB_CLIENT).encode(), kind="web")
    oauth = gdrive.GoogleWebOAuth(cfg, BASE + "/auth/callback")
    v = oauth.new_verifier()
    q = parse_qs(urlsplit(oauth.auth_url("login", "st", v)).query)
    assert q["code_challenge_method"] == ["S256"] and q["state"] == ["st"]
    assert q["scope"] == ["openid https://www.googleapis.com/auth/userinfo.email"]
    assert q["redirect_uri"] == [BASE + "/auth/callback"]
    q = parse_qs(urlsplit(oauth.auth_url("drive", "st", v, login_hint="a@b.co")).query)
    assert q["scope"] == ["https://www.googleapis.com/auth/drive.file"]
    assert q["access_type"] == ["offline"] and q["login_hint"] == ["a@b.co"]


def test_web_client_file_endpoints_pinned():
    import json
    from unidrive.backends import gdrive
    from unidrive.errors import ConfigError
    bad = {"web": {**WEB_CLIENT["web"], "token_uri": "https://evil.example/token"}}
    with pytest.raises(ConfigError):
        gdrive.validate_client_config(json.dumps(bad).encode(), kind="web")
    with pytest.raises(ConfigError):
        gdrive.validate_client_config(json.dumps(WEB_CLIENT).encode(), kind="installed")
