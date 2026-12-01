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
