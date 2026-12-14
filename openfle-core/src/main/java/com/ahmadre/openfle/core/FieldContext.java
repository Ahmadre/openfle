/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core;

import java.util.Objects;
import java.util.regex.Pattern;

/**
 * The field a value belongs to: its name, which is bound into every value, its key scope and its mode.
 *
 * <p>A queryable field is encrypted deterministically (algorithm {@code 0x02}): the same value gives the same bytes,
 * so the stored value can be searched for. Its data keys live under their own scope, {@link #dataKeyScope()}.
 *
 * @param name 1 to 128 characters from {@code A-Z a-z 0-9 . _ -}
 * @param keyScope 1 to 64 characters from the same set
 * @param queryable whether values are encrypted deterministically so they can be searched for
 */
public record FieldContext(String name, String keyScope, boolean queryable) {

    /** The key scope of fields that name none. */
    public static final String DEFAULT_SCOPE = "default";

    /** Appended to the key scope for the data keys of queryable fields. */
    public static final String QUERYABLE_SUFFIX = "/det";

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
     * A field that is not queryable.
     *
     * @param name 1 to 128 characters from {@code A-Z a-z 0-9 . _ -}
     * @param keyScope 1 to 64 characters from the same set
     */
    public FieldContext(String name, String keyScope) {
        this(name, keyScope, false);
    }

    /**
     * Scope of the data keys this field is encrypted with: the key scope, followed by {@value #QUERYABLE_SUFFIX} for
     * a queryable field. A key scope cannot contain {@code /}, so the two never meet.
     *
     * @return the scope in the key store
     */
    public String dataKeyScope() {
        return queryable ? keyScope + QUERYABLE_SUFFIX : keyScope;
    }

    /**
     * @param name the field name
     * @return the field in scope {@value #DEFAULT_SCOPE}, not queryable
     */
    public static FieldContext of(String name) {
        return new FieldContext(name, DEFAULT_SCOPE);
    }
}
