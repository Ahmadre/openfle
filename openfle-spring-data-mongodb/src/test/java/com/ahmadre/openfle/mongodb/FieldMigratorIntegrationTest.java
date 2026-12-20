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
import com.ahmadre.openfle.core.key.LocalKeyEncryptor;
import com.ahmadre.openfle.core.key.UnknownDataKeyException;
import com.ahmadre.openfle.mongodb.sample.Account;
import com.ahmadre.openfle.mongodb.sample.Device;
import com.ahmadre.openfle.mongodb.support.MongoIntegrationTest;
import com.ahmadre.openfle.mongodb.support.OpenFleTestApplication;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Updates;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import org.bson.Document;
import org.bson.types.Binary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import com.mongodb.client.MongoClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;

@SpringBootTest(classes = OpenFleTestApplication.class)
@ExtendWith(OutputCaptureExtension.class)
class FieldMigratorIntegrationTest extends MongoIntegrationTest {

    @Autowired
    MongoTemplate template;

    @Autowired
    MongoDatabaseFactory databaseFactory;

    @Autowired
    MongoClient mongoClient;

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

    @BeforeEach
    void setUp() {
        raw().drop();
        migrator = migrator(encryptor, 200);
    }

    @Test
    void run_encryptsPlaintextOnRootNestedAndListFields_andSecondRunChangesNothing() {
        raw().insertOne(new Document("_id", "a1").append("secret", "plain").append("profile", new Document("note", "n"))
                .append("devices", List.of(new Document("token", "t1"), new Document("token", "t2"))));

        MigrationReport first = migrator.run();

        assertThat(first.byField().get("account.secret").encrypted()).isEqualTo(1);
        assertThat(first.byField().get("profile.note").encrypted()).isEqualTo(1);
        assertThat(first.byField().get("device.token").encrypted()).isEqualTo(2);
        Account account = template.findById("a1", Account.class);
        assertThat(account.getSecret()).isEqualTo("plain");
        assertThat(account.getProfile().getNote()).isEqualTo("n");
        assertThat(account.getDevices()).extracting(Device::getToken).containsExactly("t1", "t2");
        assertThat(migrator.countPlaintext()).isZero();
        assertThat(migrator.run().byField().values())
                .allMatch(c -> c.encrypted() + c.converted() + c.reencrypted() + c.skipped() + c.failed() == 0);
    }

    @Test
    void run_throughAGuardedClient_encryptsPlaintextOnRootNestedAndListFields() {
        raw().insertOne(new Document("_id", "g1").append("secret", "plain").append("profile", new Document("note", "n"))
                .append("devices", List.of(new Document("token", "t1"), new Document("token", "t2"))));
        mappingContext.getPersistentEntity(Account.class);
        var locations = new EncryptedFieldScanner().scan(mappingContext).stream()
                .filter(location -> location.collection().equals("accounts")).toList();
        MongoClient guarded = new EncryptedFieldWriteGuard(() -> locations).guard(mongoClient);
        var guardedMigrator = new FieldMigrator(
                new SimpleMongoClientDatabaseFactory(guarded, databaseFactory.getMongoDatabase().getName()),
                locations, encryptor, legacyReaders, 200, PlaintextRead.ACCEPT);

        MigrationReport report = guardedMigrator.run();

        assertThat(report.byField().get("account.secret").encrypted()).isEqualTo(1);
        assertThat(report.byField().get("profile.note").encrypted()).isEqualTo(1);
        assertThat(report.byField().get("device.token").encrypted()).isEqualTo(2);
        assertThat(report.byField().values()).allMatch(c -> c.skipped() + c.failed() == 0);
        assertThat(template.findById("g1", Account.class).getProfile().getNote()).isEqualTo("n");
    }

    @Test
    void run_throughAGuardedClient_countsADocumentFailed_whenAValueNextToAChangedOneStaysUnencrypted(
            CapturedOutput output) {
        List<Document> devices = List.of(new Document("token", "legacy:cba"),
                new Document("token", "Planted-Plaintext-4712"));
        raw().insertOne(new Document("_id", "m1").append("devices", devices));
        raw().insertOne(new Document("_id", "m2").append("secret", "legacy:cba"));
        mappingContext.getPersistentEntity(Account.class);
        var locations = new EncryptedFieldScanner().scan(mappingContext).stream()
                .filter(location -> location.collection().equals("accounts")).toList();
        MongoClient guarded = new EncryptedFieldWriteGuard(() -> locations).guard(mongoClient);
        var guardedMigrator = new FieldMigrator(
                new SimpleMongoClientDatabaseFactory(guarded, databaseFactory.getMongoDatabase().getName()),
                locations, encryptor, legacyReaders, 200);

        MigrationReport report = guardedMigrator.run();

        assertThat(report.byField().get("device.token").failed()).isEqualTo(2);
        assertThat(report.byField().get("device.token").converted()).isZero();
        assertThat(report.byField().get("account.secret").converted()).isEqualTo(1);
        assertThat(raw().find(eq("_id", "m1")).first().getList("devices", Document.class)).isEqualTo(devices);
        assertThat(output.getAll()).contains("write guard refused").doesNotContain("Planted-Plaintext-4712");
    }

    @Test
    void run_whenTheDocumentChangesBetweenReadAndWrite_skipsIt_andKeepsTheNewerValue() {
        raw().insertOne(new Document("_id", "c1").append("secret", "old-plain"));
        AtomicBoolean once = new AtomicBoolean();
        migrator.beforeWrite((collection, id) -> {
            if (once.compareAndSet(false, true)) {
                raw().updateOne(eq("_id", "c1"), Updates.set("secret", "newer-plain"));
            }
        });

        MigrationReport report = migrator.run();

        assertThat(report.byField().get("account.secret").skipped()).isEqualTo(1);
        assertThat(report.remaining()).isEqualTo(1);
        assertThat(raw().find(eq("_id", "c1")).first().getString("secret")).isEqualTo("newer-plain");
        assertThat(migrator.run().byField().get("account.secret").encrypted()).isEqualTo(1);
        assertThat(template.findById("c1", Account.class).getSecret()).isEqualTo("newer-plain");
    }

    @Test
    void run_whenTheKeyCollectionWasEmptied_leavesValuesUntouched_andCountsThemFailed() {
        // a key collection of its own, so that emptying it leaves the shared test context alone
        var ownStore = new MongoDataKeyStore(databaseFactory, "openfle_keys_emptied");
        var master = new LocalKeyEncryptor(Map.of("test", OpenFleTestApplication.masterKey()), "test");
        var writer = new FieldEncryptor(new DataKeys(ownStore, master, Duration.ofMinutes(5), Clock.systemUTC()));
        Binary before = new Binary((byte) 0x80, writer.encrypt("kept", FieldContext.of("account.secret")));
        raw().insertOne(new Document("_id", "k1").append("secret", before));
        databaseFactory.getMongoDatabase().getCollection("openfle_keys_emptied").drop();
        var freshEncryptor = new FieldEncryptor(new DataKeys(ownStore, master, Duration.ofMinutes(5), Clock.systemUTC()));

        MigrationReport report = migrator(freshEncryptor, 200).run();

        assertThat(report.byField().get("account.secret").failed()).isEqualTo(1);
        assertThat(raw().find(eq("_id", "k1")).first().get("secret", Binary.class)).isEqualTo(before);
        var keyId = freshEncryptor.keyIdOf(before.getData());
        assertThatThrownBy(() -> freshEncryptor.decryptString(before.getData(), FieldContext.of("account.secret")))
                .isInstanceOf(UnknownDataKeyException.class)
                .hasMessageContaining(keyId.toString());
    }

    @Test
    void run_convertsLegacyValues() {
        raw().insertOne(new Document("_id", "g1").append("secret", "legacy:cba"));

        assertThat(migrator.run().byField().get("account.secret").converted()).isEqualTo(1);

        assertThat(raw().find(eq("_id", "g1")).first().get("secret", Binary.class).getType()).isEqualTo((byte) 0x80);
        assertThat(template.findById("g1", Account.class).getSecret()).isEqualTo("abc");
    }

    @Test
    void run_reencryptsValuesOfADemotedKey() {
        template.save(new Account("r1", "rotated"));
        var oldKey = keyIdOfSecret("r1");
        dataKeys.rotate("default");

        assertThat(migrator.run().byField().get("account.secret").reencrypted()).isEqualTo(1);

        assertThat(keyIdOfSecret("r1")).isNotEqualTo(oldKey).isEqualTo(dataKeys.active("default").id());
        assertThat(migrator.countValuesUsingKey(oldKey)).isZero();
        assertThat(template.findById("r1", Account.class).getSecret()).isEqualTo("rotated");
    }

    @Test
    void run_encryptsPlaintextByteArrays() {
        raw().insertOne(new Document("_id", "y1").append("blob", new Binary(new byte[] {1, 2, 3})));

        assertThat(migrator.run().byField().get("account.blob").encrypted()).isEqualTo(1);

        assertThat(template.findById("y1", Account.class).getBlob()).containsExactly(1, 2, 3);
    }

    @Test
    void run_leavesNullAndMissingFieldsAlone() {
        raw().insertOne(new Document("_id", "n1").append("secret", null).append("devices", List.of()));
        raw().insertOne(new Document("_id", "n2").append("profile", new Document()));

        MigrationReport report = migrator.run();

        assertThat(report.byField().values())
                .allMatch(c -> c.encrypted() + c.converted() + c.reencrypted() + c.skipped() + c.failed() == 0);
        assertThat(raw().find(eq("_id", "n1")).first()).containsEntry("secret", null);
    }

    @Test
    void run_over450DocumentsWithBatchSize200_handlesAll() {
        List<Document> documents = new ArrayList<>();
        for (int i = 0; i < 450; i++) {
            documents.add(new Document("_id", i).append("secret", "plain-" + i));
        }
        raw().insertMany(documents);

        assertThat(migrator(encryptor, 200).run().byField().get("account.secret").encrypted()).isEqualTo(450);

        assertThat(migrator.countPlaintext()).isZero();
        assertThat(template.findById(449, Account.class).getSecret()).isEqualTo("plain-449");
    }

    @Test
    void run_logsOnlyFieldNamesAndCounts(CapturedOutput output) {
        raw().insertOne(new Document("_id", "l1").append("secret", "Top-Secret-Plaintext-0815"));

        migrator.run();

        assertThat(output.getAll()).contains("account.secret").contains("encrypted=1")
                .doesNotContain("Top-Secret-Plaintext-0815");
    }

    @Test
    void run_withPlaintextReadReject_leavesPlaintextAlone_countsItAsFailed_andWarnsWithoutTheValue(
            CapturedOutput output) {
        raw().insertOne(new Document("_id", "r1").append("secret", "Planted-Plaintext-4711"));
        mappingContext.getPersistentEntity(Account.class);
        var locations = new EncryptedFieldScanner().scan(mappingContext).stream()
                .filter(location -> location.collection().equals("accounts")).toList();
        var rejecting = new FieldMigrator(databaseFactory, locations, encryptor, legacyReaders, 100);

        MigrationReport report = rejecting.run();

        assertThat(raw().find(eq("_id", "r1")).first().get("secret")).isEqualTo("Planted-Plaintext-4711");
        assertThat(report.byField().get("account.secret").encrypted()).isZero();
        assertThat(report.byField().get("account.secret").failed()).isEqualTo(1);
        assertThat(output.getAll()).contains("account.secret=1").contains("plaintext-read is reject")
                .doesNotContain("Planted-Plaintext-4711");
    }

    private FieldMigrator migrator(FieldEncryptor fieldEncryptor, int batchSize) {
        mappingContext.getPersistentEntity(Account.class);
        var locations = new EncryptedFieldScanner().scan(mappingContext).stream()
                .filter(location -> location.collection().equals("accounts")).toList();
        return new FieldMigrator(databaseFactory, locations, fieldEncryptor, legacyReaders, batchSize,
                PlaintextRead.ACCEPT);
    }

    private java.util.UUID keyIdOfSecret(String id) {
        return encryptor.keyIdOf(raw().find(eq("_id", id)).first().get("secret", Binary.class).getData());
    }

    private MongoCollection<Document> raw() {
        return template.getDb().getCollection("accounts");
    }
}
