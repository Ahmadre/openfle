/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.sample;

import com.ahmadre.openfle.mongodb.EncryptedField;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/**
 * A customer. The name stays readable in the database, the e-mail address is encrypted.
 *
 * @param id the id
 * @param name the name
 * @param email the e-mail address
 */
@Document("customers")
public record Customer(@Id String id, String name, @EncryptedField("customer.email") String email) {
}
