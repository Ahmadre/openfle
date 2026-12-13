/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import com.ahmadre.openfle.mongodb.EncryptedFieldLocation;
import com.ahmadre.openfle.mongodb.EncryptedFieldScanner;
import com.ahmadre.openfle.mongodb.EncryptedFieldWriteGuard;
import com.mongodb.client.MongoClient;
import java.util.List;
import java.util.function.Supplier;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;

/**
 * Hands out the application's {@code MongoClient} behind an {@link EncryptedFieldWriteGuard}. The encrypted fields
 * come from the mapping context, scanned again whenever it has learned new entities.
 */
final class OpenFleWriteGuardPostProcessor implements BeanPostProcessor {

    private final EncryptedFieldWriteGuard guard;

    OpenFleWriteGuardPostProcessor(ObjectProvider<MongoMappingContext> mappingContext) {
        this.guard = new EncryptedFieldWriteGuard(new Locations(mappingContext));
    }

    @Override
    public Object postProcessAfterInitialization(Object bean, String beanName) {
        return bean instanceof MongoClient client ? guard.guard(client) : bean;
    }

    private static final class Locations implements Supplier<List<EncryptedFieldLocation>> {

        private record Scan(int entities, List<EncryptedFieldLocation> locations) {
        }

        private final ObjectProvider<MongoMappingContext> mappingContext;
        private volatile Scan last = new Scan(-1, List.of());

        Locations(ObjectProvider<MongoMappingContext> mappingContext) {
            this.mappingContext = mappingContext;
        }

        @Override
        public List<EncryptedFieldLocation> get() {
            MongoMappingContext context = mappingContext.getIfAvailable();
            if (context == null) {
                return List.of();
            }
            int entities = context.getPersistentEntities().size();
            Scan scan = last;
            if (scan.entities() != entities) {
                scan = new Scan(entities, new EncryptedFieldScanner().scan(context));
                last = scan;
            }
            return scan.locations();
        }
    }
}
