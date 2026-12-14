# OpenFLE value format 1

This document describes how OpenFLE stores an encrypted field value, so that other languages can read and write
it. The layout of format 1 is frozen from release 1.0.0 on. New algorithm codes can be added; release 1.2.0 adds
`0x02` for queryable fields. A change to the layout gets a new version number, and every later version still reads
format 1.

## Algorithm

XAES-256-GCM as specified at <https://c2sp.org/XAES-256-GCM>: a 256-bit key, a random 192-bit nonce and a
128-bit tag. For key `K` and nonce `N`:

1. `L = AES-256_K(0^128)`
2. `K1 = L << 1`; if the most significant bit of `L` is set, also `K1 = K1 XOR 0x00…0087`
3. `M1 = 00 01 58 00 ‖ N[0..12)` and `M2 = 00 02 58 00 ‖ N[0..12)`
4. `Kx = AES-256_K(M1 XOR K1) ‖ AES-256_K(M2 XOR K1)`
5. `Nx = N[12..24)`
6. the result is AES-256-GCM with key `Kx` and nonce `Nx`

Each data key can encrypt about 2^80 values before nonce collisions become a concern (risk 2^-32).

## Algorithm 0x02

Algorithm `0x02` (XAES-256-GCM with a synthetic nonce, from release 1.2.0) is used for fields marked
`queryable = true`. It derives the nonce from the value instead of choosing it at random, so the same value in the
same field under the same data key always gives the same bytes. For data key `K`, header `H` (21 bytes, with
algorithm `0x02`), field name `F` and plaintext `P`:

1. `AAD = H ‖ F`, as for algorithm `0x01`
2. the nonce key `Kn` comes from the same key derivation XAES uses for its GCM key (NIST SP 800-108r1 in counter
   mode with CMAC-AES-256 under `K`, step 1 to 4 above), with label `0x44` ("D") and the fixed 12-byte context
   `OpenFLE-DET1`: `M1 = 00 01 44 00 ‖ "OpenFLE-DET1"`, `M2 = 00 02 44 00 ‖ "OpenFLE-DET1"`,
   `Kn = AES-256_K(M1 XOR K1) ‖ AES-256_K(M2 XOR K1)`
3. the nonce `N` is the first 24 bytes of `HMAC-SHA-256(Kn, be32(len(AAD)) ‖ AAD ‖ P)`, where `be32` is a 32-bit
   big-endian length
4. the ciphertext is XAES-256-GCM under `K` with nonce `N`, exactly as for algorithm `0x01`

The value is stored in the layout below with algorithm byte `0x02`. Reading is the same for both algorithms: the
nonce is part of the value and is not computed again. Two different values get the same nonce only if the first
192 bits of the HMAC collide; for `q` distinct values per data key and field the probability is at most
`q² / 2^193`.

A data key is used with one algorithm only. Queryable fields have their own data keys, in the key scope of the
annotation plus `/det` (for example `default/det`). Key scopes in annotations cannot contain `/`.

The construction is built from standard parts and has had no external review.

## Layout

An encrypted value is stored as BSON binary with subtype `0x80` (user defined). Its bytes are:

| Offset | Length | Content |
|---|---|---|
| 0 | 2 | marker `0x46 0x4C` ("FL") |
| 2 | 1 | format version `0x01` |
| 3 | 1 | algorithm: `0x01` = XAES-256-GCM, `0x02` = XAES-256-GCM with a synthetic nonce |
| 4 | 1 | value type: `0x01` = UTF-8 text, `0x02` = bytes |
| 5 | 16 | id of the data key (UUID, big endian) |
| 21 | 24 | nonce |
| 45 | n + 16 | ciphertext followed by the tag |

A value is 61 bytes longer than its plaintext; the shortest valid value is 61 bytes.

<p align="center">
  <picture>
    <source media="(prefers-reduced-motion: reduce) and (prefers-color-scheme: dark)" srcset="images/format-1-dark.png">
    <source media="(prefers-reduced-motion: reduce)" srcset="images/format-1-light.png">
    <img src="images/format-1.gif" alt="Animation: the 76 bytes that store &quot;ada@example.com&quot;: a 5-byte header (marker 46 4C, version 01, algorithm 01 for XAES-256-GCM, value type 01 for UTF-8 text), the 16-byte id of the data key, a 24-byte nonce, 15 bytes of ciphertext and a 16-byte tag. The associated data is bytes 0 to 20 plus the field name customer.email; the tag covers the ciphertext and the associated data." width="800">
  </picture>
</p>

## Associated data

The associated data is the 21 header bytes (offsets 0 to 20) followed by the field name in UTF-8. The field name
is the `value` of `@EncryptedField`, never derived from class or property names. As the header has a fixed length,
the concatenation is unambiguous. Changing version, algorithm, value type or key id, or copying the value into a
field with another name, makes decryption fail.

Field names and key scopes use 1 to 128 (field names) or 1 to 64 (key scopes) characters from
`A-Z a-z 0-9 . _ -`.

## Reading

A reader must reject, without trying to decrypt:

- values shorter than 61 bytes,
- a marker other than `46 4C`,
- an unknown version, algorithm or value type,
- a value type that does not match the type of the field.

A failed tag check must not reveal whether the key, the field name or the value was wrong.

Text is UTF-8. A writer must refuse text that cannot be encoded without loss (lone surrogates) instead of
replacing characters.

## Data keys

Data keys are 32 random bytes, one active key per key scope. They are stored wrapped, never in the clear. OpenFLE's
own key encryptor wraps them with XAES-256-GCM under a 256-bit master key: nonce (24) ‖ encrypted key (32) ‖
tag (16), 72 bytes in all. The associated data for wrapping is `46 4C 4B 01` ("FLK" and version 1) ‖ the key id
(16 bytes, big endian) ‖ the key scope in UTF-8, so a wrapped key cannot be moved to another id or scope. The
wrapping and the documents in `openfle_keys` are frozen from release 1.0.0 on, like format 1. A key management
service stores its own result instead; OpenBao Transit stores its ciphertext (`vault:v<version>:...`) as ASCII
bytes, with the same associated data.

## Test vectors

[`vectors/format-1.json`](../vectors/format-1.json) holds six values with fixed data keys and nonces: text, empty
text, text with characters outside the Basic Multilingual Plane, bytes, and text and bytes in a second key scope.
All binary fields are hex. [`vectors/queryable-1.json`](../vectors/queryable-1.json) holds five values of
algorithm `0x02`, each with its nonce key `Kn` and nonce: text, bytes, empty text, empty bytes, and a field name
with several dots and text outside the Basic Multilingual Plane.
[`scripts/verify-vectors.py`](../scripts/verify-vectors.py) is a second implementation in Python (package
`cryptography`) that checks both files:

```
python3 scripts/verify-vectors.py
format-1.json: 6 vectors OK
queryable-1.json: 5 vectors OK
```

The script prints one line per vector before each summary line.
