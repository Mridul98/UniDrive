# UniDrive formats shared by every engine

Everything below is written to, or read from, a person's Google Drive, so the Python engine
(desktop) and any other engine (Android/Kotlin) must agree byte for byte. The golden vectors in
`vectors/` are generated from the Python engine by `scripts/gen_spec.py`; CI fails if they drift.

**Rules for changing a format**
1. Change the Python code, update this file, run `python scripts/gen_spec.py`, commit the result.
2. Changes are additive. Never remove or repurpose a field; old engines must ignore unknown fields.
3. Anything incompatible gets a new version number (`v`, `UDE2`, ...). Engines must refuse a newer
   version with a clear "update UniDrive" message instead of guessing.
4. Update the Kotlin engine and its tests in the same release.

Vector files: `piece.json`, `text.json`, `keyslot.json`, `codes.json`, `manifest.json`,
`device_pairing.json`. Each has a `description` and fixed inputs; the test keys are public.

## Keys
- Master key: 32 random bytes. Its text form is URL-safe base64 (a Fernet key), shown to people
  only as a pairing code.
- Key fingerprint: `sha256(b"unidrive key fingerprint v1" + master).hex()[:16]`.

## Encrypted piece (`piece.json`)
`"UDE1" | salt(16) | nonce_prefix(7) | segment*`, segments of up to 1 MiB plaintext, each
AES-256-GCM with a 16-byte tag appended.
- key = HKDF-SHA256(master, salt = salt, info = `unidrive piece v1`, 32 bytes)
- nonce = prefix(7) | segment index (4 bytes, big endian) | last-flag (1 byte, 0x01 on the last)
- associated data = the 27-byte header
- an empty file still has one (empty) segment
- ciphertext size = 27 + length + 16 * max(1, ceil(length / 1 MiB))
- a piece is rejected if any segment fails to authenticate or the final segment is missing

## Encrypted text (`text.json`)
Used for the piece description and other short metadata.
`"ude1:" + base64url(nonce(12) | AES-256-GCM(ciphertext + tag))`, key = HKDF-SHA256(master,
salt = empty, info = `unidrive metadata v1`), no associated data. A value without the prefix is
legacy plain text and is used as is.

## Pieces on the drive
Each piece is one Drive file in the folder `UniDrive storage (managed - do not edit)` (top level
of My Drive; the folder carries appProperties `unidrive=root`). The file name is a random hex id.
Properties: `ud_node`, `ud_copy`, `ud_off`, `ud_len`, `ud_enc="1"` (legacy: `ud_sha`). The
description is encrypted text of JSON `{"path","size","sha","pts"}`; `sha` is the SHA-256 (hex)
of the plaintext piece. A file smaller than free space is one piece at offset 0; otherwise
consecutive byte ranges go to accounts in order of free space. Pieces are put back together
sorted by `ud_off`.

## Key slot (`keyslot.json`)
Lets a new computer open the key with a passphrase. Properties `ud_kind=keyslot`, `ud_kfp`.
JSON `{"v":1,"kdf":"scrypt","n","r":8,"p":1,"kfp","salt","nonce","ct"}` (standard base64, compact
separators, at most 4096 bytes). Typed passphrases are NFKC-normalised and stripped first.
wrap key = scrypt(passphrase UTF-8, salt, n, r=8, p=1, 32 bytes); AES-256-GCM over the key text
with associated data `unidrive keyslot v1|<kfp>|scrypt|<n>|8|1`. Only n of 2^16, 2^17, 2^18
are accepted (2^18 needs about 256 MiB of memory). The opened key must be a valid key whose
fingerprint equals `kfp`. Minimum passphrase length 14 characters.

## Pairing codes (`codes.json`)
base32 without padding, in groups of 4 joined by `-`. `UD1-` + 32 key bytes. `UD2-` + key +
compact JSON `{"i": client_id, "s": client_secret}` + first 4 bytes of SHA-256 of that body.
Parsing ignores case and whitespace.

## Pool manifest (`manifest.json`)
Properties `ud_kind=manifest`, `ud_enc=1`, `ud_kfp`. Body (at most 1 MiB), encrypted as a piece:
`{"v":1,"accounts":[{kind, external_id, label, updated, removed, creds, folder_id | settings}],
"devices":[{id, name, platform, added_at, last_seen, updated, removed}]}`.
`creds` is the Google authorized-user JSON (token, refresh_token, client_id, client_secret,
scopes). Merge rule: newest `updated` wins per account / device; `removed: true` entries are
tombstones. One identical copy is kept on every connected account.

## Device pairing (`device_pairing.json`)
Request (new computer): property `ud_kind=pairreq`, `ud_rid` (32 hex), content `UD`, description
JSON `{"pub": base64url X25519 public key, "name", "ts"}`. Expires after 15 minutes.
Verification code (shown on both screens): base32 of `sha256(b"unidrive pairing code v1" +
pub)[:5]`, displayed `XXXX-XXXX`.
Response (existing computer): `ud_kind=pairresp`, `ud_for=<rid>`, description JSON
`{"epk","n","ct"}` (base64url). key = HKDF-SHA256(X25519(ephemeral private, pub), no salt, info =
`unidrive device pairing v1` + rid); AES-256-GCM with the rid as associated data; plaintext =
a pairing code.

## Not shared
The local catalog (SQLite), Fernet-encrypted token storage on a computer, and the HTTP API are
private to each engine and may differ.
