/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb.support;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import java.util.UUID;
import org.springframework.data.mongodb.MongoDatabaseFactory;
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory;
import org.testcontainers.mongodb.MongoDBContainer;

/** One MongoDB 8.0 container for every test of the module, started on first use and stopped with the JVM. */
public final class MongoContainer {

    private static final MongoDBContainer CONTAINER = new MongoDBContainer("mongo:8.0");
    private static MongoClient client;

    private MongoContainer() {
    }

    /** @return the connection string of the shared container */
    public static synchronized String connectionString() {
        if (!CONTAINER.isRunning()) {
            CONTAINER.start();
        }
        return CONTAINER.getConnectionString();
    }

    /** @return a client on the shared container, kept for the whole run */
    public static synchronized MongoClient client() {
        if (client == null) {
            client = MongoClients.create(connectionString());
        }
        return client;
    }

    /** @return a factory on a database of its own, so tests do not see each other's data */
    public static MongoDatabaseFactory freshDatabase() {
        return new SimpleMongoClientDatabaseFactory(client(), "t" + UUID.randomUUID().toString().replace("-", ""));
    }
}
