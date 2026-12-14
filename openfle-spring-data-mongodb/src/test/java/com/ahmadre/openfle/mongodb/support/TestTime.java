/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb.support;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.LongSupplier;

/** Wall clock and monotonic time under the test's control; both move together. */
public final class TestTime {

    private final AtomicReference<Instant> wall = new AtomicReference<>(Instant.parse("2026-12-14T12:00:00Z"));
    private final AtomicLong nanos = new AtomicLong(1_000_000_000L);

    /** Wall clock. */
    public final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return wall.get();
        }
    };

    /** Monotonic time in nanoseconds. */
    public final LongSupplier nanoTime = nanos::get;

    /** Moves both clocks forward. */
    public void advance(Duration by) {
        wall.updateAndGet(t -> t.plus(by));
        nanos.addAndGet(by.toNanos());
    }

    /** Moves both clocks to a later wall time. */
    public void setTo(Instant to) {
        advance(Duration.between(wall.get(), to));
    }
}
