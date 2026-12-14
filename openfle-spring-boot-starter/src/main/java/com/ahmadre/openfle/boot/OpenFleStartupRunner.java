/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import com.ahmadre.openfle.core.FieldModes;
import com.ahmadre.openfle.core.key.DataKeyStore;
import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.mongodb.EncryptedFieldLocation;
import com.ahmadre.openfle.mongodb.FieldMigrator;
import com.ahmadre.openfle.mongodb.FieldModeReconciler;
import com.ahmadre.openfle.mongodb.MigrationReport;
import com.ahmadre.openfle.mongodb.MongoDataKeyStore;
import com.ahmadre.openfle.mongodb.StartupValidator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;

/**
 * Runs once all singletons exist, before the application takes requests: checks the encrypted fields, brings them
 * into the register of field modes, creates the indexes of the key store, wraps data keys again under the active
 * master key, migrates, plans the completion of fields on their way to searchable values, and writes one log line
 * with field names, their phase and counts. Without encrypted fields it does nothing.
 */
public final class OpenFleStartupRunner implements SmartInitializingSingleton {

    private static final Log LOG = LogFactory.getLog(OpenFleStartupRunner.class);
    private static final int MAX_RUNS = 3;

    private final StartupValidator validator;
    private final DataKeyStore store;
    private final Supplier<DataKeys> dataKeys;
    private final Supplier<FieldMigrator> migrator;
    private final Supplier<FieldModes> modes;
    private final Supplier<ModeChangeCompletion> completion;
    private final boolean rewrap;
    private final boolean migrate;

    /**
     * Without a register of field modes, as in OpenFLE 1.1.
     *
     * @param validator checks the encrypted fields
     * @param store the data key store
     * @param dataKeys supplies the data keys; asked for only when there are encrypted fields
     * @param migrator supplies the migrator; asked for only when there are encrypted fields
     * @param rewrap whether to wrap data keys again under the active master key
     * @param migrate whether to migrate the encrypted fields
     */
    public OpenFleStartupRunner(StartupValidator validator, DataKeyStore store, Supplier<DataKeys> dataKeys,
            Supplier<FieldMigrator> migrator, boolean rewrap, boolean migrate) {
        this(validator, store, dataKeys, migrator, () -> null, () -> null, rewrap, migrate);
    }

    /**
     * @param validator checks the encrypted fields
     * @param store the data key store
     * @param dataKeys supplies the data keys; asked for only when there are encrypted fields
     * @param migrator supplies the migrator; asked for only when there are encrypted fields
     * @param modes supplies this instance's view of the register of field modes, or {@code null} for none
     * @param completion supplies the completion of mode changes, or {@code null} to plan none
     * @param rewrap whether to wrap data keys again under the active master key
     * @param migrate whether to migrate the encrypted fields; without it nothing is planned either
     */
    public OpenFleStartupRunner(StartupValidator validator, DataKeyStore store, Supplier<DataKeys> dataKeys,
            Supplier<FieldMigrator> migrator, Supplier<FieldModes> modes, Supplier<ModeChangeCompletion> completion,
            boolean rewrap, boolean migrate) {
        this.validator = Objects.requireNonNull(validator, "validator");
        this.store = Objects.requireNonNull(store, "store");
        this.dataKeys = Objects.requireNonNull(dataKeys, "dataKeys");
        this.migrator = Objects.requireNonNull(migrator, "migrator");
        this.modes = Objects.requireNonNull(modes, "modes");
        this.completion = Objects.requireNonNull(completion, "completion");
        this.rewrap = rewrap;
        this.migrate = migrate;
    }

    @Override
    public void afterSingletonsInstantiated() {
        List<EncryptedFieldLocation> fields = validator.validate();
        if (fields.isEmpty()) {
            LOG.debug("OpenFLE: no encrypted fields, nothing to do");
            return;
        }
        FieldModes register = modes.get();
        if (register != null) {
            new FieldModeReconciler(register).reconcile(fields);
        }
        if (store instanceof MongoDataKeyStore mongo) {
            mongo.ensureIndexes();
        }
        String rewrapped = rewrap ? String.valueOf(dataKeys.get().rewrapAll()) : "off";
        MigrationReport report = migrate ? migrateUntilNothingIsSkipped() : null;
        if (migrate) {
            ModeChangeCompletion planner = completion.get();
            if (planner != null) {
                planner.schedule(fields);
            }
        }
        LOG.info("OpenFLE started: encrypted fields " + names(fields, register) + ", data keys wrapped again: "
                + rewrapped + ", migration: " + (report == null ? "off" : report));
    }

    /**
     * A value written between reading and writing is skipped; a further run usually takes it. Values a key change
     * holds on the old key are skipped as well, and a further run would only skip them again.
     */
    private MigrationReport migrateUntilNothingIsSkipped() {
        FieldMigrator runner = migrator.get();
        MigrationReport report = runner.run();
        for (int run = 1; run < MAX_RUNS && hasSkippedOutsideAKeyChange(report, runner); run++) {
            report = runner.run();
        }
        return report;
    }

    private static boolean hasSkippedOutsideAKeyChange(MigrationReport report, FieldMigrator runner) {
        Set<String> held = runner.fieldsHeldByKeyChange();
        return report.byField().entrySet().stream()
                .anyMatch(entry -> entry.getValue().skipped() > 0 && !held.contains(entry.getKey()));
    }

    private static String names(List<EncryptedFieldLocation> fields, FieldModes register) {
        if (register == null) {
            return fields.stream().map(field -> field.context().name()).distinct().sorted().toList().toString();
        }
        Map<String, String> phases = new TreeMap<>();
        fields.forEach(field -> phases.putIfAbsent(field.context().name(),
                register.state(field.context()).phase().name()));
        return phases.entrySet().stream().map(e -> e.getKey() + ": " + e.getValue())
                .collect(Collectors.joining(", ", "[", "]"));
    }
}
