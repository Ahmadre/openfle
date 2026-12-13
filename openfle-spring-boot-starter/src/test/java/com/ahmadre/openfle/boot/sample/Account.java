/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot.sample;

import com.ahmadre.openfle.mongodb.EncryptedField;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** A document with one encrypted field. */
@Document("accounts")
public class Account {

    @Id
    public String id;

    @EncryptedField("account.secret")
    public String secret;
}
