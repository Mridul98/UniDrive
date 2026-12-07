"""Web app for the unified drive. Runs in one of two modes.

Local mode (`unidrive serve`), one person on their own computer:
- Binds to 127.0.0.1; Host header must be localhost/127.0.0.1 (blocks DNS rebinding).
- Every /api call needs a random per-launch token in the X-UniDrive-Token header,
  embedded in the served page (never in a URL).

Hosted mode (`unidrive serve --hosted`), a shared pool on a server:
- People sign in with Google; only invited emails get in. Sessions live in an
  HttpOnly, Secure, SameSite=Lax `__Host-` cookie; only a hash is stored server-side.
- Every /api call also needs the session's CSRF token in X-UniDrive-Token. Other sites
  can't read it, and can't send that header cross-origin (no CORS is allowed).
- Members share one folder tree. Each member manages the Google accounts they
  connected; admins manage everything, including who is a member.

Both modes: strict CSP, no caching, downloads always served as attachments.
"""

from __future__ import annotations

import hmac
import html
import logging
import os
import re
import secrets
import tempfile
import threading
import time
from contextlib import contextmanager
from collections import defaultdict, deque
from dataclasses import dataclass
from importlib.resources import files
from pathlib import Path

from fastapi import (Depends, FastAPI, File, Form, Header, HTTPException, Path as PathParam,
                     Query, Request, UploadFile)
from fastapi.responses import (FileResponse, HTMLResponse, JSONResponse, RedirectResponse,
                               Response)
from pydantic import BaseModel, Field
from starlette.background import BackgroundTask
from starlette.middleware.trustedhost import TrustedHostMiddleware

from .. import paths
from ..config import HostedConfig
from ..engine import UnifiedDrive
from ..errors import (AlreadyExists, ConfigError, DirectoryNotEmpty, InsufficientSpace,
                      KeyConflict,
                      IntegrityError, InvalidPath, IsADirectory, NoAccounts, NotADirectory,
                      NotFound, UniDriveError)
from ..jobs import JobManager
from ..users import SESSION_TTL, OAUTH_STATE_TTL, Session, Users, normalize_email
from . import lan as lan_mode
from .lan import LanAuth

log = logging.getLogger("unidrive.web")
audit = logging.getLogger("unidrive.audit")

_STATUS = {
    InvalidPath: 400, NotADirectory: 400, IsADirectory: 400, NotFound: 404,
    AlreadyExists: 409, DirectoryNotEmpty: 409, NoAccounts: 409,
    InsufficientSpace: 507, IntegrityError: 502, ConfigError: 400, KeyConflict: 409,
}

_ACCOUNT_ID = r"^[0-9a-f]{12}$"
_JOB_ID = r"^[0-9a-f]{32}$"
_UPLOAD_ID = r"^[0-9a-f]{16,32}$"
_SIGNIN_TIMEOUT_SECONDS = 300
_SMALL_UPLOAD_PATHS = {"/api/setup/client": 64 * 1024}
SESSION_COOKIE = "__Host-unidrive_session"
OAUTH_COOKIE = "__Host-unidrive_oauth"
LAN_COOKIE = "__Host-unidrive_lan"

_STATIC = files("unidrive.web") / "static"
_CSP = ("default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data:; "
        "connect-src 'self'; font-src 'self'; base-uri 'none'; form-action 'self'; "
        "frame-ancestors 'none'")

# Fixed messages for the sign-in page (never reflect request text into HTML).
_LOGIN_MESSAGES = {
    "not_invited": "That Google account hasn't been invited to this UniDrive. "
                   "Ask an admin to invite your email address.",
    "cancelled": "Sign-in was cancelled.",
    "failed": "Sign-in didn't work. Please try again.",
    "expired": "That sign-in link expired. Please try again.",
    "signed_out": "You've been signed out.",
    "busy": "Too many sign-in attempts. Wait a minute and try again.",
}


class PathBody(BaseModel):
    path: str = Field(max_length=paths.MAX_PATH_LEN)


class MoveBody(BaseModel):
    src: str = Field(max_length=paths.MAX_PATH_LEN)
    dst: str = Field(max_length=paths.MAX_PATH_LEN)


class DeleteBody(BaseModel):
    path: str = Field(max_length=paths.MAX_PATH_LEN)
    recursive: bool = False


class ConnectBody(BaseModel):
    # Optional: pre-selects the account on Google's sign-in page when reconnecting.
    account_id: str | None = Field(default=None, pattern=_ACCOUNT_ID)


class LocationsBody(BaseModel):
    path: str = Field(max_length=paths.MAX_PATH_LEN)
    account_ids: list[str] = Field(min_length=1, max_length=50)


class PairBody(BaseModel):
    code: str = Field(min_length=20, max_length=1000)
    replace: bool = False


class JoinBody(BaseModel):
    device_name: str | None = Field(default=None, max_length=80)


class ApproveBody(BaseModel):
    id: str = Field(pattern=r"^[0-9a-f]{32}$")
    code: str = Field(max_length=20)


class PassphraseBody(BaseModel):
    passphrase: str = Field(min_length=1, max_length=200)


class DenyBody(BaseModel):
    id: str = Field(pattern=r"^[0-9a-f]{32}$")


class MemberBody(BaseModel):
    email: str = Field(min_length=3, max_length=254)


@dataclass
class Hosted:
    config: HostedConfig
    users: Users
    oauth: object  # backends.gdrive.GoogleWebOAuth (or a test double)


class _RateLimiter:
    """Small in-memory sliding window per client address (sign-in endpoints only)."""

    def __init__(self, limit: int, window: float):
        self.limit, self.window = limit, window
        self._hits: dict[str, deque] = defaultdict(deque)
        self._lock = threading.Lock()

    def allow(self, key: str) -> bool:
        now = time.monotonic()
        with self._lock:
            q = self._hits[key]
            while q and q[0] < now - self.window:
                q.popleft()
            if len(q) >= self.limit:
                return False
            q.append(now)
            if len(self._hits) > 10_000:  # bound memory
                self._hits = defaultdict(deque, {k: v for k, v in self._hits.items() if v})
            return True


def create_app(drive: UnifiedDrive, token: str | None = None,
               hosted: Hosted | None = None, cors_origins: tuple[str, ...] = (),
               lan: LanAuth | None = None) -> FastAPI:
    """`lan` switches on sharing with another device on the network (`unidrive share`)."""
    if lan is not None and hosted is not None:
        raise ValueError("LAN sharing and hosted mode can't be combined.")
    token = token or secrets.token_hex(32)
    app = FastAPI(title="UniDrive", docs_url=None, redoc_url=None, openapi_url=None)
    app.state.token = token
    jobs = JobManager()
    upload_progress: dict[str, dict] = {}  # upload id -> {sent, total, at}
    upload_lock = threading.Lock()

    transfers = {"active": 0}  # uploads/downloads running right now

    @contextmanager
    def transfer():
        with upload_lock:
            transfers["active"] += 1
        try:
            yield
        finally:
            with upload_lock:
                transfers["active"] -= 1

    def reporter(transfer_id: str):
        """A progress callback that records bytes moved for a client-chosen transfer id."""
        if not transfer_id:
            return None

        def report(done: int, total: int) -> None:
            with upload_lock:
                cur = upload_progress.get(transfer_id)
                if cur is None:
                    now = time.time()
                    for k in [k for k, v in upload_progress.items() if now - v["at"] > 3600]:
                        del upload_progress[k]
                    if len(upload_progress) >= 500:
                        return
                    cur = upload_progress[transfer_id] = {"sent": 0, "total": total, "at": now}
                cur["sent"] = max(cur["sent"], done)  # a retry never moves the bar back
                cur["total"], cur["at"] = total, time.time()

        return report
    users = hosted.users if hosted else None
    if hosted:
        allowed_hosts = [hosted.config.host]
    elif lan:
        allowed_hosts = lan.allowed_hosts   # this computer's own names and addresses only
    else:
        allowed_hosts = ["127.0.0.1", "localhost"]
    app.add_middleware(TrustedHostMiddleware, allowed_hosts=allowed_hosts)
    signin_limit = _RateLimiter(limit=20, window=60)

    @app.middleware("http")
    async def security_headers(request: Request, call_next):
        if lan and request.url.path.startswith("/api/") and \
                not lan_mode.is_allowed(request.method, request.url.path):
            # Default deny: a shared device only reaches the file operations in lan.ALLOWED.
            return JSONResponse({"error": "Not found."}, status_code=404)
        small_limit = _SMALL_UPLOAD_PATHS.get(request.url.path)
        if small_limit is not None:
            length = request.headers.get("content-length")
            if length is None or not length.isdigit() or int(length) > small_limit:
                return JSONResponse({"error": "File is too large."}, status_code=413)
        if request.url.path == "/api/upload":
            length = request.headers.get("content-length")
            if length is None or not length.isdigit():
                return JSONResponse({"error": "Upload size is required."}, status_code=411)
            if int(length) > drive.settings.max_upload_bytes + 1024 * 1024:
                return JSONResponse({"error": "File is larger than the upload limit."},
                                    status_code=413)
        try:
            response = await call_next(request)
        except Exception as exc:
            # Answer here (inside the CORS layer) so the desktop app can read the error
            # instead of reporting a bare "network error".
            log.exception("Unhandled error")
            from ..backends.gdrive import describe_error
            return JSONResponse(
                {"error": describe_error(exc) or "Something went wrong. Check the server log."},
                status_code=502 if describe_error(exc) else 500)
        response.headers["Cache-Control"] = "no-store"
        response.headers["X-Content-Type-Options"] = "nosniff"
        response.headers["Referrer-Policy"] = "no-referrer"
        response.headers["X-Frame-Options"] = "DENY"
        response.headers["Content-Security-Policy"] = _CSP
        if hosted and hosted.config.secure:
            response.headers["Strict-Transport-Security"] = "max-age=31536000"
        return response

    @app.exception_handler(UniDriveError)
    async def domain_error(_: Request, exc: UniDriveError):
        return JSONResponse({"error": str(exc)}, status_code=_STATUS.get(type(exc), 400))

    @app.exception_handler(Exception)
    async def unexpected(_: Request, exc: Exception):
        log.exception("Unhandled error")
        return JSONResponse({"error": "Something went wrong. Check the server log."},
                            status_code=500)

    # ---- authentication -------------------------------------------------------
    def authenticate(request: Request, x_unidrive_token: str = Header(default="")) -> None:
        if lan is not None:
            sess = lan.session(request.cookies.get(LAN_COOKIE))
            if sess is None:
                raise HTTPException(status_code=401, detail="Please sign in again.")
            if not hmac.compare_digest(x_unidrive_token.encode(), sess.csrf.encode()):
                raise HTTPException(status_code=403, detail="Forbidden")
            request.state.session = None
            return
        if hosted is None:
            if not hmac.compare_digest(x_unidrive_token.encode(), token.encode()):
                raise HTTPException(status_code=403, detail="Forbidden")
            request.state.session = None
            return
        sess = users.session(request.cookies.get(SESSION_COOKIE))
        if sess is None:
            raise HTTPException(status_code=401, detail="Please sign in again.")
        if not hmac.compare_digest(x_unidrive_token.encode(), sess.csrf.encode()):
            raise HTTPException(status_code=403, detail="Forbidden")
        request.state.session = sess

    api = [Depends(authenticate)]

    def who(request: Request) -> Session | None:
        return request.state.session

    def actor(request: Request) -> str:
        s = who(request)
        return s.email if s else "local-user"

    def require_admin(request: Request) -> None:
        s = who(request)
        if s is not None and not s.member.is_admin:
            raise HTTPException(status_code=403, detail="Only an admin can do that.")

    def require_account_manager(request: Request, account_id: str):
        acct = drive.accounts.get(account_id)
        s = who(request)
        if s is not None and not s.member.is_admin and acct.owner != s.email:
            raise HTTPException(status_code=403,
                                detail="Only the member who connected this account (or an "
                                       "admin) can change it.")
        return acct

    def _cookie(resp: Response, name: str, value: str, max_age: int) -> None:
        resp.set_cookie(name, value, max_age=max_age, path="/", httponly=True,
                        secure=True, samesite="lax")

    # ---- pages -------------------------------------------------------------
    def _page(name: str, **values: str) -> HTMLResponse:
        text = (_STATIC / name).read_text(encoding="utf-8")
        for k, v in values.items():
            text = text.replace(k, html.escape(v, quote=True))
        return HTMLResponse(text)

    if lan is not None:
        pin_limit = _RateLimiter(limit=30, window=60)   # on top of the PIN lockout

        def _pin_page(message: str, status: int = 200) -> HTMLResponse:
            resp = _page("pin.html", __MESSAGE__=message)
            resp.status_code = status
            return resp

        @app.post("/auth/pin")
        async def pin_sign_in(request: Request, pin: str = Form(default="", max_length=64)):
            client = request.client.host if request.client else "unknown"
            if not pin_limit.allow(client):
                return _pin_page("Too many tries. Wait a minute and try again.", 429)
            wait = lan.locked_for()
            if wait:
                return _pin_page(f"Too many wrong PINs. Try again in {wait} seconds.", 429)
            result = lan.sign_in(pin, client)
            if result is None:
                return _pin_page("That PIN didn't work. Check the code shown on your computer.",
                                 401)
            sid, _ = result
            resp = RedirectResponse("/", status_code=303)
            resp.set_cookie(LAN_COOKIE, sid, max_age=lan_mode.SESSION_TTL, path="/",
                            httponly=True, secure=True, samesite="strict")
            return resp

    @app.get("/", response_class=HTMLResponse)
    def index(request: Request, m: str = "") -> HTMLResponse:
        if lan is not None:
            sess = lan.session(request.cookies.get(LAN_COOKIE))
            if sess is None:
                return _page("pin.html", __MESSAGE__="")
            return _page("index.html", __UNIDRIVE_TOKEN__=sess.csrf)
        if hosted is None:
            return _page("index.html", __UNIDRIVE_TOKEN__=token)
        sess = users.session(request.cookies.get(SESSION_COOKIE))
        if sess is None:
            return _page("login.html", __MESSAGE__=_LOGIN_MESSAGES.get(m, ""))
        return _page("index.html", __UNIDRIVE_TOKEN__=sess.csrf)

    @app.get("/static/{name}")
    def static(name: str) -> Response:
        allowed = {"app.js": "text/javascript", "app.css": "text/css",
                   "logo.svg": "image/svg+xml", "favicon.svg": "image/svg+xml"}
        if name not in allowed:
            raise HTTPException(status_code=404)
        return Response((_STATIC / name).read_bytes(), media_type=allowed[name])

    # ---- hosted sign-in -------------------------------------------------------
    if hosted is not None:
        def _client_ip(request: Request) -> str:
            return request.client.host if request.client else "unknown"

        @app.get("/auth/login")
        def login(request: Request):
            if not signin_limit.allow(_client_ip(request)):
                return RedirectResponse("/?m=busy", status_code=303)
            verifier = hosted.oauth.new_verifier()
            state, nonce = users.begin_oauth("login", verifier)
            resp = RedirectResponse(hosted.oauth.auth_url("login", state, verifier),
                                    status_code=303)
            _cookie(resp, OAUTH_COOKIE, nonce, OAUTH_STATE_TTL)
            return resp

        @app.get("/auth/callback")
        def callback(request: Request, state: str = "", code: str = "", error: str = ""):
            def done(target: str) -> RedirectResponse:
                resp = RedirectResponse(target, status_code=303)
                resp.delete_cookie(OAUTH_COOKIE, path="/", secure=True, httponly=True,
                                   samesite="lax")
                return resp

            if not signin_limit.allow(_client_ip(request)):
                return done("/?m=busy")
            pending = users.finish_oauth(state, request.cookies.get(OAUTH_COOKIE))
            if pending is None:
                return done("/?m=expired")
            login_flow = pending.purpose == "login"

            def fail(reason: str) -> RedirectResponse:
                return done(f"/?m={reason}" if login_flow else f"/?m={reason}#accounts")

            if error or not code or len(code) > 1024:
                return fail("cancelled")
            try:
                creds = hosted.oauth.exchange(pending.purpose, code, pending.verifier)
            except Exception:
                log.warning("Google code exchange failed", exc_info=True)
                return fail("failed")

            if login_flow:
                try:
                    email = normalize_email(hosted.oauth.verified_email(creds))
                except Exception:
                    log.warning("Could not verify the signed-in identity", exc_info=True)
                    return fail("failed")
                if users.get(email) is None:
                    audit.info("event=signin_denied email=%s", email)
                    return fail("not_invited")
                sid, _ = users.create_session(email)  # fresh id: no session fixation
                audit.info("event=signin email=%s", email)
                resp = done("/")
                _cookie(resp, SESSION_COOKIE, sid, SESSION_TTL)
                return resp

            # purpose == "drive": a signed-in member connecting a Google Drive.
            sess = users.session(request.cookies.get(SESSION_COOKIE))
            if sess is None or sess.email != pending.email:
                return fail("expired")
            try:
                acct = drive.accounts.register_google(creds, owner=sess.email)
                restored = drive.restore_detached(acct.id)["restored"]
            except Exception:
                log.warning("Connecting a drive failed", exc_info=True)
                return fail("failed")
            audit.info("event=drive_connected by=%s account=%s", sess.email, acct.label)
            return done(f"/?m=connected&n={int(restored)}#accounts")

        @app.post("/api/logout", dependencies=api)
        def logout(request: Request):
            users.end_session(request.cookies.get(SESSION_COOKIE))
            audit.info("event=signout email=%s", actor(request))
            resp = JSONResponse({"ok": True})
            resp.delete_cookie(SESSION_COOKIE, path="/", secure=True, httponly=True,
                               samesite="lax")
            return resp

        @app.get("/api/members", dependencies=api)
        def members():
            return {"members": [{"email": m.email, "role": m.role, "invited_by": m.invited_by,
                                 "created_at": m.created_at} for m in users.list()]}

        @app.post("/api/members", dependencies=api)
        def invite(body: MemberBody, request: Request):
            require_admin(request)
            m = users.invite(body.email, by=actor(request))
            audit.info("event=member_invited by=%s email=%s", actor(request), m.email)
            return {"email": m.email, "role": m.role}

        @app.post("/api/members/remove", dependencies=api)
        def remove_member(body: MemberBody, request: Request):
            require_admin(request)
            email = normalize_email(body.email)
            if email == actor(request):
                raise UniDriveError("You can't remove yourself.")
            users.remove(email)
            # Their Google accounts leave the pool; files stay in those accounts.
            gone = [drive.disconnect(a.id) for a in drive.accounts.list() if a.owner == email]
            audit.info("event=member_removed by=%s email=%s drives=%d", actor(request), email,
                       len(gone))
            return {"email": email, "disconnected": [g["label"] for g in gone],
                    "unavailable": sum(g["unavailable"] for g in gone)}

    if lan is not None:
        @app.post("/api/logout", dependencies=api)
        def lan_logout(request: Request):
            lan.end(request.cookies.get(LAN_COOKIE))
            resp = JSONResponse({"ok": True})
            resp.delete_cookie(LAN_COOKIE, path="/", secure=True, httponly=True,
                               samesite="strict")
            return resp

    @app.get("/api/me", dependencies=api)
    def me(request: Request):
        s = who(request)
        if lan is not None:
            return {"mode": "lan", "email": None, "role": "member"}
        if s is None:
            return {"mode": "local", "email": None, "role": "admin"}
        return {"mode": "hosted", "email": s.email, "role": s.member.role}

    # ---- files ---------------------------------------------------------------
    @app.get("/api/ls", dependencies=api)
    def ls(path: str = "/"):
        if len(path) > paths.MAX_PATH_LEN:
            raise InvalidPath("Path is too long.")
        return {"path": paths.join(paths.split(path)),
                "entries": [e.to_dict() for e in drive.ls(path)]}

    @app.get("/api/search", dependencies=api)
    def search(q: str = Query(max_length=100)):
        return {"query": q, "entries": [e.to_dict() for e in drive.search(q)]}

    @app.get("/api/usage", dependencies=api)
    def usage():
        return drive.usage()

    @app.post("/api/mkdir", dependencies=api)
    def mkdir(body: PathBody):
        return drive.mkdir(body.path).to_dict()

    @app.post("/api/move", dependencies=api)
    def move(body: MoveBody):
        return drive.mv(body.src, body.dst).to_dict()

    @app.post("/api/delete", dependencies=api)
    def delete(body: DeleteBody, request: Request):
        n = drive.rm(body.path, recursive=body.recursive)
        if hosted:
            audit.info("event=delete by=%s files=%d", actor(request), n)
        return {"deleted_files": n}

    @app.post("/api/upload", dependencies=api)
    def upload(file: UploadFile = File(...), dir: str = Form("/", max_length=paths.MAX_PATH_LEN),
               overwrite: bool = Form(False), targets: str = Form("", max_length=700),
               upload_id: str = Form("", max_length=32)):
        # The client filename is only used as a logical display name in the catalog,
        # after validation; nothing is ever written to disk or Drive under that name.
        name = paths.validate_name(os.path.basename(file.filename or ""))
        f = file.file
        f.seek(0, os.SEEK_END)
        size = f.tell()
        f.seek(0)
        if size > drive.settings.max_upload_bytes:
            raise HTTPException(status_code=413, detail="File is larger than the upload limit.")
        dest = paths.join(paths.split(dir) + [name])
        # Empty = automatic placement; otherwise comma-separated account ids (a copy on each).
        ids = [t for t in targets.split(",") if t]
        if any(not re.fullmatch(_ACCOUNT_ID, t) for t in ids):
            raise InvalidPath("Invalid account selection.")
        if upload_id and not re.fullmatch(_UPLOAD_ID, upload_id):
            raise InvalidPath("Invalid upload id.")

        with transfer():
            return drive.put(dest, f, size, overwrite=overwrite, targets=ids or None,
                             progress=reporter(upload_id)).to_dict()

    @app.get("/api/transfers", dependencies=api)
    def active_transfers():
        with upload_lock:
            return {"active": transfers["active"]}

    @app.get("/api/upload/progress", dependencies=api)
    @app.get("/api/download/progress", dependencies=api)
    def upload_status(id: str = Query(pattern=_UPLOAD_ID)):
        with upload_lock:
            cur = upload_progress.get(id)
            return {"sent": cur["sent"], "total": cur["total"]} if cur else {"sent": 0, "total": 0}

    @app.get("/api/download", dependencies=api)
    def download(path: str, download_id: str = Query("", pattern=r"^([0-9a-f]{16,32})?$")):
        if len(path) > paths.MAX_PATH_LEN:
            raise InvalidPath("Path is too long.")
        fd, tmp = tempfile.mkstemp(dir=drive.settings.home, prefix="dl-")
        try:
            with os.fdopen(fd, "wb") as out, transfer():
                entry = drive.get(path, out, progress=reporter(download_id))
        except BaseException:
            Path(tmp).unlink(missing_ok=True)
            raise
        return FileResponse(tmp, media_type="application/octet-stream", filename=entry.name,
                            background=BackgroundTask(Path(tmp).unlink, missing_ok=True))

    # ---- accounts ----------------------------------------------------------
    @app.get("/api/accounts", dependencies=api)
    def accounts(request: Request):
        u = drive.usage()
        s = who(request)
        for d in u["drives"]:
            d["can_manage"] = s is None or s.member.is_admin or d.get("owner") == s.email
        configured = True if hosted else drive.accounts.client_configured()
        return {"client_configured": configured, "accounts": u["drives"], "pool": u["pool"]}

    if hosted is None and lan is None:
        @app.post("/api/setup/client", dependencies=api)
        def setup_client(file: UploadFile = File(...)):
            raw = file.file.read(64 * 1024 + 1)
            drive.accounts.set_client_secret(raw)
            return {"client_configured": True}

    @app.post("/api/accounts/google", dependencies=api)
    def connect_google(body: ConnectBody, request: Request):
        hint = None
        if body.account_id:
            hint = require_account_manager(request, body.account_id).label

        if hosted is not None:
            # Redirect flow: the browser goes to Google and comes back to /auth/callback.
            verifier = hosted.oauth.new_verifier()
            state, nonce = users.begin_oauth("drive", verifier, email=who(request).email)
            resp = JSONResponse({"redirect": hosted.oauth.auth_url("drive", state, verifier,
                                                                   login_hint=hint)})
            _cookie(resp, OAUTH_COOKIE, nonce, OAUTH_STATE_TTL)
            return resp

        if not drive.accounts.client_configured():
            raise ConfigError("Google sign-in isn't set up yet: add your OAuth client file first.")

        def work(job):
            job.message = "Waiting for you to finish signing in to Google in the new tab…"
            acct = drive.accounts.add_google(login_hint=hint,
                                             timeout_seconds=_SIGNIN_TIMEOUT_SECONDS,
                                             cancel=job.cancel_event)
            # Reconnecting a previously disconnected account brings its files back.
            restored = drive.restore_detached(acct.id,
                                              progress=lambda m: setattr(job, "message", m))
            # A new computer picks up the files other computers already stored here.
            drive.sync(progress=lambda m: setattr(job, "message", m))
            return {"id": acct.id, "label": acct.label, **restored}

        # A sign-in whose tab was closed has no way to report back; starting a new
        # one simply replaces it instead of making the user wait out the timeout.
        jobs.cancel_kind("signin", "Replaced by a newer sign-in.")
        job = jobs.start("signin", work, "A Google sign-in is already in progress.")
        return job.to_dict()

    @app.post("/api/accounts/{account_id}/pause", dependencies=api)
    def pause(request: Request, account_id: str = PathParam(pattern=_ACCOUNT_ID)):
        acct = require_account_manager(request, account_id)
        drive.accounts.set_enabled(acct.id, False)
        audit.info("event=drive_paused by=%s account=%s", actor(request), acct.label)
        return {"ok": True}

    @app.post("/api/accounts/{account_id}/resume", dependencies=api)
    def resume(request: Request, account_id: str = PathParam(pattern=_ACCOUNT_ID)):
        acct = require_account_manager(request, account_id)
        drive.accounts.set_enabled(acct.id, True)
        audit.info("event=drive_resumed by=%s account=%s", actor(request), acct.label)
        return {"ok": True}

    @app.post("/api/accounts/{account_id}/remove", dependencies=api)
    def remove_account(request: Request, account_id: str = PathParam(pattern=_ACCOUNT_ID)):
        acct = require_account_manager(request, account_id)
        # Disconnect only: nothing is moved or deleted in any Google account.
        result = drive.disconnect(acct.id)
        audit.info("event=drive_disconnected by=%s account=%s", actor(request), acct.label)
        return result

    @app.post("/api/locations", dependencies=api)
    def set_locations(body: LocationsBody):
        if any(not re.fullmatch(_ACCOUNT_ID, a) for a in body.account_ids):
            raise InvalidPath("Invalid account selection.")
        drive.stat(body.path)  # fail fast on a missing path

        def work(job):
            entry = drive.set_locations(body.path, body.account_ids,
                                        progress=lambda m: setattr(job, "message", m))
            return entry.to_dict()

        job = jobs.start("locations", work, "Another file's locations are being updated. "
                                            "Please wait a moment.")
        return job.to_dict()

    if hosted is None and lan is None:
        # Pairing moves the encryption key between this person's own computers. A hosted
        # server's key belongs to the operator (an environment variable) and is never shown.
        @app.get("/api/pairing/code", dependencies=api)
        def pairing_code():
            return {"code": drive.pairing_code()}

        @app.post("/api/pairing/import", dependencies=api)
        def pairing_import(body: PairBody):
            # A computer that has stored no files has nothing its old key protects, so a
            # fresh install can switch keys without a confirmation.
            replace = body.replace or not drive.has_stored_files()
            return {"ok": True, "client_installed": drive.apply_pairing(body.code, replace)}

    if hosted is None and lan is None:
        # Add a computer by approval: the new one asks, one that has the key approves.
        @app.get("/api/pairing/backup", dependencies=api)
        def key_backup_status():
            return drive.key_backup_status()

        @app.post("/api/pairing/backup/confirm", dependencies=api)
        def key_backup_confirm():
            drive.confirm_key_backup()
            return {"ok": True}

        @app.get("/api/passphrase", dependencies=api)
        def passphrase_status():
            return drive.passphrase_status()

        @app.post("/api/passphrase/set", dependencies=api)
        def passphrase_set(body: PassphraseBody):
            return {"ok": True, "written": drive.set_passphrase(body.passphrase)}

        @app.post("/api/passphrase/unlock", dependencies=api)
        def passphrase_unlock(body: PassphraseBody):
            drive.unlock_with_passphrase(body.passphrase)
            return {"ok": True}

        @app.post("/api/passphrase/remove", dependencies=api)
        def passphrase_remove():
            return {"ok": True, "removed": drive.remove_passphrase()}

        @app.get("/api/devices", dependencies=api)
        def devices_list():
            return {"devices": drive.computers(), "enabled": drive.pool_manifest}

        @app.post("/api/pairing/join", dependencies=api)
        def pairing_join(body: JoinBody):
            import socket
            return drive.pair_request(body.device_name or socket.gethostname())

        @app.get("/api/pairing/join/status", dependencies=api)
        def pairing_join_status(replace: bool = False):
            return drive.pair_check(replace)

        @app.post("/api/pairing/join/cancel", dependencies=api)
        def pairing_join_cancel():
            drive.pair_cancel()
            return {"ok": True}

        @app.get("/api/pairing/requests", dependencies=api)
        def pairing_requests():
            return {"requests": [{"id": r["id"], "name": r["name"]}
                                 for r in drive.pair_requests()]}

        @app.post("/api/pairing/approve", dependencies=api)
        def pairing_approve(body: ApproveBody):
            drive.pair_approve(body.id, body.code)
            return {"ok": True}

        @app.post("/api/pairing/deny", dependencies=api)
        def pairing_deny(body: DenyBody):
            drive.pair_deny(body.id)
            return {"ok": True}

    @app.post("/api/sync", dependencies=api)
    def sync_now():
        def work(job):
            return drive.sync(progress=lambda m: setattr(job, "message", m))

        job = jobs.start("sync", work, "A sync is already running.")
        return job.to_dict()

    @app.get("/api/jobs/{job_id}", dependencies=api)
    def job_status(job_id: str = PathParam(pattern=_JOB_ID)):
        job = jobs.get(job_id)
        if job is None:
            raise NotFound("That task is no longer available.")
        return job.to_dict()

    @app.post("/api/jobs/{job_id}/cancel", dependencies=api)
    def job_cancel(job_id: str = PathParam(pattern=_JOB_ID)):
        job = jobs.get(job_id)
        if job is None:
            raise NotFound("That task is no longer available.")
        if job.kind != "signin":
            raise UniDriveError("That task can't be cancelled.")
        jobs.cancel(job_id, "Sign-in cancelled.")
        return job.to_dict()

    if hosted is None and lan is None:
        @app.post("/api/shutdown", dependencies=api)
        def shutdown():
            drive.request_cancel()  # running transfers stop and clean up before we exit
            server = getattr(app.state, "server", None)
            if server is not None:
                server.should_exit = True
            return {"ok": True}

    # Registered last so it wraps every other middleware: even early rejections
    # (size limits, 411s) then carry the CORS headers the desktop renderer needs.
    if cors_origins:
        from starlette.middleware.cors import CORSMiddleware
        app.add_middleware(CORSMiddleware, allow_origins=list(cors_origins),
                           allow_methods=["GET", "POST", "OPTIONS"],
                           allow_headers=["X-UniDrive-Token", "Content-Type"], max_age=600)

    return app


def build_hosted(drive: UnifiedDrive, config: HostedConfig) -> Hosted:
    from ..backends import gdrive
    if not config.client_file.exists():
        raise ConfigError(f"Google client file not found at {config.client_file} "
                          "(set UNIDRIVE_GOOGLE_CLIENT_FILE).")
    client = gdrive.validate_client_config(config.client_file.read_bytes(), kind="web")
    return Hosted(config, Users(drive.catalog, config.admin_emails),
                  gdrive.GoogleWebOAuth(client, config.redirect_uri))
