/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import com.ahmadre.openfle.core.FieldEncryptionException;

/** The field encryption is set up wrongly; thrown at startup, naming class and property where it can. */
public class FieldEncryptionConfigurationException extends FieldEncryptionException {

    private static final long serialVersionUID = 1L;

    /** @param message what is wrong and where */
    public FieldEncryptionConfigurationException(String message) {
        super(message);
    }

    /**
     * @param message what is wrong and where
     * @param cause the underlying failure
     */
    public FieldEncryptionConfigurationException(String message, Throwable cause) {
        super(message, cause);
    }
}
