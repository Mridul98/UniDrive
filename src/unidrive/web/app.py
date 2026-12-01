"""Local web app for the unified drive.

Security model (single user, local machine):
- Binds to 127.0.0.1 only; Host header must be localhost/127.0.0.1 (blocks DNS rebinding).
- Every /api call needs a random per-launch token in the X-UniDrive-Token header.
  The token is embedded in the served page (never in a URL). Other websites can't read
  it, and can't send custom headers cross-origin without a CORS preflight (no CORS allowed),
  so they can't drive the API.
- Downloads are always served as attachments with a generic content type.
"""

from __future__ import annotations

import hmac
import logging
import os
import secrets
import tempfile
from importlib.resources import files
from pathlib import Path

from fastapi import Depends, FastAPI, File, Form, Header, HTTPException, Request, UploadFile
from fastapi.responses import FileResponse, HTMLResponse, JSONResponse, Response
from pydantic import BaseModel, Field
from starlette.background import BackgroundTask
from starlette.middleware.trustedhost import TrustedHostMiddleware

from .. import paths
from ..engine import UnifiedDrive
from ..errors import (AlreadyExists, DirectoryNotEmpty, InsufficientSpace, IntegrityError,
                      InvalidPath, IsADirectory, NoAccounts, NotADirectory, NotFound,
                      UniDriveError)

log = logging.getLogger("unidrive.web")

_STATUS = {
    InvalidPath: 400, NotADirectory: 400, IsADirectory: 400, NotFound: 404,
    AlreadyExists: 409, DirectoryNotEmpty: 409, NoAccounts: 409,
    InsufficientSpace: 507, IntegrityError: 502,
}

_STATIC = files("unidrive.web") / "static"
_CSP = ("default-src 'none'; script-src 'self'; style-src 'self'; img-src 'self' data:; "
        "connect-src 'self'; font-src 'self'; base-uri 'none'; form-action 'none'; "
        "frame-ancestors 'none'")


class PathBody(BaseModel):
    path: str = Field(max_length=paths.MAX_PATH_LEN)


class MoveBody(BaseModel):
    src: str = Field(max_length=paths.MAX_PATH_LEN)
    dst: str = Field(max_length=paths.MAX_PATH_LEN)


class DeleteBody(BaseModel):
    path: str = Field(max_length=paths.MAX_PATH_LEN)
    recursive: bool = False


def create_app(drive: UnifiedDrive, token: str | None = None) -> FastAPI:
    token = token or secrets.token_hex(32)
    app = FastAPI(title="UniDrive", docs_url=None, redoc_url=None, openapi_url=None)
    app.state.token = token
    app.add_middleware(TrustedHostMiddleware, allowed_hosts=["127.0.0.1", "localhost"])

    @app.middleware("http")
    async def security_headers(request: Request, call_next):
        if request.url.path == "/api/upload":
            length = request.headers.get("content-length")
            if length is None or not length.isdigit():
                return JSONResponse({"error": "Upload size is required."}, status_code=411)
            if int(length) > drive.settings.max_upload_bytes + 1024 * 1024:
                return JSONResponse({"error": "File is larger than the upload limit."},
                                    status_code=413)
        response = await call_next(request)
        response.headers["Cache-Control"] = "no-store"
        response.headers["X-Content-Type-Options"] = "nosniff"
        response.headers["Referrer-Policy"] = "no-referrer"
        response.headers["X-Frame-Options"] = "DENY"
        response.headers["Content-Security-Policy"] = _CSP
        return response

    @app.exception_handler(UniDriveError)
    async def domain_error(_: Request, exc: UniDriveError):
        return JSONResponse({"error": str(exc)}, status_code=_STATUS.get(type(exc), 400))

    @app.exception_handler(Exception)
    async def unexpected(_: Request, exc: Exception):
        log.exception("Unhandled error")
        return JSONResponse({"error": "Something went wrong. Check the server log."},
                            status_code=500)

    def require_token(x_unidrive_token: str = Header(default="")) -> None:
        if not hmac.compare_digest(x_unidrive_token.encode(), token.encode()):
            raise HTTPException(status_code=403, detail="Forbidden")

    api = [Depends(require_token)]

    # ---- pages -------------------------------------------------------------
    @app.get("/", response_class=HTMLResponse)
    def index() -> HTMLResponse:
        html = (_STATIC / "index.html").read_text(encoding="utf-8")
        return HTMLResponse(html.replace("__UNIDRIVE_TOKEN__", token))

    @app.get("/static/{name}")
    def static(name: str) -> Response:
        allowed = {"app.js": "text/javascript", "app.css": "text/css",
                   "logo.svg": "image/svg+xml", "favicon.svg": "image/svg+xml"}
        if name not in allowed:
            raise HTTPException(status_code=404)
        return Response((_STATIC / name).read_bytes(), media_type=allowed[name])

    # ---- api ---------------------------------------------------------------
    @app.get("/api/ls", dependencies=api)
    def ls(path: str = "/"):
        if len(path) > paths.MAX_PATH_LEN:
            raise InvalidPath("Path is too long.")
        return {"path": paths.join(paths.split(path)),
                "entries": [e.to_dict() for e in drive.ls(path)]}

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
    def delete(body: DeleteBody):
        return {"deleted_files": drive.rm(body.path, recursive=body.recursive)}

    @app.post("/api/upload", dependencies=api)
    def upload(file: UploadFile = File(...), dir: str = Form("/", max_length=paths.MAX_PATH_LEN),
               overwrite: bool = Form(False)):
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
        return drive.put(dest, f, size, overwrite=overwrite).to_dict()

    @app.get("/api/download", dependencies=api)
    def download(path: str):
        if len(path) > paths.MAX_PATH_LEN:
            raise InvalidPath("Path is too long.")
        fd, tmp = tempfile.mkstemp(dir=drive.settings.home, prefix="dl-")
        try:
            with os.fdopen(fd, "wb") as out:
                entry = drive.get(path, out)
        except BaseException:
            Path(tmp).unlink(missing_ok=True)
            raise
        return FileResponse(tmp, media_type="application/octet-stream", filename=entry.name,
                            background=BackgroundTask(Path(tmp).unlink, missing_ok=True))

    return app
