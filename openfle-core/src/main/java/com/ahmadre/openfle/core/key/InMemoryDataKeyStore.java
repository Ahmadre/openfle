/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** A key store in memory, for tests and for applications that keep no data across restarts. Thread-safe. */
public final class InMemoryDataKeyStore implements DataKeyStore {

    private final Map<UUID, StoredDataKey> keys = new LinkedHashMap<>();

    @Override
    public synchronized Optional<StoredDataKey> findById(UUID id) {
        return Optional.ofNullable(keys.get(id));
    }

    @Override
    public synchronized Optional<StoredDataKey> findActive(String scope) {
        return keys.values().stream()
                .filter(key -> key.state() == StoredDataKey.State.ACTIVE && key.scope().equals(scope))
                .findFirst();
    }

    @Override
    public synchronized List<StoredDataKey> findAll() {
        return new ArrayList<>(keys.values());
    }

    @Override
    public synchronized boolean insertActive(StoredDataKey key) {
        Objects.requireNonNull(key, "key");
        if (key.state() != StoredDataKey.State.ACTIVE) {
            throw new IllegalArgumentException("Only active keys can be inserted");
        }
        if (keys.containsKey(key.id()) || findActive(key.scope()).isPresent()) {
            return false;
        }
        keys.put(key.id(), key);
        return true;
    }

    @Override
    public synchronized boolean demote(UUID id) {
        StoredDataKey key = keys.get(id);
        if (key == null || key.state() != StoredDataKey.State.ACTIVE) {
            return false;
        }
        keys.put(id, key.withState(StoredDataKey.State.DECRYPT_ONLY));
        return true;
    }

    @Override
    public synchronized boolean replaceWrapping(UUID id, byte[] expectedWrapped, String masterKeyId, byte[] wrapped,
            Instant at) {
        StoredDataKey key = keys.get(id);
        if (key == null || !Arrays.equals(key.wrapped(), expectedWrapped)) {
            return false;
        }
        keys.put(id, key.withWrapping(masterKeyId, wrapped, at));
        return true;
    }

    @Override
    public synchronized boolean delete(UUID id) {
        StoredDataKey key = keys.get(id);
        if (key == null || key.state() != StoredDataKey.State.DECRYPT_ONLY) {
            return false;
        }
        keys.remove(id);
        return true;
    }
}
