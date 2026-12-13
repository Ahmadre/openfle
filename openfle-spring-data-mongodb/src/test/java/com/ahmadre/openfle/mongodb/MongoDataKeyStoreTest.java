/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static org.assertj.core.api.Assertions.assertThat;

import com.ahmadre.openfle.core.key.StoredDataKey;
import com.ahmadre.openfle.mongodb.support.MongoContainer;
import com.mongodb.MongoClientSettings;
import com.mongodb.ConnectionString;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.bson.BsonBinarySubType;
import org.bson.BsonDocument;
import org.bson.Document;
import org.bson.UuidRepresentation;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory;

class MongoDataKeyStoreTest {

    private static final String COLLECTION = "openfle_keys";
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00.123Z");

    private final MongoDatabaseFactory factory = MongoContainer.freshDatabase();
    private final MongoDataKeyStore store = new MongoDataKeyStore(factory, COLLECTION);

    @Test
    void ensureIndexes_createsPartialUniqueIndex() {
        store.ensureIndexes();
        store.ensureIndexes();

        List<Document> indexes = factory.getMongoDatabase().getCollection(COLLECTION).listIndexes()
                .into(new ArrayList<>());
        Document scopeIndex = indexes.stream()
                .filter(index -> index.get("key", Document.class).equals(new Document("scope", 1)))
                .findFirst().orElseThrow();
        assertThat(scopeIndex.getBoolean("unique")).isTrue();
        assertThat(scopeIndex.get("partialFilterExpression", Document.class))
                .isEqualTo(new Document("state", "ACTIVE"));
    }

    @Test
    void insertActive_ofSecondKeyForSameScope_returnsFalse() {
        assertThat(store.insertActive(key("a"))).isTrue();

        assertThat(store.insertActive(key("a"))).isFalse();
        assertThat(store.findAll()).hasSize(1);
    }

    @Test
    void insertActive_withoutEnsureIndexes_stillKeepsOneActiveKeyPerScope() {
        assertThat(store.insertActive(key("a"))).isTrue();
        assertThat(new MongoDataKeyStore(factory, COLLECTION).insertActive(key("a"))).isFalse();
    }

    @Test
    void insertActive_forOtherScope_succeeds() {
        store.insertActive(key("a"));

        assertThat(store.insertActive(key("b"))).isTrue();
        assertThat(store.findActive("b")).isPresent();
    }

    @Test
    void insertActive_ofSameIdTwice_returnsFalse() {
        var key = key("a");
        store.insertActive(key);
        store.demote(key.id());

        assertThat(store.insertActive(key)).isFalse();
    }

    @Test
    void demote_thenInsertActive_succeeds() {
        var old = key("a");
        store.insertActive(old);

        assertThat(store.demote(old.id())).isTrue();
        assertThat(store.demote(old.id())).isFalse();
        assertThat(store.insertActive(key("a"))).isTrue();
        assertThat(store.findById(old.id()).orElseThrow().state()).isEqualTo(StoredDataKey.State.DECRYPT_ONLY);
    }

    @Test
    void replaceWrapping_withStaleExpectedValue_returnsFalse_andChangesNothing() {
        var key = key("a");
        store.insertActive(key);
        Instant later = T0.plusSeconds(60);

        assertThat(store.replaceWrapping(key.id(), filled(72, 9), "m2", filled(72, 2), later)).isFalse();
        assertThat(store.findById(key.id()).orElseThrow()).isEqualTo(key);

        assertThat(store.replaceWrapping(key.id(), key.wrapped(), "m2", filled(72, 2), later)).isTrue();
        var moved = store.findById(key.id()).orElseThrow();
        assertThat(moved.masterKeyId()).isEqualTo("m2");
        assertThat(moved.wrapped()).isEqualTo(filled(72, 2));
        assertThat(moved.rewrappedAt()).isEqualTo(later);
        assertThat(store.replaceWrapping(key.id(), key.wrapped(), "m3", filled(72, 3), later)).isFalse();
    }

    @Test
    void delete_ofActiveKey_returnsFalse() {
        var key = key("a");
        store.insertActive(key);

        assertThat(store.delete(key.id())).isFalse();
        store.demote(key.id());
        assertThat(store.delete(key.id())).isTrue();
        assertThat(store.findById(key.id())).isEmpty();
        assertThat(store.delete(key.id())).isFalse();
    }

    @Test
    void findById_roundTripsEveryField() {
        var key = key("payment");
        store.insertActive(key);
        store.replaceWrapping(key.id(), key.wrapped(), "m2", filled(72, 5), T0.plusSeconds(5));

        var expected = new StoredDataKey(key.id(), "payment", StoredDataKey.State.ACTIVE, "m2", filled(72, 5), T0,
                T0.plusSeconds(5));
        assertThat(store.findById(key.id())).contains(expected);
        assertThat(store.findActive("payment")).contains(expected);
        assertThat(store.findAll()).containsExactly(expected);
        assertThat(store.findById(UUID.randomUUID())).isEmpty();
        assertThat(store.findActive("other")).isEmpty();
    }

    @Test
    void id_isStoredAsBinarySubtype4_whateverTheClientUuidSetting() {
        try (MongoClient standard = client(UuidRepresentation.STANDARD);
                MongoClient unspecified = client(UuidRepresentation.UNSPECIFIED)) {
            String database = factory.getMongoDatabase().getName();
            var viaStandard = new MongoDataKeyStore(new SimpleMongoClientDatabaseFactory(standard, database), COLLECTION);
            var viaUnspecified =
                    new MongoDataKeyStore(new SimpleMongoClientDatabaseFactory(unspecified, database), COLLECTION);
            var first = key("a");
            var second = key("b");

            viaStandard.insertActive(first);
            viaUnspecified.insertActive(second);

            for (BsonDocument raw : factory.getMongoDatabase().getCollection(COLLECTION, BsonDocument.class).find()) {
                assertThat(raw.get("_id").asBinary().getType()).isEqualTo(BsonBinarySubType.UUID_STANDARD.getValue());
            }
            assertThat(viaUnspecified.findById(first.id())).contains(first);
            assertThat(viaStandard.findById(second.id())).contains(second);
        }
    }

    @Test
    void insertActive_by8Threads_storesExactlyOne() throws Exception {
        store.ensureIndexes();

        List<Boolean> results = runConcurrently(8, () -> store.insertActive(key("race")));

        assertThat(results).containsOnlyOnce(true);
        assertThat(store.findAll()).hasSize(1);
    }

    private static MongoClient client(UuidRepresentation representation) {
        return MongoClients.create(MongoClientSettings.builder()
                .applyConnectionString(new ConnectionString(MongoContainer.connectionString()))
                .uuidRepresentation(representation)
                .build());
    }

    private static StoredDataKey key(String scope) {
        return new StoredDataKey(UUID.randomUUID(), scope, StoredDataKey.State.ACTIVE, "m1", filled(72, 1), T0, null);
    }

    private static byte[] filled(int length, int value) {
        byte[] bytes = new byte[length];
        Arrays.fill(bytes, (byte) value);
        return bytes;
    }

    private static <T> List<T> runConcurrently(int threads, Callable<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return task.call();
                }));
            }
            start.countDown();
            List<T> results = new ArrayList<>();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
            return results;
        } finally {
            pool.shutdownNow();
        }
    }
}
