"""Interface every physical storage account implements."""

from __future__ import annotations

from dataclasses import dataclass, field
from typing import BinaryIO, Iterator, Protocol


@dataclass(frozen=True)
class Quota:
    total: int | None  # None = unlimited
    used: int          # everything on the account (Gmail, Photos, other files...)

    def free(self, reserve: int = 0) -> int | float:
        if self.total is None:
            return float("inf")
        return max(0, self.total - self.used - reserve)


@dataclass(frozen=True)
class RemoteObject:
    remote_id: str
    size: int
    properties: dict[str, str] = field(default_factory=dict)
    description: str = ""
    created: float = 0.0  # when it was stored (epoch seconds); 0 if unknown


class StorageBackend(Protocol):
    def quota(self) -> Quota: ...

    def upload(self, stream: BinaryIO, size: int, properties: dict[str, str],
               description: str) -> str:
        """Store `size` bytes from `stream` (seekable, positioned at 0). Returns remote id."""
        ...

    def download(self, remote_id: str, out: BinaryIO) -> None: ...

    def delete(self, remote_id: str) -> None:
        """Delete permanently. Must not fail if the object is already gone."""
        ...

    def update_description(self, remote_id: str, description: str) -> None: ...

    def list_objects(self, only: dict[str, str] | None = None) -> Iterator[RemoteObject]:
        """Every object UniDrive stored on this account (used to rebuild the catalog),
        optionally only those whose properties match `only`."""
        ...
