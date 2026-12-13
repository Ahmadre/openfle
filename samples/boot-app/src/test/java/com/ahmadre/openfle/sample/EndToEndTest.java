/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.sample;

import static org.assertj.core.api.Assertions.assertThat;

import com.ahmadre.openfle.core.key.DataKeyStore;
import com.ahmadre.openfle.core.key.StoredDataKey;
import com.ahmadre.openfle.mongodb.FieldMigrator;
import com.ahmadre.openfle.mongodb.KeyRotation;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import org.bson.BsonDocument;
import org.bson.BsonValue;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.boot.WebApplicationType;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.context.ConfigurableApplicationContext;
import org.testcontainers.mongodb.MongoDBContainer;

/**
 * The life of an application against a real MongoDB, one start after the other on the same database: plaintext is
 * migrated, then rejected, the master key changes, and a data key is rotated and retired.
 */
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class EndToEndTest {

    private static final MongoDBContainer MONGO = new MongoDBContainer("mongo:8.0");
    private static final String OLD_MASTER = key((byte) 0x31);
    private static final String NEW_MASTER = key((byte) 0x32);
    private static final Map<String, String> EMAILS = Map.of("c1", "ada@example.org", "c2", "grace@example.org",
            "c3", "linus@example.org");

    private static String uri;
    private static MongoClient client;
    private static MongoDatabase database;

    @BeforeAll
    static void startMongo() {
        MONGO.start();
        uri = MONGO.getReplicaSetUrl("sample");
        client = MongoClients.create(MONGO.getConnectionString());
        database = client.getDatabase("sample");
        EMAILS.forEach((id, email) -> database.getCollection("customers")
                .insertOne(new Document("_id", id).append("name", id.toUpperCase()).append("email", email)));
    }

    @AfterAll
    static void stopMongo() {
        client.close();
        MONGO.stop();
    }

    @Test
    @Order(1)
    void startWithAccept_onPlaintextData_encryptsEverything_andReadsIt() {
        try (var app = start("openfle.plaintext-read=accept", "openfle.master-keys[0].id=2026-12",
                "openfle.master-keys[0].value=" + OLD_MASTER)) {
            assertThat(rawEmails()).hasSize(3).allSatisfy(stored -> {
                assertThat(stored.isBinary()).isTrue();
                assertThat(stored.asBinary().getType()).isEqualTo((byte) 0x80);
            });
            assertThat(rawEmails().toString()).doesNotContain("example.org");
            assertThat(emailsReadBy(app)).isEqualTo(EMAILS);
        }
    }

    @Test
    @Order(2)
    void secondStartWithReject_readsEverything() {
        try (var app = start("openfle.plaintext-read=reject", "openfle.master-keys[0].id=2026-12",
                "openfle.master-keys[0].value=" + OLD_MASTER)) {
            assertThat(emailsReadBy(app)).isEqualTo(EMAILS);
        }
    }

    @Test
    @Order(3)
    void newActiveMasterKey_rewrapsTheDataKeys_andTheOldMasterKeyCanGo() {
        try (var app = start("openfle.master-keys[0].id=2026-12", "openfle.master-keys[0].value=" + OLD_MASTER,
                "openfle.master-keys[1].id=2027-01", "openfle.master-keys[1].value=" + NEW_MASTER,
                "openfle.active-master-key=2027-01")) {
            assertThat(app.getBean(DataKeyStore.class).findAll()).isNotEmpty()
                    .extracting(StoredDataKey::masterKeyId).containsOnly("2027-01");
        }

        try (var app = start("openfle.master-keys[0].id=2027-01", "openfle.master-keys[0].value=" + NEW_MASTER)) {
            assertThat(emailsReadBy(app)).isEqualTo(EMAILS);
        }
    }

    @Test
    @Order(4)
    void dataKeyRotation_thenMigration_letsTheOldDataKeyBeRetired() {
        try (var app = start("openfle.master-keys[0].id=2027-01", "openfle.master-keys[0].value=" + NEW_MASTER)) {
            DataKeyStore store = app.getBean(DataKeyStore.class);
            UUID old = store.findActive("default").orElseThrow().id();

            UUID fresh = app.getBean(KeyRotation.class).rotateDataKey("default");
            app.getBean(FieldMigrator.class).run();

            assertThat(fresh).isNotEqualTo(old);
            assertThat(app.getBean(KeyRotation.class).retireDataKey(old)).isTrue();
            assertThat(store.findById(old)).isEmpty();
            assertThat(emailsReadBy(app)).isEqualTo(EMAILS);
        }
    }

    private static ConfigurableApplicationContext start(String... properties) {
        List<String> all = new ArrayList<>(Arrays.asList(properties));
        all.add("spring.mongodb.uri=" + uri);
        // As command line arguments, so they win over application.properties.
        return new SpringApplicationBuilder(SampleApplication.class).web(WebApplicationType.NONE)
                .run(all.stream().map(property -> "--" + property).toArray(String[]::new));
    }

    private static Map<String, String> emailsReadBy(ConfigurableApplicationContext app) {
        var emails = new TreeMap<String, String>();
        app.getBean(CustomerRepository.class).findAll().forEach(customer -> emails.put(customer.id(),
                customer.email()));
        return emails;
    }

    private static List<BsonValue> rawEmails() {
        List<BsonValue> values = new ArrayList<>();
        database.getCollection("customers", BsonDocument.class).find()
                .forEach(document -> values.add(document.get("email")));
        return values;
    }

    private static String key(byte fill) {
        byte[] bytes = new byte[32];
        Arrays.fill(bytes, fill);
        return Base64.getEncoder().encodeToString(bytes);
    }
}
