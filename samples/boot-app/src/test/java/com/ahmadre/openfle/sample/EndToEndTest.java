/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.sample;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.key.DataKeyStore;
import com.ahmadre.openfle.core.key.StoredDataKey;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoDatabase;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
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
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Window;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.mongodb.MongoDBContainer;

/**
 * The life of an application against a real MongoDB, one start after the other on the same database: plaintext is
 * migrated, then rejected, accounts are searched by their encrypted e-mail address, the master key changes, a data key
 * is rotated and retired, and the data keys move to OpenBao Transit.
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
    void queryableField_findsByEmail_refusesADuplicate_andPagesWithAKeyset() {
        try (var app = start()) {
            AccountRepository accounts = app.getBean(AccountRepository.class);
            List<String> emails = new ArrayList<>();
            for (int i = 0; i < 45; i++) {
                String email = Account.normalize("User" + i + "@Example.org");
                accounts.save(new Account("a%02d".formatted(i), email, "free"));
                emails.add(email);
            }

            assertThat(accounts.findByEmail(Account.normalize(" USER7@example.org ")).map(Account::id))
                    .hasValue("a07");
            assertThatThrownBy(() -> accounts.insert(new Account("x", Account.normalize("user7@example.org"), "pro")))
                    .isInstanceOf(DuplicateKeyException.class);

            List<String> found = new ArrayList<>();
            Window<Account> page = accounts.findTop20ByEmailInOrderByIdAsc(emails, ScrollPosition.keyset());
            while (!page.isEmpty()) {
                page.forEach(account -> found.add(account.id()));
                if (!page.hasNext()) {
                    break;
                }
                page = accounts.findTop20ByEmailInOrderByIdAsc(emails, page.positionAt(page.size() - 1));
            }
            assertThat(found).hasSize(45).isSorted();

            List<BsonValue> stored = new ArrayList<>();
            database.getCollection("accounts", BsonDocument.class).find()
                    .forEach(document -> stored.add(document.get("email")));
            assertThat(stored).allSatisfy(value -> assertThat(value.asBinary().getData()[3]).isEqualTo((byte) 0x02));
            assertThat(stored.toString()).doesNotContain("example.org");
        }
    }

    @Test
    @Order(4)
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
    @Order(5)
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

    @Test
    @Order(6)
    void openBaoProfile_movesEveryDataKeyToOpenBao_andTheLocalMasterKeyIsNoLongerNeeded() throws Exception {
        try (var bao = new GenericContainer<>("quay.io/openbao/openbao:2.7.3")
                .withEnv("BAO_DEV_ROOT_TOKEN_ID", "root-token-for-tests-only")
                .withCommand("server", "-dev", "-dev-listen-address=0.0.0.0:8200")
                .withExposedPorts(8200)
                .waitingFor(Wait.forHttp("/v1/sys/health").forStatusCode(200))) {
            bao.start();
            String address = "http://127.0.0.1:" + bao.getMappedPort(8200);
            openBao(address, "sys/mounts/transit", "{\"type\":\"transit\"}");
            openBao(address, "transit/keys/openfle-sample", "{\"type\":\"aes256-gcm96\"}");
            Path tokenFile = Files.createTempFile("openbao", ".token");
            Files.writeString(tokenFile, "root-token-for-tests-only");
            String[] openBao = {"--OPENBAO_ADDR=" + address, "--OPENBAO_TOKEN_FILE=" + tokenFile};

            try (var app = start(NEW_MASTER, openBao, "rotated", "openbao")) {
                assertThat(app.getBean(DataKeyStore.class).findAll()).isNotEmpty()
                        .extracting(StoredDataKey::masterKeyId).containsOnly("openbao:transit/openfle-sample");
                assertThat(emailsReadBy(app)).isEqualTo(EMAILS);
            }

            try (var app = start(key((byte) 0x7f), openBao, "rotated", "openbao")) {
                assertThat(emailsReadBy(app)).isEqualTo(EMAILS);
            }
            Files.delete(tokenFile);
        }
    }

    /**
     * Starts the sample with its own property files. The master keys come in the way the files expect them, as
     * OPENFLE_MASTER_KEY and OPENFLE_NEW_MASTER_KEY; command line arguments stand in for environment variables.
     */
    private static ConfigurableApplicationContext start(String... profiles) {
        return start(NEW_MASTER, new String[0], profiles);
    }

    private static ConfigurableApplicationContext start(String newMaster, String[] more, String... profiles) {
        List<String> args = new ArrayList<>(List.of("--spring.mongodb.uri=" + uri,
                "--OPENFLE_MASTER_KEY=" + OLD_MASTER, "--OPENFLE_NEW_MASTER_KEY=" + newMaster));
        args.addAll(List.of(more));
        return new SpringApplicationBuilder(SampleApplication.class).web(WebApplicationType.NONE)
                .profiles(profiles)
                .run(args.toArray(String[]::new));
    }

    private static void openBao(String address, String path, String json) throws Exception {
        var response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(address + "/v1/" + path))
                .header("X-Vault-Token", "root-token-for-tests-only")
                .POST(HttpRequest.BodyPublishers.ofString(json)).build(), HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isLessThan(300);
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
