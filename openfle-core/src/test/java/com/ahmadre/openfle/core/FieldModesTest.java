/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.core.key.FieldModeStore;
import com.ahmadre.openfle.core.key.FieldModeStore.Phase;
import com.ahmadre.openfle.core.key.InMemoryDataKeyStore;
import com.ahmadre.openfle.core.key.InMemoryFieldModeStore;
import com.ahmadre.openfle.core.key.LocalKeyEncryptor;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Two instances share the key store and the register of field modes and cache for five minutes. O is configured
 * without {@code queryable}, N with it.
 */
class FieldModesTest {

    private static final Duration TTL = Duration.ofMinutes(5);
    private static final FieldContext AS_RANDOM = new FieldContext("customer.email", "default");
    private static final FieldContext AS_QUERYABLE = new FieldContext("customer.email", "default", true);
    private static final Set<String> PLACES = Set.of("members:email");

    private final TestTime time = new TestTime();
    private final InMemoryDataKeyStore keyStore = new InMemoryDataKeyStore();
    private final FieldModeStore register = new InMemoryFieldModeStore();

    private final class Instance {
        final DataKeys keys = new DataKeys(keyStore, new LocalKeyEncryptor(Map.of("m", new byte[32]), "m"), TTL,
                time.clock);
        final FieldModes modes = new FieldModes(register, TTL, time.clock, time.nanoTime);
        final FieldEncryptor encryptor = new FieldEncryptor(keys, modes);

        boolean confirm(FieldContext context) {
            return modes.confirmSearchable(context, keys.active(AS_QUERYABLE.dataKeyScope()).id(),
                    modes.clock().instant());
        }
    }

    private static int algorithm(byte[] stored) {
        return stored[3];
    }

    private Phase phase() {
        return register.find(AS_RANDOM.name(), AS_RANDOM.keyScope()).orElseThrow().phase();
    }

    @Test
    void confirmSearchable_ofARunThatBeganBeforeTheWait_isRefusedAfterTheWaitToo() {
        Instance o = new Instance();
        o.modes.declare(AS_RANDOM, PLACES);
        Instance n = new Instance();
        n.modes.declare(AS_QUERYABLE, PLACES);
        Instant runStartedAt = time.now();
        UUID key = n.keys.active(AS_QUERYABLE.dataKeyScope()).id();

        time.setTo(n.modes.settledAt(AS_QUERYABLE).plusSeconds(1));

        assertThat(n.modes.confirmSearchable(AS_QUERYABLE, key, runStartedAt)).isFalse();
        assertThat(phase()).isEqualTo(Phase.TO_QUERYABLE);
        assertThat(n.modes.confirmSearchable(AS_QUERYABLE, key, time.now())).isTrue();
    }

    @Test
    void confirmSearchable_afterTheFieldWasAnnouncedAgainDuringTheRun_isRefused() {
        Instance n = new Instance();
        n.modes.declare(AS_QUERYABLE, PLACES);
        time.setTo(n.modes.settledAt(AS_QUERYABLE).plusSeconds(1));
        Instant runStartedAt = time.now();
        // during a long run the field goes back to random and is announced again by another instance
        register.move(AS_QUERYABLE.name(), AS_QUERYABLE.keyScope(), Phase.TO_QUERYABLE, Phase.RANDOM, time.now());
        time.advance(Duration.ofMinutes(1));
        register.move(AS_QUERYABLE.name(), AS_QUERYABLE.keyScope(), Phase.RANDOM, Phase.TO_QUERYABLE, time.now());
        UUID key = n.keys.active(AS_QUERYABLE.dataKeyScope()).id();

        assertThat(n.modes.confirmSearchable(AS_QUERYABLE, key, runStartedAt)).isFalse();
    }

    @Test
    void existingRandomField_isMadeQueryable_whileAnInstanceStillHasTheOldConfiguration() {
        Instance o = new Instance();
        Instance n = new Instance();

        byte[] a = o.encryptor.encrypt("a", AS_RANDOM);
        assertThat(algorithm(a)).isEqualTo(1);
        assertThat(phase()).isEqualTo(Phase.RANDOM);

        // N starts with the new configuration and announces the change
        n.modes.declare(AS_QUERYABLE, PLACES);
        byte[] b = n.encryptor.encrypt("b", AS_QUERYABLE);
        assertThat(phase()).isEqualTo(Phase.TO_QUERYABLE);
        assertThat(algorithm(b)).isEqualTo(2);
        assertThatThrownBy(() -> n.encryptor.searchValue("a", AS_QUERYABLE))
                .isInstanceOf(QueryableFieldNotReadyException.class);
        assertThat(n.confirm(AS_QUERYABLE)).isFalse();

        // O has not noticed: it still writes random values; nobody searches yet, so nothing is missed
        time.advance(Duration.ofMinutes(4));
        byte[] c = o.encryptor.encrypt("c", AS_RANDOM);
        assertThat(algorithm(c)).isEqualTo(1);

        // O's cache expires: it follows the register although its own configuration says random
        time.advance(Duration.ofSeconds(61));
        byte[] d = o.encryptor.encrypt("d", AS_RANDOM);
        assertThat(algorithm(d)).isEqualTo(2);
        assertThat(o.encryptor.isCurrent(d, AS_RANDOM)).isTrue();
        assertThat(o.encryptor.isCurrent(a, AS_RANDOM)).isFalse();
        assertThat(o.encryptor.decryptString(d, AS_RANDOM)).isEqualTo("d");
        assertThat(n.confirm(AS_QUERYABLE)).isFalse();

        // after the wait every instance writes searchable values; N converts the rest and confirms
        time.advance(Duration.ofMinutes(5));
        assertThat(time.now()).isAfterOrEqualTo(n.modes.settledAt(AS_QUERYABLE));
        byte[] a2 = n.encryptor.encrypt(n.encryptor.decryptString(a, AS_QUERYABLE), AS_QUERYABLE);
        byte[] c2 = n.encryptor.encrypt(n.encryptor.decryptString(c, AS_QUERYABLE), AS_QUERYABLE);
        assertThat(n.confirm(AS_QUERYABLE)).isTrue();
        assertThat(phase()).isEqualTo(Phase.QUERYABLE);
        assertThat(n.encryptor.searchValue("a", AS_QUERYABLE)).isEqualTo(a2);
        assertThat(n.encryptor.searchValue("c", AS_QUERYABLE)).isEqualTo(c2);
        assertThat(n.encryptor.searchValue("d", AS_QUERYABLE)).isEqualTo(d);

        // O's own migration would not turn the values back
        assertThat(o.encryptor.isCurrent(a2, AS_RANDOM)).isTrue();
        assertThat(o.modes.effective(AS_RANDOM).queryable()).isTrue();
    }

    @Test
    void switchBackToRandom_keepsSearchesCompleteUntilEveryInstanceNoticed() {
        Instance o = new Instance();
        Instance n = new Instance();
        n.modes.declare(AS_QUERYABLE, PLACES);
        assertThat(n.confirm(AS_QUERYABLE)).isTrue();
        o.encryptor.encrypt("x", AS_RANDOM);
        assertThat(n.encryptor.searchValue("x", AS_QUERYABLE)).isNotNull();

        // back to random, begun by the operator on O
        Instant settled = o.modes.beginSwitchToRandom(AS_RANDOM);
        assertThat(settled).isEqualTo(time.now().plus(TTL).plus(TTL));
        assertThatThrownBy(() -> o.modes.finishSwitchToRandom(AS_RANDOM)).isInstanceOf(IllegalStateException.class);
        assertThat(phase()).isEqualTo(Phase.TO_RANDOM);

        time.advance(Duration.ofMinutes(4));
        byte[] e = o.encryptor.encrypt("e", AS_RANDOM);
        assertThat(algorithm(e)).isEqualTo(2);
        assertThat(n.encryptor.searchValue("e", AS_QUERYABLE)).isEqualTo(e);

        time.advance(Duration.ofSeconds(61));
        assertThatThrownBy(() -> n.encryptor.searchValue("e", AS_QUERYABLE))
                .isInstanceOf(QueryableFieldNotReadyException.class);
        byte[] e2 = n.encryptor.encrypt("e", AS_QUERYABLE);
        assertThat(algorithm(e2)).isEqualTo(2);

        time.setTo(settled.minusSeconds(1));
        assertThatThrownBy(() -> o.modes.finishSwitchToRandom(AS_RANDOM)).isInstanceOf(IllegalStateException.class);
        time.setTo(settled);
        o.modes.finishSwitchToRandom(AS_RANDOM);
        assertThat(phase()).isEqualTo(Phase.RANDOM);
        byte[] f = o.encryptor.encrypt("f", AS_RANDOM);
        assertThat(algorithm(f)).isEqualTo(1);
        assertThat(o.encryptor.isCurrent(e, AS_RANDOM)).isFalse();
        assertThat(register.find(AS_RANDOM.name(), AS_RANDOM.keyScope()).orElseThrow().confirmedKey()).isNull();
    }

    @Test
    void newField_isSearchableAtOnce_andALaterInstanceWithAnotherConfigurationFollows() {
        Instance n = new Instance();
        var state = n.modes.declare(AS_QUERYABLE, PLACES);
        assertThat(state.fresh()).isTrue();
        assertThat(n.modes.settledAt(AS_QUERYABLE)).isEqualTo(state.since());
        assertThat(n.confirm(AS_QUERYABLE)).isTrue();
        byte[] p = n.encryptor.encrypt("p", AS_QUERYABLE);
        assertThat(n.encryptor.searchValue("p", AS_QUERYABLE)).isEqualTo(p);

        Instance o = new Instance();
        byte[] q = o.encryptor.encrypt("q", AS_RANDOM);
        assertThat(algorithm(q)).isEqualTo(2);
        assertThat(n.encryptor.searchValue("q", AS_QUERYABLE)).isEqualTo(q);
    }

    @Test
    void declare_neverAnnouncesTheWayBack() {
        Instance n = new Instance();
        n.modes.declare(AS_QUERYABLE, PLACES);
        n.confirm(AS_QUERYABLE);

        var state = new Instance().modes.declare(AS_RANDOM, Set.of("members:email"));

        assertThat(state.phase()).isEqualTo(Phase.QUERYABLE);
        assertThat(phase()).isEqualTo(Phase.QUERYABLE);
    }

    @Test
    void declare_returnsTheStateAfterTheAnnouncement() {
        new Instance().encryptor.encrypt("a", AS_RANDOM);

        var state = new Instance().modes.declare(AS_QUERYABLE, PLACES);

        assertThat(state.phase()).isEqualTo(Phase.TO_QUERYABLE);
        assertThat(state.fresh()).isFalse();
        assertThat(state.since()).isEqualTo(time.now());
    }

    @Test
    void runningInstance_doesNotAnnounce() {
        Instance n = new Instance();
        n.modes.declare(AS_QUERYABLE, PLACES);
        n.confirm(AS_QUERYABLE);
        Instance o = new Instance();
        Instant settled = o.modes.beginSwitchToRandom(AS_RANDOM);
        time.setTo(settled);
        o.modes.finishSwitchToRandom(AS_RANDOM);
        time.advance(TTL.plusSeconds(1));

        byte[] v = n.encryptor.encrypt("v", AS_QUERYABLE);

        assertThat(algorithm(v)).isEqualTo(1);
        assertThat(phase()).isEqualTo(Phase.RANDOM);
        assertThatThrownBy(() -> n.encryptor.searchValue("v", AS_QUERYABLE))
                .isInstanceOf(QueryableFieldNotReadyException.class);
    }

    @Test
    void beginSwitchToRandom_ofRandomField_throws_andTwiceIsHarmless() {
        Instance o = new Instance();
        o.encryptor.encrypt("a", AS_RANDOM);
        assertThatThrownBy(() -> o.modes.beginSwitchToRandom(AS_RANDOM))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("customer.email");

        Instance n = new Instance();
        n.modes.declare(AS_QUERYABLE, PLACES);
        Instant first = n.modes.beginSwitchToRandom(AS_QUERYABLE);
        time.advance(Duration.ofMinutes(1));
        assertThat(n.modes.beginSwitchToRandom(AS_QUERYABLE)).isEqualTo(first);
    }

    @Test
    void finishSwitchToRandom_withoutBegin_throws() {
        Instance n = new Instance();
        n.modes.declare(AS_QUERYABLE, PLACES);

        assertThatThrownBy(() -> n.modes.finishSwitchToRandom(AS_QUERYABLE)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void stateCache_usesMonotonicTime() {
        Instance o = new Instance();
        o.encryptor.encrypt("a", AS_RANDOM);
        register.move(AS_RANDOM.name(), AS_RANDOM.keyScope(), Phase.RANDOM, Phase.TO_QUERYABLE, time.now());

        // the wall clock jumps ahead, the monotonic time does not: the cached entry still holds
        time.moveWallClock(Duration.ofHours(1));
        assertThat(o.modes.state(AS_RANDOM).phase()).isEqualTo(Phase.RANDOM);

        // the wall clock goes back, the monotonic time moves past the ttl: the entry is read again
        time.moveWallClock(Duration.ofHours(-2));
        time.moveMonotonic(TTL.plusSeconds(1));
        assertThat(o.modes.state(AS_RANDOM).phase()).isEqualTo(Phase.TO_QUERYABLE);
    }

    @Test
    void stateCache_holdsForTheTtl() {
        Instance o = new Instance();
        o.encryptor.encrypt("a", AS_RANDOM);
        register.move(AS_RANDOM.name(), AS_RANDOM.keyScope(), Phase.RANDOM, Phase.TO_QUERYABLE, time.now());

        time.advance(TTL.minusSeconds(1));
        assertThat(o.modes.state(AS_RANDOM).phase()).isEqualTo(Phase.RANDOM);
        time.advance(Duration.ofSeconds(1));
        assertThat(o.modes.state(AS_RANDOM).phase()).isEqualTo(Phase.TO_QUERYABLE);
    }

    @Test
    void absence_isNeverCached() {
        var flaky = new CountingStore(register);
        flaky.failNextRegister = true;
        var modes = new FieldModes(flaky, TTL, time.clock, time.nanoTime);

        assertThatThrownBy(() -> modes.state(AS_RANDOM)).isInstanceOf(IllegalStateException.class);
        assertThat(modes.state(AS_RANDOM).phase()).isEqualTo(Phase.RANDOM);
        assertThat(flaky.finds).isEqualTo(2);
        assertThat(flaky.registers).isEqualTo(2);

        modes.state(AS_RANDOM);
        assertThat(flaky.finds).isEqualTo(2);
    }

    @Test
    void settledAt_usesAtLeastSixtySeconds() {
        var modes = new FieldModes(register, Duration.ofSeconds(10), time.clock, time.nanoTime);
        new Instance().encryptor.encrypt("a", AS_RANDOM);
        modes.declare(AS_QUERYABLE, PLACES);

        assertThat(modes.settledAt(AS_QUERYABLE)).isEqualTo(time.now().plusSeconds(70));
    }

    @Test
    void confirmSearchable_inRandomOrToRandom_isFalse() {
        Instance o = new Instance();
        o.encryptor.encrypt("a", AS_RANDOM);
        assertThat(o.confirm(AS_RANDOM)).isFalse();

        Instance n = new Instance();
        n.modes.declare(new FieldContext("customer.phone", "default", true), PLACES);
        n.modes.beginSwitchToRandom(new FieldContext("customer.phone", "default", true));
        time.advance(Duration.ofHours(1));
        assertThat(n.confirm(new FieldContext("customer.phone", "default", true))).isFalse();
    }

    @Test
    void ownPlaces_areConfirmed_andOtherApplicationsAddTheirs() {
        Instance a = new Instance();
        a.modes.declare(AS_QUERYABLE, Set.of("members:email"));
        a.confirm(AS_QUERYABLE);
        Instance b = new Instance();
        b.modes.declare(AS_QUERYABLE, Set.of("guests:email"));

        assertThat(b.modes.isSearchable(AS_QUERYABLE, b.keys.active("default/det").id())).isFalse();
        assertThat(a.modes.isSearchable(AS_QUERYABLE, a.keys.active("default/det").id())).isTrue();
        assertThat(b.confirm(AS_QUERYABLE)).isTrue();
        assertThat(b.modes.isSearchable(AS_QUERYABLE, b.keys.active("default/det").id())).isTrue();
        assertThat(register.find("customer.email", "default").orElseThrow().places())
                .containsExactlyInAnyOrder("members:email", "guests:email");
    }

    /** Counts registrations. */
    private static final class CountingStore implements FieldModeStore {
        private final FieldModeStore delegate;
        int finds;
        int registers;
        boolean failNextRegister;

        CountingStore(FieldModeStore delegate) {
            this.delegate = delegate;
        }

        @Override
        public java.util.Optional<FieldState> find(String fieldName, String keyScope) {
            finds++;
            return delegate.find(fieldName, keyScope);
        }

        @Override
        public FieldState register(String fieldName, String keyScope, boolean queryable, Instant now) {
            registers++;
            if (failNextRegister) {
                failNextRegister = false;
                throw new IllegalStateException("store not reachable");
            }
            return delegate.register(fieldName, keyScope, queryable, now);
        }

        @Override
        public boolean move(String fieldName, String keyScope, Phase from, Phase to, Instant now) {
            return delegate.move(fieldName, keyScope, from, to, now);
        }

        @Override
        public boolean confirm(String fieldName, String keyScope, java.util.UUID keyId, Set<String> places) {
            return delegate.confirm(fieldName, keyScope, keyId, places);
        }
    }
}
