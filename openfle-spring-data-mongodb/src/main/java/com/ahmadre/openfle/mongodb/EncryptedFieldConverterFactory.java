/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import com.ahmadre.openfle.core.FieldContext;
import com.ahmadre.openfle.core.FieldEncryptor;
import com.ahmadre.openfle.core.LegacyValueReader;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.data.convert.PropertyValueConverter;
import org.springframework.data.convert.PropertyValueConverterFactory;
import org.springframework.data.convert.ValueConversionContext;
import org.springframework.data.mapping.PersistentProperty;

/**
 * Creates an {@link EncryptedFieldConverter} for every property annotated with {@link EncryptedField} and nothing
 * for other properties. The encryptor and the legacy readers are looked up on first use, so that building the
 * factory does not pull other beans in early.
 */
public final class EncryptedFieldConverterFactory implements PropertyValueConverterFactory {

    private final Supplier<FieldEncryptor> encryptor;
    private final PlaintextRead plaintextRead;
    private final Supplier<List<LegacyValueReader>> legacyReaders;

    /**
     * @param encryptor supplies the field encryptor
     * @param plaintextRead what reading plaintext does
     * @param legacyReaders supplies the readers for values encrypted before OpenFLE
     */
    public EncryptedFieldConverterFactory(Supplier<FieldEncryptor> encryptor, PlaintextRead plaintextRead,
            Supplier<List<LegacyValueReader>> legacyReaders) {
        this.encryptor = Objects.requireNonNull(encryptor, "encryptor");
        this.plaintextRead = Objects.requireNonNull(plaintextRead, "plaintextRead");
        this.legacyReaders = Objects.requireNonNull(legacyReaders, "legacyReaders");
    }

    @Override
    @SuppressWarnings("unchecked")
    public <DV, SV, P extends ValueConversionContext<?>> @Nullable PropertyValueConverter<DV, SV, P> getConverter(
            PersistentProperty<?> property) {
        EncryptedField annotation = property.findAnnotation(EncryptedField.class);
        if (annotation == null) {
            return null;
        }
        var context = new FieldContext(annotation.value(), annotation.key(), annotation.queryable());
        return (PropertyValueConverter<DV, SV, P>) (PropertyValueConverter<?, ?, ?>) new EncryptedFieldConverter(
                encryptor.get(), context, property.getType(), plaintextRead, legacyReaders.get());
    }

    @Override
    public <DV, SV, C extends ValueConversionContext<?>> @Nullable PropertyValueConverter<DV, SV, C> getConverter(
            Class<? extends PropertyValueConverter<DV, SV, C>> converterType) {
        return null;
    }
}
