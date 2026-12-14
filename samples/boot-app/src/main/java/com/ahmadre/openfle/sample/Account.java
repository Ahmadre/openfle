/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.sample;

import com.ahmadre.openfle.mongodb.EncryptedField;
import java.util.Locale;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** An account whose e-mail address is encrypted and can be searched for. */
@Document("accounts")
public record Account(@Id String id, @EncryptedField(value = "account.email", queryable = true) String email,
        String plan) {

    /** One spelling for storing and searching: the search compares bytes. */
    public static String normalize(String email) {
        return email.strip().toLowerCase(Locale.ROOT);
    }
}
