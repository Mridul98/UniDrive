"""Local configuration and state locations."""

from __future__ import annotations

import os
from dataclasses import dataclass
from pathlib import Path


def _env_int(name: str, default: int) -> int:
    raw = os.environ.get(name)
    if raw is None:
        return default
    value = int(raw)
    if value < 0:
        raise ValueError(f"{name} must be >= 0")
    return value


@dataclass(frozen=True)
class Settings:
    home: Path
    # Space held back on every drive so Gmail/Photos on that account keep working.
    reserve_bytes: int
    # Largest single upload accepted by the web UI.
    max_upload_bytes: int

    @property
    def db_path(self) -> Path:
        return self.home / "catalog.db"

    @property
    def client_secret_path(self) -> Path:
        return self.home / "client_secret.json"

    @property
    def bundled_client_path(self) -> Path | None:
        """Google client shipped with the app (so users never create one), if present."""
        candidates = []
        env = os.environ.get("UNIDRIVE_DEFAULT_CLIENT_FILE")
        if env:
            candidates.append(Path(env).expanduser())
        candidates.append(Path(__file__).parent / "bundled" / "client_secret.json")
        return next((p for p in candidates if p.is_file()), None)

    @property
    def client_path(self) -> Path:
        """The client used to sign in: one the user installed, else the bundled one."""
        if self.client_secret_path.exists():
            return self.client_secret_path
        return self.bundled_client_path or self.client_secret_path

    @property
    def local_drives_dir(self) -> Path:
        return self.home / "local_drives"

    def ensure_home(self) -> None:
        # State dir holds encrypted tokens and the catalog: owner-only access.
        self.home.mkdir(mode=0o700, parents=True, exist_ok=True)
        os.chmod(self.home, 0o700)


def load_settings() -> Settings:
    home = Path(os.environ.get("UNIDRIVE_HOME", Path.home() / ".unidrive")).expanduser()
    return Settings(
        home=home,
        reserve_bytes=_env_int("UNIDRIVE_RESERVE_MB", 200) * 1024 * 1024,
        max_upload_bytes=_env_int("UNIDRIVE_MAX_UPLOAD_MB", 10 * 1024) * 1024 * 1024,
    )


@dataclass(frozen=True)
class HostedConfig:
    """Settings for running UniDrive on a server that several people sign in to."""
    public_url: str                  # e.g. https://unidrive.example.com (no trailing slash)
    admin_emails: tuple[str, ...]    # always admins; can invite others
    client_file: Path                # Google OAuth client of type "Web application"

    @property
    def host(self) -> str:
        from urllib.parse import urlsplit
        return urlsplit(self.public_url).hostname or ""

    @property
    def secure(self) -> bool:
        return self.public_url.startswith("https://")

    @property
    def redirect_uri(self) -> str:
        return self.public_url + "/auth/callback"


def load_hosted(settings: Settings) -> HostedConfig:
    from urllib.parse import urlsplit
    from .errors import ConfigError
    url = os.environ.get("UNIDRIVE_PUBLIC_URL", "").strip().rstrip("/")
    parts = urlsplit(url)
    local = parts.hostname in ("localhost", "127.0.0.1")
    if not parts.hostname or parts.path or parts.query or not (
            parts.scheme == "https" or (parts.scheme == "http" and local)):
        raise ConfigError("Set UNIDRIVE_PUBLIC_URL to the site's https:// address "
                          "(http is only allowed for localhost testing).")
    admins = tuple(e.strip() for e in os.environ.get("UNIDRIVE_ADMIN_EMAILS", "").split(",")
                   if e.strip())
    if not admins:
        raise ConfigError("Set UNIDRIVE_ADMIN_EMAILS to at least one admin's Google email.")
    client = Path(os.environ.get("UNIDRIVE_GOOGLE_CLIENT_FILE",
                                 settings.home / "client_secret_web.json")).expanduser()
    return HostedConfig(url, admins, client)
