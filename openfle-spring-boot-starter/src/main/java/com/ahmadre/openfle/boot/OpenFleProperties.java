/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import com.ahmadre.openfle.core.key.KeyEncryptor;
import com.ahmadre.openfle.core.key.LocalKeyEncryptor;
import com.ahmadre.openfle.mongodb.FieldEncryptionConfigurationException;
import com.ahmadre.openfle.mongodb.PlaintextRead;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings under {@code openfle}. The value of a master key can be set but not read back, so it shows up neither in
 * {@link #toString()} nor in the actuator endpoint {@code configprops}.
 */
@ConfigurationProperties("openfle")
public class OpenFleProperties {

    private static final int KEY_BYTES = 32;

    /** Master keys that wrap the data keys. Keep old ones until every data key is wrapped again. */
    private List<MasterKey> masterKeys = new ArrayList<>();

    /** Id of the master key that wraps new data keys. May be left out when there is only one master key. */
    private String activeMasterKey;

    /** Collection that holds the wrapped data keys. */
    private String keyCollection = "openfle_keys";

    /** How long unwrapped data keys stay in memory. */
    private Duration keyCacheTtl = Duration.ofMinutes(5);

    /** What reading a plaintext value from an encrypted field does: reject, or accept during a migration. */
    private PlaintextRead plaintextRead = PlaintextRead.REJECT;

    /** Whether the application encrypts plaintext and re-encrypts old values at startup. */
    private boolean migrateOnStartup = true;

    /** Whether the application wraps data keys again under the active master key at startup. */
    private boolean rewrapOnStartup = true;

    /** Documents per batch read during the migration. */
    private int migrationBatchSize = 200;

    public List<MasterKey> getMasterKeys() {
        return masterKeys;
    }

    public void setMasterKeys(List<MasterKey> masterKeys) {
        this.masterKeys = masterKeys;
    }

    public String getActiveMasterKey() {
        return activeMasterKey;
    }

    public void setActiveMasterKey(String activeMasterKey) {
        this.activeMasterKey = activeMasterKey;
    }

    public String getKeyCollection() {
        return keyCollection;
    }

    public void setKeyCollection(String keyCollection) {
        this.keyCollection = keyCollection;
    }

    public Duration getKeyCacheTtl() {
        return keyCacheTtl;
    }

    public void setKeyCacheTtl(Duration keyCacheTtl) {
        this.keyCacheTtl = keyCacheTtl;
    }

    public PlaintextRead getPlaintextRead() {
        return plaintextRead;
    }

    public void setPlaintextRead(PlaintextRead plaintextRead) {
        this.plaintextRead = plaintextRead;
    }

    public boolean isMigrateOnStartup() {
        return migrateOnStartup;
    }

    public void setMigrateOnStartup(boolean migrateOnStartup) {
        this.migrateOnStartup = migrateOnStartup;
    }

    public boolean isRewrapOnStartup() {
        return rewrapOnStartup;
    }

    public void setRewrapOnStartup(boolean rewrapOnStartup) {
        this.rewrapOnStartup = rewrapOnStartup;
    }

    public int getMigrationBatchSize() {
        return migrationBatchSize;
    }

    public void setMigrationBatchSize(int migrationBatchSize) {
        this.migrationBatchSize = migrationBatchSize;
    }

    /**
     * Builds the key encryptor from the configured master keys. Messages name ids and property names, never values,
     * and carry no cause that could.
     */
    KeyEncryptor keyEncryptor() {
        Map<String, byte[]> keys = new LinkedHashMap<>();
        try {
            for (int i = 0; i < masterKeys.size(); i++) {
                MasterKey key = masterKeys.get(i);
                String id = key.getId();
                if (id == null || id.isBlank()) {
                    throw new FieldEncryptionConfigurationException("openfle.master-keys[" + i + "].id is not set");
                }
                if (keys.containsKey(id)) {
                    throw new FieldEncryptionConfigurationException(
                            "Master key id " + id + " appears more than once in openfle.master-keys");
                }
                keys.put(id, decode(id, key.value()));
            }
            if (keys.isEmpty()) {
                throw new FieldEncryptionConfigurationException("openfle.master-keys is empty");
            }
            return new LocalKeyEncryptor(keys, activeId(keys));
        } finally {
            keys.values().forEach(bytes -> Arrays.fill(bytes, (byte) 0));
        }
    }

    private String activeId(Map<String, byte[]> keys) {
        if (activeMasterKey == null || activeMasterKey.isBlank()) {
            if (keys.size() > 1) {
                throw new FieldEncryptionConfigurationException("Set openfle.active-master-key to one of "
                        + String.join(", ", keys.keySet()) + "; it may only be left out with a single master key");
            }
            return keys.keySet().iterator().next();
        }
        if (!keys.containsKey(activeMasterKey)) {
            throw new FieldEncryptionConfigurationException("openfle.active-master-key is " + activeMasterKey
                    + ", which is not in openfle.master-keys (" + String.join(", ", keys.keySet()) + ")");
        }
        return activeMasterKey;
    }

    private static byte[] decode(String id, String value) {
        if (value == null || value.isBlank()) {
            throw new FieldEncryptionConfigurationException("Master key " + id + " has no value");
        }
        if (value.strip().startsWith("${")) {
            throw new FieldEncryptionConfigurationException("Master key " + id
                    + " is a placeholder that nothing resolved; is the environment variable or secret set?");
        }
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(value.strip());
        } catch (IllegalArgumentException e) {
            // The decoder's message quotes the offending character, so it is dropped.
            throw new FieldEncryptionConfigurationException("Master key " + id + " is not valid standard Base64");
        }
        if (bytes.length != KEY_BYTES) {
            int length = bytes.length;
            Arrays.fill(bytes, (byte) 0);
            throw new FieldEncryptionConfigurationException("Master key " + id + " must be exactly " + KEY_BYTES
                    + " bytes after Base64 decoding, not " + length);
        }
        return bytes;
    }

    @Override
    public String toString() {
        return "OpenFleProperties[masterKeys=" + masterKeys.stream().map(MasterKey::toString)
                .collect(Collectors.joining(", ", "[", "]")) + ", activeMasterKey=" + activeMasterKey
                + ", keyCollection=" + keyCollection + ", keyCacheTtl=" + keyCacheTtl + ", plaintextRead="
                + plaintextRead + ", migrateOnStartup=" + migrateOnStartup + ", rewrapOnStartup=" + rewrapOnStartup
                + ", migrationBatchSize=" + migrationBatchSize + "]";
    }

    /** One master key: an id and the key as standard Base64 of exactly 32 bytes. */
    public static class MasterKey {

        /** Id of the key, stored with every data key it wraps. */
        private String id;

        private String value;

        public String getId() {
            return id;
        }

        public void setId(String id) {
            this.id = id;
        }

        /**
         * Sets the key: standard Base64 of exactly 32 bytes. Spaces and line breaks at either end are ignored. There
         * is deliberately no getter.
         *
         * @param value the key
         */
        public void setValue(String value) {
            this.value = value;
        }

        String value() {
            return value;
        }

        @Override
        public String toString() {
            return "MasterKey[id=" + id + ", value=" + (value == null ? "not set" : "hidden") + "]";
        }
    }
}
