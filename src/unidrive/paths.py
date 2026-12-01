"""Validation of virtual (logical) paths inside the unified drive.

Logical names only ever live in the catalog; they are never used as names on the
local filesystem or in Google Drive (remote objects get random UUID names).
"""

from __future__ import annotations

from .errors import InvalidPath

MAX_PATH_LEN = 4096
MAX_NAME_BYTES = 255
MAX_DEPTH = 64


def validate_name(name: str) -> str:
    if not isinstance(name, str) or not name:
        raise InvalidPath("Name must not be empty.")
    if name in (".", ".."):
        raise InvalidPath("'.' and '..' are not valid names.")
    if "/" in name or "\\" in name:
        raise InvalidPath("Names may not contain '/' or '\\'.")
    if any(ord(c) < 32 or ord(c) == 127 for c in name):
        raise InvalidPath("Names may not contain control characters.")
    if name != name.strip():
        raise InvalidPath("Names may not start or end with whitespace.")
    if len(name.encode("utf-8")) > MAX_NAME_BYTES:
        raise InvalidPath(f"Names are limited to {MAX_NAME_BYTES} bytes.")
    return name


def split(path: str) -> list[str]:
    """Split an absolute-or-relative logical path into validated components.

    The empty list means the root of the unified drive.
    """
    if not isinstance(path, str):
        raise InvalidPath("Path must be a string.")
    if len(path) > MAX_PATH_LEN:
        raise InvalidPath("Path is too long.")
    parts = [p for p in path.split("/") if p != ""]
    if len(parts) > MAX_DEPTH:
        raise InvalidPath("Path is nested too deeply.")
    return [validate_name(p) for p in parts]


def join(parts: list[str]) -> str:
    return "/" + "/".join(parts)
