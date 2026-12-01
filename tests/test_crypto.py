import io
import os

import pytest

from unidrive import crypto
from unidrive.config import Settings
from unidrive.engine import UnifiedDrive
from unidrive.errors import IntegrityError

KEY = os.urandom(32)


def roundtrip(data: bytes, chunk: int = 65536) -> bytes:
    r = crypto.EncryptingReader(io.BytesIO(data), len(data), KEY)
    ct = r.read()
    assert len(ct) == r.size == crypto.ciphertext_size(len(data))
    out = io.BytesIO()
    w = crypto.DecryptingWriter(out, KEY)
    for i in range(0, len(ct), chunk):
        w.write(ct[i:i + chunk])
    w.finish()
    return out.getvalue()


@pytest.mark.parametrize("n", [0, 1, crypto.SEGMENT - 1, crypto.SEGMENT, crypto.SEGMENT + 1,
                               3 * crypto.SEGMENT + 7])
def test_roundtrip_sizes(n):
    data = os.urandom(n)
    assert roundtrip(data) == data


def test_seek_rereads_identical_bytes():
    data = os.urandom(2 * crypto.SEGMENT + 100)
    r = crypto.EncryptingReader(io.BytesIO(data), len(data), KEY)
    first = r.read()
    r.seek(crypto.HEADER + crypto.SEGMENT + 5)
    assert r.read(1000) == first[crypto.HEADER + crypto.SEGMENT + 5:][:1000]
    r.seek(0, os.SEEK_END)
    assert r.tell() == len(first)


def _ct(data):
    return crypto.EncryptingReader(io.BytesIO(data), len(data), KEY).read()


@pytest.mark.parametrize("tamper", [
    lambda ct: ct[:-1],                                      # truncated
    lambda ct: ct[:crypto.HEADER + crypto.SEGMENT + crypto.TAG],  # last segment dropped
    lambda ct: ct[:50] + bytes([ct[50] ^ 1]) + ct[51:],      # bit flip
])
def test_tampering_detected(tamper):
    ct = tamper(_ct(os.urandom(crypto.SEGMENT + 10)))
    w = crypto.DecryptingWriter(io.BytesIO(), KEY)
    with pytest.raises(IntegrityError):
        w.write(ct)
        w.finish()


def test_wrong_key_rejected():
    w = crypto.DecryptingWriter(io.BytesIO(), os.urandom(32))
    with pytest.raises(IntegrityError):
        w.write(_ct(b"secret"))
        w.finish()


def test_text_roundtrip_and_legacy_passthrough():
    enc = crypto.encrypt_text(KEY, '{"path": "/a"}')
    assert "/a" not in enc and crypto.decrypt_text(KEY, enc) == '{"path": "/a"}'
    assert crypto.decrypt_text(KEY, '{"plain": 1}') == '{"plain": 1}'


def test_drive_owner_sees_no_content_or_names(tmp_path):
    d = UnifiedDrive(Settings(home=tmp_path / "h", reserve_bytes=0, max_upload_bytes=10 ** 7))
    acct = d.accounts.add_local("member", 10 ** 6)
    secret = b"TOP-SECRET-CONTENT " * 100
    d.mkdir("/Payroll")
    d.put("/Payroll/salaries-2026.txt", io.BytesIO(secret), len(secret))
    stored = b"".join(p.read_bytes()
                      for p in (d.settings.local_drives_dir / acct.external_id).iterdir())
    assert b"TOP-SECRET" not in stored and b"salaries" not in stored and b"Payroll" not in stored
    out = io.BytesIO()
    d.get("/Payroll/salaries-2026.txt", out)
    assert out.getvalue() == secret
