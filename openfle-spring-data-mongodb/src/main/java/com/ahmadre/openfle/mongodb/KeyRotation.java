/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import com.ahmadre.openfle.core.FieldContext;
import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.core.key.FieldStateSeal;
import com.ahmadre.openfle.core.key.RevokedDataKeyException;
import com.ahmadre.openfle.core.key.UnknownDataKeyException;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

/**
 * Rotates data keys, re-wraps them under a new master key and retires keys no value uses any more.
 *
 * <p>The data key of queryable fields is replaced in two steps, {@link #beginQueryableRekey(String)} and
 * {@link #finishQueryableRekey(String)}: while the scope holds two keys, searches and writes of its queryable fields
 * are refused on every instance, so that no value is stored under a key a search does not use.
 */
public final class KeyRotation {

    private static final Log LOG = LogFactory.getLog(KeyRotation.class);

    private final DataKeys keys;
    private final FieldMigrator migrator;

    /**
     * @param keys the data keys
     * @param migrator counts the values that use a key, and moves values to the new key
     */
    public KeyRotation(DataKeys keys, FieldMigrator migrator) {
        this.keys = Objects.requireNonNull(keys, "keys");
        this.migrator = Objects.requireNonNull(migrator, "migrator");
    }

    /**
     * Makes a new active data key for a scope; the old one stays readable. Run the migration afterwards to move
     * existing values to the new key. For the keys of queryable fields use {@link #beginQueryableRekey(String)}.
     *
     * @param scope the key scope
     * @return the id of the new key
     * @throws IllegalArgumentException for the scope of queryable fields
     */
    public UUID rotateDataKey(String scope) {
        Objects.requireNonNull(scope, "scope");
        if (scope.endsWith(FieldContext.QUERYABLE_SUFFIX)) {
            throw new IllegalArgumentException("Scope " + scope + " holds the keys of queryable fields; replace its"
                    + " key with beginQueryableRekey(\""
                    + scope.substring(0, scope.length() - FieldContext.QUERYABLE_SUFFIX.length()) + "\")");
        }
        return keys.rotate(scope);
    }

    /**
     * Begins replacing the data key of the queryable fields of a key scope. From now on, and on every instance within
     * the cache time, searches and writes of these fields are refused until {@link #finishQueryableRekey(String)};
     * reading goes on.
     *
     * @param keyScope the key scope of the fields, such as {@code default}
     * @return the earliest moment for {@link #finishQueryableRekey(String)}
     * @throws IllegalStateException if a replacement is already under way
     */
    public Instant beginQueryableRekey(String keyScope) {
        String scope = queryableScope(keyScope);
        if (!keys.inactiveKeys(scope).isEmpty()) {
            throw new IllegalStateException("The data key of scope " + scope + " is already being replaced; finish"
                    + " it with finishQueryableRekey(\"" + keyScope + "\")");
        }
        keys.rotate(scope);
        return keys.settledAt(scope);
    }

    /**
     * Moves the values to the new key, confirms the fields as searchable and deletes the old keys of the scope that
     * no value uses any more. Nothing is deleted if the run has failed or skipped values in a field of the scope; call
     * it again after fixing them. Keys still used in places of other applications stay too, until these applications
     * finish as well.
     *
     * @param keyScope the key scope of the fields
     * @return what the migration did
     * @throws IllegalStateException before the time {@link #beginQueryableRekey(String)} returned
     */
    public MigrationReport finishQueryableRekey(String keyScope) {
        String scope = queryableScope(keyScope);
        Instant settled = keys.settledAt(scope);
        if (keys.clock().instant().isBefore(settled)) {
            throw new IllegalStateException("Too early for scope " + scope + ": other instances may still write"
                    + " with the old key until " + settled);
        }
        MigrationReport report = migrator.run();
        Set<String> fields = migrator.locations().stream()
                .map(EncryptedFieldLocation::context)
                .filter(context -> context.keyScope().equals(keyScope))
                .map(FieldContext::name)
                .collect(Collectors.toSet());
        List<String> incomplete = fields.stream().sorted()
                .filter(name -> report.byField().get(name).failed() > 0 || report.byField().get(name).skipped() > 0)
                .toList();
        if (!incomplete.isEmpty()) {
            LOG.warn("OpenFLE: the old data key of scope " + scope + " stays, because the migration has failed or"
                    + " skipped values in " + String.join(", ", incomplete) + "; searches stay refused. Run"
                    + " finishQueryableRekey again once they are fixed.");
            return report;
        }
        for (UUID old : keys.inactiveKeys(scope)) {
            long remaining = migrator.countValuesUsingKey(old);
            if (remaining > 0) {
                LOG.warn("OpenFLE: data key " + old + " of scope " + scope + " still encrypts " + remaining
                        + (remaining == 1 ? " value" : " values") + " outside the fields of this application; it"
                        + " stays until the applications that keep them finish the replacement as well.");
            } else {
                keys.delete(old);
            }
        }
        return report;
    }

    /** @return how many data keys were wrapped again under the active master key */
    public int rewrapDataKeys() {
        return keys.rewrapAll();
    }

    /**
     * Deletes a data key that is no longer active, after counting that no value uses it any more. The count
     * reads every collection of the database; see {@link FieldMigrator#countValuesUsingKey(UUID)}.
     *
     * @param id the data key
     * @return {@code false} if there is no such key or it is still active
     * @throws IllegalStateException while values still use the key, and for a key of {@value FieldStateSeal#SCOPE},
     *     whose seals no value count shows
     */
    public boolean retireDataKey(UUID id) {
        if (sealsTheRegister(id)) {
            throw new IllegalStateException("Data key " + id + " seals entries of the register of field modes;"
                    + " without it they count as changed. It is not retired.");
        }
        long remaining = migrator.countValuesUsingKey(id);
        if (remaining > 0) {
            throw new IllegalStateException("Data key " + id + " still encrypts " + remaining
                    + (remaining == 1 ? " value" : " values") + "; run the migration before retiring it");
        }
        return keys.delete(id);
    }

    private boolean sealsTheRegister(UUID id) {
        try {
            return keys.byId(id, Set.of(FieldStateSeal.SCOPE)).isPresent();
        } catch (UnknownDataKeyException | RevokedDataKeyException e) {
            return false;
        }
    }

    private static String queryableScope(String keyScope) {
        Objects.requireNonNull(keyScope, "keyScope");
        return new FieldContext("rekey", keyScope, true).dataKeyScope();
    }
}
