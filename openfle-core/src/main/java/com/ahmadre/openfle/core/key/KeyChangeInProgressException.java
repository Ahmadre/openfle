/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import com.ahmadre.openfle.core.FieldEncryptionException;

/**
 * A queryable field cannot be written while the data key of its scope is being replaced: the scope holds more than
 * one key, and a value under the new key would not be found by a search with the old one, nor the other way round.
 * Values stay readable. Writing resumes on every instance within the key cache time after the old key is deleted.
 */
public class KeyChangeInProgressException extends FieldEncryptionException {

    private static final long serialVersionUID = 1L;

    private final String fieldName;
    private final String keyScope;

    /**
     * Creates the exception.
     *
     * @param fieldName the field
     * @param keyScope the key scope the field is configured with
     */
    public KeyChangeInProgressException(String fieldName, String keyScope) {
        super("Field " + fieldName + " cannot be written while the data key of scope " + keyScope
                + " is being replaced; it stays readable");
        this.fieldName = fieldName;
        this.keyScope = keyScope;
    }

    /** @return the field */
    public String fieldName() {
        return fieldName;
    }

    /** @return the key scope the field is configured with */
    public String keyScope() {
        return keyScope;
    }
}
