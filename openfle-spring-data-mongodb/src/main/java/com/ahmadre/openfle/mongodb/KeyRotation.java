/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import com.ahmadre.openfle.core.key.DataKeys;
import java.util.Objects;
import java.util.UUID;

/** Rotates data keys, re-wraps them under a new master key and retires keys no value uses any more. */
public final class KeyRotation {

    private final DataKeys keys;
    private final FieldMigrator migrator;

    /**
     * @param keys the data keys
     * @param migrator counts the values that use a key
     */
    public KeyRotation(DataKeys keys, FieldMigrator migrator) {
        this.keys = Objects.requireNonNull(keys, "keys");
        this.migrator = Objects.requireNonNull(migrator, "migrator");
    }

    /**
     * Makes a new active data key for a scope; the old one stays readable. Run the migration afterwards to move
     * existing values to the new key.
     *
     * @param scope the key scope
     * @return the id of the new key
     */
    public UUID rotateDataKey(String scope) {
        return keys.rotate(scope);
    }

    /** @return how many data keys were wrapped again under the active master key */
    public int rewrapDataKeys() {
        return keys.rewrapAll();
    }

    /**
     * Deletes a data key that is no longer active, after counting that no value uses it any more. The count
     * reads every collection of the database; see {@link FieldMigrator#countValuesUsingKey(UUID)}.
     *
     * @param id the data key
     * @return {@code false} if there is no such key or it is still active
     * @throws IllegalStateException while values still use the key
     */
    public boolean retireDataKey(UUID id) {
        long remaining = migrator.countValuesUsingKey(id);
        if (remaining > 0) {
            throw new IllegalStateException("Data key " + id + " still encrypts " + remaining
                    + (remaining == 1 ? " value" : " values") + "; run the migration before retiring it");
        }
        return keys.delete(id);
    }
}
