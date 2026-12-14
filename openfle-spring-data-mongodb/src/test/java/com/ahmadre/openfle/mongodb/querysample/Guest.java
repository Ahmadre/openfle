/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb.querysample;

import com.ahmadre.openfle.mongodb.EncryptedField;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** A second collection with the same queryable field as {@link Member}, for joins. */
@Document("guests")
public class Guest {

    @Id
    public String id;

    @EncryptedField(value = "member.email", queryable = true)
    public String email;

    public Guest() {
    }

    public Guest(String id, String email) {
        this.id = id;
        this.email = email;
    }
}
