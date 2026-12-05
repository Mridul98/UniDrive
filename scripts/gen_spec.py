"""Generate the golden test vectors every UniDrive engine must reproduce (see spec/FORMATS.md).

    python scripts/gen_spec.py            # write spec/vectors/*.json
    python scripts/gen_spec.py --check    # fail if the committed files are out of date (CI)

Each vector is built from fixed inputs with the plain crypto primitives, then checked against
the real Python engine (decrypting/parsing it with the production code). So a vector is only
written if the Python engine agrees with it, and a change to the engine's formats shows up
as a diff here. Other engines (the Kotlin one) must read every vector and, where the format
is deterministic, produce identical bytes.

The test keys below are public and for tests only. Never use them for real data.
"""

from __future__ import annotations

import argparse
import base64
import hashlib
import io
import json
import sys
import unicodedata
from pathlib import Path

from cryptography.hazmat.primitives import hashes
from cryptography.hazmat.primitives.asymmetric.x25519 import X25519PrivateKey, X25519PublicKey
from cryptography.hazmat.primitives.ciphers.aead import AESGCM
from cryptography.hazmat.primitives.kdf.hkdf import HKDF
from cryptography.hazmat.primitives.kdf.scrypt import Scrypt
from cryptography.hazmat.primitives.serialization import Encoding, PublicFormat

ROOT = Path(__file__).resolve().parent.parent
sys.path.insert(0, str(ROOT / "src"))

from unidrive import crypto, devicepair, keyslot, manifest, secrets  # noqa: E402

OUT = ROOT / "spec" / "vectors"
SEGMENT = crypto.SEGMENT
TAG = crypto.TAG

MASTER = bytes(range(32))                                    # test master key
KEY_TEXT = base64.urlsafe_b64encode(MASTER).decode("ascii")  # the Fernet-style key text


def hx(b: bytes) -> str:
    return b.hex()


def pattern(n: int) -> bytes:
    """Deterministic plaintext: byte i is i mod 251."""
    return bytes(i % 251 for i in range(n))


def hkdf(master: bytes, salt: bytes | None, info: bytes) -> bytes:
    return HKDF(algorithm=hashes.SHA256(), length=32, salt=salt, info=info).derive(master)


def seal_piece(plain: bytes, salt: bytes, prefix: bytes) -> bytes:
    """A piece, built straight from the format description in spec/FORMATS.md."""
    header = b"UDE1" + salt + prefix
    aead = AESGCM(hkdf(MASTER, salt, b"unidrive piece v1"))
    n = max(1, -(-len(plain) // SEGMENT))
    out = bytearray(header)
    for i in range(n):
        last = i == n - 1
        nonce = prefix + i.to_bytes(4, "big") + (b"\x01" if last else b"\x00")
        out += aead.encrypt(nonce, plain[i * SEGMENT:(i + 1) * SEGMENT], header)
    return bytes(out)


def open_piece(blob: bytes) -> bytes:
    """Decrypt with the production code, to prove the vector is what the engine accepts."""
    out = io.BytesIO()
    w = crypto.DecryptingWriter(out, MASTER)
    for i in range(0, len(blob), 4096):
        w.write(blob[i:i + 4096])
    w.finish()
    return out.getvalue()


# ---------------------------------------------------------------------------------------------

def piece_vectors() -> dict:
    cases = []
    for name, length in [("empty", 0), ("short", 11), ("one_segment", SEGMENT),
                         ("two_segments", SEGMENT + 1)]:
        salt = bytes((7 * i + length) % 256 for i in range(16))
        prefix = bytes((3 * i + 1) % 256 for i in range(7))
        plain = pattern(length)
        blob = seal_piece(plain, salt, prefix)
        assert open_piece(blob) == plain, name
        assert len(blob) == crypto.ciphertext_size(length), name
        case = {"name": name, "plaintext_length": length, "salt": hx(salt),
                "nonce_prefix": hx(prefix), "ciphertext_size": len(blob),
                "ciphertext_sha256": hashlib.sha256(blob).hexdigest()}
        if len(blob) <= 4096:       # small ones are stored whole, big ones by hash
            case["ciphertext"] = hx(blob)
        cases.append(case)
    return {
        "description": "Piece format. Plaintext byte i is (i mod 251). The key is "
                       "HKDF-SHA256(master, salt, 'unidrive piece v1').",
        "master_key": hx(MASTER), "master_key_text": KEY_TEXT, "segment": SEGMENT, "tag": TAG,
        "cases": cases,
    }


def text_vectors() -> dict:
    cases = []
    for i, text in enumerate(["", "report.pdf", '{"path":"/a/b.txt","size":3,"sha":"00"}',
                              "naïve café — 日本語 🚀"]):
        nonce = bytes((5 * j + i) % 256 for j in range(12))
        ct = AESGCM(hkdf(MASTER, b"", b"unidrive metadata v1")).encrypt(
            nonce, text.encode("utf-8"), None)
        value = "ude1:" + base64.urlsafe_b64encode(nonce + ct).decode("ascii")
        assert crypto.decrypt_text(MASTER, value) == text
        cases.append({"plaintext": text, "nonce": hx(nonce), "value": value})
    return {"description": "Encrypted metadata text. Key = HKDF-SHA256(master, empty salt, "
                           "'unidrive metadata v1'); no associated data.",
            "master_key": hx(MASTER), "cases": cases}


def keyslot_vectors() -> dict:
    kfp = manifest.key_fingerprint(MASTER)
    cases = []
    for name, passphrase, typed, n in [
        ("plain_2^16", "correct horse battery staple", "correct horse battery staple", 2 ** 16),
        ("default_2^18", "tr0ub4dor and three more words", "tr0ub4dor and three more words",
         2 ** 18),
        # Typed text is normalised (NFKC) and trimmed first: both spellings give the same slot.
        ("normalised_2^16", "ｆｕｌｌｗｉｄｔｈ passphrase ok", "  fullwidth passphrase ok ", 2 ** 16),
    ]:
        salt = bytes((11 * i + n % 251) % 256 for i in range(16))
        nonce = bytes((13 * i + 2) % 256 for i in range(12))
        norm = unicodedata.normalize("NFKC", passphrase).strip()
        wrap = Scrypt(salt=salt, length=32, n=n, r=8, p=1).derive(norm.encode("utf-8"))
        aad = f"unidrive keyslot v1|{kfp}|scrypt|{n}|8|1".encode("ascii")
        sealed = AESGCM(wrap).encrypt(nonce, KEY_TEXT.encode("ascii"), aad)
        raw = json.dumps({"v": 1, "kdf": "scrypt", "n": n, "r": 8, "p": 1, "kfp": kfp,
                          "salt": base64.b64encode(salt).decode("ascii"),
                          "nonce": base64.b64encode(nonce).decode("ascii"),
                          "ct": base64.b64encode(sealed).decode("ascii")},
                         separators=(",", ":")).encode("utf-8")
        # The engine normalises what the person typed (keyslot._norm) before opening a slot.
        assert keyslot._norm(passphrase) == keyslot._norm(typed) == norm, name
        assert keyslot.open_slot(raw, norm) == KEY_TEXT, name
        assert keyslot.open_slot(raw, "not the right passphrase") is None
        cases.append({"name": name, "passphrase": passphrase, "also_opens_with": typed,
                      "slot": raw.decode("utf-8")})
    return {"description": "Key slots. scrypt(r=8,p=1) over the NFKC-normalised, stripped "
                           "passphrase, then AES-256-GCM. Only N of 2^16, 2^17, 2^18 are "
                           "accepted. The slot opens to the key text; kfp must match its "
                           "fingerprint.",
            "key_text": KEY_TEXT, "key_fingerprint": kfp, "cases": cases}


def code_vectors() -> dict:
    raw = MASTER
    ud1 = "UD1-" + secrets._group(raw)
    client = ("1234567890-abc.apps.googleusercontent.com", "GOCSPX-test-secret")
    body = raw + json.dumps({"i": client[0], "s": client[1]}, separators=(",", ":")).encode()
    ud2 = "UD2-" + secrets._group(body + hashlib.sha256(body).digest()[:4])
    p1, p2 = secrets.parse_pairing(ud1), secrets.parse_pairing(ud2)
    assert p1.key == KEY_TEXT and p1.client_id is None
    assert (p2.key, p2.client_id, p2.client_secret) == (KEY_TEXT, *client)
    assert secrets.parse_pairing(ud1.lower().replace("-", "- ")).key == KEY_TEXT
    return {"description": "Pairing codes: base32 (no padding) in groups of 4 joined by '-'. "
                           "UD1 = 32 key bytes. UD2 = key + compact JSON {i,s} + the first 4 "
                           "bytes of SHA-256 of that body. Parsing ignores case and any "
                           "whitespace; the prefix keeps its dash.",
            "key_text": KEY_TEXT, "ud1": ud1, "ud2": ud2, "client_id": client[0],
            "client_secret": client[1],
            "key_fingerprint": manifest.key_fingerprint(MASTER),
            "fingerprint_rule": "sha256(b'unidrive key fingerprint v1' + master).hex()[:16]"}


def manifest_vectors() -> dict:
    kfp = manifest.key_fingerprint(MASTER)
    body = {"v": 1,
            "accounts": [{"kind": "gdrive", "external_id": "alice@example.com",
                          "label": "alice@example.com", "updated": 1700000000.5,
                          "removed": False,
                          "creds": json.dumps({"token": "ya29.t", "refresh_token": "1//r",
                                               "client_id": "cid", "client_secret": "cs",
                                               "scopes": ["https://www.googleapis.com/auth/"
                                                          "drive.file"]},
                                              separators=(",", ":")),
                          "folder_id": "folderAAA"},
                         {"kind": "gdrive", "external_id": "gone@example.com", "label": "",
                          "updated": 1700000100.0, "removed": True}],
            "devices": [{"id": "d" * 32, "name": "Work laptop", "platform": "darwin",
                         "added_at": 1699990000.0, "last_seen": 1700000200.0,
                         "updated": 1700000200.0, "removed": False}]}
    plain = json.dumps(body, separators=(",", ":")).encode("utf-8")
    salt, prefix = bytes(range(100, 116)), bytes(range(200, 207))
    blob = seal_piece(plain, salt, prefix)
    assert open_piece(blob) == plain
    return {"description": "Pool manifest: this JSON, encrypted as a piece, stored with "
                           "properties ud_kind=manifest, ud_enc=1, ud_kfp=<fingerprint>.",
            "properties": {"ud_kind": "manifest", "ud_enc": "1", "ud_kfp": kfp},
            "plaintext_json": plain.decode("utf-8"), "ciphertext": hx(blob)}


def device_pairing_vectors() -> dict:
    new_priv = X25519PrivateKey.from_private_bytes(bytes(range(1, 33)))
    eph_priv = X25519PrivateKey.from_private_bytes(bytes(range(33, 65)))

    def pub(k: X25519PrivateKey) -> bytes:
        return k.public_key().public_bytes(Encoding.Raw, PublicFormat.Raw)

    rid = "0123456789abcdef0123456789abcdef"
    code = "UD1-" + secrets._group(MASTER)
    nonce = bytes(range(50, 62))
    shared = eph_priv.exchange(X25519PublicKey.from_public_bytes(pub(new_priv)))
    assert shared == new_priv.exchange(X25519PublicKey.from_public_bytes(pub(eph_priv)))
    key = devicepair._derive(shared, rid)
    assert key == hkdf(shared, None, b"unidrive device pairing v1" + rid.encode())
    sealed = AESGCM(key).encrypt(nonce, code.encode("utf-8"), rid.encode("ascii"))
    return {"description": "Device pairing response. Key = HKDF-SHA256(X25519 shared secret, "
                           "no salt, 'unidrive device pairing v1' + request id); AES-256-GCM "
                           "with the request id as associated data; the plaintext is a "
                           "pairing code. 'verification_code' is shown on both screens.",
            "request_id": rid, "new_computer_private": hx(bytes(range(1, 33))),
            "new_computer_public": hx(pub(new_priv)),
            "approver_ephemeral_private": hx(bytes(range(33, 65))),
            "approver_ephemeral_public": hx(pub(eph_priv)),
            "shared_secret": hx(shared), "derived_key": hx(key), "nonce": hx(nonce),
            "plaintext_code": code, "ciphertext": hx(sealed),
            "verification_code": devicepair.verification_code(pub(new_priv)),
            "verification_rule": "base32(sha256(b'unidrive pairing code v1' + public)[:5]) "
                                 "shown as XXXX-XXXX"}


FILES = {
    "piece.json": piece_vectors,
    "text.json": text_vectors,
    "keyslot.json": keyslot_vectors,
    "codes.json": code_vectors,
    "manifest.json": manifest_vectors,
    "device_pairing.json": device_pairing_vectors,
}


def main() -> int:
    ap = argparse.ArgumentParser()
    ap.add_argument("--check", action="store_true", help="fail if committed files differ")
    args = ap.parse_args()
    stale = []
    for name, build in FILES.items():
        text = json.dumps(build(), indent=2, ensure_ascii=False) + "\n"
        path = OUT / name
        if args.check:
            if not path.exists() or path.read_text(encoding="utf-8") != text:
                stale.append(name)
        else:
            OUT.mkdir(parents=True, exist_ok=True)
            path.write_text(text, encoding="utf-8")
            print(f"wrote {path.relative_to(ROOT)}")
    if stale:
        print("spec/vectors are out of date: " + ", ".join(stale) +
              "\nRun: python scripts/gen_spec.py", file=sys.stderr)
        return 1
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
