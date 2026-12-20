/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import com.ahmadre.openfle.core.FieldEncryptionException;

/**
 * A write would have stored something other than an OpenFLE value at the path of an encrypted field. Nothing was
 * sent to MongoDB. The message names the collection, the path and the field, never the value.
 */
public class UnencryptedWriteException extends FieldEncryptionException {

    private static final long serialVersionUID = 1L;

    /**
     * Creates the exception.
     *
     * @param collection the collection written to
     * @param location the encrypted field the write would have stored an unencrypted value in
     */
    public UnencryptedWriteException(String collection, EncryptedFieldLocation location) {
        super("Refused a write to " + collection + ": the value at " + location.path() + " (encrypted field "
                + location.context().name() + ") is not encrypted by OpenFLE. Write it through Spring Data with an"
                + " entity, or encrypt it with the FieldEncryptor bean; to remove it, use $unset.");
    }

    /**
     * Creates the exception for a bulk write of the client, whose models do not show what they write.
     *
     * @param location an encrypted field the write could reach
     */
    UnencryptedWriteException(EncryptedFieldLocation location) {
        super("Refused a bulk write of the client: OpenFLE cannot see what its models write, and " + location.path()
                + " in " + location.collection() + " is encrypted. Write through Spring Data, or with the bulkWrite"
                + " of each collection.");
    }
}
