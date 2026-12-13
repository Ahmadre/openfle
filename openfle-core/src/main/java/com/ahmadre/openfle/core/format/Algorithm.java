/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.format;

/** Encryption algorithm of a value, byte 3 of format 1. */
public enum Algorithm {

    /** XAES-256-GCM, code {@code 0x01}. */
    XAES_256_GCM((byte) 0x01);

    private final byte code;

    Algorithm(byte code) {
        this.code = code;
    }

    /**
     * Code in the stored value.
     *
     * @return the code byte
     */
    public byte code() {
        return code;
    }

    /**
     * Looks up an algorithm by its code.
     *
     * @param code the code byte
     * @return the algorithm
     * @throws MalformedEnvelopeException if the code is unknown
     */
    public static Algorithm of(byte code) {
        for (Algorithm a : values()) {
            if (a.code == code) {
                return a;
            }
        }
        throw new MalformedEnvelopeException("Unknown algorithm code " + (code & 0xff));
    }
}
