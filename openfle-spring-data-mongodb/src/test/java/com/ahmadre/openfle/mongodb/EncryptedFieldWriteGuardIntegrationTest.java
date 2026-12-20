/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.exists;
import static com.mongodb.client.model.Filters.in;
import static com.mongodb.client.model.Filters.type;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.format.Envelope;
import com.ahmadre.openfle.mongodb.sample.Account;
import com.ahmadre.openfle.mongodb.support.MongoContainer;
import com.mongodb.MongoNamespace;
import com.mongodb.WriteConcern;
import com.mongodb.client.ClientSession;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCluster;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Aggregates;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.IndexModel;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.InsertOneModel;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.ReplaceOptions;
import com.mongodb.client.model.UpdateManyModel;
import com.mongodb.client.model.UpdateOneModel;
import com.mongodb.client.model.UpdateOptions;
import com.mongodb.client.model.Updates;
import com.mongodb.client.model.bulk.ClientNamespacedWriteModel;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.bson.BsonDocument;
import org.bson.BsonType;
import org.bson.Document;
import org.bson.types.Binary;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

class EncryptedFieldWriteGuardIntegrationTest {

    private static final Binary OPENFLE_VALUE = new Binary(Envelope.BSON_SUBTYPE, new byte[] {1, 2, 3});

    private final List<EncryptedFieldLocation> locations =
            new EncryptedFieldScanner().scan(EncryptedFieldScannerTest.context(Account.class));
    private final MongoClient guarded = new EncryptedFieldWriteGuard(() -> locations).guard(MongoContainer.client());
    private final String databaseName = "guard_" + UUID.randomUUID().toString().replace("-", "");

    private MongoDatabase database;
    private MongoCollection<Document> accounts;

    @BeforeEach
    void setUp() {
        database = guarded.getDatabase(databaseName);
        accounts = database.getCollection("accounts");
        MongoContainer.client().getDatabase(databaseName).getCollection("accounts")
                .insertOne(new Document("_id", "a").append("secret", OPENFLE_VALUE).append("name", "n"));
    }

    @AfterEach
    void dropDatabase() {
        MongoContainer.client().getDatabase(databaseName).drop();
    }

    @Test
    void aGuardedClient_refusesAnUnencryptedValueForAnEncryptedField_andTheDocumentStaysAsItWas() {
        assertThatThrownBy(() -> accounts.updateOne(eq("_id", "a"), Updates.set("secret", "plain")))
                .isInstanceOf(UnencryptedWriteException.class).hasMessageContaining("accounts");
        assertThatThrownBy(() -> accounts.updateMany(eq("_id", "a"), Updates.inc("secret", 1)))
                .isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> accounts.findOneAndUpdate(eq("_id", "a"),
                List.of(BsonDocument.parse("{\"$set\": {\"secret\": \"$name\"}}"))))
                .isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> accounts.insertOne(new Document("_id", "b").append("secret", "plain")))
                .isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> accounts.insertMany(List.of(new Document("_id", "c").append("secret", "plain"))))
                .isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> accounts.replaceOne(eq("_id", "a"), new Document("secret", "plain"),
                new ReplaceOptions())).isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> accounts.findOneAndReplace(eq("_id", "a"), new Document("secret", "plain")))
                .isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> accounts.bulkWrite(List.of(
                new InsertOneModel<>(new Document("_id", "d").append("name", "ok")),
                new UpdateOneModel<>(eq("_id", "a"), Updates.set("profile.note", "plain")))))
                .isInstanceOf(UnencryptedWriteException.class);

        assertThat(accounts.countDocuments()).isEqualTo(1);
        assertThat(accounts.find(eq("_id", "a")).first().get("secret")).isEqualTo(OPENFLE_VALUE);
    }

    @Test
    void anUpsert_whoseFilterWouldPutAnUnencryptedValueIntoAnEncryptedField_isRefused() {
        UpdateOptions upsert = new UpdateOptions().upsert(true);
        assertThatThrownBy(() -> accounts.updateOne(eq("secret", "plain"), Updates.set("name", "x"), upsert))
                .isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> accounts.updateMany(eq("profile.note", "plain"), Updates.set("name", "x"), upsert))
                .isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> accounts.findOneAndUpdate(eq("secret", "plain"), Updates.set("name", "x"),
                new FindOneAndUpdateOptions().upsert(true))).isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> accounts.bulkWrite(List.of(new UpdateOneModel<>(eq("secret", "plain"),
                Updates.set("name", "x"), upsert)))).isInstanceOf(UnencryptedWriteException.class);

        assertThatThrownBy(() -> accounts.updateOne(eq("secret", "plain"), Updates.set("name", "x")))
                .isInstanceOf(EncryptedFieldNotQueryableException.class);
        assertThatThrownBy(() -> accounts.updateOne(in("secret", "plain"), Updates.set("name", "x"), upsert))
                .isInstanceOf(UnencryptedWriteException.class);
        accounts.updateOne(eq("_id", "g"), Updates.set("name", "x"), upsert);
        assertThat(accounts.countDocuments()).isEqualTo(2);
        assertThat(accounts.countDocuments(type("secret", BsonType.STRING))).isZero();
    }

    @Test
    void filtersSetLater_andArrayFilters_areChecked_beforeAnythingIsSent() {
        assertThatThrownBy(() -> accounts.find().filter(eq("secret", "plain")).first())
                .isInstanceOf(EncryptedFieldNotQueryableException.class);
        assertThatThrownBy(() -> accounts.find().sort(new Document("_id", 1)).filter(eq("profile.note", "plain"))
                .first()).isInstanceOf(EncryptedFieldNotQueryableException.class);
        assertThatThrownBy(() -> accounts.distinct("name", String.class).filter(eq("secret", "plain")).first())
                .isInstanceOf(EncryptedFieldNotQueryableException.class);
        assertThatThrownBy(() -> accounts.updateMany(new Document(), Updates.set("devices.$[d].token", null),
                new UpdateOptions().arrayFilters(List.of(eq("d.token", "plain")))))
                .isInstanceOf(EncryptedFieldNotQueryableException.class);
        assertThatThrownBy(() -> accounts.findOneAndUpdate(new Document(), Updates.set("devices.$[d].token", null),
                new FindOneAndUpdateOptions().arrayFilters(List.of(eq("d.token", "plain")))))
                .isInstanceOf(EncryptedFieldNotQueryableException.class);
        assertThatThrownBy(() -> accounts.bulkWrite(List.of(new UpdateManyModel<>(new Document(),
                Updates.set("devices.$[d].token", null),
                new UpdateOptions().arrayFilters(List.of(eq("d.token", "plain")))))))
                .isInstanceOf(EncryptedFieldNotQueryableException.class);

        assertThat(accounts.find().filter(eq("name", "x")).first()).isNull();
    }

    @Test
    void copiesOfTheClient_projections_bounds_indexes_views_andPull_areChecked() {
        MongoCluster copy = guarded.withWriteConcern(WriteConcern.MAJORITY).withTimeout(30, TimeUnit.SECONDS);
        assertThat(copy).isInstanceOf(EncryptedFieldWriteGuard.Guarded.class);
        MongoCollection<Document> viaCopy = copy.getDatabase(databaseName).getCollection("accounts");
        assertThatThrownBy(() -> viaCopy.updateOne(eq("_id", "a"), Updates.set("secret", "plain")))
                .isInstanceOf(UnencryptedWriteException.class);
        List<ClientNamespacedWriteModel> models = List.of(ClientNamespacedWriteModel.insertOne(
                new MongoNamespace(databaseName, "others"), new Document("secret", "plain")));
        assertThatThrownBy(() -> copy.bulkWrite(models)).isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> guarded.bulkWrite(models)).isInstanceOf(UnencryptedWriteException.class);
        assertThatThrownBy(() -> accounts.find().projection(Projections.elemMatch("devices", eq("token", "plain")))
                .first()).isInstanceOf(EncryptedFieldNotQueryableException.class);
        assertThatThrownBy(() -> accounts.find().hint(new Document("secret", 1)).min(new Document("secret", "p"))
                .first()).isInstanceOf(EncryptedFieldNotQueryableException.class);
        assertThatThrownBy(() -> accounts.createIndex(Indexes.ascending("name"),
                new IndexOptions().partialFilterExpression(eq("secret", "plain"))))
                .isInstanceOf(EncryptedFieldNotQueryableException.class);
        assertThatThrownBy(() -> accounts.createIndexes(List.of(new IndexModel(Indexes.ascending("name"),
                new IndexOptions().partialFilterExpression(eq("devices.token", "plain"))))))
                .isInstanceOf(EncryptedFieldNotQueryableException.class);
        assertThatThrownBy(() -> database.createView("plainView", "accounts",
                List.of(Aggregates.match(eq("secret", "plain"))))).isInstanceOf(EncryptedFieldNotQueryableException.class);
        assertThatThrownBy(() -> accounts.updateOne(eq("_id", "a"),
                Updates.pull("devices", new Document("token", "plain"))))
                .isInstanceOf(EncryptedFieldNotQueryableException.class);

        accounts.createIndex(Indexes.ascending("name"), new IndexOptions().partialFilterExpression(exists("secret")));
        database.createView("namedView", "accounts", List.of(Aggregates.match(eq("name", "n"))));
        accounts.updateOne(eq("_id", "a"), Updates.pull("devices", new Document("name", "x")));
        assertThat(accounts.find().projection(Projections.elemMatch("devices", eq("name", "x"))).first()).isNotNull();
        assertThat(viaCopy.find(eq("_id", "a")).first()).isNotNull();
        assertThat(database.listCollectionNames()).contains("namedView").doesNotContain("plainView");
        assertThat(database.getCollection("others").countDocuments()).isZero();
    }

    @Test
    void collectionsAndDatabasesDerivedFromAGuardedOne_andWritesInASession_areGuarded_too() {
        MongoCollection<Document> derived = guarded.getDatabase(databaseName).withWriteConcern(WriteConcern.MAJORITY)
                .getCollection("accounts").withWriteConcern(WriteConcern.W1);
        assertThatThrownBy(() -> derived.updateOne(eq("_id", "a"), Updates.set("secret", "plain")))
                .isInstanceOf(UnencryptedWriteException.class);
        MongoCollection<BsonDocument> typed = database.getCollection("accounts", BsonDocument.class);
        assertThatThrownBy(() -> typed.insertOne(BsonDocument.parse("{\"_id\": \"e\", \"secret\": \"plain\"}")))
                .isInstanceOf(UnencryptedWriteException.class);
        try (ClientSession session = guarded.startSession()) {
            assertThatThrownBy(() -> accounts.updateOne(session, eq("_id", "a"), Updates.set("secret", "plain")))
                    .isInstanceOf(UnencryptedWriteException.class);
        }
    }

    @Test
    void openFleValues_null_unset_andOtherFieldsAndCollections_areWritten() {
        accounts.updateOne(eq("_id", "a"), Updates.combine(Updates.set("secret", OPENFLE_VALUE),
                Updates.set("name", "renamed"), Updates.unset("blob")));
        accounts.insertOne(new Document("_id", "f").append("secret", null).append("profile",
                new Document("note", OPENFLE_VALUE)));
        database.getCollection("others").insertOne(new Document("secret", "plain"));

        assertThat(accounts.find(eq("_id", "a")).first().getString("name")).isEqualTo("renamed");
        assertThat(accounts.countDocuments()).isEqualTo(2);
        assertThat(database.getCollection("others").countDocuments()).isEqualTo(1);
    }
}
