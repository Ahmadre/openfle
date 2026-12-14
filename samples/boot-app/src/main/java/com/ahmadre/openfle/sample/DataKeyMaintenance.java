/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.sample;

import com.ahmadre.openfle.core.key.DataKeyStore;
import com.ahmadre.openfle.mongodb.FieldMigrator;
import com.ahmadre.openfle.mongodb.KeyRotation;
import com.ahmadre.openfle.mongodb.MigrationReport;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Replaces the data key of a key scope, for random and for queryable fields. */
@Component
public class DataKeyMaintenance {

    private final DataKeyStore store;
    private final KeyRotation rotation;
    private final FieldMigrator migrator;

    DataKeyMaintenance(DataKeyStore store, KeyRotation rotation, FieldMigrator migrator) {
        this.store = store;
        this.rotation = rotation;
        this.migrator = migrator;
    }

    /**
     * Makes a new data key, encrypts every value again with it and deletes the old key.
     *
     * @param scope the key scope, {@code default} unless the annotation names another
     * @return the id of the deleted key
     */
    public UUID replaceDataKey(String scope) {
        UUID old = store.findActive(scope).orElseThrow().id();
        rotation.rotateDataKey(scope);
        migrator.run();
        rotation.retireDataKey(old);
        return old;
    }

    /**
     * Begins replacing the data key of the queryable fields of a key scope. Until
     * {@link #finishReplacingQueryableKey(String)}, writing and searching these fields fail on every instance.
     *
     * @param scope the key scope
     * @return the earliest moment to finish
     */
    public Instant beginReplacingQueryableKey(String scope) {
        return rotation.beginQueryableRekey(scope);
    }

    /**
     * Encrypts every value of the queryable fields again with the new key and deletes the old one.
     *
     * @param scope the key scope
     * @return what the migration did
     */
    public MigrationReport finishReplacingQueryableKey(String scope) {
        return rotation.finishQueryableRekey(scope);
    }
}
