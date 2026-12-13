/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb.sample;

import com.ahmadre.openfle.mongodb.EncryptedField;
import org.springframework.data.annotation.Id;

/** Projection on accounts that reads the encrypted secret under the same name. */
public class AccountSummary {

    @Id
    private String id;

    @EncryptedField("account.secret")
    private String secret;

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getSecret() {
        return secret;
    }

    public void setSecret(String secret) {
        this.secret = secret;
    }
}
