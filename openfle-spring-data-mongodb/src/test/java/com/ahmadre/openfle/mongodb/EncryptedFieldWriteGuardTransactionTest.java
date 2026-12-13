/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static com.mongodb.client.model.Filters.eq;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.mongodb.sample.Account;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import com.mongodb.client.MongoCollection;
import org.bson.Document;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.MongoTransactionManager;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory;
import org.springframework.data.mongodb.core.query.BasicQuery;
import org.springframework.data.mongodb.core.query.BasicUpdate;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.mongodb.MongoDBContainer;

/** Transactions need a replica set, so this test has a container of its own. */
class EncryptedFieldWriteGuardTransactionTest {

    private static final MongoDBContainer REPLICA_SET = new MongoDBContainer("mongo:8.0").withReplicaSet();
    private static MongoClient client;

    @BeforeAll
    static void start() {
        REPLICA_SET.start();
        client = MongoClients.create(REPLICA_SET.getReplicaSetUrl());
    }

    @AfterAll
    static void stop() {
        client.close();
        REPLICA_SET.stop();
    }

    @Test
    void writesThroughSpringData_inATransaction_stayInTheTransaction() {
        MongoClient guarded = new EncryptedFieldWriteGuard(
                () -> new EncryptedFieldScanner().scan(EncryptedFieldScannerTest.context(Account.class))).guard(client);
        MongoDatabaseFactory factory = new SimpleMongoClientDatabaseFactory(guarded, "guard_tx");
        MongoTemplate template = new MongoTemplate(factory);
        TransactionTemplate transaction = new TransactionTemplate(new MongoTransactionManager(factory));
        MongoCollection<Document> accounts = client.getDatabase("guard_tx").getCollection("accounts");
        accounts.insertOne(new Document("_id", "a").append("name", "n"));

        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> {
            template.insert(new Document("_id", "t").append("name", "n"), "accounts");
            template.updateFirst(new BasicQuery("{'_id': 'a'}"), new BasicUpdate("{'$set': {'name': 'changed'}}"),
                    "accounts");
            throw new IllegalStateException("roll back");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(accounts.countDocuments(eq("_id", "t"))).isZero();
        assertThat(accounts.find(eq("_id", "a")).first().getString("name")).isEqualTo("n");
        assertThatThrownBy(() -> transaction.executeWithoutResult(status -> template.updateFirst(
                new BasicQuery("{'_id': 'a'}"), new BasicUpdate("{'$set': {'secret': 'plain'}}"), "accounts")))
                .isInstanceOf(UnencryptedWriteException.class);
    }
}
