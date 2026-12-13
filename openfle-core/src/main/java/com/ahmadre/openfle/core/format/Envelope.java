/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.format;

import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * An encrypted value in format 1, stored as BSON binary subtype {@code 0x80}.
 *
 * <pre>
 * offset  length  content
 *      0       2  marker 0x46 0x4C ("FL")
 *      2       1  format version 0x01
 *      3       1  algorithm (0x01 = XAES-256-GCM)
 *      4       1  value type (0x01 = UTF-8 text, 0x02 = bytes)
 *      5      16  data key id (UUID, big endian)
 *     21      24  nonce
 *     45  n + 16  ciphertext and tag
 * </pre>
 *
 * <p>The 21 header bytes are part of the associated data, so a changed header fails authentication. Arrays are copied
 * on the way in and out.
 *
 * @param algorithm encryption algorithm
 * @param type plaintext type
 * @param keyId id of the data key
 * @param nonce 24-byte nonce
 * @param ciphertext ciphertext followed by the 16-byte tag
 */
public record Envelope(Algorithm algorithm, ValueType type, UUID keyId, byte[] nonce, byte[] ciphertext) {

    /** Length of the header (marker, version, algorithm, type, key id). */
    public static final int HEADER_BYTES = 21;
    /** Shortest valid value: header, nonce and tag of an empty plaintext. */
    public static final int MIN_BYTES = 61;
    /** BSON binary subtype of a stored value (user defined). */
    public static final byte BSON_SUBTYPE = (byte) 0x80;

    private static final byte MARKER_0 = 0x46;
    private static final byte MARKER_1 = 0x4C;
    private static final byte VERSION = 0x01;
    private static final int NONCE_BYTES = 24;
    private static final int TAG_BYTES = 16;

    /**
     * Checks and copies the parts.
     *
     * @throws IllegalArgumentException if the nonce is not 24 bytes or the ciphertext is shorter than the tag
     */
    public Envelope {
        Objects.requireNonNull(algorithm, "algorithm");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(keyId, "keyId");
        Objects.requireNonNull(nonce, "nonce");
        Objects.requireNonNull(ciphertext, "ciphertext");
        if (nonce.length != NONCE_BYTES) {
            throw new IllegalArgumentException("Nonce must be " + NONCE_BYTES + " bytes");
        }
        if (ciphertext.length < TAG_BYTES) {
            throw new IllegalArgumentException("Ciphertext must hold at least the " + TAG_BYTES + "-byte tag");
        }
        nonce = nonce.clone();
        ciphertext = ciphertext.clone();
    }

    /**
     * Reads a stored value strictly.
     *
     * @param stored the content of the BSON binary
     * @return the parsed value
     * @throws MalformedEnvelopeException if the value is not well-formed format 1
     */
    public static Envelope parse(byte[] stored) {
        if (stored == null || stored.length < MIN_BYTES) {
            throw new MalformedEnvelopeException("Value too short for format 1");
        }
        if (stored[0] != MARKER_0 || stored[1] != MARKER_1) {
            throw new MalformedEnvelopeException("Value does not start with the format marker");
        }
        if (stored[2] != VERSION) {
            throw new MalformedEnvelopeException("Unknown format version " + (stored[2] & 0xff));
        }
        Algorithm algorithm = Algorithm.of(stored[3]);
        ValueType type = ValueType.of(stored[4]);
        ByteBuffer id = ByteBuffer.wrap(stored, 5, 16);
        UUID keyId = new UUID(id.getLong(), id.getLong());
        byte[] nonce = Arrays.copyOfRange(stored, HEADER_BYTES, HEADER_BYTES + NONCE_BYTES);
        byte[] ciphertext = Arrays.copyOfRange(stored, HEADER_BYTES + NONCE_BYTES, stored.length);
        return new Envelope(algorithm, type, keyId, nonce, ciphertext);
    }

    /**
     * Header bytes for the given parts, as used in the associated data.
     *
     * @param algorithm encryption algorithm
     * @param type plaintext type
     * @param keyId id of the data key
     * @return the 21 header bytes
     */
    public static byte[] header(Algorithm algorithm, ValueType type, UUID keyId) {
        return ByteBuffer.allocate(HEADER_BYTES)
            .put(MARKER_0)
            .put(MARKER_1)
            .put(VERSION)
            .put(algorithm.code())
            .put(type.code())
            .putLong(keyId.getMostSignificantBits())
            .putLong(keyId.getLeastSignificantBits())
            .array();
    }

    /**
     * Header bytes of this value.
     *
     * @return the 21 header bytes
     */
    public byte[] header() {
        return header(algorithm, type, keyId);
    }

    /**
     * The value as stored.
     *
     * @return header, nonce, ciphertext and tag
     */
    public byte[] toBytes() {
        return ByteBuffer.allocate(HEADER_BYTES + NONCE_BYTES + ciphertext.length)
            .put(header())
            .put(nonce)
            .put(ciphertext)
            .array();
    }

    /**
     * Copy of the nonce.
     *
     * @return the 24-byte nonce
     */
    @Override
    public byte[] nonce() {
        return nonce.clone();
    }

    /**
     * Copy of ciphertext and tag.
     *
     * @return ciphertext followed by the tag
     */
    @Override
    public byte[] ciphertext() {
        return ciphertext.clone();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Envelope e
            && algorithm == e.algorithm
            && type == e.type
            && keyId.equals(e.keyId)
            && Arrays.equals(nonce, e.nonce)
            && Arrays.equals(ciphertext, e.ciphertext);
    }

    @Override
    public int hashCode() {
        return Objects.hash(algorithm, type, keyId, Arrays.hashCode(nonce), Arrays.hashCode(ciphertext));
    }

    /** Names algorithm, type, key id and ciphertext length, never nonce or ciphertext. */
    @Override
    public String toString() {
        return "Envelope[algorithm=" + algorithm + ", type=" + type + ", keyId=" + keyId
            + ", ciphertextBytes=" + ciphertext.length + "]";
    }
}
