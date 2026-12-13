/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.sample;

import com.ahmadre.openfle.core.key.DataKeyStore;
import com.ahmadre.openfle.mongodb.FieldMigrator;
import com.ahmadre.openfle.mongodb.KeyRotation;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Replaces the data key of a key scope. */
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
}
