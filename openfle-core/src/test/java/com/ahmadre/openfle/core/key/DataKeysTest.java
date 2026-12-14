/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.AuthenticationFailedException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

class DataKeysTest {

    private static final byte[] OLD = filled(32, 0x01);
    private static final byte[] NEW = filled(32, 0x02);
    private static final Duration TTL = Duration.ofMinutes(5);
    private static final byte[] NONCE = filled(24, 0x07);
    private static final byte[] AAD = "field".getBytes(StandardCharsets.UTF_8);

    private final MutableClock clock = new MutableClock(Instant.parse("2026-12-13T10:00:00Z"));
    private final InMemoryDataKeyStore store = new InMemoryDataKeyStore();
    private final DataKeys keys = keysWith("old");

    @Test
    void active_onFirstUse_createsAndStoresWrappedKey() {
        var resolved = keys.active("default");

        var stored = store.findById(resolved.id()).orElseThrow();
        assertThat(stored.scope()).isEqualTo("default");
        assertThat(stored.state()).isEqualTo(StoredDataKey.State.ACTIVE);
        assertThat(stored.masterKeyId()).isEqualTo("old");
        assertThat(stored.wrapped()).hasSize(72);
        assertThat(stored.createdAt()).isEqualTo(clock.instant());
        assertThat(stored.rewrappedAt()).isNull();
        assertThat(keys.active("default").id()).isEqualTo(resolved.id());
    }

    @Test
    void active_calledBy16ThreadsAtOnce_yieldsOneKey() throws Exception {
        var ids = runConcurrently(16, () -> keys.active("default").id());

        assertThat(new HashSet<>(ids)).hasSize(1);
        assertThat(store.findAll()).hasSize(1);
    }

    @Test
    void active_ofTwoScopes_yieldsTwoKeys() {
        assertThat(keys.active("a").id()).isNotEqualTo(keys.active("b").id());
        assertThat(store.findAll()).hasSize(2);
    }

    @Test
    void byId_ofKeyFromOtherInstance_decryptsItsValues() {
        var resolved = keys.active("default");
        byte[] sealed = resolved.aead().seal(NONCE, AAD, AAD);

        var other = keysWith("old").byId(resolved.id());

        assertThat(other.aead().open(NONCE, sealed, AAD)).isEqualTo(AAD);
    }

    @Test
    void byId_ofUnknownId_throwsWithTheId() {
        UUID id = UUID.fromString("0f1e2d3c-4b5a-6978-8796-a5b4c3d2e1f0");

        assertThatThrownBy(() -> keys.byId(id))
                .isInstanceOf(UnknownDataKeyException.class)
                .hasMessageContaining(id.toString())
                .satisfies(e -> assertThat(((UnknownDataKeyException) e).id()).isEqualTo(id));
    }

    @Test
    void byId_withUnknownMasterKey_throwsUnknownMasterKey() {
        var id = keys.active("default").id();

        assertThatThrownBy(() -> keysWith(Map.of("new", NEW), "new").byId(id))
                .isInstanceOf(UnknownMasterKeyException.class);
    }

    @Test
    void rotate_demotesOldKey_andCreatesNewActive() {
        var old = keys.active("default").id();

        UUID fresh = keys.rotate("default");

        assertThat(fresh).isNotEqualTo(old);
        assertThat(store.findById(old).orElseThrow().state()).isEqualTo(StoredDataKey.State.DECRYPT_ONLY);
        assertThat(store.findActive("default").orElseThrow().id()).isEqualTo(fresh);
        assertThat(keys.active("default").id()).isEqualTo(fresh);
    }

    @Test
    void rotate_withoutExistingKey_createsActive() {
        UUID fresh = keys.rotate("default");

        assertThat(store.findActive("default").orElseThrow().id()).isEqualTo(fresh);
    }

    @Test
    void rotate_keepsOldKeyReadable() {
        var old = keys.active("default");
        byte[] sealed = old.aead().seal(NONCE, AAD, AAD);

        keys.rotate("default");

        assertThat(keysWith("old").byId(old.id()).aead().open(NONCE, sealed, AAD)).isEqualTo(AAD);
    }

    @Test
    void active_afterRotationElsewhere_switchesAfterTtl() {
        var first = keys.active("default").id();
        UUID fresh = keysWith("old").rotate("default");

        clock.advance(TTL.minusSeconds(1));
        assertThat(keys.active("default").id()).isEqualTo(first);

        clock.advance(Duration.ofSeconds(2));
        assertThat(keys.active("default").id()).isEqualTo(fresh);
    }

    @Test
    void cache_dropsEveryExpiredEntry_theNextTimeTheStoreIsAsked() {
        keys.active("default");
        keys.active("other");
        assertThat(keys.cachedEntries()).isEqualTo(4);

        clock.advance(TTL.plusSeconds(1));
        keys.active("default");

        assertThat(keys.cachedEntries()).isEqualTo(2);
    }

    @Test
    void cache_dropsEveryExpiredEntry_alsoWhenAKeyIsLookedUpById() {
        UUID first = keys.active("default").id();
        UUID second = keysWith("old").active("other").id();
        keys.byId(first);
        assertThat(keys.cachedEntries()).isEqualTo(2);

        clock.advance(TTL.plusSeconds(1));
        keys.byId(second);

        assertThat(keys.cachedEntries()).isEqualTo(1);
    }

    @Test
    void active_whenTheStoreNamesARevokedKeyAsActive_demotesIt_andEncryptsWithANewKey() {
        UUID exposed = keys.active("default").id();
        var restored = new InMemoryDataKeyStore();
        restored.insertActive(store.findById(exposed).orElseThrow());
        var revoking = new DataKeys(restored, new LocalKeyEncryptor(Map.of("old", OLD), "old"), TTL, clock,
                Set.of(exposed));

        UUID used = revoking.active("default").id();

        assertThat(used).isNotEqualTo(exposed);
        assertThat(restored.findById(exposed).orElseThrow().state()).isEqualTo(StoredDataKey.State.DECRYPT_ONLY);
        assertThat(restored.findActive("default").orElseThrow().id()).isEqualTo(used);
    }

    @Test
    void byId_ofARevokedKey_fails_namingTheId_andAnotherKeyStaysReadable() {
        UUID exposed = keys.active("default").id();
        UUID other = keys.active("other").id();
        var revoking = new DataKeys(store, new LocalKeyEncryptor(Map.of("old", OLD), "old"), TTL, clock,
                Set.of(exposed));

        assertThatThrownBy(() -> revoking.byId(exposed)).isInstanceOf(RevokedDataKeyException.class)
                .hasMessageContaining(exposed.toString());
        assertThat(revoking.byId(other).id()).isEqualTo(other);
    }

    @Test
    void rewrapAll_afterMasterKeyChange_movesEveryKey_andSecondRunDoesNothing() {
        var id = keysWith("old").active("default").id();
        var rotated = keysWith(Map.of("old", OLD, "new", NEW), "new");

        assertThat(rotated.rewrapAll()).isEqualTo(1);
        var stored = store.findById(id).orElseThrow();
        assertThat(stored.masterKeyId()).isEqualTo("new");
        assertThat(stored.rewrappedAt()).isEqualTo(clock.instant());
        assertThat(rotated.rewrapAll()).isZero();
        assertThat(keysWith("new").byId(id)).isNotNull();
    }

    @Test
    void rewrapAll_keepsDecryptOnlyState() {
        var old = keys.active("default").id();
        keys.rotate("default");

        assertThat(keysWith(Map.of("old", OLD, "new", NEW), "new").rewrapAll()).isEqualTo(2);
        assertThat(store.findById(old).orElseThrow().state()).isEqualTo(StoredDataKey.State.DECRYPT_ONLY);
    }

    @Test
    void rewrapAll_rewrapsKeysTheEncryptorCallsOutdated() {
        var outdated = keys.active("a").id();
        var current = keys.active("b").id();
        byte[] outdatedWrapping = store.findById(outdated).orElseThrow().wrapped();
        byte[] currentWrapping = store.findById(current).orElseThrow().wrapped();
        var encryptor = new VersionedEncryptor(new LocalKeyEncryptor(Map.of("old", OLD), "old"), outdatedWrapping);
        var versioned = new DataKeys(store, encryptor, TTL, clock);

        assertThat(versioned.rewrapAll()).isEqualTo(1);

        var stored = store.findById(outdated).orElseThrow();
        assertThat(stored.wrapped()).isNotEqualTo(outdatedWrapping);
        assertThat(stored.masterKeyId()).isEqualTo("old");
        assertThat(stored.rewrappedAt()).isEqualTo(clock.instant());
        assertThat(store.findById(current).orElseThrow().wrapped()).isEqualTo(currentWrapping);
        assertThat(encryptor.askedAbout).contains("old");
        assertThat(versioned.rewrapAll()).isZero();
        assertThat(keysWith("old").byId(outdated)).isNotNull();
    }

    @Test
    void rewrapAll_leavesCurrentKeysAlone() {
        var id = keys.active("default").id();
        byte[] wrapping = store.findById(id).orElseThrow().wrapped();
        var encryptor = new VersionedEncryptor(new LocalKeyEncryptor(Map.of("old", OLD), "old"), new byte[0]);

        assertThat(new DataKeys(store, encryptor, TTL, clock).rewrapAll()).isZero();
        assertThat(store.findById(id).orElseThrow().wrapped()).isEqualTo(wrapping);
        assertThat(store.findById(id).orElseThrow().rewrappedAt()).isNull();
    }

    @Test
    void delete_ofActiveKey_isRefused() {
        var id = keys.active("default").id();

        assertThat(keys.delete(id)).isFalse();
        assertThat(store.findById(id)).isPresent();
    }

    @Test
    void delete_ofDecryptOnlyKey_makesItUnreadable() {
        var id = keys.active("default").id();
        keys.rotate("default");

        assertThat(keys.delete(id)).isTrue();

        assertThatThrownBy(() -> keys.byId(id)).isInstanceOf(UnknownDataKeyException.class);
    }

    @Test
    void byId_withWrappedKeyMovedToOtherScope_fails() {
        var original = store.findById(keys.active("a").id()).orElseThrow();
        var forged = new InMemoryDataKeyStore();
        forged.insertActive(new StoredDataKey(original.id(), "b", StoredDataKey.State.ACTIVE,
                original.masterKeyId(), original.wrapped(), original.createdAt(), null));

        var reader = new DataKeys(forged, new LocalKeyEncryptor(Map.of("old", OLD), "old"), TTL, clock);

        assertThatThrownBy(() -> reader.byId(original.id())).isInstanceOf(AuthenticationFailedException.class);
    }

    @Test
    void byId_withWrappedKeyMovedToOtherId_fails() {
        var original = store.findById(keys.active("a").id()).orElseThrow();
        UUID otherId = UUID.randomUUID();
        var forged = new InMemoryDataKeyStore();
        forged.insertActive(new StoredDataKey(otherId, "a", StoredDataKey.State.ACTIVE,
                original.masterKeyId(), original.wrapped(), original.createdAt(), null));

        var reader = new DataKeys(forged, new LocalKeyEncryptor(Map.of("old", OLD), "old"), TTL, clock);

        assertThatThrownBy(() -> reader.byId(otherId)).isInstanceOf(AuthenticationFailedException.class);
    }

    @Test
    void wrapAad_isPrefixUuidAndScope() {
        UUID id = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");

        assertThat(DataKeys.wrapAad(id, "ab")).containsExactly(
                0x46, 0x4C, 0x4B, 0x01,
                0x00, 0x11, 0x22, 0x33, 0x44, 0x55, 0x66, 0x77,
                0x88, 0x99, 0xaa, 0xbb, 0xcc, 0xdd, 0xee, 0xff,
                'a', 'b');
    }

    @Test
    void active_ofTwoScopes_usesDifferentKeyMaterial() {
        byte[] a = keys.active("a").aead().seal(NONCE, AAD, AAD);
        byte[] b = keys.active("b").aead().seal(NONCE, AAD, AAD);

        assertThat(a).isNotEqualTo(b);
    }

    @Test
    void byId_withinTtl_servesFromCache_andAfterTtlReadsStoreAgain() {
        var id = keys.active("default").id();
        keys.rotate("default");
        assertThat(keys.byId(id)).isNotNull();
        store.delete(id);

        clock.advance(TTL.minusSeconds(1));
        assertThat(keys.byId(id).id()).isEqualTo(id);

        clock.advance(Duration.ofSeconds(2));
        assertThatThrownBy(() -> keys.byId(id)).isInstanceOf(UnknownDataKeyException.class);
    }

    @Test
    void active_afterByIdOfSameKey_unwrapsOnlyOnce() {
        var id = keys.active("default").id();
        var counting = new CountingEncryptor(new LocalKeyEncryptor(Map.of("old", OLD), "old"));
        var fresh = new DataKeys(store, counting, TTL, clock);

        fresh.byId(id);
        fresh.active("default");
        fresh.active("default");

        assertThat(counting.unwraps).isEqualTo(1);
    }

    @Test
    void active_whenStoreKeepsNoActiveKey_throws() {
        DataKeyStore forgetful = new DataKeyStore() {
            @Override
            public java.util.Optional<StoredDataKey> findById(UUID id) {
                return java.util.Optional.empty();
            }

            @Override
            public java.util.Optional<StoredDataKey> findActive(String scope) {
                return java.util.Optional.empty();
            }

            @Override
            public List<StoredDataKey> findAll() {
                return List.of();
            }

            @Override
            public boolean insertActive(StoredDataKey key) {
                return false;
            }

            @Override
            public boolean demote(UUID id) {
                return false;
            }

            @Override
            public boolean replaceWrapping(UUID id, byte[] expectedWrapped, String masterKeyId, byte[] wrapped,
                    Instant at) {
                return false;
            }

            @Override
            public boolean delete(UUID id) {
                return false;
            }
        };
        var broken = new DataKeys(forgetful, new LocalKeyEncryptor(Map.of("old", OLD), "old"), TTL, clock);

        assertThatThrownBy(() -> broken.active("s"))
                .isInstanceOf(com.ahmadre.openfle.core.FieldEncryptionException.class)
                .hasMessageContaining("s");
    }

    @Test
    void constructor_withNegativeTtl_throws() {
        assertThatThrownBy(() -> new DataKeys(store, new LocalKeyEncryptor(Map.of("old", OLD), "old"),
                Duration.ofSeconds(-1), clock)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void cache_expiresAlthoughWallClockWentBack() {
        var id = keys.active("default").id();
        keys.rotate("default");
        keys.byId(id);
        store.delete(id);

        clock.moveWallClock(Duration.ofHours(-1));
        clock.moveMonotonic(TTL.plusSeconds(1));

        assertThatThrownBy(() -> keys.byId(id)).isInstanceOf(UnknownDataKeyException.class);
    }

    @Test
    void cache_holdsAlthoughWallClockJumpedAhead() {
        var id = keys.active("default").id();
        keys.rotate("default");
        keys.byId(id);
        store.delete(id);

        clock.moveWallClock(Duration.ofHours(1));
        clock.moveMonotonic(TTL.minusSeconds(1));

        assertThat(keys.byId(id).id()).isEqualTo(id);
    }

    @Test
    void settledAt_usesAtLeastSixtySeconds() {
        var shortCache = new DataKeys(store, new LocalKeyEncryptor(Map.of("old", OLD), "old"), Duration.ofSeconds(10),
                clock, Set.of(), clock::nanos);
        shortCache.active("default/det");

        assertThat(shortCache.settledAt("default/det")).isEqualTo(clock.instant().plusSeconds(70));
    }

    @Test
    void settledAt_isTheNewestKeyPlusTwiceTheCacheTime() {
        keys.active("default/det");
        clock.advance(Duration.ofMinutes(3));
        keys.rotate("default/det");

        assertThat(keys.settledAt("default/det")).isEqualTo(clock.instant().plus(TTL).plus(TTL));
    }

    @Test
    void isChanging_withOneKey_isFalse() {
        keys.active("default/det");

        assertThat(keys.isChanging("default/det")).isFalse();
        assertThat(keys.isChanging("other")).isFalse();
    }

    @Test
    void isChanging_afterRotationOnThisInstance_isTrueAtOnce() {
        keys.active("default/det");
        keys.active("default");
        keys.rotate("default/det");

        assertThat(keys.isChanging("default/det")).isTrue();
        assertThat(keys.isChanging("default")).isFalse();
    }

    @Test
    void isChanging_afterDeletingTheOldKeyOnThisInstance_isFalseAtOnce() {
        UUID old = keys.active("default/det").id();
        keys.rotate("default/det");
        assertThat(keys.isChanging("default/det")).isTrue();

        assertThat(keys.delete(old)).isTrue();

        assertThat(keys.isChanging("default/det")).isFalse();
    }

    @Test
    void isChanging_afterRotationElsewhere_isTrueAfterTheCacheTime() {
        keys.active("default/det");
        keysWith("old").rotate("default/det");

        clock.advance(TTL.minusSeconds(1));
        assertThat(keys.isChanging("default/det")).isFalse();

        clock.advance(Duration.ofSeconds(2));
        assertThat(keys.isChanging("default/det")).isTrue();
    }

    @Test
    void isChanging_afterTheOldKeyIsDeletedElsewhere_isFalseAfterTheCacheTime() {
        UUID old = keys.active("default/det").id();
        keys.rotate("default/det");
        assertThat(keys.isChanging("default/det")).isTrue();
        assertThat(keysWith("old").delete(old)).isTrue();

        assertThat(keys.isChanging("default/det")).isTrue();
        clock.advance(TTL.plusSeconds(1));
        assertThat(keys.isChanging("default/det")).isFalse();
    }

    @Test
    void inactiveKeys_listsEveryKeyOfTheScopeButTheActiveOne() {
        UUID first = keys.active("default/det").id();
        keys.rotate("default/det");
        UUID second = keys.active("default/det").id();
        keys.rotate("default/det");
        keys.active("default");

        assertThat(keys.inactiveKeys("default/det")).containsExactlyInAnyOrder(first, second);
        assertThat(keys.inactiveKeys("default")).isEmpty();
        assertThat(keys.inactiveKeys("nowhere")).isEmpty();
    }

    @Test
    void cacheTtl_largerThanNanosecondsCanHold_staysValid() {
        var forever = new DataKeys(store, new LocalKeyEncryptor(Map.of("old", OLD), "old"),
                Duration.ofDays(365L * 1000), clock, Set.of(), clock::nanos);
        UUID id = forever.active("default").id();
        forever.rotate("default");
        forever.byId(id);
        assertThat(store.delete(id)).isTrue();
        clock.advance(Duration.ofDays(365));

        assertThat(forever.byId(id).id()).isEqualTo(id);
    }

    @Test
    void cache_expiresAtExactlyTheCacheTime() {
        var id = keys.active("default").id();
        keys.rotate("default");
        keys.byId(id);
        store.delete(id);

        clock.moveMonotonic(TTL);

        assertThatThrownBy(() -> keys.byId(id)).isInstanceOf(UnknownDataKeyException.class);
    }

    @Test
    void settledAt_ignoresNewerKeysOfOtherScopes() {
        keys.active("default/det");
        Instant created = clock.instant();
        clock.advance(Duration.ofMinutes(3));
        keys.active("default");

        assertThat(keys.settledAt("default/det")).isEqualTo(created.plus(TTL).plus(TTL));
    }

    @Test
    void settledAt_withoutAKey_isRefused() {
        assertThatThrownBy(() -> keys.settledAt("nowhere"))
                .isInstanceOf(com.ahmadre.openfle.core.FieldEncryptionException.class)
                .hasMessageContaining("nowhere");
    }

    private DataKeys keysWith(String masterKeyId) {
        return keysWith(Map.of(masterKeyId, masterKeyId.equals("old") ? OLD : NEW), masterKeyId);
    }

    private DataKeys keysWith(Map<String, byte[]> masterKeys, String activeId) {
        return new DataKeys(store, new LocalKeyEncryptor(masterKeys, activeId), TTL, clock, Set.of(), clock::nanos);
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

    private static byte[] filled(int length, int value) {
        byte[] bytes = new byte[length];
        Arrays.fill(bytes, (byte) value);
        return bytes;
    }

    /** Counts unwrap calls. */
    static final class CountingEncryptor implements KeyEncryptor {

        private final KeyEncryptor delegate;
        private int unwraps;

        CountingEncryptor(KeyEncryptor delegate) {
            this.delegate = delegate;
        }

        @Override
        public String activeId() {
            return delegate.activeId();
        }

        @Override
        public java.util.Set<String> knownIds() {
            return delegate.knownIds();
        }

        @Override
        public byte[] wrap(byte[] dataKey, byte[] aad) {
            return delegate.wrap(dataKey, aad);
        }

        @Override
        public synchronized byte[] unwrap(String masterKeyId, byte[] wrapped, byte[] aad) {
            unwraps++;
            return delegate.unwrap(masterKeyId, wrapped, aad);
        }
    }

    /** Calls exactly one wrapped value outdated, like a key service after a key version change. */
    static final class VersionedEncryptor implements KeyEncryptor {

        private final KeyEncryptor delegate;
        private final byte[] outdated;
        private final List<String> askedAbout = new ArrayList<>();

        VersionedEncryptor(KeyEncryptor delegate, byte[] outdated) {
            this.delegate = delegate;
            this.outdated = outdated;
        }

        @Override
        public String activeId() {
            return delegate.activeId();
        }

        @Override
        public java.util.Set<String> knownIds() {
            return delegate.knownIds();
        }

        @Override
        public byte[] wrap(byte[] dataKey, byte[] aad) {
            return delegate.wrap(dataKey, aad);
        }

        @Override
        public byte[] unwrap(String masterKeyId, byte[] wrapped, byte[] aad) {
            return delegate.unwrap(masterKeyId, wrapped, aad);
        }

        @Override
        public synchronized boolean isCurrent(String masterKeyId, byte[] wrapped) {
            askedAbout.add(masterKeyId);
            return !Arrays.equals(wrapped, outdated);
        }
    }

    /** A clock that tests move forward by hand. */
    static final class MutableClock extends Clock {

        private volatile Instant now;
        private volatile long nanos = 1_000_000_000L;

        MutableClock(Instant start) {
            this.now = start;
        }

        /** Moves the wall clock and the monotonic time forward. */
        void advance(Duration by) {
            now = now.plus(by);
            nanos += by.toNanos();
        }

        /** Moves only the wall clock, for example backwards. */
        void moveWallClock(Duration by) {
            now = now.plus(by);
        }

        /** Moves only the monotonic time. */
        void moveMonotonic(Duration by) {
            nanos += by.toNanos();
        }

        long nanos() {
            return nanos;
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
