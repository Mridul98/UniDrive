"""Build the UniDrive engine into dist-server/ (a folder with unidrive-server[.exe]).

The desktop installer copies that folder next to the app, so users don't need Python.
Run it on the OS you are building for (a Windows .exe must be built on Windows):

    uv run --with pyinstaller python scripts/build_server.py
"""

from __future__ import annotations

import os
import shutil
import subprocess
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ENTRY = ROOT / "desktop" / "scripts" / "unidrive_server.py"
OUT = ROOT / "dist-server"
WORK = ROOT / "build" / "pyinstaller"


def main() -> int:
    import googleapiclient

    # Google's API description is read at run time; ship it so no network lookup is needed.
    doc = Path(googleapiclient.__file__).parent / "discovery_cache" / "documents" / "drive.v3.json"
    if not doc.is_file():
        print(f"Missing {doc}; reinstall google-api-python-client.", file=sys.stderr)
        return 1
    tmp = WORK / "dist"
    for path in (tmp, OUT):
        shutil.rmtree(path, ignore_errors=True)
    cmd = [
        sys.executable, "-m", "PyInstaller", "--noconfirm", "--clean", "--onedir",
        "--name", "unidrive-server", "--console",
        "--distpath", str(tmp), "--workpath", str(WORK / "work"), "--specpath", str(WORK),
        "--paths", str(ROOT / "src"),
        "--collect-data", "unidrive",
        "--copy-metadata", "keyring", "--copy-metadata", "google-api-python-client",
        "--collect-submodules", "uvicorn", "--collect-submodules", "keyring.backends",
        "--add-data", f"{doc}{os.pathsep}googleapiclient/discovery_cache/documents",
        str(ENTRY),
    ]
    subprocess.run(cmd, check=True, cwd=ROOT)
    shutil.move(str(tmp / "unidrive-server"), str(OUT))
    # The Google library ships descriptions of ~600 APIs (about 110 MB); UniDrive only uses Drive.
    for docs in OUT.glob("**/discovery_cache/documents"):
        for f in docs.glob("*.json"):
            if f.name != "drive.v3.json":
                f.unlink()
    exe = OUT / ("unidrive-server.exe" if os.name == "nt" else "unidrive-server")
    if not exe.is_file():
        print("Build finished but the engine program is missing.", file=sys.stderr)
        return 1
    print(f"Engine built: {exe}")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
