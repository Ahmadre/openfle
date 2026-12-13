/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core;

/**
 * Reads values that an application stored encrypted before it used OpenFLE, so that they stay readable and the
 * migration can move them to format 1. Implementations must decrypt and authenticate; they must never return a
 * value they could not check.
 */
public interface LegacyValueReader {

    /**
     * @param stored the value as read from the database
     * @param context the field
     * @return whether this reader takes the value
     */
    boolean supports(Object stored, FieldContext context);

    /**
     * @param stored a value this reader supports
     * @param context the field
     * @return the plaintext, a {@code String} or a {@code byte[]}
     * @throws FieldEncryptionException if the value cannot be read
     */
    Object read(Object stored, FieldContext context);
}
