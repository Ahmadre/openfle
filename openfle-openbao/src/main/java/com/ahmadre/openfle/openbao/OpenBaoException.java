/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.openbao;

import com.ahmadre.openfle.core.FieldEncryptionException;

/**
 * OpenBao could not be reached or refused a request. The message names the address, the path and the HTTP status;
 * it never holds a token, a secret id, a key or a value.
 */
public class OpenBaoException extends FieldEncryptionException {

    private static final long serialVersionUID = 1L;

    private final int status;

    /**
     * Creates the exception for an answer of OpenBao.
     *
     * @param message what went wrong
     * @param status the HTTP status
     */
    public OpenBaoException(String message, int status) {
        super(message);
        this.status = status;
    }

    /**
     * Creates the exception for a request that got no answer.
     *
     * @param message what went wrong
     * @param cause the I/O error
     */
    public OpenBaoException(String message, Throwable cause) {
        super(message, cause);
        this.status = 0;
    }

    /** @return the HTTP status of the answer, or 0 if there was none */
    public int status() {
        return status;
    }
}
