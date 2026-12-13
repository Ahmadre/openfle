/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;

/**
 * A data key as the key store keeps it: wrapped, never in the clear.
 *
 * @param id the key id, as written into every value it encrypts
 * @param scope the key scope
 * @param state whether new values use the key
 * @param masterKeyId the master key that wrapped it
 * @param wrapped the wrapped key; copied on the way in and out
 * @param createdAt when the key was created
 * @param rewrappedAt when the key was last wrapped again, or {@code null}
 */
public record StoredDataKey(UUID id, String scope, State state, String masterKeyId, byte[] wrapped,
        Instant createdAt, Instant rewrappedAt) {

    /** Whether new values use a key. */
    public enum State {
        /** New values of the scope use this key. At most one per scope. */
        ACTIVE,
        /** Only reads use this key. */
        DECRYPT_ONLY
    }

    /** Checks the fields and copies the wrapped key. */
    public StoredDataKey {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(scope, "scope");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(masterKeyId, "masterKeyId");
        Objects.requireNonNull(wrapped, "wrapped");
        Objects.requireNonNull(createdAt, "createdAt");
        wrapped = wrapped.clone();
    }

    @Override
    public byte[] wrapped() {
        return wrapped.clone();
    }

    /**
     * @param newState the state of the copy
     * @return a copy in another state
     */
    public StoredDataKey withState(State newState) {
        return new StoredDataKey(id, scope, newState, masterKeyId, wrapped, createdAt, rewrappedAt);
    }

    /**
     * @param newMasterKeyId the master key that wrapped the copy
     * @param newWrapped the new wrapped key
     * @param at when it was wrapped
     * @return a copy wrapped under another master key
     */
    public StoredDataKey withWrapping(String newMasterKeyId, byte[] newWrapped, Instant at) {
        return new StoredDataKey(id, scope, state, newMasterKeyId, newWrapped, createdAt, at);
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof StoredDataKey that
                && id.equals(that.id)
                && scope.equals(that.scope)
                && state == that.state
                && masterKeyId.equals(that.masterKeyId)
                && Arrays.equals(wrapped, that.wrapped)
                && createdAt.equals(that.createdAt)
                && Objects.equals(rewrappedAt, that.rewrappedAt);
    }

    @Override
    public int hashCode() {
        return Objects.hash(id, scope, state, masterKeyId, Arrays.hashCode(wrapped), createdAt, rewrappedAt);
    }

    @Override
    public String toString() {
        return "StoredDataKey[id=" + id + ", scope=" + scope + ", state=" + state + ", masterKeyId=" + masterKeyId
                + ", createdAt=" + createdAt + ", rewrappedAt=" + rewrappedAt + "]";
    }
}
