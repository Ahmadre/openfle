/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoClients;
import java.util.UUID;
import org.testcontainers.mongodb.MongoDBContainer;

/** One MongoDB 8.0 container for every test of the module, started on first use and stopped with the JVM. */
final class MongoContainer {

    private static final MongoDBContainer CONTAINER = new MongoDBContainer("mongo:8.0");
    private static MongoClient client;

    private MongoContainer() {
    }

    /** @return a connection string to a database of its own, so tests do not see each other's data */
    static synchronized String freshUri() {
        if (!CONTAINER.isRunning()) {
            CONTAINER.start();
        }
        return CONTAINER.getReplicaSetUrl("t" + UUID.randomUUID().toString().replace("-", ""));
    }

    /** @return a client on the shared container, kept for the whole run */
    static synchronized MongoClient client() {
        if (client == null) {
            freshUri();
            client = MongoClients.create(CONTAINER.getConnectionString());
        }
        return client;
    }

    /** @return the database name in a connection string from {@link #freshUri()} */
    static String database(String uri) {
        return uri.substring(uri.lastIndexOf('/') + 1).replaceAll("\\?.*", "");
    }
}
