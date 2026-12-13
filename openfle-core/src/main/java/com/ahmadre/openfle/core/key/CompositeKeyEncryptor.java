/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Combines several key encryptors, for example a local master key and a key management service while moving from
 * one to the other. New data keys are wrapped by the encryptor whose active id is {@code activeId}; a data key is
 * unwrapped by the encryptor that knows its master key id. After {@link DataKeys#rewrapAll()} every data key is
 * under the active encryptor and the others can be removed.
 */
public final class CompositeKeyEncryptor implements KeyEncryptor {

    private final KeyEncryptor active;
    private final Map<String, KeyEncryptor> byId;

    /**
     * Creates the composite.
     *
     * @param encryptors the encryptors; no master key id may be known to two of them
     * @param activeId the active id of the encryptor that wraps new data keys
     * @throws IllegalArgumentException if the list is empty, an id is known twice or no encryptor wraps with
     *     {@code activeId}
     */
    public CompositeKeyEncryptor(List<KeyEncryptor> encryptors, String activeId) {
        Objects.requireNonNull(encryptors, "encryptors");
        Objects.requireNonNull(activeId, "activeId");
        if (encryptors.isEmpty()) {
            throw new IllegalArgumentException("At least one key encryptor is needed");
        }
        Map<String, KeyEncryptor> owners = new LinkedHashMap<>();
        KeyEncryptor wrapping = null;
        for (KeyEncryptor encryptor : encryptors) {
            Objects.requireNonNull(encryptor, "encryptor");
            for (String id : encryptor.knownIds()) {
                if (owners.putIfAbsent(id, encryptor) != null) {
                    throw new IllegalArgumentException("Master key id " + id + " is known to two key encryptors");
                }
            }
            if (encryptor.activeId().equals(activeId)) {
                wrapping = encryptor;
            }
        }
        if (wrapping == null) {
            throw new IllegalArgumentException("No key encryptor wraps with master key id " + activeId);
        }
        this.active = wrapping;
        this.byId = Map.copyOf(owners);
    }

    @Override
    public String activeId() {
        return active.activeId();
    }

    @Override
    public Set<String> knownIds() {
        return byId.keySet();
    }

    @Override
    public byte[] wrap(byte[] dataKey, byte[] aad) {
        return active.wrap(dataKey, aad);
    }

    @Override
    public byte[] unwrap(String masterKeyId, byte[] wrapped, byte[] aad) {
        KeyEncryptor owner = byId.get(masterKeyId);
        if (owner == null) {
            throw new UnknownMasterKeyException(masterKeyId);
        }
        return owner.unwrap(masterKeyId, wrapped, aad);
    }

    @Override
    public boolean isCurrent(String masterKeyId, byte[] wrapped) {
        KeyEncryptor owner = byId.get(masterKeyId);
        return owner == null || owner.isCurrent(masterKeyId, wrapped);
    }
}
