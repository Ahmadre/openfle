/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot.querysample.after;

import com.ahmadre.openfle.mongodb.EncryptedField;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** Test entity with the e-mail queryable. */
@Document("contacts")
public class Contact {

    @Id
    public String id;

    @EncryptedField(value = "contact.email", queryable = true)
    public String email;

    public Contact() {
    }

    public Contact(String id, String email) {
        this.id = id;
        this.email = email;
    }
}
