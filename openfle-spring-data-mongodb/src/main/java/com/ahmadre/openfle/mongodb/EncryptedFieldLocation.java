/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import com.ahmadre.openfle.core.FieldContext;

/**
 * Where an encrypted field lives.
 *
 * @param collection the collection of the root document
 * @param path the field names from the root, separated by dots; a segment {@code *} stands for the keys of a map,
 *     lists need no segment of their own
 * @param context field name and key scope from the annotation
 * @param javaType the Java type of the property
 * @param owner the class that declares the property
 * @param property the Java name of the property
 */
public record EncryptedFieldLocation(String collection, String path, FieldContext context, Class<?> javaType,
        Class<?> owner, String property) {

    /** Path segment for the keys of a map. */
    public static final String MAP_KEYS = "*";
}
