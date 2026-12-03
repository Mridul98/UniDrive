"""Entry point for the bundled engine (PyInstaller builds this into unidrive-server)."""

from unidrive.cli import app

if __name__ == "__main__":
    app()
