/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static com.mongodb.client.model.Filters.eq;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.FieldContext;
import com.ahmadre.openfle.core.FieldEncryptor;
import com.ahmadre.openfle.core.LegacyValueReader;
import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.core.key.FieldStateSeal;
import com.ahmadre.openfle.core.key.LocalKeyEncryptor;
import com.ahmadre.openfle.mongodb.sample.Account;
import com.ahmadre.openfle.mongodb.sample.Device;
import com.ahmadre.openfle.mongodb.sample.Patient;
import com.ahmadre.openfle.mongodb.support.MongoIntegrationTest;
import com.ahmadre.openfle.mongodb.support.OpenFleTestApplication;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.bson.Document;
import org.bson.types.Binary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;

@SpringBootTest(classes = OpenFleTestApplication.class)
class KeyRotationIntegrationTest extends MongoIntegrationTest {

    @Autowired
    MongoTemplate template;

    @Autowired
    MongoDatabaseFactory databaseFactory;

    @Autowired
    MongoMappingContext mappingContext;

    @Autowired
    MongoDataKeyStore keyStore;

    @Autowired
    DataKeys dataKeys;

    @Autowired
    FieldEncryptor encryptor;

    @Autowired
    List<LegacyValueReader> legacyReaders;

    private FieldMigrator migrator;
    private KeyRotation rotation;

    @BeforeEach
    void setUp() {
        template.getDb().getCollection("accounts").drop();
        mappingContext.getPersistentEntity(Account.class);
        var locations = new EncryptedFieldScanner().scan(mappingContext).stream()
                .filter(location -> location.collection().equals("accounts")).toList();
        migrator = new FieldMigrator(databaseFactory, locations, encryptor, legacyReaders, 100);
        rotation = new KeyRotation(dataKeys, migrator);
    }

    @Test
    void rotateDataKey_thenRun_thenRetire_deletesTheOldKey_andValuesStayReadable() {
        template.save(new Account("x1", "value"));
        UUID old = keyIdOfSecret("x1");

        UUID fresh = rotation.rotateDataKey("default");
        migrator.run();

        assertThat(rotation.retireDataKey(old)).isTrue();
        assertThat(keyStore.findById(old)).isEmpty();
        assertThat(keyIdOfSecret("x1")).isEqualTo(fresh);
        assertThat(template.findById("x1", Account.class).getSecret()).isEqualTo("value");
    }

    @Test
    void retireDataKey_ofTheRegisterScope_isRefused_becauseSealsUseIt() {
        UUID old = dataKeys.active(FieldStateSeal.SCOPE).id();
        rotation.rotateDataKey(FieldStateSeal.SCOPE);

        assertThatThrownBy(() -> rotation.retireDataKey(old))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("register");
        assertThat(keyStore.findById(old)).isPresent();
        assertThat(rotation.retireDataKey(UUID.randomUUID())).isFalse();
    }

    @Test
    void retireDataKey_whileValuesRemain_throws_andKeepsTheKey() {
        template.save(new Account("x2", "value"));
        UUID old = keyIdOfSecret("x2");
        rotation.rotateDataKey("default");

        assertThatThrownBy(() -> rotation.retireDataKey(old))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(old.toString())
                .hasMessageContaining("still encrypts 1 value;");
        assertThat(keyStore.findById(old)).isPresent();
    }

    @Test
    void retireDataKey_whileValuesOutsideTheScannedFieldsUseTheKey_throws_andKeepsTheKey() {
        template.save(new Account("x6", "value"));
        UUID old = keyIdOfSecret("x6");
        var context = FieldContext.of("account.secret");
        var nodes = template.getDb().getCollection("nodes");
        nodes.drop();
        nodes.insertOne(new Document("_id", "n1").append("children", List.of(new Document("child",
                new Document("secret", new Binary((byte) 0x80, encryptor.encrypt("deep", context)))))));
        template.getDb().getCollection("accounts").updateOne(eq("_id", "x6"),
                new Document("$set", new Document("removedField", new Binary((byte) 0x80,
                        encryptor.encrypt("gone", context)))));
        rotation.rotateDataKey("default");
        migrator.run();

        assertThatThrownBy(() -> rotation.retireDataKey(old))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("still encrypts 2 values");
        assertThat(keyStore.findById(old)).isPresent();
    }

    @Test
    void retireDataKey_ofActiveKey_returnsFalse() {
        template.getDb().getCollection("accounts").insertOne(new Document("_id", "x5"));
        UUID active = dataKeys.active("default").id();

        assertThat(rotation.retireDataKey(active)).isFalse();
        assertThat(keyStore.findById(active)).isPresent();
    }

    @Test
    void rewrapDataKeys_afterMasterKeyChange_keepsValuesReadable_withoutTheOldMasterKey() {
        template.save(new Account("x3", "value"));
        byte[] stored = rawSecret("x3");
        byte[] next = new byte[32];
        Arrays.fill(next, (byte) 0x5d);
        var both = new DataKeys(keyStore, new LocalKeyEncryptor(Map.of("test", OpenFleTestApplication.masterKey(),
                "next", next), "next"), Duration.ofMinutes(5), Clock.systemUTC());

        int moved = new KeyRotation(both, migrator).rewrapDataKeys();

        assertThat(moved).isEqualTo(keyStore.findAll().size()).isPositive();
        assertThat(keyStore.findAll()).allMatch(key -> key.masterKeyId().equals("next"));
        var onlyNext = new FieldEncryptor(new DataKeys(keyStore, new LocalKeyEncryptor(Map.of("next", next), "next"),
                Duration.ofMinutes(5), Clock.systemUTC()));
        assertThat(onlyNext.decryptString(stored, FieldContext.of("account.secret"))).isEqualTo("value");
    }

    @Test
    void rotateDataKey_ofOneScope_leavesOtherScopesAlone() {
        template.save(new Account("x4", "value").withDevices(List.of(new Device("phone", "token"))));
        UUID devicesKey = keyStore.findActive("devices").orElseThrow().id();

        rotation.rotateDataKey("default");
        MigrationReport report = migrator.run();

        assertThat(keyStore.findActive("devices").orElseThrow().id()).isEqualTo(devicesKey);
        assertThat(report.byField().get("account.secret").reencrypted()).isEqualTo(1);
        assertThat(report.byField().get("device.token").reencrypted()).isZero();
    }

    @Test
    void rotateDataKey_thenRun_reencryptsAFieldOfAnUnwrappedType_andRetireDeletesTheOldKey() {
        var patients = template.getDb().getCollection("patients");
        patients.drop();
        template.getDb().getCollection("nodes").drop();
        mappingContext.getPersistentEntity(Patient.class);
        var locations = new EncryptedFieldScanner().scan(mappingContext).stream()
                .filter(location -> location.collection().equals("patients")).toList();
        var patientMigrator = new FieldMigrator(databaseFactory, locations, encryptor, legacyReaders, 100);
        var patientRotation = new KeyRotation(dataKeys, patientMigrator);
        template.save(new Patient("p1", "INS-1"));
        try {
            UUID old = encryptor.keyIdOf(patients.find(eq("_id", "p1")).first().get("ins_number", Binary.class)
                    .getData());

            UUID fresh = patientRotation.rotateDataKey("default");
            MigrationReport report = patientMigrator.run();

            assertThat(report.byField().get("insurance.number").reencrypted()).isEqualTo(1);
            assertThat(encryptor.keyIdOf(patients.find(eq("_id", "p1")).first().get("ins_number", Binary.class)
                    .getData())).isEqualTo(fresh);
            assertThat(patientRotation.retireDataKey(old)).isTrue();
            assertThat(template.findById("p1", Patient.class).getInsurance().getNumber()).isEqualTo("INS-1");
        } finally {
            // other tests count values per key across the whole database
            patients.drop();
        }
    }

    private UUID keyIdOfSecret(String id) {
        return encryptor.keyIdOf(rawSecret(id));
    }

    private byte[] rawSecret(String id) {
        return template.getDb().getCollection("accounts").find(eq("_id", id)).first().get("secret", Binary.class).getData();
    }
}
