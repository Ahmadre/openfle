/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.format;

/** Java type of the plaintext, byte 4 of format 1. */
public enum ValueType {

    /** UTF-8 text, code {@code 0x01}. */
    STRING((byte) 0x01),
    /** Raw bytes, code {@code 0x02}. */
    BYTES((byte) 0x02);

    private final byte code;

    ValueType(byte code) {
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
     * Looks up a value type by its code.
     *
     * @param code the code byte
     * @return the value type
     * @throws MalformedEnvelopeException if the code is unknown
     */
    public static ValueType of(byte code) {
        for (ValueType t : values()) {
            if (t.code == code) {
                return t;
            }
        }
        throw new MalformedEnvelopeException("Unknown value type code " + (code & 0xff));
    }
}
