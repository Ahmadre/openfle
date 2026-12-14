/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import com.ahmadre.openfle.core.FieldContext;
import com.ahmadre.openfle.core.FieldModes;
import com.ahmadre.openfle.core.key.FieldModeStore.Phase;
import com.ahmadre.openfle.mongodb.EncryptedFieldLocation;
import com.ahmadre.openfle.mongodb.FieldMigrator;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

/**
 * Completes the change of a field to searchable values without a call from the application: for each field this
 * application configures as queryable and the register has in {@link Phase#TO_QUERYABLE}, it runs the migration once
 * the wait is over ({@link FieldModes#settledAt(FieldContext)}), plus up to 30 seconds at random so that several
 * instances do not all run at the same moment. A run without failed and without skipped values confirms the field. If
 * a run does not confirm it, the run is repeated after the cache time, at most three times, and then a warning names
 * the field.
 *
 * <p>Works on a daemon thread of its own, which {@link #close()} ends, or on the {@link Scheduler} it is given.
 */
public final class ModeChangeCompletion implements AutoCloseable {

    /** Runs a task once after a delay. */
    @FunctionalInterface
    public interface Scheduler {

        /**
         * @param task the task
         * @param delay how long to wait before running it, zero or more
         */
        void schedule(Runnable task, Duration delay);
    }

    private static final Log LOG = LogFactory.getLog(ModeChangeCompletion.class);
    private static final int REPEATS = 3;
    private static final long JITTER_MILLIS = 30_000;

    private final FieldModes modes;
    private final FieldMigrator migrator;
    private final Clock clock;
    private final Duration cacheTtl;
    private final Scheduler scheduler;
    private final ScheduledThreadPoolExecutor executor;

    /**
     * Completes the changes on a daemon thread of its own.
     *
     * @param modes this instance's view of the register of field modes
     * @param migrator the migration to run
     * @param clock the clock the register's times are compared with
     * @param cacheTtl how long instances keep what they read; the time between repeated runs
     */
    public ModeChangeCompletion(FieldModes modes, FieldMigrator migrator, Clock clock, Duration cacheTtl) {
        this(modes, migrator, clock, cacheTtl, null);
    }

    /**
     * @param modes this instance's view of the register of field modes
     * @param migrator the migration to run
     * @param clock the clock the register's times are compared with
     * @param cacheTtl how long instances keep what they read; the time between repeated runs
     * @param scheduler runs the migrations, or {@code null} for a daemon thread of its own
     */
    public ModeChangeCompletion(FieldModes modes, FieldMigrator migrator, Clock clock, Duration cacheTtl,
            Scheduler scheduler) {
        this.modes = Objects.requireNonNull(modes, "modes");
        this.migrator = Objects.requireNonNull(migrator, "migrator");
        this.clock = Objects.requireNonNull(clock, "clock");
        this.cacheTtl = Objects.requireNonNull(cacheTtl, "cacheTtl");
        if (scheduler == null) {
            executor = new ScheduledThreadPoolExecutor(1, runnable -> {
                Thread thread = new Thread(runnable, "openfle-mode-change");
                thread.setDaemon(true);
                return thread;
            });
            executor.setExecuteExistingDelayedTasksAfterShutdownPolicy(false);
            this.scheduler = (task, delay) -> executor.schedule(task, delay.toMillis(), TimeUnit.MILLISECONDS);
        } else {
            executor = null;
            this.scheduler = scheduler;
        }
    }

    /**
     * Plans a migration for each field of these locations that is configured queryable and on its way to searchable
     * values.
     *
     * @param locations the encrypted fields of this application
     */
    public void schedule(List<EncryptedFieldLocation> locations) {
        Map<String, FieldContext> pending = new LinkedHashMap<>();
        for (EncryptedFieldLocation location : locations) {
            FieldContext context = location.context();
            if (context.queryable() && modes.state(context).phase() == Phase.TO_QUERYABLE) {
                pending.putIfAbsent(context.keyScope() + "/" + context.name(), context);
            }
        }
        for (FieldContext context : pending.values()) {
            Instant settled = modes.settledAt(context);
            Duration wait = Duration.between(clock.instant(), settled);
            Duration delay = (wait.isNegative() ? Duration.ZERO : wait)
                    .plusMillis(ThreadLocalRandom.current().nextLong(JITTER_MILLIS + 1));
            scheduler.schedule(() -> complete(context, 0), delay);
        }
    }

    private void complete(FieldContext context, int repeats) {
        try {
            migrator.run();
        } catch (RuntimeException e) {
            LOG.warn("OpenFLE: the migration to complete field " + context.name() + " failed: "
                    + e.getClass().getName());
        }
        Phase phase = modes.state(context).phase();
        if (phase != Phase.TO_QUERYABLE) {
            return;
        }
        if (repeats < REPEATS) {
            scheduler.schedule(() -> complete(context, repeats + 1), cacheTtl);
        } else {
            LOG.warn("OpenFLE: field " + context.name() + " is still not searchable after " + (repeats + 1)
                    + " migration runs; the migration report names its failed or skipped values. Fix them and run"
                    + " FieldMigrator.run(), or restart an instance.");
        }
    }

    /** Ends the own thread; planned runs that have not started are dropped. */
    @Override
    public void close() {
        if (executor != null) {
            executor.shutdownNow();
        }
    }
}
