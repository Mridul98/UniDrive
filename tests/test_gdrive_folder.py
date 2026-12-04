"""If UniDrive's folder is deleted or trashed on the Google Drive website, uploads recreate it."""

import io

from googleapiclient.errors import HttpError

from unidrive.backends import gdrive


class _Resp:
    def __init__(self, status):
        self.status, self.reason = status, "x"


def _http(status):
    return HttpError(_Resp(status), b"{}")


class _Files:
    def __init__(self, state):
        self.state = state

    def get(self, fileId, fields):
        state = self.state

        class _Req:
            def execute(self, num_retries=0):
                if state["folder"] == "gone":
                    raise _http(404)
                return {"id": fileId, "trashed": state["folder"] == "trashed"}

        return _Req()


class _Svc:
    def __init__(self, state):
        self._files = _Files(state)

    def files(self):
        return self._files


def _backend(monkeypatch, folder_state):
    state = {"folder": folder_state}
    seen = []
    monkeypatch.setattr(gdrive, "_service", lambda creds: _Svc(state))

    def recreate(creds):
        state["folder"] = "ok"
        return "newfolder123"

    monkeypatch.setattr(gdrive, "find_or_create_app_folder", recreate)
    return gdrive.GDriveBackend(object(), "oldfolder456", seen.append), seen


def test_deleted_folder_is_recreated(monkeypatch):
    b, seen = _backend(monkeypatch, "gone")
    b._ensure_folder()
    assert b.folder_id == "newfolder123" and seen == ["newfolder123"]


def test_trashed_folder_is_recreated(monkeypatch):
    b, seen = _backend(monkeypatch, "trashed")
    b._ensure_folder()
    assert b.folder_id == "newfolder123" and seen == ["newfolder123"]


def test_healthy_folder_is_left_alone(monkeypatch):
    b, seen = _backend(monkeypatch, "ok")
    b._ensure_folder()
    assert b.folder_id == "oldfolder456" and seen == []


def test_upload_retries_after_folder_vanishes(monkeypatch):
    b, seen = _backend(monkeypatch, "ok")
    calls = {"n": 0}

    class _Create:
        def next_chunk(self, num_retries=0):
            calls["n"] += 1
            if calls["n"] == 1:
                raise _http(404)  # folder deleted right after the health check
            return None, {"id": "fileid7890123"}

    class _Files2(_Files):
        def create(self, body, media_body, fields):
            return _Create()

    class _Svc2(_Svc):
        def __init__(self, state):
            self._files = _Files2(state)

    monkeypatch.setattr(gdrive, "_service", lambda creds: _Svc2({"folder": "ok"}))
    rid = b.upload(io.BytesIO(b"data"), 4, {}, "")
    assert rid == "fileid7890123" and calls["n"] == 2 and seen == ["newfolder123"]
