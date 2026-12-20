/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import com.ahmadre.openfle.core.FieldEncryptor;
import com.ahmadre.openfle.core.FieldModes;
import com.ahmadre.openfle.core.LegacyValueReader;
import com.ahmadre.openfle.core.key.DataKeyStore;
import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.core.key.FieldStateSeal;
import com.ahmadre.openfle.core.key.FieldModeStore;
import com.ahmadre.openfle.core.key.KeyEncryptor;
import com.ahmadre.openfle.mongodb.EncryptedFieldScanner;
import com.ahmadre.openfle.mongodb.FieldMigrator;
import com.ahmadre.openfle.mongodb.FieldModeSwitch;
import com.ahmadre.openfle.mongodb.KeyRotation;
import com.ahmadre.openfle.mongodb.MongoFieldModeStore;
import java.time.Clock;
import java.util.Set;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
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
    FieldEncryptor openFleFieldEncryptor(DataKeys dataKeys, FieldModes modes) {
        return new FieldEncryptor(dataKeys, modes);
    }

    @Bean
    @ConditionalOnMissingBean(FieldModeStore.class)
    MongoFieldModeStore openFleFieldModeStore(MongoDatabaseFactory databaseFactory, OpenFleProperties properties,
            DataKeys dataKeys) {
        return new MongoFieldModeStore(databaseFactory, properties.getFieldsCollection(),
                new FieldStateSeal(dataKeys));
    }

    @Bean
    @ConditionalOnMissingBean
    FieldModes openFleFieldModes(FieldModeStore store, OpenFleProperties properties) {
        return new FieldModes(store, properties.getKeyCacheTtl(), Clock.systemUTC(), System::nanoTime);
    }

    @Bean
    @ConditionalOnMissingBean
    FieldModeSwitch openFleFieldModeSwitch(FieldModes modes, FieldMigrator migrator) {
        return new FieldModeSwitch(modes, migrator);
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "openfle", name = "complete-mode-changes", havingValue = "true",
            matchIfMissing = true)
    ModeChangeCompletion openFleModeChangeCompletion(FieldModes modes, FieldMigrator migrator,
            OpenFleProperties properties, ObjectProvider<ModeChangeCompletion.Scheduler> scheduler) {
        return new ModeChangeCompletion(modes, migrator, Clock.systemUTC(), properties.getKeyCacheTtl(),
                scheduler.getIfAvailable());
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
