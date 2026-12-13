/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.mongodb.sample.Account;
import com.ahmadre.openfle.mongodb.support.MongoIntegrationTest;
import com.ahmadre.openfle.mongodb.support.NotWiredApplication;
import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;

@SpringBootTest(classes = NotWiredApplication.class)
class NotWiredIntegrationTest extends MongoIntegrationTest {

    @Autowired
    MongoTemplate template;

    @Test
    void save_withoutTheLibraryWiredIn_fails_andWritesNothing() {
        assertThatThrownBy(() -> template.save(new Account("a9", "s3cret-value"))).isInstanceOf(RuntimeException.class)
                .hasStackTraceContaining("EncryptedFieldConverter");

        assertThat(rawAccounts().countDocuments()).isZero();
    }

    private MongoCollection<Document> rawAccounts() {
        return template.getDb().getCollection("accounts");
    }
}
