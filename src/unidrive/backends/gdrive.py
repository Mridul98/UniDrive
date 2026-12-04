"""Google Drive backend.

Uses the `drive.file` scope: UniDrive can only see and touch files it created
itself, never the rest of the user's Drive.
"""

from __future__ import annotations

import json
import logging
import re
import time
import uuid
from pathlib import Path
from typing import BinaryIO, Iterator

from google.auth.exceptions import GoogleAuthError, RefreshError
from google.auth.transport.requests import Request
from google.oauth2.credentials import Credentials
from google_auth_oauthlib.flow import InstalledAppFlow
from googleapiclient.discovery import build
from googleapiclient.errors import HttpError
from googleapiclient.http import MediaIoBaseDownload, MediaIoBaseUpload

from ..errors import AuthExpired, ConfigError, UniDriveError
from .base import Quota, RemoteObject

SCOPES = ["https://www.googleapis.com/auth/drive.file"]
APP_FOLDER_NAME = "UniDrive storage (managed - do not edit)"
log = logging.getLogger("unidrive")
_TRANSFER_CHUNK = 8 * 1024 * 1024
_RETRIES = 5
# Drive ids are URL-safe base64-ish; validated before being placed in a query string.
_PROP_RE = re.compile(r"^[A-Za-z0-9_]{1,64}$")
_DRIVE_ID_RE = re.compile(r"^[A-Za-z0-9_-]{10,200}$")


def _check_id(value: str) -> str:
    if not _DRIVE_ID_RE.fullmatch(value):
        raise ValueError("unexpected Google Drive id format")
    return value


_AUTH_URI = "https://accounts.google.com/o/oauth2/auth"
_TOKEN_URI = "https://oauth2.googleapis.com/token"
_CLIENT_ID_RE = re.compile(r"^[0-9]{6,30}-[a-z0-9]{10,64}\.apps\.googleusercontent\.com$")
_ALLOWED_CLIENT_KEYS = {"client_id", "client_secret", "project_id", "auth_uri", "token_uri",
                        "auth_provider_x509_cert_url", "redirect_uris"}
MAX_CLIENT_FILE_BYTES = 16 * 1024


def validate_client_config(raw: bytes, kind: str = "installed") -> dict:
    """Validate a downloaded OAuth client file and return a sanitized copy.

    `kind` is "installed" (Desktop app, used on your own computer) or "web" (Web
    application, used when UniDrive runs on a server). The endpoints are pinned to
    Google's: the sign-in code is sent to `token_uri`, so a tampered file must not be
    able to redirect it anywhere else.
    """
    if kind == "web":
        return _validate_web_client(raw)
    bad = ConfigError("That file isn't a Google OAuth client file. In Google Cloud, create an "
                      "OAuth client ID of type 'Desktop app' and download its JSON.")
    if len(raw) > MAX_CLIENT_FILE_BYTES:
        raise bad
    try:
        data = json.loads(raw.decode("utf-8"))
    except (UnicodeDecodeError, ValueError):
        raise bad from None
    if not isinstance(data, dict):
        raise bad
    if "web" in data:
        raise ConfigError("This is a 'Web application' client. UniDrive needs a 'Desktop app' "
                          "OAuth client: create one under APIs & Services → Credentials.")
    c = data.get("installed")
    if set(data) != {"installed"} or not isinstance(c, dict):
        raise bad
    cid, secret = c.get("client_id"), c.get("client_secret")
    if not (isinstance(cid, str) and _CLIENT_ID_RE.fullmatch(cid)
            and isinstance(secret, str) and 10 <= len(secret) <= 200):
        raise bad
    if c.get("auth_uri", _AUTH_URI) != _AUTH_URI or c.get("token_uri", _TOKEN_URI) != _TOKEN_URI:
        raise ConfigError("The client file points at non-Google sign-in servers; refusing it.")
    clean = {k: v for k, v in c.items() if k in _ALLOWED_CLIENT_KEYS}
    clean.update(auth_uri=_AUTH_URI, token_uri=_TOKEN_URI, redirect_uris=["http://localhost"])
    return {"installed": clean}


def _validate_web_client(raw: bytes) -> dict:
    bad = ConfigError("The server's Google client file is invalid. Create an OAuth client ID "
                      "of type 'Web application' and download its JSON.")
    try:
        data = json.loads(raw.decode("utf-8"))
    except (UnicodeDecodeError, ValueError):
        raise bad from None
    c = data.get("web") if isinstance(data, dict) else None
    if len(raw) > MAX_CLIENT_FILE_BYTES or not isinstance(c, dict) or set(data) != {"web"}:
        raise bad
    cid, secret = c.get("client_id"), c.get("client_secret")
    if not (isinstance(cid, str) and _CLIENT_ID_RE.fullmatch(cid)
            and isinstance(secret, str) and 10 <= len(secret) <= 200):
        raise bad
    if c.get("auth_uri", _AUTH_URI) != _AUTH_URI or c.get("token_uri", _TOKEN_URI) != _TOKEN_URI:
        raise ConfigError("The client file points at non-Google sign-in servers; refusing it.")
    clean = {k: v for k, v in c.items() if k in _ALLOWED_CLIENT_KEYS - {"redirect_uris"}}
    clean.update(auth_uri=_AUTH_URI, token_uri=_TOKEN_URI)
    return {"web": clean}


LOGIN_SCOPES = ["openid", "https://www.googleapis.com/auth/userinfo.email"]


class GoogleWebOAuth:
    """Server-side Google sign-in (authorization code + PKCE, redirect back to us).

    Used for two things: members signing in to UniDrive (identity only), and members
    connecting a Google Drive account to the pool (drive.file, offline access).
    """

    def __init__(self, client_config: dict, redirect_uri: str):
        self.config = client_config
        self.client_id = client_config["web"]["client_id"]
        self.redirect_uri = redirect_uri

    @staticmethod
    def new_verifier() -> str:
        import secrets as _s
        return _s.token_urlsafe(64)  # 86 chars, within PKCE's 43-128

    def _flow(self, purpose: str, verifier: str, state: str | None = None):
        from google_auth_oauthlib.flow import Flow
        scopes = LOGIN_SCOPES if purpose == "login" else SCOPES
        return Flow.from_client_config(self.config, scopes=scopes, redirect_uri=self.redirect_uri,
                                       state=state, code_verifier=verifier,
                                       autogenerate_code_verifier=False)

    def auth_url(self, purpose: str, state: str, verifier: str,
                 login_hint: str | None = None) -> str:
        extra = {"login_hint": login_hint} if login_hint else {}
        if purpose == "login":
            extra.update(access_type="online", prompt="select_account")
        else:
            # prompt=consent guarantees a refresh token for the drive account.
            extra.update(access_type="offline", prompt="consent select_account")
        url, _ = self._flow(purpose, verifier).authorization_url(state=state, **extra)
        return url

    def exchange(self, purpose: str, code: str, verifier: str) -> Credentials:
        flow = self._flow(purpose, verifier)
        flow.fetch_token(code=code)
        return flow.credentials

    def verified_email(self, creds: Credentials) -> str:
        """The Google-verified email of the person who just signed in."""
        from google.oauth2 import id_token
        info = id_token.verify_oauth2_token(creds.id_token, Request(), audience=self.client_id)
        if not info.get("email_verified") or not info.get("email"):
            raise ConfigError("Google didn't return a verified email address.")
        return str(info["email"])


def load_client_config(client_secret_path: Path) -> dict:
    if not client_secret_path.exists():
        raise ConfigError("Google sign-in isn't set up yet: add your OAuth client file first "
                          "(Accounts tab, or `unidrive account set-client FILE`).")
    return validate_client_config(client_secret_path.read_bytes())


def authorize(client_secret_path: Path, login_hint: str | None = None,
              timeout_seconds: int | None = None,
              cancel: "threading.Event | None" = None) -> Credentials:
    """Run the browser-based OAuth consent flow (with PKCE) for one Google account.

    Like InstalledAppFlow.run_local_server, but the wait for Google's redirect can be
    interrupted: closing the sign-in tab gives Google no way to tell us, so callers
    (the web app's Cancel button, or a newer sign-in replacing this one) signal the
    `cancel` event instead of waiting for the timeout.
    """
    import time
    import webbrowser
    import wsgiref.simple_server
    from google_auth_oauthlib.flow import (WSGITimeoutError, _ExclusiveWSGIServer,
                                           _RedirectWSGIApp, _WSGIRequestHandler)
    from ..errors import SignInCancelled

    flow = InstalledAppFlow.from_client_config(
        load_client_config(client_secret_path), scopes=SCOPES, autogenerate_code_verifier=True)
    extra = {"login_hint": login_hint} if login_hint else {}
    wsgi_app = _RedirectWSGIApp(
        "UniDrive: sign-in complete. You can close this tab and return to UniDrive.")
    # Loopback redirect on an ephemeral port; prompt=consent guarantees a refresh token.
    local_server = wsgiref.simple_server.make_server(
        "localhost", 0, wsgi_app,
        server_class=_ExclusiveWSGIServer, handler_class=_WSGIRequestHandler)
    try:
        flow.redirect_uri = f"http://localhost:{local_server.server_port}/"
        auth_url, _ = flow.authorization_url(access_type="offline", prompt="consent", **extra)
        webbrowser.get(None).open(auth_url, new=1, autoraise=True)
        print("Opening browser for Google sign-in...")
        deadline = None if timeout_seconds is None else time.monotonic() + timeout_seconds
        local_server.timeout = 0.5
        while wsgi_app.last_request_uri is None:
            if cancel is not None and cancel.is_set():
                raise SignInCancelled("Sign-in cancelled.")
            local_server.handle_request()
            if deadline is not None and time.monotonic() >= deadline:
                raise WSGITimeoutError(
                    "Timed out waiting for response from authorization server")
        # Note: using https here because oauthlib is very picky that
        # OAuth 2.0 should only occur over https.
        authorization_response = wsgi_app.last_request_uri.replace("http", "https")
        flow.fetch_token(authorization_response=authorization_response)
        return flow.credentials
    finally:
        local_server.server_close()


def _parse_time(value: str | None) -> float:
    """Google's RFC 3339 timestamp as epoch seconds (0 if missing or odd)."""
    if not value:
        return 0.0
    try:
        from datetime import datetime
        return datetime.fromisoformat(value.replace("Z", "+00:00")).timestamp()
    except ValueError:
        return 0.0


def describe_error(exc: BaseException) -> str | None:
    """A short, user-facing explanation for Google API / sign-in failures (else None)."""
    if isinstance(exc, HttpError):
        status = exc.resp.status
        reason = str(exc.reason or "").strip() or "no details given"
        hint = {
            401: "The sign-in for this Google account is no longer valid. Reconnect it in the "
                 "Accounts tab.",
            403: "Google refused the request. Common causes: the account is out of space, or "
                 "Google is limiting requests (wait a few minutes and try again).",
            404: "Google could not find UniDrive's folder or a file in it. It may have been "
                 "deleted on the Drive website. Press Refresh to sync, then try again.",
            429: "Google is limiting requests. Wait a few minutes and try again.",
        }.get(status)
        if hint is None and status >= 500:
            hint = "Google Drive had a temporary problem. Try again in a moment."
        return (f"Google Drive error ({status}): {reason}." + (f" {hint}" if hint else ""))
    if isinstance(exc, (GoogleAuthError,)) or type(exc).__module__.startswith(
            ("oauthlib", "google_auth_oauthlib")):
        return "Google sign-in was cancelled, denied or timed out. Please try again."
    return None


def credentials_to_json(creds: Credentials) -> str:
    # Persist only what is needed to refresh; the short-lived access token is dropped.
    data = json.loads(creds.to_json())
    data.pop("token", None)
    data.pop("expiry", None)
    return json.dumps(data)


def credentials_from_json(blob: str) -> Credentials:
    return Credentials.from_authorized_user_info(json.loads(blob), SCOPES)


def _service(creds: Credentials):
    if not creds.valid:
        try:
            creds.refresh(Request())
        except RefreshError as exc:
            raise AuthExpired("Google sign-in expired or was revoked. Reconnect this account.") from exc
    # A fresh client per call: the underlying httplib2 transport is not thread-safe.
    return build("drive", "v3", credentials=creds, cache_discovery=False)


def whoami(creds: Credentials) -> tuple[str, str]:
    """Return (stable account id, email) for the signed-in Google account."""
    about = _service(creds).about().get(fields="user(emailAddress,permissionId)").execute()
    return about["user"]["permissionId"], about["user"]["emailAddress"]


def find_or_create_app_folder(creds: Credentials) -> str:
    """Reuse UniDrive's folder if this account was connected before (enables `rebuild`)."""
    svc = _service(creds)
    q = ("mimeType = 'application/vnd.google-apps.folder' and trashed = false and "
         "appProperties has { key='unidrive' and value='root' }")
    found = svc.files().list(q=q, spaces="drive", fields="files(id)", pageSize=10,
                             orderBy="createdTime").execute().get("files", [])
    if found:
        return _check_id(found[0]["id"])
    body = {"name": APP_FOLDER_NAME, "mimeType": "application/vnd.google-apps.folder",
            "appProperties": {"unidrive": "root"}}
    return _check_id(svc.files().create(body=body, fields="id").execute()["id"])


class GDriveBackend:
    def __init__(self, creds: Credentials, folder_id: str, on_folder_change=None):
        self.creds = creds
        self.folder_id = _check_id(folder_id)
        self._on_folder_change = on_folder_change  # called with the new id if we recreate it
        self._folder_ok_until = 0.0

    def _ensure_folder(self, force: bool = False) -> None:
        """If UniDrive's folder was deleted or trashed (e.g. from the Drive website), make a
        fresh one so new files have somewhere to go. Checked at most once a minute."""
        now = time.monotonic()
        if not force and now < self._folder_ok_until:
            return
        gone = force
        if not gone:
            try:
                info = _service(self.creds).files().get(
                    fileId=self.folder_id, fields="id,trashed").execute(num_retries=_RETRIES)
                gone = bool(info.get("trashed"))
            except HttpError as exc:
                if exc.resp.status != 404:
                    raise
                gone = True
        if gone:
            log.warning("UniDrive's folder is missing on this Google account; recreating it")
            self.folder_id = find_or_create_app_folder(self.creds)
            if self._on_folder_change:
                self._on_folder_change(self.folder_id)
        self._folder_ok_until = now + 60

    def quota(self) -> Quota:
        about = _service(self.creds).about().get(fields="storageQuota").execute()
        q = about["storageQuota"]
        total = int(q["limit"]) if "limit" in q else None
        return Quota(total=total, used=int(q.get("usage", 0)))

    def upload(self, stream: BinaryIO, size: int, properties: dict[str, str],
               description: str) -> str:
        self._ensure_folder()
        for attempt in (0, 1):
            body = {"name": uuid.uuid4().hex, "parents": [self.folder_id],
                    "appProperties": properties, "description": description}
            media = MediaIoBaseUpload(stream, mimetype="application/octet-stream",
                                      chunksize=_TRANSFER_CHUNK, resumable=True)
            req = _service(self.creds).files().create(body=body, media_body=media, fields="id")
            try:
                resp = None
                while resp is None:
                    _, resp = req.next_chunk(num_retries=_RETRIES)
                return _check_id(resp["id"])
            except HttpError as exc:
                # The folder vanished after our check: recreate it and try once more.
                if exc.resp.status != 404 or attempt:
                    raise
                self._ensure_folder(force=True)
                stream.seek(0)
        raise UniDriveError("Could not upload to Google Drive.")  # not reached

    def download(self, remote_id: str, out: BinaryIO) -> None:
        req = _service(self.creds).files().get_media(fileId=_check_id(remote_id))
        dl = MediaIoBaseDownload(out, req, chunksize=_TRANSFER_CHUNK)
        done = False
        while not done:
            _, done = dl.next_chunk(num_retries=_RETRIES)

    def delete(self, remote_id: str) -> None:
        try:
            _service(self.creds).files().delete(fileId=_check_id(remote_id)).execute(
                num_retries=_RETRIES)
        except HttpError as exc:
            if exc.resp.status != 404:
                raise

    def update_description(self, remote_id: str, description: str) -> None:
        _service(self.creds).files().update(
            fileId=_check_id(remote_id), body={"description": description},
            fields="id").execute(num_retries=_RETRIES)

    def list_objects(self, only: dict[str, str] | None = None) -> Iterator[RemoteObject]:
        """Everything UniDrive stored here; `only` narrows it to objects with these properties
        (a cheap query, used for things like pairing requests)."""
        svc = _service(self.creds)
        q = f"'{self.folder_id}' in parents and trashed = false"
        for key, value in (only or {}).items():
            if not (_PROP_RE.fullmatch(key) and _PROP_RE.fullmatch(value)):
            	raise ValueError("unexpected property filter")
            q += f" and appProperties has {{ key='{key}' and value='{value}' }}"
        token = None
        while True:
            resp = svc.files().list(
                q=q, pageSize=1000, pageToken=token, spaces="drive",
                fields="nextPageToken, files(id, size, appProperties, description, createdTime)",
            ).execute(num_retries=_RETRIES)
            for f in resp.get("files", []):
                yield RemoteObject(f["id"], int(f.get("size", 0)),
                                   f.get("appProperties", {}), f.get("description", ""),
                                   _parse_time(f.get("createdTime")))
            token = resp.get("nextPageToken")
            if not token:
                return
