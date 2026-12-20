/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/**
 * Register of field modes: for every encrypted field (field name and key scope) the form in which every instance
 * writes it and whether it may be searched. The register is shared by all instances; each one follows it instead
 * of its own configuration. Entries are never deleted, and every change is a single atomic operation.
 */
public interface FieldModeStore {

    /** Where a field stands. */
    enum Phase {
        /** Values are written with random nonces. The field is not searched. */
        RANDOM,
        /** Announced: instances that see this write searchable values. Not searched yet. */
        TO_QUERYABLE,
        /** Every stored value is searchable under the confirmed key in the confirmed places. */
        QUERYABLE,
        /** Announced: no longer searched; values are still written searchable until every instance has noticed. */
        TO_RANDOM
    }

    /**
     * The recorded state of a field.
     *
     * @param phase where the field stands
     * @param since when the phase began
     * @param fresh true if no instance had registered the field before this phase began
     * @param confirmedKey the data key all values were confirmed under, or null
     * @param places the places ({@code <collection>:<path>}) whose values were checked; copied
     */
    record FieldState(Phase phase, Instant since, boolean fresh, UUID confirmedKey, Set<String> places) {

        /** Checks and copies. */
        public FieldState {
            Objects.requireNonNull(phase, "phase");
            Objects.requireNonNull(since, "since");
            places = Set.copyOf(Objects.requireNonNull(places, "places"));
        }

        /**
         * @return whether values of the field are written in the searchable form
         */
        public boolean deterministic() {
            return phase != Phase.RANDOM;
        }
    }

    /**
     * @param fieldName the field name
     * @param keyScope the key scope as configured for the field (without {@code /det})
     * @return the recorded state, if the field was ever registered
     * @throws AlteredFieldModeException in a store that seals its entries, if the entry's seal does not match
     * @throws UnsealedFieldModeException in a store that seals its entries, if the entry has no seal yet
     */
    Optional<FieldState> find(String fieldName, String keyScope);

    /**
     * Records a field that no instance has registered yet: {@link Phase#RANDOM} for a field configured random,
     * {@link Phase#TO_QUERYABLE} with {@code fresh} for one configured queryable. Changes nothing if the field is
     * registered.
     *
     * @param fieldName the field name
     * @param keyScope the key scope as configured for the field
     * @param queryable the mode the calling instance is configured with
     * @param now the current time
     * @return the recorded state, new or existing
     */
    FieldState register(String fieldName, String keyScope, boolean queryable, Instant now);

    /**
     * Moves a field from one phase to another, only if it is in the first. Sets {@code since} to {@code now} and
     * {@code fresh} to false; a move to {@link Phase#RANDOM} also drops the confirmed key and places.
     *
     * @param fieldName the field name
     * @param keyScope the key scope as configured for the field
     * @param from the expected phase
     * @param to the new phase
     * @param now the current time
     * @return whether the field was moved
     */
    boolean move(String fieldName, String keyScope, Phase from, Phase to, Instant now);

    /**
     * Records that every value in the given places is searchable under a data key, and sets the phase to
     * {@link Phase#QUERYABLE}. Only for a field in {@link Phase#TO_QUERYABLE} or {@link Phase#QUERYABLE}. The same
     * key adds the places; another key starts again with these places.
     *
     * @param fieldName the field name
     * @param keyScope the key scope as configured for the field
     * @param keyId the data key
     * @param places the places that were checked
     * @return whether it was recorded
     */
    boolean confirm(String fieldName, String keyScope, UUID keyId, Set<String> places);

    /**
     * Seals an entry that a version without seals wrote, if it still names exactly the given state. Only a store
     * that seals its entries does anything here.
     *
     * @param fieldName the field name
     * @param keyScope the key scope as configured for the field
     * @param state the state the caller read and accepts
     * @return whether the entry was sealed
     */
    default boolean adopt(String fieldName, String keyScope, FieldState state) {
        return false;
    }
}
