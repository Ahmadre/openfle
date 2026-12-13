/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import java.util.Objects;
import org.jspecify.annotations.Nullable;
import org.springframework.data.convert.PropertyValueConverter;
import org.springframework.data.convert.PropertyValueConverterFactory;
import org.springframework.data.convert.ValueConversionContext;
import org.springframework.data.mapping.PersistentProperty;

/** Entry points for wiring the field encryption by hand. */
public final class OpenFle {

    private OpenFle() {
    }

    /**
     * Puts the field encryption in front of an existing converter factory. Use it for a
     * {@code SimplePropertyValueConversions} of your own:
     * {@code conversions.setConverterFactory(OpenFle.chain(factory, conversions.getConverterFactory()))}.
     *
     * @param own the factory for annotated fields
     * @param existing the factory used so far, or {@code null}
     * @return a factory that asks {@code own} first and {@code existing} for every other property
     */
    public static PropertyValueConverterFactory chain(EncryptedFieldConverterFactory own,
            @Nullable PropertyValueConverterFactory existing) {
        return new Chain(Objects.requireNonNull(own, "own"), existing);
    }

    /** @return whether the factory already starts with the field encryption */
    static boolean isChained(@Nullable PropertyValueConverterFactory factory) {
        return factory instanceof Chain;
    }

    private record Chain(EncryptedFieldConverterFactory own, @Nullable PropertyValueConverterFactory existing)
            implements PropertyValueConverterFactory {

        @Override
        public <DV, SV, P extends ValueConversionContext<?>> @Nullable PropertyValueConverter<DV, SV, P> getConverter(
                PersistentProperty<?> property) {
            PropertyValueConverter<DV, SV, P> converter = own.getConverter(property);
            if (converter != null || existing == null) {
                return converter;
            }
            return existing.getConverter(property);
        }

        @Override
        public <DV, SV, C extends ValueConversionContext<?>> @Nullable PropertyValueConverter<DV, SV, C> getConverter(
                Class<? extends PropertyValueConverter<DV, SV, C>> converterType) {
            return existing == null ? null : existing.getConverter(converterType);
        }
    }
}
