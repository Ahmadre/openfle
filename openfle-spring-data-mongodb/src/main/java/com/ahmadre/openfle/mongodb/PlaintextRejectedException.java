/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import com.ahmadre.openfle.core.FieldEncryptionException;

/** An encrypted field holds plaintext while plaintext reads are rejected. */
public class PlaintextRejectedException extends FieldEncryptionException {

    private static final long serialVersionUID = 1L;

    /** @param fieldName the field name from the annotation */
    public PlaintextRejectedException(String fieldName) {
        super("Field " + fieldName + " holds plaintext; run the migration or set plaintext-read to accept meanwhile");
    }
}
