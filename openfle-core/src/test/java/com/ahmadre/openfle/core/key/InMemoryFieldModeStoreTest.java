/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import static org.assertj.core.api.Assertions.assertThat;

import com.ahmadre.openfle.core.key.FieldModeStore.Phase;
import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class InMemoryFieldModeStoreTest {

    private static final Instant T0 = Instant.parse("2026-12-14T08:00:00Z");
    private static final Instant T1 = T0.plusSeconds(60);

    private final FieldModeStore store = new InMemoryFieldModeStore();

    @Test
    void register_twice_keepsTheFirst() {
        var first = store.register("customer.email", "default", true, T0);
        var second = store.register("customer.email", "default", false, T1);

        assertThat(first.phase()).isEqualTo(Phase.TO_QUERYABLE);
        assertThat(first.fresh()).isTrue();
        assertThat(first.since()).isEqualTo(T0);
        assertThat(second).isEqualTo(first);
        assertThat(store.find("customer.email", "default")).contains(first);
    }

    @Test
    void register_random_isNotFresh() {
        var state = store.register("customer.email", "default", false, T0);

        assertThat(state.phase()).isEqualTo(Phase.RANDOM);
        assertThat(state.fresh()).isFalse();
        assertThat(state.deterministic()).isFalse();
        assertThat(state.confirmedKey()).isNull();
        assertThat(state.places()).isEmpty();
    }

    @Test
    void find_ofUnknownField_isEmpty_andScopesAreSeparate() {
        store.register("customer.email", "default", false, T0);

        assertThat(store.find("customer.email", "crm")).isEmpty();
        assertThat(store.find("customer.mail", "default")).isEmpty();
    }

    @Test
    void move_onlyFromTheExpectedPhase() {
        store.register("f", "default", false, T0);

        assertThat(store.move("f", "default", Phase.QUERYABLE, Phase.TO_RANDOM, T1)).isFalse();
        assertThat(store.find("f", "default").orElseThrow().phase()).isEqualTo(Phase.RANDOM);
        assertThat(store.move("f", "default", Phase.RANDOM, Phase.TO_QUERYABLE, T1)).isTrue();
        var moved = store.find("f", "default").orElseThrow();
        assertThat(moved.phase()).isEqualTo(Phase.TO_QUERYABLE);
        assertThat(moved.since()).isEqualTo(T1);
        assertThat(moved.fresh()).isFalse();
        assertThat(moved.deterministic()).isTrue();
        assertThat(store.move("unknown", "default", Phase.RANDOM, Phase.TO_QUERYABLE, T1)).isFalse();
    }

    @Test
    void move_toRandom_dropsConfirmation() {
        UUID key = UUID.randomUUID();
        store.register("f", "default", true, T0);
        store.confirm("f", "default", key, Set.of("members:email"));
        store.move("f", "default", Phase.QUERYABLE, Phase.TO_RANDOM, T1);
        assertThat(store.find("f", "default").orElseThrow().confirmedKey()).isEqualTo(key);

        store.move("f", "default", Phase.TO_RANDOM, Phase.RANDOM, T1);

        var state = store.find("f", "default").orElseThrow();
        assertThat(state.confirmedKey()).isNull();
        assertThat(state.places()).isEmpty();
    }

    @Test
    void confirm_sameKey_addsPlaces() {
        UUID key = UUID.randomUUID();
        store.register("f", "default", true, T0);

        assertThat(store.confirm("f", "default", key, Set.of("a:x"))).isTrue();
        assertThat(store.confirm("f", "default", key, Set.of("b:y"))).isTrue();

        var state = store.find("f", "default").orElseThrow();
        assertThat(state.phase()).isEqualTo(Phase.QUERYABLE);
        assertThat(state.confirmedKey()).isEqualTo(key);
        assertThat(state.places()).containsExactlyInAnyOrder("a:x", "b:y");
        assertThat(state.since()).isEqualTo(T0);
        assertThat(state.fresh()).isTrue();
    }

    @Test
    void confirm_otherKey_replacesPlaces() {
        store.register("f", "default", true, T0);
        store.confirm("f", "default", UUID.randomUUID(), Set.of("a:x"));
        UUID other = UUID.randomUUID();

        assertThat(store.confirm("f", "default", other, Set.of("b:y"))).isTrue();

        var state = store.find("f", "default").orElseThrow();
        assertThat(state.confirmedKey()).isEqualTo(other);
        assertThat(state.places()).containsExactly("b:y");
    }

    @Test
    void confirm_inRandom_isRefused() {
        store.register("f", "default", false, T0);

        assertThat(store.confirm("f", "default", UUID.randomUUID(), Set.of("a:x"))).isFalse();
        assertThat(store.confirm("unknown", "default", UUID.randomUUID(), Set.of("a:x"))).isFalse();
        store.move("f", "default", Phase.RANDOM, Phase.TO_QUERYABLE, T1);
        store.confirm("f", "default", UUID.randomUUID(), Set.of());
        store.move("f", "default", Phase.QUERYABLE, Phase.TO_RANDOM, T1);
        assertThat(store.confirm("f", "default", UUID.randomUUID(), Set.of("a:x"))).isFalse();
        assertThat(store.find("f", "default").orElseThrow().phase()).isEqualTo(Phase.TO_RANDOM);
    }

    @Test
    void fieldState_copiesPlaces() {
        var places = new java.util.HashSet<>(Set.of("a:x"));
        var state = new FieldModeStore.FieldState(Phase.QUERYABLE, T0, false, UUID.randomUUID(), places);
        places.add("b:y");

        assertThat(state.places()).containsExactly("a:x");
    }
}
