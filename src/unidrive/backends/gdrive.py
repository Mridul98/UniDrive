"""Google Drive backend.

Uses the `drive.file` scope: UniDrive can only see and touch files it created
itself, never the rest of the user's Drive.
"""

from __future__ import annotations

import json
import re
import uuid
from pathlib import Path
from typing import BinaryIO, Iterator

from google.auth.transport.requests import Request
from google.oauth2.credentials import Credentials
from google_auth_oauthlib.flow import InstalledAppFlow
from googleapiclient.discovery import build
from googleapiclient.errors import HttpError
from googleapiclient.http import MediaIoBaseDownload, MediaIoBaseUpload

from ..errors import ConfigError
from .base import Quota, RemoteObject

SCOPES = ["https://www.googleapis.com/auth/drive.file"]
APP_FOLDER_NAME = "UniDrive storage (managed - do not edit)"
_TRANSFER_CHUNK = 8 * 1024 * 1024
_RETRIES = 5
# Drive ids are URL-safe base64-ish; validated before being placed in a query string.
_DRIVE_ID_RE = re.compile(r"^[A-Za-z0-9_-]{10,200}$")


def _check_id(value: str) -> str:
    if not _DRIVE_ID_RE.fullmatch(value):
        raise ValueError("unexpected Google Drive id format")
    return value


def authorize(client_secret_path: Path) -> Credentials:
    """Run the browser-based OAuth consent flow (with PKCE) for one Google account."""
    if not client_secret_path.exists():
        raise ConfigError(
            f"OAuth client file not found at {client_secret_path}. "
            "See README: 'Google Cloud setup'.")
    flow = InstalledAppFlow.from_client_secrets_file(
        str(client_secret_path), scopes=SCOPES, autogenerate_code_verifier=True)
    # Loopback redirect on an ephemeral port; prompt=consent guarantees a refresh token.
    return flow.run_local_server(host="localhost", port=0, open_browser=True,
                                 access_type="offline", prompt="consent",
                                 authorization_prompt_message="Opening browser for Google sign-in...")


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
        creds.refresh(Request())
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
    def __init__(self, creds: Credentials, folder_id: str):
        self.creds = creds
        self.folder_id = _check_id(folder_id)

    def quota(self) -> Quota:
        about = _service(self.creds).about().get(fields="storageQuota").execute()
        q = about["storageQuota"]
        total = int(q["limit"]) if "limit" in q else None
        return Quota(total=total, used=int(q.get("usage", 0)))

    def upload(self, stream: BinaryIO, size: int, properties: dict[str, str],
               description: str) -> str:
        body = {"name": uuid.uuid4().hex, "parents": [self.folder_id],
                "appProperties": properties, "description": description}
        media = MediaIoBaseUpload(stream, mimetype="application/octet-stream",
                                  chunksize=_TRANSFER_CHUNK, resumable=True)
        req = _service(self.creds).files().create(body=body, media_body=media, fields="id")
        resp = None
        while resp is None:
            _, resp = req.next_chunk(num_retries=_RETRIES)
        return _check_id(resp["id"])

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

    def list_objects(self) -> Iterator[RemoteObject]:
        svc = _service(self.creds)
        q = f"'{self.folder_id}' in parents and trashed = false"
        token = None
        while True:
            resp = svc.files().list(
                q=q, pageSize=1000, pageToken=token, spaces="drive",
                fields="nextPageToken, files(id, size, appProperties, description)",
            ).execute(num_retries=_RETRIES)
            for f in resp.get("files", []):
                yield RemoteObject(f["id"], int(f.get("size", 0)),
                                   f.get("appProperties", {}), f.get("description", ""))
            token = resp.get("nextPageToken")
            if not token:
                return
