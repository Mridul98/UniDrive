"""Background jobs for slow actions started from the web app (Google sign-in, draining)."""

from __future__ import annotations

import logging
import threading
import time
import uuid
from dataclasses import asdict, dataclass, field
from typing import Any, Callable

from .errors import UniDriveError

log = logging.getLogger("unidrive.jobs")

_KEEP_FINISHED_SECONDS = 3600


@dataclass
class Job:
    id: str
    kind: str
    status: str = "running"  # running | done | error
    message: str = ""
    result: Any = None
    started_at: float = field(default_factory=time.time)
    finished_at: float | None = None

    def to_dict(self) -> dict:
        return asdict(self)


class JobManager:
    def __init__(self) -> None:
        self._jobs: dict[str, Job] = {}
        self._lock = threading.Lock()

    def start(self, kind: str, fn: Callable[[Job], Any], busy_message: str) -> Job:
        with self._lock:
            self._prune()
            if any(j.kind == kind and j.status == "running" for j in self._jobs.values()):
                raise UniDriveError(busy_message)
            job = Job(id=uuid.uuid4().hex, kind=kind)
            self._jobs[job.id] = job
        threading.Thread(target=self._run, args=(job, fn), daemon=True,
                         name=f"unidrive-{kind}").start()
        return job

    def get(self, job_id: str) -> Job | None:
        with self._lock:
            return self._jobs.get(job_id)

    def _run(self, job: Job, fn: Callable[[Job], Any]) -> None:
        from .backends.gdrive import describe_error
        try:
            job.result = fn(job)
            job.status = "done"
        except UniDriveError as exc:
            job.status, job.message = "error", str(exc)
        except Exception as exc:
            friendly = describe_error(exc)
            if friendly is None:
                log.exception("Background job %s failed", job.kind)
            job.status = "error"
            job.message = friendly or "Something went wrong. Check the server log."
        finally:
            job.finished_at = time.time()

    def _prune(self) -> None:
        cutoff = time.time() - _KEEP_FINISHED_SECONDS
        for jid in [j.id for j in self._jobs.values()
                    if j.finished_at is not None and j.finished_at < cutoff]:
            del self._jobs[jid]
