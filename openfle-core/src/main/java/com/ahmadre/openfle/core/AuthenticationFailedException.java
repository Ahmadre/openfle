/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core;

/**
 * A ciphertext could not be authenticated: it was changed, or the key, nonce or associated data does not
 * match. Carries no cause, so that nothing about the failed check leaks.
 */
public class AuthenticationFailedException extends FieldEncryptionException {

    private static final long serialVersionUID = 1L;

    /** Creates the exception. */
    public AuthenticationFailedException() {
        super("Authentication failed");
    }
}
