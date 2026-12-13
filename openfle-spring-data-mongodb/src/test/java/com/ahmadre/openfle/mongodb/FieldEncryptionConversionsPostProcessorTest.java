/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.springframework.data.convert.SimplePropertyValueConversions;
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;

class FieldEncryptionConversionsPostProcessorTest {

    @Test
    void supplierConstructor_resolvesTheFactoryOnlyForAConversionsBean() {
        var calls = new AtomicInteger();
        var factory = new EncryptedFieldConverterFactory(() -> null, PlaintextRead.REJECT, List::of);
        var processor = new FieldEncryptionConversionsPostProcessor(() -> {
            calls.incrementAndGet();
            return factory;
        });

        processor.postProcessAfterInitialization(new Object(), "other");
        assertThat(calls).hasValue(0);

        var conversions = new MongoCustomConversions(List.of());
        processor.postProcessAfterInitialization(conversions, "conversions");

        assertThat(calls).hasValue(1);
        assertThat(OpenFle.isChained(((SimplePropertyValueConversions) conversions.getPropertyValueConversions())
                .getConverterFactory())).isTrue();
    }
}
