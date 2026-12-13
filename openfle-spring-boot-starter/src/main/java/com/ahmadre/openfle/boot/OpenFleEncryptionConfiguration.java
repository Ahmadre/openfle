/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import com.ahmadre.openfle.core.FieldEncryptor;
import com.ahmadre.openfle.core.LegacyValueReader;
import com.ahmadre.openfle.core.key.DataKeyStore;
import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.core.key.KeyEncryptor;
import com.ahmadre.openfle.mongodb.EncryptedFieldScanner;
import com.ahmadre.openfle.mongodb.FieldMigrator;
import com.ahmadre.openfle.mongodb.KeyRotation;
import java.time.Clock;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;

/** The beans that need a master key: data keys, field encryptor, migrator and key rotation. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnBean(KeyEncryptor.class)
class OpenFleEncryptionConfiguration {

    @Bean
    @ConditionalOnMissingBean
    DataKeys openFleDataKeys(DataKeyStore store, KeyEncryptor keyEncryptor, OpenFleProperties properties) {
        return new DataKeys(store, keyEncryptor, properties.getKeyCacheTtl(), Clock.systemUTC(),
                Set.copyOf(properties.getRevokedDataKeys()));
    }

    @Bean
    @ConditionalOnMissingBean
    FieldEncryptor openFleFieldEncryptor(DataKeys dataKeys) {
        return new FieldEncryptor(dataKeys);
    }

    @Bean
    @ConditionalOnMissingBean
    FieldMigrator openFleFieldMigrator(MongoDatabaseFactory databaseFactory, MongoMappingContext mappingContext,
            FieldEncryptor encryptor, ObjectProvider<LegacyValueReader> legacyReaders, OpenFleProperties properties) {
        return new FieldMigrator(databaseFactory, new EncryptedFieldScanner().scan(mappingContext), encryptor,
                legacyReaders.orderedStream().toList(), properties.getMigrationBatchSize(),
                properties.getPlaintextRead());
    }

    @Bean
    @ConditionalOnMissingBean
    KeyRotation openFleKeyRotation(DataKeys dataKeys, FieldMigrator migrator) {
        return new KeyRotation(dataKeys, migrator);
    }
}
