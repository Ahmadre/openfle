/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import com.ahmadre.openfle.core.FieldEncryptionException;

/**
 * A query compares an encrypted field with a value. Every encryption gives another ciphertext, so the query would
 * never match; this exception makes that visible. Only {@code $exists}, {@code $type} and {@code null} work.
 */
public class EncryptedFieldNotQueryableException extends FieldEncryptionException {

    private static final long serialVersionUID = 1L;

    /**
     * @param fieldName the field name from the annotation
     * @param operator the query operator, such as {@code $eq}
     */
    public EncryptedFieldNotQueryableException(String fieldName, String operator) {
        super("Field " + fieldName + " is encrypted and cannot be queried with " + operator
                + "; only $exists, $type and null work");
    }
}
