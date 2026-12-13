/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb.support;

import com.ahmadre.openfle.core.FieldContext;
import com.ahmadre.openfle.core.FieldEncryptor;
import com.ahmadre.openfle.core.LegacyValueReader;
import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.core.key.LocalKeyEncryptor;
import com.ahmadre.openfle.mongodb.EncryptedFieldConverterFactory;
import com.ahmadre.openfle.mongodb.FieldEncryptionConversionsPostProcessor;
import com.ahmadre.openfle.mongodb.MongoDataKeyStore;
import com.ahmadre.openfle.mongodb.PlaintextRead;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.env.Environment;
import org.springframework.data.mongodb.MongoDatabaseFactory;

/**
 * Boot's MongoDB auto-configuration plus the field encryption, wired by hand: the post-processor is the only hook
 * into Spring Data. {@code openfle.test.plaintext-read} switches plaintext reads.
 */
@SpringBootConfiguration
@EnableAutoConfiguration
public class OpenFleTestApplication {

    @Bean
    MongoDataKeyStore dataKeyStore(MongoDatabaseFactory databaseFactory) {
        return new MongoDataKeyStore(databaseFactory, "openfle_keys");
    }

    /** The master key of the tests, id {@code test}. */
    public static byte[] masterKey() {
        byte[] master = new byte[32];
        Arrays.fill(master, (byte) 0x3c);
        return master;
    }

    @Bean
    DataKeys dataKeys(MongoDataKeyStore store) {
        return new DataKeys(store, new LocalKeyEncryptor(Map.of("test", masterKey()), "test"), Duration.ofMinutes(5),
                Clock.systemUTC());
    }

    @Bean
    FieldEncryptor fieldEncryptor(DataKeys dataKeys) {
        return new FieldEncryptor(dataKeys);
    }

    /** Stands in for an application's old encryption: "legacy:" followed by the reversed plaintext. */
    @Bean
    LegacyValueReader reversingLegacyReader() {
        return new LegacyValueReader() {
            @Override
            public boolean supports(Object stored, FieldContext context) {
                return stored instanceof String text && text.startsWith("legacy:");
            }

            @Override
            public Object read(Object stored, FieldContext context) {
                return new StringBuilder(((String) stored).substring("legacy:".length())).reverse().toString();
            }
        };
    }

    @Bean
    static FieldEncryptionConversionsPostProcessor fieldEncryptionConversionsPostProcessor(
            ObjectProvider<FieldEncryptor> encryptor, ObjectProvider<LegacyValueReader> legacyReaders,
            Environment environment) {
        PlaintextRead plaintextRead =
                PlaintextRead.valueOf(environment.getProperty("openfle.test.plaintext-read", "REJECT"));
        return new FieldEncryptionConversionsPostProcessor(new EncryptedFieldConverterFactory(
                encryptor::getObject, plaintextRead, () -> legacyReaders.orderedStream().toList()));
    }
}
