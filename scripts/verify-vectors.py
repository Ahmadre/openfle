#!/usr/bin/env python3
# Copyright (c) 2026 - Rebar Ahmad
# SPDX-License-Identifier: MIT
"""Checks vectors/format-1.json and vectors/queryable-1.json with a second, independent implementation.

XAES-256-GCM is built here from AES-256 (ECB, single blocks) and AES-256-GCM of the
Python package `cryptography`, following https://c2sp.org/XAES-256-GCM, and format 1
follows docs/format-1.md. For algorithm 0x02 (queryable fields) the nonce key and the
synthetic nonce are computed here as well, with HMAC-SHA-256 of `cryptography`.
Nothing is shared with the Java code.

Usage: python3 scripts/verify-vectors.py [path/to/vectors.json ...]
"""

import json
import sys
import uuid
from pathlib import Path

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives import hashes, hmac
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

MARKER = b"FL"
VERSION = 0x01
ALGORITHM_XAES_256_GCM = 0x01
ALGORITHM_XAES_256_GCM_DET = 0x02
NONCE_CONTEXT = b"OpenFLE-DET1"
TYPES = {"string": 0x01, "bytes": 0x02}
HEADER_BYTES = 21
NONCE_BYTES = 24
TAG_BYTES = 16


def aes_block(key: bytes, block: bytes) -> bytes:
    """The AES block cipher on exactly one 16-byte block, for the CMAC key derivation. ECB is how the
    library exposes a single block; no message is encrypted this way."""
    encryptor = Cipher(algorithms.AES(key), modes.ECB()).encryptor()
    return encryptor.update(block) + encryptor.finalize()


def kdf(key: bytes, label: bytes, context: bytes) -> bytes:
    """NIST SP 800-108r1 counter KDF on CMAC-AES-256, two blocks, one-block messages (as in XAES-256-GCM)."""
    l_block = int.from_bytes(aes_block(key, bytes(16)), "big")
    k1 = (l_block << 1) & ((1 << 128) - 1)
    if l_block >> 127:
        k1 ^= 0x87
    k1_bytes = k1.to_bytes(16, "big")
    m1 = b"\x00\x01" + label + b"\x00" + context
    m2 = b"\x00\x02" + label + b"\x00" + context
    return aes_block(key, bytes(a ^ b for a, b in zip(m1, k1_bytes))) + aes_block(
        key, bytes(a ^ b for a, b in zip(m2, k1_bytes))
    )


def xaes_derive(key: bytes, nonce: bytes) -> tuple[bytes, bytes]:
    """Returns (Kx, Nx) for a 32-byte key and a 24-byte nonce."""
    if len(key) != 32 or len(nonce) != NONCE_BYTES:
        raise ValueError("XAES-256-GCM needs a 32-byte key and a 24-byte nonce")
    return kdf(key, b"X", nonce[:12]), nonce[12:]


def nonce_key(key: bytes) -> bytes:
    """Kn of algorithm 0x02: the same KDF with label D and context OpenFLE-DET1."""
    return kdf(key, b"D", NONCE_CONTEXT)


def synthetic_nonce(key: bytes, aad: bytes, plaintext: bytes) -> bytes:
    """First 24 bytes of HMAC-SHA-256(Kn, be32(len(aad)) || aad || plaintext)."""
    mac = hmac.HMAC(nonce_key(key), hashes.SHA256())
    mac.update(len(aad).to_bytes(4, "big") + aad + plaintext)
    return mac.finalize()[:NONCE_BYTES]


def xaes_seal(key: bytes, nonce: bytes, plaintext: bytes, aad: bytes) -> bytes:
    kx, nx = xaes_derive(key, nonce)
    return AESGCM(kx).encrypt(nx, plaintext, aad)


def xaes_open(key: bytes, nonce: bytes, ciphertext: bytes, aad: bytes) -> bytes:
    kx, nx = xaes_derive(key, nonce)
    return AESGCM(kx).decrypt(nx, ciphertext, aad)


def self_test() -> None:
    """The two vectors of the XAES-256-GCM specification."""
    nonce = b"ABCDEFGHIJKLMNOPQRSTUVWX"
    message = b"XAES-256-GCM"
    cases = [
        (bytes([1]) * 32, b"", "ce546ef63c9cc60765923609b33a9a1974e96e52daf2fcf7075e2271"),
        (bytes([3]) * 32, b"c2sp.org/XAES-256-GCM", "986ec1832593df5443a179437fd083bf3fdb41abd740a21f71eb769d"),
    ]
    for key, aad, expected in cases:
        if xaes_seal(key, nonce, message, aad).hex() != expected:
            raise SystemExit("XAES-256-GCM self-test failed")


def header(value_type: str, key_id: uuid.UUID, algorithm: int = ALGORITHM_XAES_256_GCM) -> bytes:
    return MARKER + bytes([VERSION, algorithm, TYPES[value_type]]) + key_id.bytes


def check(vector: dict, algorithm: int) -> None:
    key = bytes.fromhex(vector["dataKey"])
    key_id = uuid.UUID(vector["dataKeyId"])
    nonce = bytes.fromhex(vector["nonce"])
    plaintext = bytes.fromhex(vector["plaintext"])
    value = bytes.fromhex(vector["value"])
    head = header(vector["type"], key_id, algorithm)
    aad = head + vector["fieldName"].encode("utf-8")
    if algorithm == ALGORITHM_XAES_256_GCM_DET:
        if nonce_key(key) != bytes.fromhex(vector["nonceKey"]):
            raise AssertionError("nonce key does not match")
        if synthetic_nonce(key, aad, plaintext) != nonce:
            raise AssertionError("synthetic nonce does not match")

    expected = head + nonce + xaes_seal(key, nonce, plaintext, aad)
    if expected != value:
        raise AssertionError("encrypting does not give the expected value")
    if len(value) != len(plaintext) + 61:
        raise AssertionError("value is not 61 bytes longer than its plaintext")

    stored_head, stored_nonce = value[:HEADER_BYTES], value[HEADER_BYTES : HEADER_BYTES + NONCE_BYTES]
    if stored_head != head:
        raise AssertionError("header does not match")
    opened = xaes_open(key, stored_nonce, value[HEADER_BYTES + NONCE_BYTES :], aad)
    if opened != plaintext:
        raise AssertionError("decrypting does not give the plaintext")

    try:
        xaes_open(key, stored_nonce, value[HEADER_BYTES + NONCE_BYTES :], head + b"other.field")
    except InvalidTag:
        pass
    else:
        raise AssertionError("value decrypts under another field name")


def main() -> None:
    folder = Path(__file__).resolve().parent.parent / "vectors"
    paths = [Path(a) for a in sys.argv[1:]] or [folder / "format-1.json", folder / "queryable-1.json"]
    self_test()
    for path in paths:
        content = json.loads(path.read_text(encoding="utf-8"))
        algorithm = content.get("algorithm", ALGORITHM_XAES_256_GCM)
        if algorithm not in (ALGORITHM_XAES_256_GCM, ALGORITHM_XAES_256_GCM_DET):
            raise SystemExit(f"{path.name}: unknown algorithm {algorithm}")
        vectors = content["vectors"]
        for index, vector in enumerate(vectors):
            try:
                check(vector, algorithm)
            except (AssertionError, InvalidTag, ValueError, KeyError) as error:
                raise SystemExit(f"{path.name}, vector {index} ({vector.get('comment', '')}): {error}") from None
            print(f"{path.name}, vector {index} ({vector.get('comment', '')}): ok")
        print(f"{path.name}: {len(vectors)} vectors OK")


if __name__ == "__main__":
    main()
