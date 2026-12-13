/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.format;

import com.ahmadre.openfle.core.FieldEncryptionException;

/** A stored value is not a well-formed value of format 1: wrong marker, unknown version, algorithm or type, too short. */
public class MalformedEnvelopeException extends FieldEncryptionException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param message what is wrong, without the value itself
     */
    public MalformedEnvelopeException(String message) {
        super(message);
    }
}
