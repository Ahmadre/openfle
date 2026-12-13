/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Where wrapped data keys live. Every change is conditional, so several instances can share one store.
 */
public interface DataKeyStore {

    /**
     * @param id the key id
     * @return the key, if stored
     */
    Optional<StoredDataKey> findById(UUID id);

    /**
     * @param scope the key scope
     * @return the active key of the scope, if there is one
     */
    Optional<StoredDataKey> findActive(String scope);

    /** @return every stored key */
    List<StoredDataKey> findAll();

    /**
     * Stores a new active key.
     *
     * @param key a key in state {@link StoredDataKey.State#ACTIVE}
     * @return {@code false} if the scope already has an active key; nothing is stored then
     */
    boolean insertActive(StoredDataKey key);

    /**
     * Sets an active key to {@link StoredDataKey.State#DECRYPT_ONLY}.
     *
     * @param id the key id
     * @return {@code false} if there is no such active key
     */
    boolean demote(UUID id);

    /**
     * Replaces the wrapping of a key, but only if it is still wrapped as expected.
     *
     * @param id the key id
     * @param expectedWrapped the wrapped key as last read
     * @param masterKeyId the master key of the new wrapping
     * @param wrapped the new wrapped key
     * @param at the time to record as {@code rewrappedAt}
     * @return {@code false} if the key is gone or was wrapped again meanwhile
     */
    boolean replaceWrapping(UUID id, byte[] expectedWrapped, String masterKeyId, byte[] wrapped, Instant at);

    /**
     * Deletes a key, which makes every value it encrypted unreadable for good.
     *
     * @param id the key id
     * @return {@code false} if there is no such key or it is still active
     */
    boolean delete(UUID id);
}
