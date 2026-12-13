/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.sample;

import org.springframework.data.mongodb.repository.MongoRepository;

/** Customers by id. */
public interface CustomerRepository extends MongoRepository<Customer, String> {
}
