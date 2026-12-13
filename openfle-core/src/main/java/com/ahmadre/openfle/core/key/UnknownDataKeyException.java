/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import com.ahmadre.openfle.core.FieldEncryptionException;
import java.util.UUID;

/**
 * No data key with this id is in the key store, for example because it was deleted on purpose. The message names
 * the id, so that the affected values can be found.
 */
public class UnknownDataKeyException extends FieldEncryptionException {

    private static final long serialVersionUID = 1L;

    private final UUID id;

    /**
     * Creates the exception.
     *
     * @param id the missing data key
     */
    public UnknownDataKeyException(UUID id) {
        super("Unknown data key: " + id);
        this.id = id;
    }

    /** @return the missing data key */
    public UUID id() {
        return id;
    }
}
