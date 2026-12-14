/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import com.ahmadre.openfle.core.key.CompositeKeyEncryptor;
import com.ahmadre.openfle.core.key.KeyEncryptor;
import com.ahmadre.openfle.core.key.LocalKeyEncryptor;
import com.ahmadre.openfle.mongodb.FieldEncryptionConfigurationException;
import com.ahmadre.openfle.mongodb.PlaintextRead;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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

    /** Collection that holds the register of field modes: which fields are written searchable. */
    private String fieldsCollection = "openfle_fields";

    /**
     * Whether the application completes the change of a field to searchable values by itself: it runs the migration
     * once every instance has seen the change. Only with migrate-on-startup.
     */
    private boolean completeModeChanges = true;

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

    /**
     * Data keys that are never used again, neither to encrypt nor to read, whatever the key collection says. For a
     * data key that was exposed: revoke it after the migration has moved its values to a new key.
     */
    private List<UUID> revokedDataKeys = new ArrayList<>();

    /**
     * Whether the application's {@code MongoClient} refuses writes that would put anything but an OpenFLE value or
     * {@code null} into an encrypted field.
     */
    private boolean writeGuard = true;

    /** OpenBao Transit as key service; used when {@code openfle.openbao.address} is set. */
    private final OpenBao openbao = new OpenBao();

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

    public String getFieldsCollection() {
        return fieldsCollection;
    }

    public void setFieldsCollection(String fieldsCollection) {
        this.fieldsCollection = fieldsCollection;
    }

    public boolean isCompleteModeChanges() {
        return completeModeChanges;
    }

    public void setCompleteModeChanges(boolean completeModeChanges) {
        this.completeModeChanges = completeModeChanges;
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

    public List<UUID> getRevokedDataKeys() {
        return revokedDataKeys;
    }

    public void setRevokedDataKeys(List<UUID> revokedDataKeys) {
        this.revokedDataKeys = revokedDataKeys;
    }

    public boolean isWriteGuard() {
        return writeGuard;
    }

    public void setWriteGuard(boolean writeGuard) {
        this.writeGuard = writeGuard;
    }

    public OpenBao getOpenbao() {
        return openbao;
    }

    /**
     * Builds the key encryptor from the configured master keys. Messages name ids and property names, never values,
     * and carry no cause that could.
     */
    KeyEncryptor keyEncryptor() {
        Map<String, byte[]> keys = decodedMasterKeys();
        try {
            if (keys.isEmpty()) {
                throw new FieldEncryptionConfigurationException("openfle.master-keys is empty");
            }
            return new LocalKeyEncryptor(keys, activeId(keys));
        } finally {
            keys.values().forEach(bytes -> Arrays.fill(bytes, (byte) 0));
        }
    }

    /**
     * Combines a key service with the configured master keys, if there are any. The key service is active unless
     * {@code openfle.active-master-key} names one of the master keys; that is how one moves to the service and,
     * if need be, back.
     */
    KeyEncryptor keyEncryptorWith(KeyEncryptor service) {
        String serviceId = service.activeId();
        boolean activeSet = activeMasterKey != null && !activeMasterKey.isBlank();
        Map<String, byte[]> keys = decodedMasterKeys();
        try {
            if (keys.isEmpty()) {
                if (activeSet && !activeMasterKey.equals(serviceId)) {
                    throw new FieldEncryptionConfigurationException("openfle.active-master-key is " + activeMasterKey
                            + ", but the only master key is the key service's " + serviceId);
                }
                return service;
            }
            String active = activeSet ? activeMasterKey : serviceId;
            if (!active.equals(serviceId) && !keys.containsKey(active)) {
                throw new FieldEncryptionConfigurationException("openfle.active-master-key is " + active
                        + ", which is neither in openfle.master-keys (" + String.join(", ", keys.keySet())
                        + ") nor the key service's " + serviceId);
            }
            if (keys.containsKey(serviceId)) {
                throw new FieldEncryptionConfigurationException("Master key id " + serviceId
                        + " is used both in openfle.master-keys and by the key service");
            }
            String localActive = keys.containsKey(active) ? active : keys.keySet().iterator().next();
            return new CompositeKeyEncryptor(List.of(new LocalKeyEncryptor(keys, localActive), service), active);
        } finally {
            keys.values().forEach(bytes -> Arrays.fill(bytes, (byte) 0));
        }
    }

    private Map<String, byte[]> decodedMasterKeys() {
        Map<String, byte[]> keys = new LinkedHashMap<>();
        boolean done = false;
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
            done = true;
            return keys;
        } finally {
            if (!done) {
                keys.values().forEach(bytes -> Arrays.fill(bytes, (byte) 0));
            }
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
                + ", keyCollection=" + keyCollection + ", fieldsCollection=" + fieldsCollection
                + ", completeModeChanges=" + completeModeChanges + ", keyCacheTtl=" + keyCacheTtl + ", plaintextRead="
                + plaintextRead + ", migrateOnStartup=" + migrateOnStartup + ", rewrapOnStartup=" + rewrapOnStartup
                + ", migrationBatchSize=" + migrationBatchSize + ", openbao=" + openbao + "]";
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

    /** OpenBao Transit as key service. */
    public static class OpenBao {

        /** Address of OpenBao, https (plain http only on localhost). Setting it turns OpenBao on. */
        private String address;

        /** PEM file with the CA certificates to trust instead of the JDK's. */
        private Path caCert;

        /** Where the Transit engine is mounted. */
        private String mount = "transit";

        /** Name of the Transit key that wraps the data keys. */
        private String key;

        /** Time limit for connecting to OpenBao and for each answer. */
        private Duration timeout = Duration.ofSeconds(5);

        /** How to sign in to OpenBao. */
        private final Auth auth = new Auth();

        public String getAddress() {
            return address;
        }

        public void setAddress(String address) {
            this.address = address;
        }

        public Path getCaCert() {
            return caCert;
        }

        public void setCaCert(Path caCert) {
            this.caCert = caCert;
        }

        public String getMount() {
            return mount;
        }

        public void setMount(String mount) {
            this.mount = mount;
        }

        public String getKey() {
            return key;
        }

        public void setKey(String key) {
            this.key = key;
        }

        public Duration getTimeout() {
            return timeout;
        }

        public void setTimeout(Duration timeout) {
            this.timeout = timeout;
        }

        public Auth getAuth() {
            return auth;
        }

        @Override
        public String toString() {
            return "OpenBao[address=" + address + ", caCert=" + caCert + ", mount=" + mount + ", key=" + key
                    + ", timeout=" + timeout + ", auth=" + auth + "]";
        }
    }

    /** How to sign in to OpenBao. Secrets are read from files, never set as values. */
    public static class Auth {

        /** The sign-in method. */
        private AuthMethod method;

        /** With method token: the file holding the token. */
        private Path tokenFile;

        /** With method approle: the role id. */
        private String roleId;

        /** With method approle: the file holding the secret id. */
        private Path secretIdFile;

        /** With method kubernetes: the OpenBao role bound to the service account. */
        private String role;

        /** With method kubernetes: the service account token. */
        private Path jwtFile = Path.of("/var/run/secrets/kubernetes.io/serviceaccount/token");

        /** Where the sign-in method is mounted; approle or kubernetes when not set. */
        private String mount;

        public AuthMethod getMethod() {
            return method;
        }

        public void setMethod(AuthMethod method) {
            this.method = method;
        }

        public Path getTokenFile() {
            return tokenFile;
        }

        public void setTokenFile(Path tokenFile) {
            this.tokenFile = tokenFile;
        }

        public String getRoleId() {
            return roleId;
        }

        public void setRoleId(String roleId) {
            this.roleId = roleId;
        }

        public Path getSecretIdFile() {
            return secretIdFile;
        }

        public void setSecretIdFile(Path secretIdFile) {
            this.secretIdFile = secretIdFile;
        }

        public String getRole() {
            return role;
        }

        public void setRole(String role) {
            this.role = role;
        }

        public Path getJwtFile() {
            return jwtFile;
        }

        public void setJwtFile(Path jwtFile) {
            this.jwtFile = jwtFile;
        }

        public String getMount() {
            return mount;
        }

        public void setMount(String mount) {
            this.mount = mount;
        }

        @Override
        public String toString() {
            return "Auth[method=" + method + ", tokenFile=" + tokenFile + ", roleId=" + roleId + ", secretIdFile="
                    + secretIdFile + ", role=" + role + ", jwtFile=" + jwtFile + ", mount=" + mount + "]";
        }
    }

    /** How OpenFLE signs in to OpenBao. */
    public enum AuthMethod {
        /** A token read from a file. */
        TOKEN,
        /** An AppRole with a secret id read from a file. */
        APPROLE,
        /** The pod's Kubernetes service account token. */
        KUBERNETES
    }
}
