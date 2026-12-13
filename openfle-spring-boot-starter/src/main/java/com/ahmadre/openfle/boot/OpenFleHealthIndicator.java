/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import com.ahmadre.openfle.core.key.DataKeyStore;
import com.ahmadre.openfle.core.key.KeyEncryptor;
import com.ahmadre.openfle.core.key.StoredDataKey;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;
import java.util.function.Supplier;
import java.util.stream.Collectors;
import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;

/**
 * Reports the active master key id, the number of data keys under each master key and the number of data keys that
 * only decrypt. A master key whose count reaches zero can be removed from the configuration. No key values.
 */
public class OpenFleHealthIndicator extends AbstractHealthIndicator {

    private final DataKeyStore store;
    private final Supplier<KeyEncryptor> keyEncryptor;

    /**
     * @param store the data key store
     * @param keyEncryptor supplies the key encryptor, or {@code null} if none is configured
     */
    public OpenFleHealthIndicator(DataKeyStore store, Supplier<KeyEncryptor> keyEncryptor) {
        super("OpenFLE health check failed");
        this.store = Objects.requireNonNull(store, "store");
        this.keyEncryptor = Objects.requireNonNull(keyEncryptor, "keyEncryptor");
    }

    @Override
    protected void doHealthCheck(Health.Builder builder) {
        KeyEncryptor encryptor = keyEncryptor.get();
        List<StoredDataKey> keys = store.findAll();
        Map<String, Long> byMasterKey = keys.stream()
                .collect(Collectors.groupingBy(StoredDataKey::masterKeyId, TreeMap::new, Collectors.counting()));
        long decryptOnly = keys.stream().filter(key -> key.state() == StoredDataKey.State.DECRYPT_ONLY).count();
        builder.up()
                .withDetail("activeMasterKey", encryptor == null ? "none" : encryptor.activeId())
                .withDetail("dataKeysByMasterKey", byMasterKey)
                .withDetail("decryptOnlyDataKeys", decryptOnly);
    }
}
