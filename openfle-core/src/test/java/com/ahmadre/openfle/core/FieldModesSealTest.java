/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.ahmadre.openfle.core.key.AlteredFieldModeException;
import com.ahmadre.openfle.core.key.FieldModeStore;
import com.ahmadre.openfle.core.key.FieldModeStore.FieldState;
import com.ahmadre.openfle.core.key.FieldModeStore.Phase;
import com.ahmadre.openfle.core.key.InMemoryFieldModeStore;
import com.ahmadre.openfle.core.key.UnsealedFieldModeException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** How {@link FieldModes} treats entries of a register that seals them: changed ones and ones without a seal. */
class FieldModesSealTest {

    private static final Duration TTL = Duration.ofMinutes(5);
    private static final FieldContext AS_RANDOM = new FieldContext("customer.email", "default");
    private static final FieldContext AS_QUERYABLE = new FieldContext("customer.email", "default", true);
    private static final UUID KEY = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final FieldState CONFIRMED =
            new FieldState(Phase.QUERYABLE, Instant.parse("2026-12-01T00:00:00Z"), false, KEY, Set.of("c:email"));

    private final TestTime time = new TestTime();

    /** A register whose entry is altered or not sealed until {@link #adopt} seals it. */
    private static final class SealingStore implements FieldModeStore {
        final InMemoryFieldModeStore entries = new InMemoryFieldModeStore();
        final List<FieldState> adopted = new ArrayList<>();
        boolean altered;
        boolean sealed;
        boolean adoptSeals = true;
        int failingAdopts;

        private void check(String fieldName, String keyScope) {
            if (altered) {
                throw new AlteredFieldModeException(fieldName, keyScope, "its seal does not match");
            }
            Optional<FieldState> state = entries.find(fieldName, keyScope);
            if (!sealed && state.isPresent()) {
                throw new UnsealedFieldModeException(fieldName, keyScope, state.get());
            }
        }

        @Override
        public Optional<FieldState> find(String fieldName, String keyScope) {
            check(fieldName, keyScope);
            return entries.find(fieldName, keyScope);
        }

        @Override
        public FieldState register(String fieldName, String keyScope, boolean queryable, Instant now) {
            sealed = true;
            return entries.register(fieldName, keyScope, queryable, now);
        }

        @Override
        public boolean move(String fieldName, String keyScope, Phase from, Phase to, Instant now) {
            check(fieldName, keyScope);
            return entries.move(fieldName, keyScope, from, to, now);
        }

        @Override
        public boolean confirm(String fieldName, String keyScope, UUID keyId, Set<String> places) {
            check(fieldName, keyScope);
            return entries.confirm(fieldName, keyScope, keyId, places);
        }

        @Override
        public boolean adopt(String fieldName, String keyScope, FieldState state) {
            adopted.add(state);
            if (failingAdopts > 0) {
                failingAdopts--;
                return false;
            }
            sealed = adoptSeals;
            return adoptSeals;
        }

        void put(FieldState state) {
            entries.register(AS_RANDOM.name(), AS_RANDOM.keyScope(), state.phase() != Phase.RANDOM, state.since());
            if (state.phase() == Phase.QUERYABLE) {
                entries.confirm(AS_RANDOM.name(), AS_RANDOM.keyScope(), state.confirmedKey(), state.places());
            }
        }
    }

    private FieldModes modes(FieldModeStore store) {
        return new FieldModes(store, TTL, time.clock, time.nanoTime);
    }

    @Test
    void anAlteredEntry_givesTheConfiguredMode_neverSearched_andConfirmsNothing() {
        var store = new SealingStore();
        store.put(CONFIRMED);
        store.altered = true;
        FieldModes modes = modes(store);

        assertThat(modes.effective(AS_RANDOM).queryable()).isFalse();
        assertThat(modes.state(AS_RANDOM)).isEqualTo(new FieldState(Phase.RANDOM, Instant.EPOCH, false, null,
                Set.of()));
        FieldModes other = modes(store);
        assertThat(other.effective(AS_QUERYABLE).queryable()).isTrue();
        assertThat(other.state(AS_QUERYABLE)).isEqualTo(new FieldState(Phase.TO_QUERYABLE, Instant.EPOCH, false,
                null, Set.of()));
        assertThat(other.isSearchable(AS_QUERYABLE, KEY)).isFalse();
        assertThat(other.confirmSearchable(AS_QUERYABLE, KEY, time.clock.instant())).isFalse();
        assertThat(other.declare(AS_QUERYABLE, Set.of("c:email")).phase()).isEqualTo(Phase.TO_QUERYABLE);
        assertThat(store.adopted).isEmpty();
    }

    @Test
    void anUnsealedEntry_namingSearchableValues_isNotAdopted_byAFieldConfiguredRandom() {
        var store = new SealingStore();
        store.put(CONFIRMED);
        store.sealed = false;

        FieldModes modes = modes(store);

        assertThat(modes.effective(AS_RANDOM).queryable()).isFalse();
        assertThat(modes.state(AS_RANDOM).phase()).isEqualTo(Phase.RANDOM);
        assertThat(store.adopted).isEmpty();
    }

    @Test
    void anUnsealedEntry_isAdoptedAsItIs_whenTheConfigurationAgrees() {
        var queryable = new SealingStore();
        queryable.put(CONFIRMED);
        queryable.sealed = false;
        FieldState stored = queryable.entries.find(AS_QUERYABLE.name(), AS_QUERYABLE.keyScope()).orElseThrow();
        assertThat(stored.confirmedKey()).isEqualTo(KEY);
        assertThat(modes(queryable).state(AS_QUERYABLE)).isEqualTo(stored);
        assertThat(queryable.adopted).containsExactly(stored);

        var random = new SealingStore();
        random.put(new FieldState(Phase.RANDOM, CONFIRMED.since(), false, null, Set.of()));
        random.sealed = false;
        FieldModes modes = modes(random);
        assertThat(modes.state(AS_RANDOM).phase()).isEqualTo(Phase.RANDOM);
        assertThat(modes.state(AS_RANDOM).since()).isEqualTo(CONFIRMED.since());
        assertThat(random.adopted).hasSize(1);
    }

    @Test
    void anUnsealedEntry_changedWhileBeingSealed_isSealedOnTheNextAttempt() {
        var store = new SealingStore();
        store.put(CONFIRMED);
        store.sealed = false;
        store.failingAdopts = 2;

        FieldState state = modes(store).state(AS_QUERYABLE);

        assertThat(state.confirmedKey()).isEqualTo(KEY);
        assertThat(store.adopted).hasSize(3);
    }

    @Test
    void anUnsealedEntry_thatCannotBeSealed_isIgnored() {
        var store = new SealingStore();
        store.put(CONFIRMED);
        store.sealed = false;
        store.adoptSeals = false;

        FieldModes modes = modes(store);

        assertThat(modes.state(AS_QUERYABLE)).isEqualTo(new FieldState(Phase.TO_QUERYABLE, Instant.EPOCH, false,
                null, Set.of()));
        assertThat(modes.isSearchable(AS_QUERYABLE, KEY)).isFalse();
        assertThat(modes.confirmSearchable(AS_QUERYABLE, KEY, time.clock.instant())).isFalse();
    }
}
