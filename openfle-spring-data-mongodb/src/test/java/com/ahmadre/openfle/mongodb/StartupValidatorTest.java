/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.FieldEncryptor;
import com.ahmadre.openfle.core.key.DataKeyStore;
import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.core.key.InMemoryDataKeyStore;
import com.ahmadre.openfle.core.key.KeyEncryptor;
import com.ahmadre.openfle.core.key.LocalKeyEncryptor;
import com.ahmadre.openfle.mongodb.sample.Account;
import com.ahmadre.openfle.mongodb.sample.Patient;
import com.ahmadre.openfle.mongodb.sample.Profile;
import java.lang.reflect.Proxy;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;
import org.springframework.data.mongodb.core.mapping.Document;

class StartupValidatorTest {

    private static final byte[] OLD = filled(0x0a);
    private static final byte[] NEW = filled(0x0b);

    private final InMemoryDataKeyStore store = new InMemoryDataKeyStore();
    private final LocalKeyEncryptor keyEncryptor = new LocalKeyEncryptor(Map.of("k", NEW), "k");

    @Test
    void validate_ofCorrectSetup_returnsTheLocations() {
        var validator = new StartupValidator(EncryptedFieldScannerTest.context(Account.class), wired(), () -> keyEncryptor, store);

        assertThat(validator.validate()).extracting(EncryptedFieldLocation::path)
                .containsExactlyInAnyOrder("secret", "blob", "profile.note", "devices.token");
    }

    @Test
    void validate_ofAFieldOfAnUnwrappedType_findsOurConverter() {
        var validator = new StartupValidator(EncryptedFieldScannerTest.context(Patient.class), wired(), () -> keyEncryptor, store);

        assertThat(validator.validate()).extracting(EncryptedFieldLocation::path).containsExactly("ins_number");
    }

    @Test
    void validate_ofIntegerFieldWithAnnotation_fails_namingClassAndProperty() {
        var validator = new StartupValidator(EncryptedFieldScannerTest.context(BadType.class), wired(), () -> keyEncryptor, store);

        assertThatThrownBy(validator::validate)
                .isInstanceOf(FieldEncryptionConfigurationException.class)
                .hasMessageContaining(BadType.class.getName())
                .hasMessageContaining("count")
                .hasMessageContaining("Integer");
    }

    @Test
    void validate_mixedModesForOneField_fails() {
        var validator = new StartupValidator(EncryptedFieldScannerTest.context(MixedRandom.class, MixedQueryable.class),
                wired(), () -> keyEncryptor, store);

        assertThatThrownBy(validator::validate)
                .isInstanceOf(FieldEncryptionConfigurationException.class)
                .hasMessageContaining("shared.email")
                .hasMessageContaining(MixedRandom.class.getName() + ".email")
                .hasMessageContaining(MixedQueryable.class.getName() + ".contact");
    }

    @Test
    void validate_sameModeForOneFieldInTwoTypes_passes() {
        var validator = new StartupValidator(EncryptedFieldScannerTest.context(Account.class, MixedRandom.class),
                wired(), () -> keyEncryptor, store);

        assertThat(validator.validate()).extracting(EncryptedFieldLocation::path).contains("email");
    }

    @Test
    void validate_ofInvalidName_fails() {
        var validator = new StartupValidator(EncryptedFieldScannerTest.context(BadName.class), wired(), () -> keyEncryptor, store);

        assertThatThrownBy(validator::validate)
                .isInstanceOf(FieldEncryptionConfigurationException.class)
                .hasMessageContaining(BadName.class.getName())
                .hasMessageContaining("note");
    }

    @Test
    void validate_whenConversionsDoNotYieldOurConverter_fails() {
        var validator = new StartupValidator(EncryptedFieldScannerTest.context(Account.class),
                new MongoCustomConversions(List.of()), () -> keyEncryptor, store);

        assertThatThrownBy(validator::validate)
                .isInstanceOf(FieldEncryptionConfigurationException.class)
                .hasMessageContaining(Account.class.getName())
                .hasMessageContaining("OpenFle.chain");
    }

    @Test
    void validate_withoutKeyEncryptor_fails_namingTheProperty() {
        var validator = new StartupValidator(EncryptedFieldScannerTest.context(Account.class), wired(), () -> null, store);

        assertThatThrownBy(validator::validate)
                .isInstanceOf(FieldEncryptionConfigurationException.class)
                .hasMessageContaining("openfle.master-keys");
    }

    @Test
    void validate_withoutKeyEncryptor_namesTheProperty_evenWhenTheConverterNeedsTheMissingKey() {
        var conversions = new MongoCustomConversions(List.of());
        new FieldEncryptionConversionsPostProcessor(new EncryptedFieldConverterFactory(() -> {
            throw new IllegalStateException("no FieldEncryptor without a master key");
        }, PlaintextRead.REJECT, List::of)).postProcessAfterInitialization(conversions, "conversions");
        var validator = new StartupValidator(EncryptedFieldScannerTest.context(Account.class), conversions, () -> null, store);

        assertThatThrownBy(validator::validate)
                .isInstanceOf(FieldEncryptionConfigurationException.class)
                .hasMessageContaining("openfle.master-keys");
    }

    @Test
    void validate_whenKeyEncryptorCannotRoundTrip_fails() {
        KeyEncryptor broken = new KeyEncryptor() {
            @Override
            public String activeId() {
                return "k";
            }

            @Override
            public java.util.Set<String> knownIds() {
                return java.util.Set.of("k");
            }

            @Override
            public byte[] wrap(byte[] dataKey, byte[] aad) {
                return keyEncryptor.wrap(dataKey, aad);
            }

            @Override
            public byte[] unwrap(String masterKeyId, byte[] wrapped, byte[] aad) {
                return new byte[32];
            }
        };
        var validator = new StartupValidator(EncryptedFieldScannerTest.context(Account.class), wired(), () -> broken, store);

        assertThatThrownBy(validator::validate)
                .isInstanceOf(FieldEncryptionConfigurationException.class)
                .hasMessageContaining("k");
    }

    @Test
    void validate_whenStoredDataKeyNeedsAnUnknownMasterKey_fails_namingIdAndCount() {
        var oldKeys = new DataKeys(store, new LocalKeyEncryptor(Map.of("old", OLD), "old"), Duration.ZERO, Clock.systemUTC());
        oldKeys.active("a");
        oldKeys.active("b");
        var validator = new StartupValidator(EncryptedFieldScannerTest.context(Account.class), wired(), () -> keyEncryptor, store);

        assertThatThrownBy(validator::validate)
                .isInstanceOf(FieldEncryptionConfigurationException.class)
                .hasMessageContaining("old")
                .hasMessageContaining("2");
    }

    @Test
    void validate_withoutAnnotatedFields_returnsEmpty_andNeedsNoKey() {
        Supplier<KeyEncryptor> noKey = () -> {
            throw new AssertionError("key encryptor must not be needed");
        };
        DataKeyStore noStore = (DataKeyStore) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {DataKeyStore.class}, (proxy, method, args) -> {
                    throw new AssertionError("store must not be touched");
                });
        var validator = new StartupValidator(EncryptedFieldScannerTest.context(Plain.class, Profile.class),
                new MongoCustomConversions(List.of()), noKey, noStore);

        assertThat(validator.validate()).isEmpty();
    }

    private MongoCustomConversions wired() {
        var encryptor = new FieldEncryptor(new DataKeys(store, keyEncryptor, Duration.ofMinutes(5), Clock.systemUTC()));
        var conversions = new MongoCustomConversions(List.of());
        new FieldEncryptionConversionsPostProcessor(new EncryptedFieldConverterFactory(() -> encryptor,
                PlaintextRead.REJECT, List::of)).postProcessAfterInitialization(conversions, "conversions");
        return conversions;
    }

    private static byte[] filled(int value) {
        byte[] bytes = new byte[32];
        java.util.Arrays.fill(bytes, (byte) value);
        return bytes;
    }

    @Document("mixed_random")
    static class MixedRandom {

        @Id
        String id;

        @EncryptedField("shared.email")
        String email;
    }

    @Document("mixed_queryable")
    static class MixedQueryable {

        @Id
        String id;

        @EncryptedField(value = "shared.email", queryable = true)
        String contact;
    }

    @Document("bad_types")
    static class BadType {
        @Id
        String id;

        @EncryptedField("bad.count")
        Integer count;
    }

    @Document("bad_names")
    static class BadName {
        @Id
        String id;

        @EncryptedField("not a valid name")
        String note;
    }

    @Document("plain")
    static class Plain {
        @Id
        String id;

        String text;
    }
}
