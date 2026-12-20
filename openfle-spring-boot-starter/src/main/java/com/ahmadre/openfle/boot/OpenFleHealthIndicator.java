/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import com.ahmadre.openfle.core.FieldContext;
import com.ahmadre.openfle.core.FieldEncryptor;
import com.ahmadre.openfle.core.key.AlteredFieldModeException;
import com.ahmadre.openfle.core.key.DataKeyStore;
import com.ahmadre.openfle.core.key.FieldModeStore;
import com.ahmadre.openfle.core.key.FieldModeStore.FieldState;
import com.ahmadre.openfle.core.key.FieldModeStore.Phase;
import com.ahmadre.openfle.core.key.KeyEncryptor;
import com.ahmadre.openfle.core.key.StoredDataKey;
import com.ahmadre.openfle.core.key.UnsealedFieldModeException;
import com.ahmadre.openfle.mongodb.EncryptedFieldLocation;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;

/**
 * Reports the active master key id, the number of data keys under each master key and the number of data keys that
 * only decrypt. A master key whose count reaches zero can be removed from the configuration. With a register of field
 * modes it also reports, per encrypted field, its phase, whether it can be searched now and whether this application
 * configures it differently from the register, and per key scope whether its data key is being replaced. No key
 * values and no field values.
 */
public class OpenFleHealthIndicator extends AbstractHealthIndicator {

    private final DataKeyStore store;
    private final Supplier<KeyEncryptor> keyEncryptor;
    private final Supplier<FieldModeStore> modeStore;
    private final Supplier<FieldEncryptor> encryptor;
    private final Supplier<List<EncryptedFieldLocation>> locations;

    /**
     * @param store the data key store
     * @param keyEncryptor supplies the key encryptor, or {@code null} if none is configured
     */
    public OpenFleHealthIndicator(DataKeyStore store, Supplier<KeyEncryptor> keyEncryptor) {
        this(store, keyEncryptor, () -> null, () -> null, List::of);
    }

    /**
     * @param store the data key store
     * @param keyEncryptor supplies the key encryptor, or {@code null} if none is configured
     * @param modeStore supplies the register of field modes, or {@code null} if there is none
     * @param encryptor supplies the field encryptor, or {@code null} if there is none
     * @param locations supplies the encrypted fields of this application
     */
    public OpenFleHealthIndicator(DataKeyStore store, Supplier<KeyEncryptor> keyEncryptor,
            Supplier<FieldModeStore> modeStore, Supplier<FieldEncryptor> encryptor,
            Supplier<List<EncryptedFieldLocation>> locations) {
        super("OpenFLE health check failed");
        this.store = Objects.requireNonNull(store, "store");
        this.keyEncryptor = Objects.requireNonNull(keyEncryptor, "keyEncryptor");
        this.modeStore = Objects.requireNonNull(modeStore, "modeStore");
        this.encryptor = Objects.requireNonNull(encryptor, "encryptor");
        this.locations = Objects.requireNonNull(locations, "locations");
    }

    @Override
    protected void doHealthCheck(Health.Builder builder) {
        KeyEncryptor master = keyEncryptor.get();
        List<StoredDataKey> keys = store.findAll();
        Map<String, Long> byMasterKey = keys.stream()
                .collect(Collectors.groupingBy(StoredDataKey::masterKeyId, TreeMap::new, Collectors.counting()));
        long decryptOnly = keys.stream().filter(key -> key.state() == StoredDataKey.State.DECRYPT_ONLY).count();
        builder.up()
                .withDetail("activeMasterKey", master == null ? "none" : master.activeId())
                .withDetail("dataKeysByMasterKey", byMasterKey)
                .withDetail("decryptOnlyDataKeys", decryptOnly);
        FieldModeStore register = modeStore.get();
        if (register == null) {
            return;
        }
        Map<String, Boolean> keyChange = keys.stream()
                .collect(Collectors.groupingBy(StoredDataKey::scope, TreeMap::new, Collectors.counting()))
                .entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue() > 1, (a, b) -> a, TreeMap::new));
        builder.withDetail("fields", fields(register)).withDetail("keyChange", keyChange);
    }

    private Map<String, Map<String, Object>> fields(FieldModeStore register) {
        FieldEncryptor fieldEncryptor = encryptor.get();
        Map<String, Map<String, Object>> fields = new TreeMap<>();
        for (EncryptedFieldLocation location : locations.get()) {
            FieldContext context = location.context();
            Optional<FieldState> state;
            String untrusted = null;
            try {
                state = register.find(context.name(), context.keyScope());
            } catch (AlteredFieldModeException e) {
                state = Optional.empty();
                untrusted = "ALTERED";
            } catch (UnsealedFieldModeException e) {
                state = Optional.of(e.state());
                untrusted = "UNSEALED";
            }
            boolean differs = state.isPresent() && context.queryable() != state.get().deterministic();
            Map<String, Object> previous = fields.get(context.name());
            if (previous != null) {
                if (differs) {
                    previous.put("configuredDiffers", true);
                }
                continue;
            }
            boolean searchable = state.isPresent() && state.get().phase() == Phase.QUERYABLE && context.queryable()
                    && fieldEncryptor != null && fieldEncryptor.isSearchable(context);
            Map<String, Object> details = new TreeMap<>();
            details.put("phase", "ALTERED".equals(untrusted) ? untrusted
                    : state.map(s -> s.phase().name()).orElse("UNREGISTERED"));
            if (untrusted != null) {
                details.put("registerEntry", untrusted);
            }
            details.put("searchable", searchable);
            details.put("configuredDiffers", differs);
            fields.put(context.name(), details);
        }
        return fields;
    }
}
