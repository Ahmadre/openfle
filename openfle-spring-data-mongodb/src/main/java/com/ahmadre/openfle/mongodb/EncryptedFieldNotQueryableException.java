/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import com.ahmadre.openfle.core.FieldEncryptionException;

/**
 * A query uses an encrypted field in a way the field does not support. A field that is not queryable gives another
 * ciphertext for every encryption, so only {@code $exists}, {@code $type} and {@code null} work; a queryable field
 * ({@link EncryptedField#queryable()}) also takes {@code $eq}, {@code $ne}, {@code $in} and {@code $nin}, but no
 * ordering, prefix or pattern query. The message names the field and the operator, never a value.
 */
public class EncryptedFieldNotQueryableException extends FieldEncryptionException {

    private static final long serialVersionUID = 1L;

    /**
     * @param fieldName the field name from the annotation
     * @param operator the query operator, such as {@code $eq}
     */
    public EncryptedFieldNotQueryableException(String fieldName, String operator) {
        this(fieldName, operator, false);
    }

    /**
     * @param fieldName the field name from the annotation
     * @param operator the query operator, such as {@code $gt}
     * @param queryable whether the field is queryable for equality
     */
    public EncryptedFieldNotQueryableException(String fieldName, String operator, boolean queryable) {
        super(queryable
                ? "Field " + fieldName + " is encrypted for equality search and cannot be queried with " + operator
                        + "; only $eq, $ne, $in, $nin, $exists, $type and null work"
                : "Field " + fieldName + " is encrypted and cannot be queried with " + operator
                        + "; only $exists, $type and null work");
    }
}
