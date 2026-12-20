/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import com.ahmadre.openfle.core.FieldEncryptionException;
import com.ahmadre.openfle.core.key.FieldModeStore.FieldState;
import java.util.Objects;

/**
 * An entry of the register of field modes has no seal yet: a version of OpenFLE that does not seal wrote it. The
 * caller decides whether to take it over with {@link FieldModeStore#adopt(String, String, FieldState)}.
 */
public class UnsealedFieldModeException extends FieldEncryptionException {

    private static final long serialVersionUID = 1L;

    private final transient FieldState state;

    /**
     * Creates the exception.
     *
     * @param fieldName the field name
     * @param keyScope the key scope of the field
     * @param state the state the entry names
     */
    public UnsealedFieldModeException(String fieldName, String keyScope, FieldState state) {
        super("The register entry of field " + fieldName + " (key scope " + keyScope + ") has no seal");
        this.state = Objects.requireNonNull(state, "state");
    }

    /** @return the state the unsealed entry names */
    public FieldState state() {
        return state;
    }
}
