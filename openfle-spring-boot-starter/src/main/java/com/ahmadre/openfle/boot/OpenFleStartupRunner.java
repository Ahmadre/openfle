/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import com.ahmadre.openfle.core.key.DataKeyStore;
import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.mongodb.EncryptedFieldLocation;
import com.ahmadre.openfle.mongodb.FieldMigrator;
import com.ahmadre.openfle.mongodb.MigrationReport;
import com.ahmadre.openfle.mongodb.MongoDataKeyStore;
import com.ahmadre.openfle.mongodb.StartupValidator;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.springframework.beans.factory.SmartInitializingSingleton;

/**
 * Runs once all singletons exist, before the application takes requests: checks the encrypted fields, creates the
 * indexes of the key store, wraps data keys again under the active master key, migrates, and writes one log line
 * with field names and counts. Without encrypted fields it does nothing.
 */
public final class OpenFleStartupRunner implements SmartInitializingSingleton {

    private static final Log LOG = LogFactory.getLog(OpenFleStartupRunner.class);

    private final StartupValidator validator;
    private final DataKeyStore store;
    private final Supplier<DataKeys> dataKeys;
    private final Supplier<FieldMigrator> migrator;
    private final boolean rewrap;
    private final boolean migrate;

    /**
     * @param validator checks the encrypted fields
     * @param store the data key store
     * @param dataKeys supplies the data keys; asked for only when there are encrypted fields
     * @param migrator supplies the migrator; asked for only when there are encrypted fields
     * @param rewrap whether to wrap data keys again under the active master key
     * @param migrate whether to migrate the encrypted fields
     */
    public OpenFleStartupRunner(StartupValidator validator, DataKeyStore store, Supplier<DataKeys> dataKeys,
            Supplier<FieldMigrator> migrator, boolean rewrap, boolean migrate) {
        this.validator = Objects.requireNonNull(validator, "validator");
        this.store = Objects.requireNonNull(store, "store");
        this.dataKeys = Objects.requireNonNull(dataKeys, "dataKeys");
        this.migrator = Objects.requireNonNull(migrator, "migrator");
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
        if (store instanceof MongoDataKeyStore mongo) {
            mongo.ensureIndexes();
        }
        String rewrapped = rewrap ? String.valueOf(dataKeys.get().rewrapAll()) : "off";
        MigrationReport report = migrate ? migrator.get().run() : null;
        List<String> names = fields.stream().map(field -> field.context().name()).distinct().sorted().toList();
        LOG.info("OpenFLE started: encrypted fields " + names + ", data keys wrapped again: " + rewrapped
                + ", migration: " + (report == null ? "off" : report));
    }
}
