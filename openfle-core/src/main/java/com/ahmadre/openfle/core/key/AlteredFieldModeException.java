/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import com.ahmadre.openfle.core.FieldEncryptionException;

/**
 * An entry of the register of field modes does not carry a valid seal: it was changed outside the application, or
 * written by a version of OpenFLE that does not seal and changed after it was sealed. OpenFLE ignores the entry and
 * uses the mode the field is configured with.
 */
public class AlteredFieldModeException extends FieldEncryptionException {

    private static final long serialVersionUID = 1L;

    private final String fieldName;
    private final String keyScope;

    /**
     * Creates the exception.
     *
     * @param fieldName the field name
     * @param keyScope the key scope of the field
     * @param reason why the entry is not trusted
     */
    public AlteredFieldModeException(String fieldName, String keyScope, String reason) {
        super("The register entry of field " + fieldName + " (key scope " + keyScope + ") is not trusted: " + reason
                + ". OpenFLE ignores it and uses the configured mode. Check who changed it; to start the field again"
                + " from its configuration, delete the entry from the register.");
        this.fieldName = fieldName;
        this.keyScope = keyScope;
    }

    /** @return the field name */
    public String fieldName() {
        return fieldName;
    }

    /** @return the key scope of the field */
    public String keyScope() {
        return keyScope;
    }
}
