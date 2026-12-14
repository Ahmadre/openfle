/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static com.mongodb.client.model.Filters.eq;

import com.ahmadre.openfle.core.FieldContext;
import com.ahmadre.openfle.core.FieldEncryptor;
import com.ahmadre.openfle.core.FieldModes;
import com.ahmadre.openfle.core.format.Envelope;
import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.core.key.LocalKeyEncryptor;
import com.ahmadre.openfle.mongodb.support.MongoContainer;
import com.ahmadre.openfle.mongodb.support.TestTime;
import com.mongodb.client.MongoCollection;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bson.Document;
import org.bson.types.Binary;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.MongoDatabaseFactory;

/**
 * Several application instances on one database: each has its own caches and its own view of the shared key store
 * and register of field modes. Values are written and searched on raw documents.
 */
final class QueryableFixture {

    static final Duration TTL = Duration.ofMinutes(5);
    static final FieldContext RANDOM = new FieldContext("person.email", "default");
    static final FieldContext QUERYABLE = new FieldContext("person.email", "default", true);

    final TestTime time = new TestTime();
    final MongoDatabaseFactory factory = MongoContainer.freshDatabase();
    final MongoDataKeyStore keyStore = new MongoDataKeyStore(factory, "openfle_keys");
    final MongoFieldModeStore register = new MongoFieldModeStore(factory, "openfle_fields");

    /** One application instance. */
    final class Instance {
        final DataKeys keys = new DataKeys(keyStore, new LocalKeyEncryptor(Map.of("m", new byte[32]), "m"), TTL,
                time.clock, Set.of(), time.nanoTime);
        final FieldEncryptor encryptor = new FieldEncryptor(keys, new FieldModes(register, TTL, time.clock,
                time.nanoTime));
        final List<EncryptedFieldLocation> locations;

        Instance(Class<?>... types) {
            locations = new EncryptedFieldScanner().scan(EncryptedFieldScannerTest.context(types));
        }

        FieldContext context() {
            return locations.get(0).context();
        }

        List<FieldModeReconciler.Mismatch> start() {
            return new FieldModeReconciler(encryptor.modes()).reconcile(locations);
        }

        FieldMigrator migrator() {
            return new FieldMigrator(factory, locations, encryptor, List.of(), 100, PlaintextRead.ACCEPT);
        }

        MigrationReport.Counts migrate() {
            return migrator().run().byField().get(context().name());
        }

        void store(String collection, String id, String email) {
            collection(collection).insertOne(new Document("_id", id)
                    .append("email", new Binary(Envelope.BSON_SUBTYPE, encryptor.encrypt(email, context()))));
        }

        List<String> search(String collection, String email) {
            byte[] value = encryptor.searchValue(email, QUERYABLE);
            return collection(collection).find(eq("email", new Binary(Envelope.BSON_SUBTYPE, value)))
                    .map(d -> d.getString("_id")).into(new ArrayList<>()).stream().sorted().toList();
        }
    }

    MongoCollection<Document> collection(String name) {
        return factory.getMongoDatabase().getCollection(name);
    }

    /** @return the algorithm byte of each document's email, in {@code _id} order, as {@code id=02} */
    List<String> algorithms(String collection) {
        List<String> found = new ArrayList<>();
        for (Document document : collection(collection).find().sort(new Document("_id", 1))) {
            byte[] stored = document.get("email", Binary.class).getData();
            found.add(document.getString("_id") + "="
                    + HexFormat.of().toHexDigits(Envelope.parse(stored).algorithm().code()));
        }
        return found;
    }

    @org.springframework.data.mongodb.core.mapping.Document("people")
    static class PersonRandom {
        @Id
        String id;

        @EncryptedField("person.email")
        String email;
    }

    @org.springframework.data.mongodb.core.mapping.Document("people")
    static class PersonQueryable {
        @Id
        String id;

        @EncryptedField(value = "person.email", queryable = true)
        String email;
    }

    @org.springframework.data.mongodb.core.mapping.Document("guests")
    static class GuestQueryable {
        @Id
        String id;

        @EncryptedField(value = "person.email", queryable = true)
        String email;
    }
}
