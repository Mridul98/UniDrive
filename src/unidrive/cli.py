"""Command-line interface: `unidrive --help`."""

from __future__ import annotations

import logging
import os
import tempfile
import time
import webbrowser
from pathlib import Path

import typer

from .config import load_settings
from .engine import UnifiedDrive
from .errors import UniDriveError

app = typer.Typer(help="One drive on top of many Google Drive accounts.", no_args_is_help=True)
account_app = typer.Typer(help="Connect and manage the drives in the pool.", no_args_is_help=True)
app.add_typer(account_app, name="account")


def _drive(pool_manifest: bool = True) -> UnifiedDrive:
    # pool_manifest: share the account list between this person's own computers.
    return UnifiedDrive(load_settings(), pool_manifest=pool_manifest)


def _fmt(n: float | None) -> str:
    if n is None:
        return "unlimited"
    for unit in ("B", "KB", "MB", "GB", "TB"):
        if abs(n) < 1024 or unit == "TB":
            return f"{n:.0f} {unit}" if unit == "B" else f"{n:.1f} {unit}"
        n /= 1024
    return str(n)


def _run(fn):
    try:
        return fn()
    except UniDriveError as exc:
        typer.secho(f"Error: {exc}", fg=typer.colors.RED, err=True)
        raise typer.Exit(1)
    except Exception as exc:
        # Show Google API / sign-in failures as one readable line instead of a stack trace.
        from .backends.gdrive import describe_error
        msg = describe_error(exc)
        if msg is None:
            raise
        typer.secho(f"Error: {msg}", fg=typer.colors.RED, err=True)
        raise typer.Exit(1)


# ---------------------------------------------------------------- accounts
@account_app.command("add-google")
def add_google():
    """Sign in to a Google account and add its Drive to the pool (re-run to reconnect)."""
    d = _drive()
    acct = _run(lambda: d.accounts.add_google())
    typer.secho(f"Connected {acct.label} (id {acct.id})", fg=typer.colors.GREEN)
    r = _run(lambda: d.restore_detached(acct.id, progress=typer.echo))
    if r["restored"]:
        typer.secho(f"Restored {r['restored']} file(s) from when it was disconnected.",
                    fg=typer.colors.GREEN)
    _report_sync(_run(lambda: d.sync(progress=typer.echo)))


@account_app.command("set-client")
def set_client(file: Path = typer.Argument(..., exists=True, dir_okay=False, readable=True)):
    """Install the Google OAuth client file (Desktop app JSON from Google Cloud)."""
    _run(lambda: _drive().accounts.set_client_secret(file.read_bytes()))
    typer.secho("Google sign-in is set up. Now run: unidrive account add-google",
                fg=typer.colors.GREEN)


@account_app.command("add-local")
def add_local(label: str, capacity_mb: int = typer.Option(100, min=1)):
    """Add a simulated drive (a local folder with a size limit) for demos."""
    acct = _run(lambda: _drive().accounts.add_local(label, capacity_mb * 1024 * 1024))
    typer.secho(f"Added simulated drive {acct.label} ({capacity_mb} MB)", fg=typer.colors.GREEN)


@account_app.command("list")
def list_accounts():
    """Show connected drives and their free space."""
    u = _run(lambda: _drive().usage())
    if not u["drives"]:
        typer.echo("No drives connected. Run: unidrive account add-google")
        return
    for d in u["drives"]:
        state = "" if d["enabled"] else " [paused]"
        state += "" if d["status"] == "ok" else f" [{d['message']}]"
        typer.echo(f"{d['id']}  {d['label']:<36} {d['kind']:<7} "
                   f"used {_fmt(d['used'])} / {_fmt(d['total'])}, "
                   f"UniDrive data {_fmt(d['unidrive_bytes'])}{state}")


@account_app.command("drain")
def drain(account: str):
    """Optional: move every file off ACCOUNT onto the other drives before disconnecting."""
    d = _drive()
    n = _run(lambda: d.drain(account, progress=typer.echo))
    typer.secho(f"Moved {n} file(s). '{account}' is paused; remove it with "
                f"`unidrive account remove {account}`.", fg=typer.colors.GREEN)


@account_app.command("remove")
def remove(account: str, yes: bool = typer.Option(False, "--yes", "-y", help="Don't ask.")):
    """Disconnect a drive. Its files stay in that account; reconnecting restores them."""
    d = _drive()
    acct = _run(lambda: d.accounts.get(account))
    info = next((x for x in d.usage()["drives"] if x["id"] == acct.id), {})
    if info.get("only_here"):
        typer.echo(f"{info['only_here']} file(s) are only on '{acct.label}'. They'll leave "
                   "UniDrive until you reconnect it (nothing is deleted from the account).")
    if not yes:
        typer.confirm(f"Disconnect '{acct.label}'?", abort=True)
    r = _run(lambda: d.disconnect(acct.id))
    typer.secho(f"Disconnected {r['label']}", fg=typer.colors.GREEN)


# ---------------------------------------------------------------- files
@app.command()
def ls(path: str = typer.Argument("/")):
    """List a folder."""
    for e in _run(lambda: _drive().ls(path)):
        kind = "DIR " if e.is_dir else "    "
        where = "" if e.is_dir else "  [" + ", ".join(" + ".join(c) for c in e.copies) + "]"
        typer.echo(f"{kind}{_fmt(e.size):>10}  {e.name}{where}")


@app.command()
def mkdir(path: str, parents: bool = typer.Option(False, "-p", "--parents")):
    """Create a folder."""
    _run(lambda: _drive().mkdir(path, parents=parents))


@app.command()
def put(local: Path = typer.Argument(..., exists=True, dir_okay=False, readable=True),
        dest: str = typer.Argument(None, help="Destination path (default: /<filename>)"),
        overwrite: bool = typer.Option(False, "--overwrite"),
        to: list[str] = typer.Option(None, "--to", help="Account (email or id) to store a copy "
                                     "on; repeat for several copies. Default: automatic")):
    """Upload a local file."""
    d = _drive()

    def go():
        target = dest or "/" + local.name
        if target.endswith("/"):
            target += local.name
        else:
            try:
                if d.stat(target).is_dir:
                    target = target.rstrip("/") + "/" + local.name
            except UniDriveError:
                pass
        with open(local, "rb") as f:
            return d.put(target, f, os.fstat(f.fileno()).st_size, overwrite=overwrite,
                         targets=to or None)

    e = _run(go)
    typer.secho(f"Uploaded {e.path} ({_fmt(e.size)}) → "
                f"{', '.join(' + '.join(c) for c in e.copies) or 'empty'}",
                fg=typer.colors.GREEN)


@app.command()
def get(path: str, local: Path = typer.Argument(None),
        overwrite: bool = typer.Option(False, "--overwrite")):
    """Download a file (checksums are verified)."""
    d = _drive()
    entry = _run(lambda: d.stat(path))
    target = local or Path(entry.name)
    if target.is_dir():
        target = target / entry.name
    if target.exists() and not overwrite:
        typer.secho(f"Error: {target} exists (use --overwrite)", fg=typer.colors.RED, err=True)
        raise typer.Exit(1)
    # Write to a temp file next to the target; only move into place once verified.
    fd, tmp = tempfile.mkstemp(dir=target.parent or ".", prefix=".unidrive-")
    try:
        with os.fdopen(fd, "wb") as out:
            _run(lambda: d.get(path, out))
        os.replace(tmp, target)
    finally:
        Path(tmp).unlink(missing_ok=True)
    typer.secho(f"Downloaded to {target}", fg=typer.colors.GREEN)


@app.command()
def place(path: str, to: list[str] = typer.Option(..., "--to", help="Account to keep a copy "
                                                  "on; repeat for several copies")):
    """Choose which account(s) hold a file: one full copy on each --to account."""
    e = _run(lambda: _drive().set_locations(path, to, progress=typer.echo))
    typer.secho(f"{e.path} is now stored on: {', '.join(' + '.join(c) for c in e.copies)}",
                fg=typer.colors.GREEN)


@app.command()
def mv(src: str, dst: str):
    """Move or rename a file or folder."""
    _run(lambda: _drive().mv(src, dst))


@app.command()
def rm(path: str, recursive: bool = typer.Option(False, "-r", "--recursive")):
    """Delete a file or folder (permanently, from every drive)."""
    n = _run(lambda: _drive().rm(path, recursive=recursive))
    typer.echo(f"Deleted {n} file(s).")


@app.command()
def usage():
    """Pooled storage and the breakdown by file type."""
    u = _run(lambda: _drive().usage())
    p = u["pool"]
    typer.secho(f"Pool: {_fmt(p['used'])} used of {_fmt(p['total'])}, {_fmt(p['free'])} free",
                bold=True)
    typer.echo(f"UniDrive holds {u['files']} file(s), {_fmt(u['stored_bytes'])}\n")
    for r in u["by_type"]:
        typer.echo(f"  {r['category']:<14} {_fmt(r['bytes']):>10}  ({r['files']} files)")


# ---------------------------------------------------------------- sync
def _report_sync(r: dict) -> None:
    if r.get("skipped"):
        typer.echo(r["skipped"])
        return
    typer.echo(f"Sync: {r['added']} new, {r['removed']} removed, {r['moved']} renamed/moved, "
               f"{r['copies_added']} extra copies.")
    if r["unreachable"]:
        typer.secho("Couldn't read: " + ", ".join(r["unreachable"]) +
                    " (their files were left as they were)", fg=typer.colors.YELLOW)
    if r["suspicious"]:
        typer.secho("Skipped removals for: " + ", ".join(r["suspicious"]) +
                    " (it suddenly looked empty; check that account)", fg=typer.colors.YELLOW)
    if r["unreadable"]:
        typer.secho(f"{r['unreadable']} stored piece(s) can't be decrypted with this computer's "
                    "key. If they were uploaded from another computer, run `unidrive key import`.",
                    fg=typer.colors.RED)


@app.command()
def sync():
    """Pick up changes made from other computers (new, renamed, moved and deleted files)."""
    _report_sync(_run(lambda: _drive().sync(progress=typer.echo)))


key_app = typer.Typer(help="Move the encryption key to another computer.", no_args_is_help=True)
app.add_typer(key_app, name="key")


@key_app.command("export")
def key_export():
    """Print this computer's key so you can import it on another computer."""
    typer.echo(_run(lambda: _drive().pairing_code()))
    typer.secho("Anyone with this code (and access to the drives) can read your files. Store it "
                "in a password manager; never paste it into chats, tickets or email.",
                fg=typer.colors.YELLOW, err=True)


@key_app.command("import")
def key_import(replace: bool = typer.Option(False, "--replace", help=(
        "Replace a different key already stored on this computer."))):
    """Store a key exported from another computer (typed hidden, never put in a command)."""
    value = typer.prompt("Pairing code", hide_input=True)
    d = _drive()
    client = _run(lambda: d.apply_pairing(value, replace=replace))
    typer.secho("Paired." + (" Google sign-in is set up too." if client else
                             " Also run: unidrive account set-client FILE"), fg=typer.colors.GREEN)
    typer.echo("Now run: unidrive account add-google (for each account), then: unidrive sync")


# ---------------------------------------------------------------- maintenance
@app.command()
def rebuild():
    """Recover the file list from the drives (e.g. after losing ~/.unidrive)."""
    r = _run(lambda: _drive().rebuild())
    typer.echo(f"Recovered {r['recovered']} file(s); {r['incomplete']} incomplete/unreadable.")


@app.command()
def gc():
    """Retry cleaning up file pieces whose deletion failed earlier."""
    ok, failed = _run(lambda: _drive().gc())
    typer.echo(f"Cleaned {ok}; {failed} still pending.")


def _free_port() -> int:
    import socket
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return int(s.getsockname()[1])


@app.command()
def serve(port: int = typer.Option(8765, min=0, max=65535, help=(
        "0 picks a free port; the chosen port is printed with the ready line.")),
          open_browser: bool = typer.Option(True, "--open/--no-open"),
          machine: bool = typer.Option(False, "--machine", help=(
              "For a supervising program (e.g. the desktop app): print one "
              "UNIDRIVE_READY {json} line with the url and API token, and never "
              "open a browser.")),
          cors_origin: list[str] = typer.Option(None, "--cors-origin", help=(
              "Origin allowed to call the API from a browser context (repeatable); "
              "used by the desktop app's renderer.")),
          hosted: bool = typer.Option(False, "--hosted", help=(
              "Run as a shared server that people sign in to with Google. Configured with "
              "UNIDRIVE_PUBLIC_URL, UNIDRIVE_ADMIN_EMAILS, UNIDRIVE_GOOGLE_CLIENT_FILE and "
              "UNIDRIVE_MASTER_KEY; listens on 0.0.0.0:$PORT behind the platform's HTTPS."))):
    """Start the web app (this computer only, unless --hosted)."""
    import uvicorn

    from .web.app import build_hosted, create_app

    logging.basicConfig(level=logging.INFO, format="%(levelname)s %(name)s: %(message)s")
    drive = _drive(pool_manifest=not hosted)  # a shared server never shares sign-ins
    drive.cleanup_temp()  # half-finished downloads from an earlier run
    if not hosted:
        import json
        import secrets as pysecrets
        if port == 0:
            port = _free_port()
        token = pysecrets.token_hex(32)
        application = create_app(drive, token=token, cors_origins=tuple(cors_origin or ()))
        url = f"http://127.0.0.1:{port}/"
        if machine:
            typer.echo(f"UNIDRIVE_READY {json.dumps({'url': url, 'token': token})}", err=False)
        else:
            typer.secho(f"UniDrive is running at {url}  (Ctrl+C to stop)", fg=typer.colors.GREEN)
            if open_browser:
                webbrowser.open(url)
        # Loopback only: local mode is a single-user tool.
        _start_auto_sync(drive)
        server = uvicorn.Server(uvicorn.Config(application, host="127.0.0.1", port=port,
                                               log_level="warning", server_header=False))
        application.state.server = server  # lets POST /api/shutdown stop us cleanly
        server.run()
        return

    from . import secrets as keys
    from .config import load_hosted
    if not os.environ.get(keys.ENV_VAR):
        typer.secho(f"Error: set {keys.ENV_VAR} (create one with `unidrive generate-key`).",
                    fg=typer.colors.RED, err=True)
        raise typer.Exit(1)
    config = _run(lambda: load_hosted(drive.settings))
    application = create_app(drive, hosted=_run(lambda: build_hosted(drive, config)))
    _start_auto_sync(drive)
    listen = int(os.environ.get("PORT", "8080"))
    typer.secho(f"UniDrive (hosted) for {config.public_url} listening on port {listen}",
                fg=typer.colors.GREEN)
    # TLS is terminated by the hosting platform's proxy; trust its forwarded headers
    # (only the platform can reach this port).
    uvicorn.run(application, host="0.0.0.0", port=listen, log_level="info",
                server_header=False, proxy_headers=True,
                forwarded_allow_ips=os.environ.get("FORWARDED_ALLOW_IPS", "127.0.0.1"))


@app.command()
def share(port: int = typer.Option(8443, min=1, max=65535, help="Port to listen on."),
          bind: str = typer.Option("0.0.0.0", help=(
              "Address to listen on. The default is every network this computer is on; give "
              "one address (for example a hotspot's) to listen on that network only.")),
          address: list[str] = typer.Option(None, "--address", help=(
              "An extra name or address this computer is reached by (repeatable).")),
          ):
    """Use your files from a phone or tablet on the same network.

    This computer keeps the key and does the work; the other device just opens a web page.
    You sign in on it with a one-time PIN shown here. Stop sharing with Ctrl+C.
    """
    import ipaddress
    import re

    import uvicorn

    from .web import lan as lan_mode
    from .web.app import create_app

    try:
        bind_ip = ipaddress.IPv4Address(bind)
    except ValueError:
        typer.secho("Error: --bind must be an IPv4 address such as 192.168.1.20.",
                    fg=typer.colors.RED, err=True)
        raise typer.Exit(1)
    addresses = lan_mode.local_addresses()
    if not bind_ip.is_unspecified:
        addresses = [str(bind_ip)] if not bind_ip.is_loopback else []
    names = lan_mode.host_names()
    for extra in address or []:
        try:
            addresses.append(str(ipaddress.IPv4Address(extra)))
        except ValueError:
            if not re.fullmatch(r"[A-Za-z0-9.-]{1,253}", extra):
                typer.secho(f"Error: {extra!r} is not a valid name or address.",
                            fg=typer.colors.RED, err=True)
                raise typer.Exit(1)
            names.append(extra.lower())
    addresses = sorted(set(addresses))
    if not addresses:
        typer.secho("Error: this computer isn't on a network. Connect to Wi-Fi (or turn on "
                    "your phone's hotspot) and try again.", fg=typer.colors.RED, err=True)
        raise typer.Exit(1)

    drive = _drive(pool_manifest=True)
    drive.cleanup_temp()
    cert, key, fingerprint = lan_mode.ensure_certificate(drive.settings.home / "lan",
                                                         addresses, names)
    typer.secho("UniDrive is shared on your network. Only share on a network you trust "
                "(your own Wi-Fi or hotspot).", fg=typer.colors.GREEN)
    typer.echo("On the other device, open one of:")
    for a in addresses:
        typer.echo(f"  https://{a}:{port}/")
    typer.echo("The browser will warn that the certificate is not trusted: this computer made "
               "it itself.\nIf the fingerprint it shows matches the one below, continue.")
    typer.echo(f"  Certificate fingerprint (SHA-256): {fingerprint}")

    def show_pin(pin: str) -> None:
        typer.secho(f"\n  PIN for the next device: {lan_mode.format_pin(pin)}",
                    fg=typer.colors.YELLOW, bold=True)
        typer.echo("  (it works once; a new one appears here after a device connects)\n")

    lan = lan_mode.LanAuth(sorted(set(names) | set(addresses)), on_pin=show_pin)
    application = create_app(drive, lan=lan)
    _start_auto_sync(drive)
    server = uvicorn.Server(uvicorn.Config(application, host=str(bind_ip), port=port,
                                           ssl_certfile=str(cert), ssl_keyfile=str(key),
                                           log_level="warning", server_header=False))
    try:
        server.run()
    finally:
        lan.end_all()   # nothing stays signed in once sharing stops


def _start_auto_sync(drive: UnifiedDrive) -> None:
    """Pick up other computers' changes in the background (UNIDRIVE_SYNC_SECONDS, 0 = off)."""
    import threading
    try:
        every = int(os.environ.get("UNIDRIVE_SYNC_SECONDS", "60"))
    except ValueError:
        every = 60
    if every <= 0:
        return
    every = max(every, 15)

    def loop() -> None:
        delay = 2  # first sync shortly after start-up, then on the interval
        while True:
            time.sleep(delay)
            delay = every
            try:
                drive.sync()
            except Exception:
                logging.getLogger("unidrive").warning("Background sync failed", exc_info=True)

    threading.Thread(target=loop, daemon=True, name="unidrive-sync").start()


@app.command("generate-key")
def generate_key():
    """Print a new master key for a hosted server (store it in a secret manager)."""
    from . import secrets as keys
    typer.echo(keys.generate_key())
    typer.secho("Keep this secret and backed up: without it, stored files can't be read.",
                fg=typer.colors.YELLOW, err=True)


if __name__ == "__main__":
    app()
