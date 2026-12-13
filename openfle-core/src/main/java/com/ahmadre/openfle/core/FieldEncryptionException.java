/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core;

/**
 * Root of all exceptions thrown by OpenFLE. Unchecked.
 *
 * <p>Messages never contain plaintext, ciphertext, keys or nonces.
 */
public class FieldEncryptionException extends RuntimeException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates an exception with a message.
     *
     * @param message what went wrong, without any secret material
     */
    public FieldEncryptionException(String message) {
        super(message);
    }

    /**
     * Creates an exception with a message and a cause.
     *
     * @param message what went wrong, without any secret material
     * @param cause the underlying exception
     */
    public FieldEncryptionException(String message, Throwable cause) {
        super(message, cause);
    }
}
