/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import org.springframework.data.convert.ValueConverter;

/**
 * Stores a {@code String} or {@code byte[]} property encrypted. The name in {@link #value()} is bound into every
 * value; renaming the Java property does not matter, changing the name makes existing values unreadable.
 *
 * <p>Projections and DTOs that read the field carry the same annotation with the same name. Two fields with the same
 * name and key scope are not protected against each other, so that an embedded type may appear in several entities.
 *
 * <p>The meta-annotation {@code @ValueConverter} is a safety net: if the library is not wired into Spring Data,
 * the converter cannot be created and the first access fails instead of writing plaintext.
 */
@Documented
@Target({ElementType.FIELD, ElementType.ANNOTATION_TYPE})
@Retention(RetentionPolicy.RUNTIME)
@ValueConverter(EncryptedFieldConverter.class)
public @interface EncryptedField {

    /** @return the field name bound into every value: 1 to 128 characters from {@code A-Z a-z 0-9 . _ -} */
    String value();

    /** @return the key scope: 1 to 64 characters from the same set */
    String key() default "default";

    /**
     * Whether the field can be searched for equality ({@code is}, {@code ne}, {@code in}, {@code nin} and derived
     * queries such as {@code findByEmail}). Equal values of the field then give equal stored bytes under the data
     * keys of {@code <key>/det}, which shows which documents hold the same value; ordering, prefix and pattern
     * queries stay refused.
     *
     * @return whether the field is queryable for equality
     */
    boolean queryable() default false;
}
