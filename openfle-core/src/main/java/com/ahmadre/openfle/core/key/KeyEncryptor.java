/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import java.util.Set;

/**
 * Wraps and unwraps data keys with a master key. The master key never encrypts field values.
 *
 * <p>Implementations for a key management service must keep the master key inside that service and must wrap
 * either symmetrically with a 256-bit key (for example an AES-256 key held by the service) or with ML-KEM, hybrid
 * if need be. Wrapping with RSA-OAEP or ECIES is not allowed: a quantum computer would later open every data key
 * recorded today.
 */
public interface KeyEncryptor {

    /** @return the id of the master key that {@link #wrap} uses */
    String activeId();

    /** @return the ids of every master key that {@link #unwrap} accepts */
    Set<String> knownIds();

    /**
     * Wraps a data key with the active master key.
     *
     * @param dataKey 32 bytes
     * @param aad associated data that unwrapping must repeat
     * @return the wrapped key
     */
    byte[] wrap(byte[] dataKey, byte[] aad);

    /**
     * Unwraps a data key.
     *
     * @param masterKeyId the master key the data key was wrapped with
     * @param wrapped the output of {@link #wrap}
     * @param aad the associated data used to wrap
     * @return the 32-byte data key
     * @throws UnknownMasterKeyException if the master key is not known
     * @throws com.ahmadre.openfle.core.AuthenticationFailedException if the wrapped key or the data does not match
     */
    byte[] unwrap(String masterKeyId, byte[] wrapped, byte[] aad);

    /**
     * Tells whether a wrapped data key is under the newest version of its master key. A key management service that
     * rotates a master key by adding versions answers {@code false} for keys wrapped under an older version, so that
     * {@link DataKeys#rewrapAll()} wraps them again. Must not call the service for every key; the answer may be
     * cached.
     *
     * @param masterKeyId the master key the data key was wrapped with
     * @param wrapped the output of {@link #wrap}
     * @return {@code true} unless the wrapping should be renewed; {@code true} by default
     */
    default boolean isCurrent(String masterKeyId, byte[] wrapped) {
        return true;
    }
}
