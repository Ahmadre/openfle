/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.sample;

import static org.assertj.core.api.Assertions.assertThat;

import com.ahmadre.openfle.core.key.DataKeyStore;
import com.ahmadre.openfle.core.key.StoredDataKey;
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
    void startWithMigrationProfile_onPlaintextData_encryptsEverything_andReadsIt() {
        try (var app = start("migration")) {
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
    void secondStartWithoutProfile_rejectsPlaintext_andReadsEverything() {
        try (var app = start()) {
            assertThat(app.getEnvironment().getProperty("openfle.plaintext-read")).isNull();
            assertThat(emailsReadBy(app)).isEqualTo(EMAILS);
        }
    }

    @Test
    @Order(3)
    void rotationProfile_rewrapsTheDataKeys_andRotatedProfileReadsWithoutTheOldMasterKey() {
        try (var app = start("rotation")) {
            assertThat(app.getBean(DataKeyStore.class).findAll()).isNotEmpty()
                    .extracting(StoredDataKey::masterKeyId).containsOnly("2027-01");
        }

        try (var app = start("rotated")) {
            assertThat(app.getEnvironment().getProperty("openfle.master-keys[1].id")).isNull();
            assertThat(emailsReadBy(app)).isEqualTo(EMAILS);
        }
    }

    @Test
    @Order(4)
    void replaceDataKey_encryptsEveryValueAgain_andDeletesTheOldKey() {
        try (var app = start("rotated")) {
            DataKeyStore store = app.getBean(DataKeyStore.class);
            UUID before = store.findActive("default").orElseThrow().id();

            UUID deleted = app.getBean(DataKeyMaintenance.class).replaceDataKey("default");

            assertThat(deleted).isEqualTo(before);
            assertThat(store.findById(before)).isEmpty();
            assertThat(store.findActive("default").orElseThrow().id()).isNotEqualTo(before);
            assertThat(emailsReadBy(app)).isEqualTo(EMAILS);
        }
    }

    /**
     * Starts the sample with its own property files. The master keys come in the way the files expect them, as
     * OPENFLE_MASTER_KEY and OPENFLE_NEW_MASTER_KEY; command line arguments stand in for environment variables.
     */
    private static ConfigurableApplicationContext start(String... profiles) {
        return new SpringApplicationBuilder(SampleApplication.class).web(WebApplicationType.NONE)
                .profiles(profiles)
                .run("--spring.mongodb.uri=" + uri, "--OPENFLE_MASTER_KEY=" + OLD_MASTER,
                        "--OPENFLE_NEW_MASTER_KEY=" + NEW_MASTER);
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
