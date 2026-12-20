/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.key.FieldModeStore.FieldState;
import com.ahmadre.openfle.core.key.FieldModeStore.Phase;
import com.ahmadre.openfle.mongodb.support.MongoContainer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.MongoDatabaseFactory;

class MongoFieldModeStoreTest {

    static final String COLLECTION = "openfle_fields";
    static final Instant T0 = Instant.parse("2026-12-14T10:00:00.123Z");
    static final Instant T1 = T0.plusSeconds(60);

    final MongoDatabaseFactory factory = MongoContainer.freshDatabase();
    final MongoFieldModeStore store = newStore(factory);

    /** The store under test; the sealed variant overrides it. */
    MongoFieldModeStore newStore(MongoDatabaseFactory databaseFactory) {
        return new MongoFieldModeStore(databaseFactory, COLLECTION);
    }

    @Test
    void register_ofAQueryableField_isFreshAndAnnounced_andStoredAsDocumented() {
        FieldState state = store.register("member.email", "default", true, T0);

        assertThat(state).isEqualTo(new FieldState(Phase.TO_QUERYABLE, T0, true, null, Set.of()));
        Document raw = factory.getMongoDatabase().getCollection(COLLECTION).find().first();
        assertThat(raw.getString("_id")).isEqualTo("default/member.email");
        assertThat(raw.getString("field")).isEqualTo("member.email");
        assertThat(raw.getString("keyScope")).isEqualTo("default");
        assertThat(raw.getString("phase")).isEqualTo("TO_QUERYABLE");
        assertThat(raw.getBoolean("fresh")).isTrue();
        assertThat(store.find("member.email", "default")).contains(state);
        assertThat(store.find("member.email", "other")).isEmpty();
    }

    @Test
    void register_twice_keepsTheFirst() {
        FieldState first = store.register("member.note", "default", false, T0);
        FieldState second = store.register("member.note", "default", true, T1);

        assertThat(first).isEqualTo(new FieldState(Phase.RANDOM, T0, false, null, Set.of()));
        assertThat(second).isEqualTo(first);
    }

    @Test
    void concurrentRegister_keepsOneEntry() throws Exception {
        List<FieldState> states = runConcurrently(16,
                i -> store.register("member.email", "default", i % 2 == 0, T0.plusMillis(i)));

        assertThat(factory.getMongoDatabase().getCollection(COLLECTION).countDocuments()).isEqualTo(1);
        assertThat(new HashSet<>(states)).hasSize(1);
        assertThat(store.find("member.email", "default")).contains(states.get(0));
    }

    @Test
    void move_onlyFromTheExpectedPhase() {
        store.register("member.email", "default", false, T0);

        assertThat(store.move("member.email", "default", Phase.QUERYABLE, Phase.TO_RANDOM, T1)).isFalse();
        assertThat(store.move("member.email", "default", Phase.RANDOM, Phase.TO_QUERYABLE, T1)).isTrue();
        assertThat(store.find("member.email", "default"))
                .contains(new FieldState(Phase.TO_QUERYABLE, T1, false, null, Set.of()));
        assertThat(store.move("unknown", "default", Phase.RANDOM, Phase.TO_QUERYABLE, T1)).isFalse();
    }

    @Test
    void move_toRandom_dropsTheConfirmation_otherMovesKeepIt() {
        UUID key = UUID.randomUUID();
        store.register("member.email", "default", true, T0);
        store.confirm("member.email", "default", key, Set.of("members:email"));

        assertThat(store.move("member.email", "default", Phase.QUERYABLE, Phase.TO_RANDOM, T1)).isTrue();
        assertThat(store.find("member.email", "default"))
                .contains(new FieldState(Phase.TO_RANDOM, T1, false, key, Set.of("members:email")));
        assertThat(store.move("member.email", "default", Phase.TO_RANDOM, Phase.RANDOM, T1)).isTrue();
        assertThat(store.find("member.email", "default"))
                .contains(new FieldState(Phase.RANDOM, T1, false, null, Set.of()));
    }

    @Test
    void concurrentMoves_onlyOneWins() throws Exception {
        store.register("member.email", "default", false, T0);

        List<Boolean> moved = runConcurrently(16,
                i -> store.move("member.email", "default", Phase.RANDOM, Phase.TO_QUERYABLE, T1));

        assertThat(moved.stream().filter(Boolean::booleanValue).count()).isEqualTo(1);
    }

    @Test
    void confirm_sameKey_addsPlaces() {
        UUID key = UUID.randomUUID();
        store.register("member.email", "default", true, T0);

        assertThat(store.confirm("member.email", "default", key, Set.of("members:email"))).isTrue();
        assertThat(store.confirm("member.email", "default", key, Set.of("guests:email"))).isTrue();

        assertThat(store.find("member.email", "default")).contains(
                new FieldState(Phase.QUERYABLE, T0, true, key, Set.of("members:email", "guests:email")));
    }

    @Test
    void confirm_otherKey_replacesPlaces() {
        store.register("member.email", "default", true, T0);
        store.confirm("member.email", "default", UUID.randomUUID(), Set.of("members:email", "guests:email"));
        UUID next = UUID.randomUUID();

        assertThat(store.confirm("member.email", "default", next, Set.of("members:email"))).isTrue();

        assertThat(store.find("member.email", "default")).contains(
                new FieldState(Phase.QUERYABLE, T0, true, next, Set.of("members:email")));
    }

    @Test
    void concurrentConfirms_keepAllPlaces() throws Exception {
        UUID key = UUID.randomUUID();
        store.register("member.email", "default", true, T0);

        List<Boolean> confirmed = runConcurrently(16,
                i -> store.confirm("member.email", "default", key, Set.of("c" + i + ":email")));

        assertThat(confirmed).containsOnly(true);
        Set<String> expected = new HashSet<>();
        for (int i = 0; i < 16; i++) {
            expected.add("c" + i + ":email");
        }
        assertThat(store.find("member.email", "default").orElseThrow().places()).isEqualTo(expected);
    }

    @Test
    void confirm_inRandom_isRefused() {
        store.register("member.note", "default", false, T0);

        assertThat(store.confirm("member.note", "default", UUID.randomUUID(), Set.of("members:note"))).isFalse();
        assertThat(store.confirm("unknown", "default", UUID.randomUUID(), Set.of("members:note"))).isFalse();
        assertThat(store.find("member.note", "default").orElseThrow().confirmedKey()).isNull();
    }

    @Test
    void constructor_refusesABlankCollection() {
        assertThatThrownBy(() -> new MongoFieldModeStore(factory, " ")).isInstanceOf(IllegalArgumentException.class);
    }

    private interface Indexed<T> {
        T call(int i) throws Exception;
    }

    private static <T> List<T> runConcurrently(int threads, Indexed<T> task) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            CountDownLatch start = new CountDownLatch(1);
            List<Future<T>> futures = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                int index = i;
                Callable<T> waiting = () -> {
                    start.await();
                    return task.call(index);
                };
                futures.add(pool.submit(waiting));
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
