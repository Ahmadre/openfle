/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb.support;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** Points Boot at the shared container, one database per test class. */
public abstract class MongoIntegrationTest {

    @DynamicPropertySource
    static void mongo(DynamicPropertyRegistry registry) {
        registry.add("spring.mongodb.uri", () -> MongoContainer.connectionString() + "/it_" + Long.toHexString(System.nanoTime()));
        registry.add("spring.data.mongodb.representation.big-decimal", () -> "decimal128");
    }
}
