/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core;

import com.ahmadre.openfle.core.key.AlteredFieldModeException;
import com.ahmadre.openfle.core.key.FieldModeStore;
import com.ahmadre.openfle.core.key.FieldModeStore.FieldState;
import com.ahmadre.openfle.core.key.FieldModeStore.Phase;
import com.ahmadre.openfle.core.key.UnsealedFieldModeException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;

/**
 * One instance's view of the register of field modes ({@link FieldModeStore}). Every instance writes a field in the
 * mode the register names, not in the mode of its own configuration, and searches a field only once the register
 * confirms that every value is searchable under the active data key in every place this instance knows. A change of
 * mode is announced and completed only after every instance has read the announcement:
 * {@link #settledAt(FieldContext)}.
 *
 * <p>An entry read from the register is kept for {@code cacheTtl}, measured with monotonic time. A field the register
 * does not know is registered before it is used; absence is never kept.
 *
 * <p>In a register that seals its entries, an entry whose seal does not match is ignored and logged as an error each
 * time it is read: the field is written in its configured mode and not searched. An entry without a seal, from a
 * version that did not seal, is sealed as it is, unless it names searchable values for a field configured with
 * random values; such an entry is ignored as well. Thread-safe.
 */
public final class FieldModes {

    private static final Duration MIN_MARGIN = Duration.ofSeconds(60);
    private static final System.Logger LOG = System.getLogger(FieldModes.class.getName());
    private static final int ADOPT_ATTEMPTS = 3;

    private final FieldModeStore store;
    private final Duration cacheTtl;
    private final Clock clock;
    private final LongSupplier nanoTime;
    private final ConcurrentHashMap<String, Cached> states = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Set<String>> places = new ConcurrentHashMap<>();

    private record Cached(FieldState state, long readAt) {
    }

    /**
     * Creates the view.
     *
     * @param store the shared register
     * @param cacheTtl how long an entry read from the register is kept; the same as for data keys
     * @param clock wall clock, for the times recorded in the register
     * @param nanoTime monotonic time in nanoseconds, for the age of kept entries ({@code System::nanoTime})
     */
    public FieldModes(FieldModeStore store, Duration cacheTtl, Clock clock, LongSupplier nanoTime) {
        this.store = Objects.requireNonNull(store, "store");
        this.cacheTtl = Objects.requireNonNull(cacheTtl, "cacheTtl");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.nanoTime = Objects.requireNonNull(nanoTime, "nanoTime");
        if (cacheTtl.isNegative()) {
            throw new IllegalArgumentException("cacheTtl must not be negative");
        }
    }

    /**
     * Called once per field when the application starts: registers the field if the register does not know it,
     * remembers the places this application keeps it in, and announces the change to searchable values if this
     * instance is configured queryable and the register names {@link Phase#RANDOM}. The way back to random is never
     * announced here, only by {@link #beginSwitchToRandom(FieldContext)}.
     *
     * @param context the field as configured in this instance
     * @param where the places of the field, {@code <collection>:<path>}
     * @return the state in the register afterwards, read fresh
     */
    public FieldState declare(FieldContext context, Set<String> where) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(where, "where");
        places.merge(id(context), Set.copyOf(where), (a, b) -> {
            Set<String> all = new TreeSet<>(a);
            all.addAll(b);
            return Set.copyOf(all);
        });
        FieldState state = refresh(context);
        if (context.queryable() && state.phase() == Phase.RANDOM) {
            store.move(context.name(), context.keyScope(), Phase.RANDOM, Phase.TO_QUERYABLE, clock.instant());
            state = refresh(context);
        }
        return state;
    }

    /**
     * @param context the field as configured
     * @return the field in the mode the register names: queryable in every phase but {@link Phase#RANDOM}
     */
    public FieldContext effective(FieldContext context) {
        boolean deterministic = state(context).deterministic();
        return deterministic == context.queryable() ? context
                : new FieldContext(context.name(), context.keyScope(), deterministic);
    }

    /**
     * @param context the field
     * @return the state of the field, at most {@code cacheTtl} old; registered first if the register does not know it
     */
    public FieldState state(FieldContext context) {
        Objects.requireNonNull(context, "context");
        Cached cached = states.get(id(context));
        if (cached != null && nanoTime.getAsLong() - cached.readAt() < cacheTtl.toNanos()) {
            return cached.state();
        }
        return refresh(context);
    }

    /**
     * @param context the field
     * @return when every instance has read the current phase: at once for a field that was new when it was
     *     registered, otherwise {@code since + cacheTtl + max(cacheTtl, 60 s)}
     */
    public Instant settledAt(FieldContext context) {
        return settledAt(state(context));
    }

    /**
     * @param context the field as configured
     * @param activeKey the active data key of the field's queryable scope
     * @return whether a search finds every value: the register names {@link Phase#QUERYABLE}, the confirmed key is
     *     the active key and the confirmed places include every place of this application
     */
    public boolean isSearchable(FieldContext context, UUID activeKey) {
        Objects.requireNonNull(activeKey, "activeKey");
        FieldState state = state(context);
        return state.phase() == Phase.QUERYABLE
                && activeKey.equals(state.confirmedKey())
                && state.places().containsAll(places.getOrDefault(id(context), Set.of()));
    }

    /**
     * Confirms, after a migration run without failed and without skipped values for the field, that every value
     * in this application's places is searchable under the active key. Refused for a field in {@link Phase#RANDOM}
     * or {@link Phase#TO_RANDOM}, and in {@link Phase#TO_QUERYABLE} if the run began before
     * {@link #settledAt(FieldContext)}: until then an instance that has not read the announcement may still write
     * random values, also into documents the run has already passed. An announcement made while the run went on moves
     * that time past the start of the run, so it is refused as well.
     *
     * @param context the field
     * @param activeKey the active data key of the field's queryable scope
     * @param runStartedAt when the migration run began, by {@link #clock()}
     * @return whether the register recorded the confirmation
     */
    public boolean confirmSearchable(FieldContext context, UUID activeKey, Instant runStartedAt) {
        Objects.requireNonNull(activeKey, "activeKey");
        Objects.requireNonNull(runStartedAt, "runStartedAt");
        FieldState state = refresh(context);
        if (state.phase() == Phase.TO_QUERYABLE && runStartedAt.isBefore(settledAt(state))) {
            return false;
        }
        if (state.phase() != Phase.TO_QUERYABLE && state.phase() != Phase.QUERYABLE) {
            return false;
        }
        boolean confirmed;
        try {
            confirmed = store.confirm(context.name(), context.keyScope(), activeKey,
                    places.getOrDefault(id(context), Set.of()));
        } catch (AlteredFieldModeException | UnsealedFieldModeException e) {
            confirmed = false;
        }
        refresh(context);
        return confirmed;
    }

    /**
     * Begins the way back to random values: searching stops on every instance within {@code cacheTtl}, values are
     * still written searchable until {@link #finishSwitchToRandom(FieldContext)}. Calling it again changes nothing.
     *
     * @param context the field
     * @return the earliest time for {@link #finishSwitchToRandom(FieldContext)}
     * @throws IllegalStateException if the field is not queryable or announced as such
     */
    public Instant beginSwitchToRandom(FieldContext context) {
        Instant now = clock.instant();
        if (!store.move(context.name(), context.keyScope(), Phase.QUERYABLE, Phase.TO_RANDOM, now)
                && !store.move(context.name(), context.keyScope(), Phase.TO_QUERYABLE, Phase.TO_RANDOM, now)
                && refresh(context).phase() != Phase.TO_RANDOM) {
            throw new IllegalStateException("Field " + context.name() + " is not queryable");
        }
        return settledAt(refresh(context));
    }

    /**
     * Completes the way back: from now on every instance writes random values, and the migration turns the stored
     * values back.
     *
     * @param context the field
     * @throws IllegalStateException if the way back was not begun, or before the time
     *     {@link #beginSwitchToRandom(FieldContext)} returned
     */
    public void finishSwitchToRandom(FieldContext context) {
        FieldState state = refresh(context);
        if (state.phase() != Phase.TO_RANDOM) {
            throw new IllegalStateException("Field " + context.name() + " is not on its way back to random values");
        }
        Instant settled = settledAt(state);
        if (clock.instant().isBefore(settled)) {
            throw new IllegalStateException("Too early for field " + context.name()
                    + ": other instances may search it until " + settled);
        }
        store.move(context.name(), context.keyScope(), Phase.TO_RANDOM, Phase.RANDOM, clock.instant());
        refresh(context);
    }

    /**
     * @return the wall clock of this view, which also stamps the times in the register
     */
    public Clock clock() {
        return clock;
    }

    private Instant settledAt(FieldState state) {
        if (state.fresh()) {
            return state.since();
        }
        Duration margin = cacheTtl.compareTo(MIN_MARGIN) > 0 ? cacheTtl : MIN_MARGIN;
        return state.since().plus(cacheTtl).plus(margin);
    }

    private FieldState refresh(FieldContext context) {
        Objects.requireNonNull(context, "context");
        long readAt = nanoTime.getAsLong();
        FieldState state;
        try {
            state = read(context);
        } catch (UnsealedFieldModeException e) {
            state = adopt(context, e.state());
        } catch (AlteredFieldModeException e) {
            state = ignore(context, e);
        }
        states.put(id(context), new Cached(state, readAt));
        return state;
    }

    private FieldState read(FieldContext context) {
        return store.find(context.name(), context.keyScope())
                .orElseGet(() -> store.register(context.name(), context.keyScope(), context.queryable(),
                        clock.instant()));
    }

    /**
     * Takes over an entry written by a version without seals. One that names searchable values for a field this
     * instance is configured to write with random nonces is not taken over: that is what a changed entry would say.
     */
    private FieldState adopt(FieldContext context, FieldState found) {
        if (!context.queryable() && found.deterministic()) {
            return ignore(context, new AlteredFieldModeException(context.name(), context.keyScope(),
                    "it has no seal and names searchable values for a field configured with random values"));
        }
        FieldState seen = found;
        for (int attempt = 0; attempt < ADOPT_ATTEMPTS; attempt++) {
            store.adopt(context.name(), context.keyScope(), seen);
            try {
                return read(context);
            } catch (UnsealedFieldModeException e) {
                // changed in between by an instance without seals: take the new state, if it is acceptable
                seen = e.state();
                if (!context.queryable() && seen.deterministic()) {
                    break;
                }
            } catch (AlteredFieldModeException e) {
                return ignore(context, e);
            }
        }
        return ignore(context, new AlteredFieldModeException(context.name(), context.keyScope(),
                "it has no seal and could not be sealed; an instance of a version without seals keeps changing it"));
    }

    /**
     * The state used instead of an entry that is not trusted: the configured mode, never searched. A field configured
     * queryable is written in the searchable form, as announced, so that no random values come in meanwhile.
     */
    private static FieldState ignore(FieldContext context, AlteredFieldModeException e) {
        LOG.log(System.Logger.Level.ERROR, e.getMessage());
        return context.queryable()
                ? new FieldState(Phase.TO_QUERYABLE, Instant.EPOCH, false, null, Set.of())
                : new FieldState(Phase.RANDOM, Instant.EPOCH, false, null, Set.of());
    }

    private static String id(FieldContext context) {
        return context.keyScope() + "/" + context.name();
    }
}
