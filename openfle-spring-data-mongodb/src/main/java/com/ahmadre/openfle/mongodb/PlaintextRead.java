/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

/** What reading a plaintext value from an encrypted field does. */
public enum PlaintextRead {
    /** Plaintext fails with {@link PlaintextRejectedException}. The default. */
    REJECT,
    /** Plaintext is returned as it is, for the time of a migration. */
    ACCEPT
}
