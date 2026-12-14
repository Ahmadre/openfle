/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import java.time.Instant;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/** Register of field modes in memory, for tests and for a single instance. Thread-safe. */
public final class InMemoryFieldModeStore implements FieldModeStore {

    private final ConcurrentHashMap<String, FieldState> states = new ConcurrentHashMap<>();

    /** Creates an empty register. */
    public InMemoryFieldModeStore() {
    }

    private static String id(String fieldName, String keyScope) {
        return Objects.requireNonNull(keyScope, "keyScope") + "/" + Objects.requireNonNull(fieldName, "fieldName");
    }

    @Override
    public Optional<FieldState> find(String fieldName, String keyScope) {
        return Optional.ofNullable(states.get(id(fieldName, keyScope)));
    }

    @Override
    public FieldState register(String fieldName, String keyScope, boolean queryable, Instant now) {
        Objects.requireNonNull(now, "now");
        return states.computeIfAbsent(id(fieldName, keyScope), k -> queryable
                ? new FieldState(Phase.TO_QUERYABLE, now, true, null, Set.of())
                : new FieldState(Phase.RANDOM, now, false, null, Set.of()));
    }

    @Override
    public boolean move(String fieldName, String keyScope, Phase from, Phase to, Instant now) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(now, "now");
        boolean[] moved = {false};
        states.computeIfPresent(id(fieldName, keyScope), (k, old) -> {
            if (old.phase() != from) {
                return old;
            }
            moved[0] = true;
            return to == Phase.RANDOM ? new FieldState(to, now, false, null, Set.of())
                    : new FieldState(to, now, false, old.confirmedKey(), old.places());
        });
        return moved[0];
    }

    @Override
    public boolean confirm(String fieldName, String keyScope, UUID keyId, Set<String> places) {
        Objects.requireNonNull(keyId, "keyId");
        Objects.requireNonNull(places, "places");
        boolean[] done = {false};
        states.computeIfPresent(id(fieldName, keyScope), (k, old) -> {
            if (old.phase() != Phase.TO_QUERYABLE && old.phase() != Phase.QUERYABLE) {
                return old;
            }
            done[0] = true;
            Set<String> all = new TreeSet<>(places);
            if (keyId.equals(old.confirmedKey())) {
                all.addAll(old.places());
            }
            return new FieldState(Phase.QUERYABLE, old.since(), old.fresh(), keyId, all);
        });
        return done[0];
    }
}
