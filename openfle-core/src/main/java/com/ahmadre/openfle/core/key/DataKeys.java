/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import com.ahmadre.openfle.core.FieldEncryptionException;
import com.ahmadre.openfle.core.crypto.Xaes256Gcm;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * Finds, creates, rotates and re-wraps data keys and keeps unwrapped ones in memory for a while.
 *
 * <p>Unwrapped keys and the active key of each scope are cached for {@code cacheTtl} and dropped from the cache
 * the next time the store is asked after that. After a rotation on another
 * instance this instance keeps writing with the old key for at most that long; the old key stays readable.
 * The cache time is measured with a monotonic clock, so setting the wall clock back does not keep an entry longer.
 * Thread-safe.
 */
public final class DataKeys {

    /** A data key ready for use. */
    public record Resolved(UUID id, Xaes256Gcm aead) {
    }

    private static final byte[] WRAP_PREFIX = {0x46, 0x4C, 0x4B, 0x01};
    private static final Duration MIN_MARGIN = Duration.ofSeconds(60);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final DataKeyStore store;
    private final KeyEncryptor encryptor;
    private final Duration cacheTtl;
    private final long cacheNanos;
    private final Clock clock;
    private final LongSupplier nanoTime;
    private final Set<UUID> revoked;
    private final ConcurrentHashMap<UUID, Expiring<Unwrapped>> byId = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Expiring<ActiveKey>> activeByScope = new ConcurrentHashMap<>();

    /** The active key of a scope and whether the scope held other keys when it was read. */
    private record ActiveKey(UUID id, boolean changing) {
    }

    /** An unwrapped key and the scope it was wrapped for. */
    private record Unwrapped(Resolved key, String scope) {
    }

    /**
     * Creates the key manager.
     *
     * @param store where wrapped keys live
     * @param encryptor wraps and unwraps with the master keys
     * @param cacheTtl how long unwrapped keys and the active key of a scope stay in memory
     * @param clock the time source
     */
    public DataKeys(DataKeyStore store, KeyEncryptor encryptor, Duration cacheTtl, Clock clock) {
        this(store, encryptor, cacheTtl, clock, Set.of());
    }

    /**
     * Creates the key manager with a list of revoked data keys, which takes precedence over the state in the key
     * store. A revoked key is never used to encrypt; if the store names it as the active key of a scope, it is
     * demoted and a new key is made. Values under a revoked key cannot be read
     * ({@link RevokedDataKeyException}), so revoke a key once the migration has moved its values to another one.
     *
     * @param store where wrapped keys live
     * @param encryptor wraps and unwraps with the master keys
     * @param cacheTtl how long unwrapped keys and the active key of a scope stay in memory
     * @param clock the time source
     * @param revoked the ids of revoked data keys
     */
    public DataKeys(DataKeyStore store, KeyEncryptor encryptor, Duration cacheTtl, Clock clock, Set<UUID> revoked) {
        this(store, encryptor, cacheTtl, clock, revoked, System::nanoTime);
    }

    /**
     * Creates the key manager with revoked data keys (see
     * {@link #DataKeys(DataKeyStore, KeyEncryptor, Duration, Clock, Set)}) and a monotonic time source for the
     * cache.
     *
     * @param store where wrapped keys live
     * @param encryptor wraps and unwraps with the master keys
     * @param cacheTtl how long unwrapped keys and the active key of a scope stay in memory
     * @param clock the time source for the times recorded in the key store
     * @param revoked the ids of revoked data keys
     * @param nanoTime monotonic time in nanoseconds that measures the cache time, usually {@code System::nanoTime}
     */
    public DataKeys(DataKeyStore store, KeyEncryptor encryptor, Duration cacheTtl, Clock clock, Set<UUID> revoked,
            LongSupplier nanoTime) {
        this.revoked = Set.copyOf(Objects.requireNonNull(revoked, "revoked"));
        this.store = Objects.requireNonNull(store, "store");
        this.encryptor = Objects.requireNonNull(encryptor, "encryptor");
        this.cacheTtl = Objects.requireNonNull(cacheTtl, "cacheTtl");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
        if (cacheTtl.isNegative()) {
            throw new IllegalArgumentException("cacheTtl must not be negative");
        }
        this.cacheNanos = nanos(cacheTtl);
    }

    private static long nanos(Duration duration) {
        try {
            return duration.toNanos();
        } catch (ArithmeticException tooLong) {
            return Long.MAX_VALUE;
        }
    }

    /**
     * @return how long unwrapped keys and the active key of a scope stay in memory
     */
    public Duration cacheTtl() {
        return cacheTtl;
    }

    /**
     * Whether a scope holds more than one data key, as this instance last read it with the active key of the scope:
     * the answer is at most {@code cacheTtl} old. After {@link #rotate(String)} on this instance it is true at once.
     * Reads the active key, and creates one if there is none.
     *
     * @param scope the key scope
     * @return {@code true} while the scope holds its active key and at least one other
     */
    public boolean isChanging(String scope) {
        return activeKey(scope).changing();
    }

    /**
     * When every instance has read the newest key of a scope: its creation time, plus {@code cacheTtl}, plus the
     * same again but at least 60 seconds as a margin for clocks that differ. Read from the key store.
     *
     * @param scope the key scope
     * @return the earliest moment the values of the scope may be moved to the active key
     * @throws FieldEncryptionException if the scope has no key
     */
    public Instant settledAt(String scope) {
        Objects.requireNonNull(scope, "scope");
        Instant newest = store.findAll().stream()
                .filter(key -> key.scope().equals(scope))
                .map(StoredDataKey::createdAt)
                .max(Instant::compareTo)
                .orElseThrow(() -> new FieldEncryptionException("No data key for scope " + scope));
        Duration margin = cacheTtl.compareTo(MIN_MARGIN) > 0 ? cacheTtl : MIN_MARGIN;
        return newest.plus(cacheTtl).plus(margin);
    }

    /**
     * @param scope the key scope
     * @return the ids of the keys of the scope that are not active, read from the key store
     */
    public List<UUID> inactiveKeys(String scope) {
        Objects.requireNonNull(scope, "scope");
        return store.findAll().stream()
                .filter(key -> key.scope().equals(scope) && key.state() != StoredDataKey.State.ACTIVE)
                .map(StoredDataKey::id)
                .toList();
    }

    /**
     * @return the time source for the times recorded in the key store
     */
    public Clock clock() {
        return clock;
    }

    /**
     * Returns the active key of a scope and creates one if there is none. When another instance creates one at
     * the same time, the store keeps only one and this method returns that one.
     *
     * @param scope the key scope
     * @return the active key
     */
    public Resolved active(String scope) {
        return byId(activeKey(scope).id());
    }

    private ActiveKey activeKey(String scope) {
        Objects.requireNonNull(scope, "scope");
        long now = nanoTime.getAsLong();
        Expiring<ActiveKey> cached = activeByScope.get(scope);
        if (cached != null && cached.validAt(now, cacheNanos)) {
            return cached.value();
        }
        evictExpired(now);
        StoredDataKey key = store.findActive(scope).orElse(null);
        if (key != null && revoked.contains(key.id())) {
            store.demote(key.id());
            key = null;
        }
        if (key == null) {
            key = create(scope);
        }
        if (revoked.contains(key.id())) {
            throw new RevokedDataKeyException(key.id());
        }
        UUID activeId = key.id();
        boolean changing = store.findAll().stream()
                .anyMatch(other -> other.scope().equals(scope) && !other.id().equals(activeId));
        resolve(key, now);
        var active = new ActiveKey(activeId, changing);
        activeByScope.put(scope, new Expiring<>(active, now));
        return active;
    }

    /**
     * Returns a key by its id, active or not.
     *
     * @param id the key id from a value
     * @return the key
     * @throws UnknownDataKeyException if the store has no such key
     * @throws RevokedDataKeyException if the configuration revokes the key
     */
    public Resolved byId(UUID id) {
        return unwrapped(id).key();
    }

    /**
     * Returns a key by its id if it belongs to one of the given scopes. The scope is bound into the wrapping of the
     * key, so changing it in the key store makes the key fail to unwrap.
     *
     * @param id the key id from a value
     * @param scopes the scopes the key may belong to
     * @return the key, or empty if it belongs to another scope
     * @throws UnknownDataKeyException if the store has no such key
     * @throws RevokedDataKeyException if the configuration revokes the key
     */
    public Optional<Resolved> byId(UUID id, Set<String> scopes) {
        Objects.requireNonNull(scopes, "scopes");
        Unwrapped unwrapped = unwrapped(id);
        return scopes.contains(unwrapped.scope()) ? Optional.of(unwrapped.key()) : Optional.empty();
    }

    private Unwrapped unwrapped(UUID id) {
        Objects.requireNonNull(id, "id");
        if (revoked.contains(id)) {
            throw new RevokedDataKeyException(id);
        }
        long now = nanoTime.getAsLong();
        Expiring<Unwrapped> cached = byId.get(id);
        if (cached != null && cached.validAt(now, cacheNanos)) {
            return cached.value();
        }
        evictExpired(now);
        StoredDataKey key = store.findById(id).orElseThrow(() -> new UnknownDataKeyException(id));
        return resolve(key, now);
    }

    /**
     * Makes a new active key for a scope; the old one stays readable in state
     * {@link StoredDataKey.State#DECRYPT_ONLY}. This instance reads the scope again at its next use, so
     * {@link #isChanging(String)} is true here at once and on other instances within {@code cacheTtl}.
     *
     * @param scope the key scope
     * @return the id of the new active key
     */
    public UUID rotate(String scope) {
        Objects.requireNonNull(scope, "scope");
        store.findActive(scope).ifPresent(old -> store.demote(old.id()));
        UUID id = create(scope).id();
        activeByScope.remove(scope);
        return id;
    }

    /**
     * Wraps every data key that is not under the active master key, or not under its newest version
     * ({@link KeyEncryptor#isCurrent}), again with the active one. Each change is bound to the wrapped value it
     * replaces, so instances running this at once do not interfere.
     *
     * @return how many keys this call wrapped again
     */
    public int rewrapAll() {
        String activeId = encryptor.activeId();
        int moved = 0;
        for (StoredDataKey key : store.findAll()) {
            if (key.masterKeyId().equals(activeId) && encryptor.isCurrent(key.masterKeyId(), key.wrapped())) {
                continue;
            }
            byte[] aad = wrapAad(key.id(), key.scope());
            byte[] raw = encryptor.unwrap(key.masterKeyId(), key.wrapped(), aad);
            try {
                byte[] wrapped = encryptor.wrap(raw, aad);
                if (store.replaceWrapping(key.id(), key.wrapped(), activeId, wrapped, clock.instant())) {
                    moved++;
                }
            } finally {
                Arrays.fill(raw, (byte) 0);
            }
        }
        return moved;
    }

    /**
     * Deletes a key that is no longer active. Every value it encrypted becomes unreadable for good. This instance
     * reads the active keys again at their next use, so {@link #isChanging(String)} reflects the deletion here at once
     * and on other instances within {@code cacheTtl}.
     *
     * @param id the key id
     * @return {@code false} if there is no such key or it is still active
     */
    public boolean delete(UUID id) {
        Objects.requireNonNull(id, "id");
        boolean deleted = store.delete(id);
        if (deleted) {
            byId.remove(id);
            activeByScope.clear();
        }
        return deleted;
    }

    /**
     * Associated data for wrapping a data key: {@code 46 4C 4B 01}, the id (16 bytes, big endian) and the scope in
     * UTF-8. A wrapped key cannot be moved to another id or scope.
     *
     * @param id the key id
     * @param scope the key scope
     * @return the associated data
     */
    public static byte[] wrapAad(UUID id, String scope) {
        byte[] scopeBytes = scope.getBytes(StandardCharsets.UTF_8);
        return ByteBuffer.allocate(WRAP_PREFIX.length + 16 + scopeBytes.length)
                .put(WRAP_PREFIX)
                .putLong(id.getMostSignificantBits())
                .putLong(id.getLeastSignificantBits())
                .put(scopeBytes)
                .array();
    }

    private StoredDataKey create(String scope) {
        UUID id = UUID.randomUUID();
        byte[] raw = new byte[Xaes256Gcm.KEY_BYTES];
        RANDOM.nextBytes(raw);
        try {
            byte[] wrapped = encryptor.wrap(raw, wrapAad(id, scope));
            var key = new StoredDataKey(id, scope, StoredDataKey.State.ACTIVE, encryptor.activeId(), wrapped,
                    clock.instant(), null);
            if (store.insertActive(key)) {
                return key;
            }
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
        Optional<StoredDataKey> winner = store.findActive(scope);
        return winner.orElseThrow(
                () -> new FieldEncryptionException("No active data key for scope " + scope + " after creating one"));
    }

    private Unwrapped resolve(StoredDataKey key, long now) {
        Expiring<Unwrapped> cached = byId.get(key.id());
        if (cached != null && cached.validAt(now, cacheNanos)) {
            return cached.value();
        }
        byte[] raw = encryptor.unwrap(key.masterKeyId(), key.wrapped(), wrapAad(key.id(), key.scope()));
        try {
            var unwrapped = new Unwrapped(new Resolved(key.id(), new Xaes256Gcm(raw)), key.scope());
            byId.put(key.id(), new Expiring<>(unwrapped, now));
            return unwrapped;
        } finally {
            Arrays.fill(raw, (byte) 0);
        }
    }

    /**
     * Drops every cache entry whose time is up, so that an unwrapped key does not stay referenced after
     * {@code cacheTtl}. Called whenever the store is asked, which is at most once per key and {@code cacheTtl}.
     */
    private void evictExpired(long now) {
        byId.values().removeIf(entry -> !entry.validAt(now, cacheNanos));
        activeByScope.values().removeIf(entry -> !entry.validAt(now, cacheNanos));
    }

    /** @return how many entries the caches hold, for tests */
    int cachedEntries() {
        return byId.size() + activeByScope.size();
    }

    /** A cache entry and the monotonic time it was read at. */
    private record Expiring<T>(T value, long readAt) {

        boolean validAt(long now, long ttlNanos) {
            return now - readAt < ttlNanos;
        }
    }
}
