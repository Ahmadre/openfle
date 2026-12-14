/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core;

/**
 * A queryable field cannot be searched now: it is not confirmed that every stored value of it is in the searchable
 * form under the active data key and in every place this application knows. A search now could miss documents, so
 * none is made. The message names the field, never a value.
 */
public class QueryableFieldNotReadyException extends FieldEncryptionException {

    private static final long serialVersionUID = 1L;

    /**
     * @param fieldName the field
     */
    public QueryableFieldNotReadyException(String fieldName) {
        super("Field " + fieldName + " cannot be searched now: not every stored value is confirmed in the searchable"
                + " form under the active data key. Run the migration until it reports no failed and no skipped"
                + " values for the field");
    }
}
