/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import com.ahmadre.openfle.core.FieldContext;
import com.ahmadre.openfle.core.FieldModes;
import java.time.Instant;
import java.util.Objects;

/**
 * Turns a queryable field back to random values. Remove {@code queryable} from the annotation and every search of
 * the field from the code first, and roll that out: an instance that still knows the field as queryable announces the
 * change to searchable values again when it starts.
 */
public final class FieldModeSwitch {

    private final FieldModes modes;
    private final FieldMigrator migrator;

    /**
     * @param modes this instance's view of the register of field modes
     * @param migrator turns the stored values back
     */
    public FieldModeSwitch(FieldModes modes, FieldMigrator migrator) {
        this.modes = Objects.requireNonNull(modes, "modes");
        this.migrator = Objects.requireNonNull(migrator, "migrator");
    }

    /**
     * Begins the way back: searching the field stops on every instance within the cache time, values are still
     * written searchable until {@link #finishSwitchToRandom(String, String)}. Calling it again returns the same time.
     *
     * @param fieldName the field
     * @param keyScope its key scope
     * @return the earliest moment for {@link #finishSwitchToRandom(String, String)}
     * @throws IllegalStateException if the field is neither queryable nor announced as such, or if this application
     *     still configures it as queryable
     */
    public Instant beginSwitchToRandom(String fieldName, String keyScope) {
        FieldContext context = context(fieldName, keyScope);
        migrator.locations().stream()
                .filter(location -> location.context().name().equals(fieldName)
                        && location.context().keyScope().equals(keyScope) && location.context().queryable())
                .findFirst()
                .ifPresent(location -> {
                    throw new IllegalStateException(location.owner().getName() + "." + location.property()
                            + " is still annotated queryable; remove queryable and the searches of field " + fieldName
                            + " first, or this application announces searchable values again");
                });
        return modes.beginSwitchToRandom(context);
    }

    /**
     * Completes the way back: from now on every instance writes random values, and the migration turns the stored
     * values back.
     *
     * @param fieldName the field
     * @param keyScope its key scope
     * @return what the migration did
     * @throws IllegalStateException if the way back was not begun, or before the time
     *     {@link #beginSwitchToRandom(String, String)} returned
     */
    public MigrationReport finishSwitchToRandom(String fieldName, String keyScope) {
        modes.finishSwitchToRandom(context(fieldName, keyScope));
        return migrator.run();
    }

    private static FieldContext context(String fieldName, String keyScope) {
        return new FieldContext(fieldName, keyScope, false);
    }
}
