/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The field a value belongs to: its name, which is bound into every value, and its key scope.
 *
 * @param name 1 to 128 characters from {@code A-Z a-z 0-9 . _ -}
 * @param keyScope 1 to 64 characters from the same set
 */
public record FieldContext(String name, String keyScope) {

    /** The key scope of fields that name none. */
    public static final String DEFAULT_SCOPE = "default";

    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9._-]{1,128}");
    private static final Pattern SCOPE = Pattern.compile("[A-Za-z0-9._-]{1,64}");

    /** Checks both names. */
    public FieldContext {
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(keyScope, "keyScope");
        if (!NAME.matcher(name).matches()) {
            throw new IllegalArgumentException(
                    "Field name must be 1 to 128 characters from A-Z a-z 0-9 . _ - but is \"" + name + "\"");
        }
        if (!SCOPE.matcher(keyScope).matches()) {
            throw new IllegalArgumentException(
                    "Key scope must be 1 to 64 characters from A-Z a-z 0-9 . _ - but is \"" + keyScope + "\"");
        }
    }

    /**
     * @param name the field name
     * @return the field in scope {@value #DEFAULT_SCOPE}
     */
    public static FieldContext of(String name) {
        return new FieldContext(name, DEFAULT_SCOPE);
    }
}
