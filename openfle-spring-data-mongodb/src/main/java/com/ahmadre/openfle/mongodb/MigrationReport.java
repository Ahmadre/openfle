/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import java.util.Map;
import java.util.stream.Collectors;

/**
 * What a migration run did, by field name. Holds only names and numbers, never values.
 *
 * @param byField counts by field name from the annotation, every known field included
 */
public record MigrationReport(Map<String, Counts> byField) {

    /**
     * Counts for one field.
     *
     * @param encrypted plaintext values now in format 1
     * @param converted legacy values now in format 1
     * @param reencrypted values moved from a data key that is no longer active to the active one
     * @param skipped values left because the document changed between read and write, or because the data key of a
     *     queryable field is being replaced and has not settled yet; a later run takes them
     * @param failed values that could not be read or written back and were left unchanged
     * @param stray values found not current in a place the register had confirmed as searchable: written by an
     *     instance that does not follow the register, such as one with OpenFLE 1.1; also counted above
     */
    public record Counts(long encrypted, long converted, long reencrypted, long skipped, long failed, long stray) {

        /** Counts without stray values. */
        public Counts(long encrypted, long converted, long reencrypted, long skipped, long failed) {
            this(encrypted, converted, reencrypted, skipped, failed, 0);
        }
    }

    /** Copies the map. */
    public MigrationReport {
        byField = Map.copyOf(byField);
    }

    /** @return skipped and failed values over all fields: what a later run still has to look at */
    public long remaining() {
        return byField.values().stream().mapToLong(c -> c.skipped() + c.failed()).sum();
    }

    @Override
    public String toString() {
        return byField.entrySet().stream()
                .sorted(Map.Entry.comparingByKey())
                .map(e -> e.getKey() + " encrypted=" + e.getValue().encrypted() + " converted="
                        + e.getValue().converted() + " reencrypted=" + e.getValue().reencrypted() + " skipped="
                        + e.getValue().skipped() + " failed=" + e.getValue().failed()
                        + (e.getValue().stray() > 0 ? " stray=" + e.getValue().stray() : ""))
                .collect(Collectors.joining("; "));
    }
}
