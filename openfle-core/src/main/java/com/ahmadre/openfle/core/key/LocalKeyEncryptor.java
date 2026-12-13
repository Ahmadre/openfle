/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import com.ahmadre.openfle.core.AuthenticationFailedException;
import com.ahmadre.openfle.core.crypto.Xaes256Gcm;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Wraps data keys with XAES-256-GCM under master keys held in memory. A wrapped key is nonce (24) followed by the
 * encrypted key (32) and the tag (16), 72 bytes in all.
 */
public final class LocalKeyEncryptor implements KeyEncryptor {

    /** Length of a wrapped data key. */
    public static final int WRAPPED_BYTES = Xaes256Gcm.NONCE_BYTES + Xaes256Gcm.KEY_BYTES + Xaes256Gcm.TAG_BYTES;

    private static final SecureRandom RANDOM = new SecureRandom();

    private final Map<String, Xaes256Gcm> ciphers;
    private final String activeId;

    /**
     * Creates the encryptor.
     *
     * @param masterKeys master keys of exactly 32 bytes each, by id; the bytes are not kept
     * @param activeId the id used for wrapping
     * @throws IllegalArgumentException if there is no key, a key is not 32 bytes long or the active id is unknown
     */
    public LocalKeyEncryptor(Map<String, byte[]> masterKeys, String activeId) {
        Objects.requireNonNull(masterKeys, "masterKeys");
        Objects.requireNonNull(activeId, "activeId");
        if (masterKeys.isEmpty()) {
            throw new IllegalArgumentException("No master key configured");
        }
        var built = new HashMap<String, Xaes256Gcm>();
        masterKeys.forEach((id, key) -> {
            if (id == null || id.isBlank()) {
                throw new IllegalArgumentException("Master key id must not be blank");
            }
            if (key == null || key.length != Xaes256Gcm.KEY_BYTES) {
                throw new IllegalArgumentException(
                        "Master key " + id + " must be exactly " + Xaes256Gcm.KEY_BYTES + " bytes");
            }
            built.put(id, new Xaes256Gcm(key));
        });
        if (!built.containsKey(activeId)) {
            throw new IllegalArgumentException("Active master key id " + activeId + " is not configured");
        }
        this.ciphers = Map.copyOf(built);
        this.activeId = activeId;
    }

    @Override
    public String activeId() {
        return activeId;
    }

    @Override
    public Set<String> knownIds() {
        return ciphers.keySet();
    }

    @Override
    public byte[] wrap(byte[] dataKey, byte[] aad) {
        if (dataKey == null || dataKey.length != Xaes256Gcm.KEY_BYTES) {
            throw new IllegalArgumentException("A data key must be exactly " + Xaes256Gcm.KEY_BYTES + " bytes");
        }
        byte[] nonce = new byte[Xaes256Gcm.NONCE_BYTES];
        RANDOM.nextBytes(nonce);
        byte[] sealed = ciphers.get(activeId).seal(nonce, dataKey, aad);
        byte[] out = new byte[WRAPPED_BYTES];
        System.arraycopy(nonce, 0, out, 0, nonce.length);
        System.arraycopy(sealed, 0, out, nonce.length, sealed.length);
        return out;
    }

    @Override
    public byte[] unwrap(String masterKeyId, byte[] wrapped, byte[] aad) {
        Xaes256Gcm cipher = ciphers.get(masterKeyId);
        if (cipher == null) {
            throw new UnknownMasterKeyException(masterKeyId);
        }
        if (wrapped == null || wrapped.length != WRAPPED_BYTES) {
            throw new AuthenticationFailedException();
        }
        byte[] nonce = Arrays.copyOfRange(wrapped, 0, Xaes256Gcm.NONCE_BYTES);
        byte[] sealed = Arrays.copyOfRange(wrapped, Xaes256Gcm.NONCE_BYTES, wrapped.length);
        return cipher.open(nonce, sealed, aad);
    }
}
