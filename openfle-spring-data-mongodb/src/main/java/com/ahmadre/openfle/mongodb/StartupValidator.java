/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import com.ahmadre.openfle.core.key.DataKeyStore;
import com.ahmadre.openfle.core.key.KeyEncryptor;
import com.ahmadre.openfle.core.key.StoredDataKey;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.data.convert.PropertyValueConversions;
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;
import org.springframework.data.mongodb.core.mapping.MongoPersistentProperty;

/**
 * Checks at startup that every encrypted field can work: its type is {@code String} or {@code byte[]}, its names
 * follow the rule, Spring Data really uses the OpenFLE converter for it, the active master key can wrap and unwrap,
 * and no stored data key needs a master key that is not configured. Without encrypted fields nothing is checked and
 * no key is needed.
 */
public final class StartupValidator {

    private static final byte[] PROBE_AAD = "openfle-startup-check".getBytes(StandardCharsets.UTF_8);

    private final MongoMappingContext mappingContext;
    private final MongoCustomConversions conversions;
    private final Supplier<KeyEncryptor> keyEncryptor;
    private final DataKeyStore store;
    private final EncryptedFieldScanner scanner = new EncryptedFieldScanner();

    /**
     * @param mappingContext the mapping context with the document types
     * @param conversions the conversions Spring Data uses
     * @param keyEncryptor supplies the key encryptor, or {@code null} if none is configured
     * @param store the data key store
     */
    public StartupValidator(MongoMappingContext mappingContext, MongoCustomConversions conversions,
            Supplier<KeyEncryptor> keyEncryptor, DataKeyStore store) {
        this.mappingContext = Objects.requireNonNull(mappingContext, "mappingContext");
        this.conversions = Objects.requireNonNull(conversions, "conversions");
        this.keyEncryptor = Objects.requireNonNull(keyEncryptor, "keyEncryptor");
        this.store = Objects.requireNonNull(store, "store");
    }

    /**
     * @return every encrypted field
     * @throws FieldEncryptionConfigurationException on the first problem found
     */
    public List<EncryptedFieldLocation> validate() {
        List<EncryptedFieldLocation> locations = scanner.scan(mappingContext);
        if (locations.isEmpty()) {
            return locations;
        }
        locations.forEach(StartupValidator::checkType);
        checkModes(locations);
        // The key comes before the wiring: without a key the converter cannot be built, and that must not be
        // reported as a wiring problem.
        KeyEncryptor encryptor = keyEncryptor.get();
        if (encryptor == null) {
            throw new FieldEncryptionConfigurationException("There are encrypted fields (" + locations.get(0).owner()
                    .getName() + "." + locations.get(0).property() + " and others) but no master key; set"
                    + " openfle.master-keys or openfle.openbao.address, or provide a KeyEncryptor bean");
        }
        locations.forEach(this::checkWiring);
        checkRoundTrip(encryptor);
        checkStoredKeys(encryptor);
        return locations;
    }

    private static void checkType(EncryptedFieldLocation location) {
        if (location.javaType() != String.class && location.javaType() != byte[].class) {
            throw new FieldEncryptionConfigurationException("@EncryptedField on " + where(location) + " of type "
                    + location.javaType().getTypeName() + "; only String and byte[] can be encrypted");
        }
    }

    /**
     * A field name and key scope is one field in the register of field modes, so every place of it in the
     * application has the same mode.
     */
    private static void checkModes(List<EncryptedFieldLocation> locations) {
        Map<String, EncryptedFieldLocation> first = new TreeMap<>();
        for (EncryptedFieldLocation location : locations) {
            String field = location.context().keyScope() + "/" + location.context().name();
            EncryptedFieldLocation seen = first.putIfAbsent(field, location);
            if (seen != null && seen.context().queryable() != location.context().queryable()) {
                EncryptedFieldLocation queryable = seen.context().queryable() ? seen : location;
                EncryptedFieldLocation random = seen.context().queryable() ? location : seen;
                throw new FieldEncryptionConfigurationException("Field " + location.context().name() + " (key "
                        + location.context().keyScope() + ") is queryable on " + where(queryable) + " but not on "
                        + where(random) + "; give every place of a field the same mode");
            }
        }
    }

    private void checkWiring(EncryptedFieldLocation location) {
        MongoPersistentProperty property = mappingContext.getRequiredPersistentEntity(location.owner())
                .getRequiredPersistentProperty(location.property());
        PropertyValueConversions valueConversions = conversions.getPropertyValueConversions();
        Object converter;
        try {
            converter = valueConversions != null && valueConversions.hasValueConverter(property)
                    ? valueConversions.getValueConverter(property)
                    : null;
        } catch (RuntimeException e) {
            converter = null;
        }
        if (!(converter instanceof EncryptedFieldConverter own) || !own.fieldContext().equals(location.context())) {
            throw new FieldEncryptionConfigurationException("Spring Data does not use the OpenFLE converter for "
                    + where(location) + "; register FieldEncryptionConversionsPostProcessor or wire it by hand with"
                    + " OpenFle.chain(factory, existing)");
        }
    }

    private static void checkRoundTrip(KeyEncryptor encryptor) {
        byte[] probe = new byte[32];
        new SecureRandom().nextBytes(probe);
        try {
            byte[] back = encryptor.unwrap(encryptor.activeId(), encryptor.wrap(probe, PROBE_AAD), PROBE_AAD);
            if (!Arrays.equals(probe, back)) {
                throw new FieldEncryptionConfigurationException(
                        "Master key " + encryptor.activeId() + " does not give back a test key it wrapped");
            }
        } catch (FieldEncryptionConfigurationException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new FieldEncryptionConfigurationException(
                    "Master key " + encryptor.activeId() + " cannot wrap and unwrap a test key", e);
        } finally {
            Arrays.fill(probe, (byte) 0);
        }
    }

    private void checkStoredKeys(KeyEncryptor encryptor) {
        Set<String> known = encryptor.knownIds();
        Map<String, Long> unknown = store.findAll().stream()
                .map(StoredDataKey::masterKeyId)
                .filter(id -> !known.contains(id))
                .collect(Collectors.groupingBy(id -> id, TreeMap::new, Collectors.counting()));
        if (!unknown.isEmpty()) {
            String list = unknown.entrySet().stream()
                    .map(entry -> entry.getKey() + " (" + entry.getValue() + " data keys)")
                    .collect(Collectors.joining(", "));
            throw new FieldEncryptionConfigurationException("Data keys are wrapped under master keys that are not"
                    + " configured: " + list + "; configure them again until the data keys are re-wrapped");
        }
    }

    private static String where(EncryptedFieldLocation location) {
        return location.owner().getName() + "." + location.property();
    }
}
