/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import com.ahmadre.openfle.core.FieldEncryptor;
import com.ahmadre.openfle.core.key.DataKeyStore;
import com.ahmadre.openfle.core.key.FieldModeStore;
import com.ahmadre.openfle.core.key.KeyEncryptor;
import com.ahmadre.openfle.mongodb.EncryptedFieldScanner;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;

/** The health indicator, only with Spring Boot's health support on the classpath. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "org.springframework.boot.health.contributor.AbstractHealthIndicator")
@ConditionalOnEnabledHealthIndicator("openfle")
class OpenFleHealthConfiguration {

    @Bean
    @ConditionalOnMissingBean
    OpenFleHealthIndicator openfleHealthIndicator(DataKeyStore store, ObjectProvider<KeyEncryptor> keyEncryptor,
            ObjectProvider<FieldModeStore> modeStore, ObjectProvider<FieldEncryptor> encryptor,
            ObjectProvider<MongoMappingContext> mappingContext) {
        return new OpenFleHealthIndicator(store, keyEncryptor::getIfAvailable, modeStore::getIfAvailable,
                encryptor::getIfAvailable, () -> new EncryptedFieldScanner().scan(mappingContext.getObject()));
    }
}
