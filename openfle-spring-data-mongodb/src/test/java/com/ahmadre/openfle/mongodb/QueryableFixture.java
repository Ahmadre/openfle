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
import com.ahmadre.openfle.core.key.KeyEncryptor;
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
    static final KeyEncryptor MASTER = new LocalKeyEncryptor(Map.of("m", new byte[32]), "m");

    final TestTime time = new TestTime();
    final MongoDatabaseFactory factory = MongoContainer.freshDatabase();
    final MongoDataKeyStore keyStore = new MongoDataKeyStore(factory, "openfle_keys");
    final MongoFieldModeStore register = new MongoFieldModeStore(factory, "openfle_fields");

    /** One application instance. */
    final class Instance {
        final DataKeys keys;
        final FieldEncryptor encryptor;
        final List<EncryptedFieldLocation> locations;

        Instance(Class<?>... types) {
            this(MASTER, types);
        }

        Instance(KeyEncryptor master, Class<?>... types) {
            keys = new DataKeys(keyStore, master, TTL, time.clock, Set.of(), time.nanoTime);
            encryptor = new FieldEncryptor(keys, new FieldModes(register, TTL, time.clock, time.nanoTime));
            locations = new EncryptedFieldScanner().scan(EncryptedFieldScannerTest.context(types));
        }

        FieldContext context() {
            return locations.get(0).context();
        }

        FieldContext context(String name) {
            return locations.stream().map(EncryptedFieldLocation::context).filter(c -> c.name().equals(name))
                    .findFirst().orElseThrow();
        }

        KeyRotation rotation() {
            return new KeyRotation(keys, migrator());
        }

        FieldModeSwitch modeSwitch() {
            return new FieldModeSwitch(encryptor.modes(), migrator());
        }

        /** Inserts a document with each named field encrypted as this instance writes it. */
        void insert(String collection, String id, Map<String, String> fields) {
            Document document = new Document("_id", id);
            fields.forEach((field, value) -> document.append(field.substring(field.indexOf('.') + 1),
                    new Binary(Envelope.BSON_SUBTYPE, encryptor.encrypt(value, context(field)))));
            collection(collection).insertOne(document);
        }

        String read(String collection, String id, String field) {
            byte[] stored = collection(collection).find(eq("_id", id)).first()
                    .get(field.substring(field.indexOf('.') + 1), Binary.class).getData();
            return encryptor.decryptString(stored, context(field));
        }

        List<String> search(String collection, String field, String value) {
            byte[] search = encryptor.searchValue(value, context(field));
            return collection(collection).find(eq(field.substring(field.indexOf('.') + 1),
                    new Binary(Envelope.BSON_SUBTYPE, search)))
                    .map(d -> d.getString("_id")).into(new ArrayList<>()).stream().sorted().toList();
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
            if (!(document.get("email") instanceof Binary)) {
                continue;
            }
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

    /** @return the id of the data key of each document's email, in {@code _id} order */
    List<java.util.UUID> keyIds(String collection) {
        List<java.util.UUID> found = new ArrayList<>();
        for (Document document : collection(collection).find().sort(new Document("_id", 1))) {
            found.add(Envelope.parse(document.get("email", Binary.class).getData()).keyId());
        }
        return found;
    }

    @org.springframework.data.mongodb.core.mapping.Document("members")
    static class Member {
        @Id
        String id;

        @EncryptedField(value = "member.email", queryable = true)
        String email;

        @EncryptedField(value = "member.status", queryable = true)
        String status;

        String nickname;
    }

    @org.springframework.data.mongodb.core.mapping.Document("guests")
    static class GuestQueryable {
        @Id
        String id;

        @EncryptedField(value = "person.email", queryable = true)
        String email;
    }
}
