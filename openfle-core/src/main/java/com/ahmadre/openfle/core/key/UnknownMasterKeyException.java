/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import com.ahmadre.openfle.core.FieldEncryptionException;

/** A data key is wrapped under a master key that is not configured. The message names the master key id. */
public class UnknownMasterKeyException extends FieldEncryptionException {

    private static final long serialVersionUID = 1L;

    private final String masterKeyId;

    /**
     * Creates the exception.
     *
     * @param masterKeyId the id that is not configured
     */
    public UnknownMasterKeyException(String masterKeyId) {
        super("Unknown master key id: " + masterKeyId);
        this.masterKeyId = masterKeyId;
    }

    /** @return the id that is not configured */
    public String masterKeyId() {
        return masterKeyId;
    }
}
