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
import com.ahmadre.openfle.core.key.KeyEncryptor;
import com.ahmadre.openfle.mongodb.EncryptedFieldConverterFactory;
import com.ahmadre.openfle.mongodb.FieldEncryptionConversionsPostProcessor;
import com.ahmadre.openfle.mongodb.FieldMigrator;
import com.ahmadre.openfle.mongodb.MongoDataKeyStore;
import com.ahmadre.openfle.mongodb.StartupValidator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;

/**
 * Sets up OpenFLE on top of Boot's Spring Data MongoDB. Every bean gives way to one the application defines itself.
 * The key encryptor exists only when {@code openfle.master-keys} or {@code openfle.openbao.address} is set; the beans
 * that need a key exist only with a key encryptor. Without encrypted fields the library stays idle and needs no key.
 */
@AutoConfiguration(afterName = "org.springframework.boot.data.mongodb.autoconfigure.DataMongoAutoConfiguration")
@ConditionalOnBean({ MongoDatabaseFactory.class, MongoMappingContext.class, MongoCustomConversions.class })
@EnableConfigurationProperties(OpenFleProperties.class)
// The order matters: the key encryptor must be registered before the beans that need it are looked at.
@Import({ OpenFleOpenBaoConfiguration.class, OpenFleKeyEncryptorConfiguration.class,
        OpenFleEncryptionConfiguration.class,
        OpenFleHealthConfiguration.class, OpenFleActuatorConfiguration.class })
public final class OpenFleAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean(DataKeyStore.class)
    MongoDataKeyStore openFleDataKeyStore(MongoDatabaseFactory databaseFactory, OpenFleProperties properties) {
        return new MongoDataKeyStore(databaseFactory, properties.getKeyCollection());
    }

    @Bean
    @ConditionalOnMissingBean
    EncryptedFieldConverterFactory openFleConverterFactory(ObjectProvider<FieldEncryptor> encryptor,
            ObjectProvider<LegacyValueReader> legacyReaders, OpenFleProperties properties) {
        return new EncryptedFieldConverterFactory(encryptor::getObject, properties.getPlaintextRead(),
                () -> legacyReaders.orderedStream().toList());
    }

    /** Static, and resolves the factory late, so that it does not pull beans in before they are post-processed. */
    @Bean
    @ConditionalOnMissingBean
    static FieldEncryptionConversionsPostProcessor openFleConversionsPostProcessor(
            ObjectProvider<EncryptedFieldConverterFactory> factory) {
        return new FieldEncryptionConversionsPostProcessor(factory::getObject);
    }

    /** Static, and finds the encrypted fields only at the first write, for the same reason. */
    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "openfle", name = "write-guard", havingValue = "true", matchIfMissing = true)
    static OpenFleWriteGuardPostProcessor openFleWriteGuardPostProcessor(
            ObjectProvider<MongoMappingContext> mappingContext) {
        return new OpenFleWriteGuardPostProcessor(mappingContext);
    }

    @Bean
    @ConditionalOnMissingBean
    StartupValidator openFleStartupValidator(MongoMappingContext mappingContext, MongoCustomConversions conversions,
            ObjectProvider<KeyEncryptor> keyEncryptor, DataKeyStore store) {
        return new StartupValidator(mappingContext, conversions, keyEncryptor::getIfAvailable, store);
    }

    @Bean
    @ConditionalOnMissingBean
    OpenFleStartupRunner openFleStartupRunner(StartupValidator validator, DataKeyStore store,
            ObjectProvider<DataKeys> dataKeys, ObjectProvider<FieldMigrator> migrator,
            ObjectProvider<FieldModes> modes, ObjectProvider<ModeChangeCompletion> completion,
            OpenFleProperties properties) {
        return new OpenFleStartupRunner(validator, store, dataKeys::getObject, migrator::getObject,
                modes::getIfAvailable, completion::getIfAvailable, properties.isRewrapOnStartup(),
                properties.isMigrateOnStartup());
    }
}
