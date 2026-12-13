#!/usr/bin/env python3
# Copyright (c) 2026 - Rebar Ahmad
# SPDX-License-Identifier: MIT
"""Checks vectors/format-1.json with a second, independent implementation.

XAES-256-GCM is built here from AES-256 (ECB, single blocks) and AES-256-GCM of the
Python package `cryptography`, following https://c2sp.org/XAES-256-GCM, and format 1
follows docs/format-1.md. Nothing is shared with the Java code.

Usage: python3 scripts/verify-vectors.py [path/to/format-1.json]
"""

import json
import sys
import uuid
from pathlib import Path

from cryptography.exceptions import InvalidTag
from cryptography.hazmat.primitives.ciphers import Cipher, algorithms, modes
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

MARKER = b"FL"
VERSION = 0x01
ALGORITHM_XAES_256_GCM = 0x01
TYPES = {"string": 0x01, "bytes": 0x02}
HEADER_BYTES = 21
NONCE_BYTES = 24
TAG_BYTES = 16


def aes_block(key: bytes, block: bytes) -> bytes:
    encryptor = Cipher(algorithms.AES(key), modes.ECB()).encryptor()
    return encryptor.update(block) + encryptor.finalize()


def xaes_derive(key: bytes, nonce: bytes) -> tuple[bytes, bytes]:
    """Returns (Kx, Nx) for a 32-byte key and a 24-byte nonce."""
    if len(key) != 32 or len(nonce) != NONCE_BYTES:
        raise ValueError("XAES-256-GCM needs a 32-byte key and a 24-byte nonce")
    l_block = int.from_bytes(aes_block(key, bytes(16)), "big")
    k1 = (l_block << 1) & ((1 << 128) - 1)
    if l_block >> 127:
        k1 ^= 0x87
    k1_bytes = k1.to_bytes(16, "big")
    m1 = b"\x00\x01X\x00" + nonce[:12]
    m2 = b"\x00\x02X\x00" + nonce[:12]
    kx = aes_block(key, bytes(a ^ b for a, b in zip(m1, k1_bytes))) + aes_block(
        key, bytes(a ^ b for a, b in zip(m2, k1_bytes))
    )
    return kx, nonce[12:]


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


def header(value_type: str, key_id: uuid.UUID) -> bytes:
    return MARKER + bytes([VERSION, ALGORITHM_XAES_256_GCM, TYPES[value_type]]) + key_id.bytes


def check(vector: dict) -> None:
    key = bytes.fromhex(vector["dataKey"])
    key_id = uuid.UUID(vector["dataKeyId"])
    nonce = bytes.fromhex(vector["nonce"])
    plaintext = bytes.fromhex(vector["plaintext"])
    value = bytes.fromhex(vector["value"])
    head = header(vector["type"], key_id)
    aad = head + vector["fieldName"].encode("utf-8")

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
    path = Path(sys.argv[1]) if len(sys.argv) > 1 else Path(__file__).resolve().parent.parent / "vectors" / "format-1.json"
    self_test()
    vectors = json.loads(path.read_text(encoding="utf-8"))["vectors"]
    for index, vector in enumerate(vectors):
        try:
            check(vector)
        except (AssertionError, InvalidTag, ValueError) as error:
            raise SystemExit(f"vector {index} ({vector.get('comment', '')}): {error}") from None
    print(f"{len(vectors)} vectors OK")


if __name__ == "__main__":
    main()
