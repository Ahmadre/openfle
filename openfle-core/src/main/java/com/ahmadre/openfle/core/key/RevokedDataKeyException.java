/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import com.ahmadre.openfle.core.FieldEncryptionException;
import java.util.UUID;

/**
 * A value names a data key that the configuration revokes. OpenFLE neither encrypts nor decrypts with a revoked key,
 * whatever the key store says about it. The message names the id, so that the affected values can be found.
 */
public class RevokedDataKeyException extends FieldEncryptionException {

    private static final long serialVersionUID = 1L;

    private final UUID id;

    /**
     * Creates the exception.
     *
     * @param id the revoked data key
     */
    public RevokedDataKeyException(UUID id) {
        super("Data key " + id + " is revoked by the configuration; it is neither used nor read");
        this.id = id;
    }

    /** @return the revoked data key */
    public UUID id() {
        return id;
    }
}
