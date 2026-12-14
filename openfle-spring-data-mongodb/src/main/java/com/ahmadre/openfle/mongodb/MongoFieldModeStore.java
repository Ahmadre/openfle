/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.in;
import static com.mongodb.client.model.Filters.ne;

import com.ahmadre.openfle.core.key.FieldModeStore;
import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Updates;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.bson.Document;
import org.bson.conversions.Bson;
import org.springframework.data.mongodb.MongoDatabaseFactory;

/**
 * The register of field modes in a MongoDB collection, shared by every instance of every application that uses the
 * database. One document per field and key scope:
 * {@code {_id: "<keyScope>/<field>", field, keyScope, phase, since, fresh, confirmedKey, places, confirmedAt}},
 * with the confirmed key as text. Every change is one atomic update of that document. Thread-safe.
 */
public final class MongoFieldModeStore implements FieldModeStore {

    private static final String ID = "_id";
    private static final String FIELD = "field";
    private static final String KEY_SCOPE = "keyScope";
    private static final String PHASE = "phase";
    private static final String SINCE = "since";
    private static final String FRESH = "fresh";
    private static final String CONFIRMED_KEY = "confirmedKey";
    private static final String PLACES = "places";
    private static final String CONFIRMED_AT = "confirmedAt";
    private static final List<String> CONFIRMABLE = List.of(Phase.TO_QUERYABLE.name(), Phase.QUERYABLE.name());

    private final MongoDatabaseFactory databaseFactory;
    private final String collectionName;

    /**
     * Creates the store. Nothing touches the database before the first call.
     *
     * @param databaseFactory the database to use
     * @param collectionName the collection for the register, for example {@code openfle_fields}
     */
    public MongoFieldModeStore(MongoDatabaseFactory databaseFactory, String collectionName) {
        this.databaseFactory = Objects.requireNonNull(databaseFactory, "databaseFactory");
        this.collectionName = Objects.requireNonNull(collectionName, "collectionName");
        if (collectionName.isBlank()) {
            throw new IllegalArgumentException("collectionName must not be blank");
        }
    }

    @Override
    public Optional<FieldState> find(String fieldName, String keyScope) {
        return Optional.ofNullable(collection().find(eq(ID, id(fieldName, keyScope))).first())
                .map(MongoFieldModeStore::fromDocument);
    }

    @Override
    public FieldState register(String fieldName, String keyScope, boolean queryable, Instant now) {
        Objects.requireNonNull(now, "now");
        String id = id(fieldName, keyScope);
        Phase phase = queryable ? Phase.TO_QUERYABLE : Phase.RANDOM;
        try {
            collection().insertOne(new Document(ID, id)
                    .append(FIELD, fieldName)
                    .append(KEY_SCOPE, keyScope)
                    .append(PHASE, phase.name())
                    .append(SINCE, Date.from(now))
                    .append(FRESH, queryable)
                    .append(CONFIRMED_KEY, null)
                    .append(PLACES, List.of())
                    .append(CONFIRMED_AT, null));
        } catch (MongoWriteException e) {
            if (ErrorCategory.fromErrorCode(e.getError().getCode()) != ErrorCategory.DUPLICATE_KEY) {
                throw e;
            }
        }
        return find(fieldName, keyScope).orElseThrow(
                () -> new IllegalStateException("Field " + fieldName + " is not in the register after registering"));
    }

    @Override
    public boolean move(String fieldName, String keyScope, Phase from, Phase to, Instant now) {
        Objects.requireNonNull(from, "from");
        Objects.requireNonNull(to, "to");
        Objects.requireNonNull(now, "now");
        List<Bson> changes = new ArrayList<>(List.of(
                Updates.set(PHASE, to.name()), Updates.set(SINCE, Date.from(now)), Updates.set(FRESH, false)));
        if (to == Phase.RANDOM) {
            changes.add(Updates.set(CONFIRMED_KEY, null));
            changes.add(Updates.set(PLACES, List.of()));
            changes.add(Updates.set(CONFIRMED_AT, null));
        }
        return collection().updateOne(and(eq(ID, id(fieldName, keyScope)), eq(PHASE, from.name())),
                Updates.combine(changes)).getMatchedCount() == 1;
    }

    /**
     * Adds the places when the key is already the confirmed one; otherwise replaces key and places, but only if the
     * key differs, so that two confirmations of the same key at once do not overwrite each other's places.
     */
    @Override
    public boolean confirm(String fieldName, String keyScope, UUID keyId, Set<String> places) {
        Objects.requireNonNull(keyId, "keyId");
        Objects.requireNonNull(places, "places");
        String key = keyId.toString();
        Date now = new Date();
        Bson confirmable = and(eq(ID, id(fieldName, keyScope)), in(PHASE, CONFIRMABLE));
        Bson add = Updates.combine(Updates.addEachToSet(PLACES, new ArrayList<>(places)),
                Updates.set(PHASE, Phase.QUERYABLE.name()), Updates.set(CONFIRMED_AT, now));
        if (collection().updateOne(and(confirmable, eq(CONFIRMED_KEY, key)), add).getMatchedCount() == 1) {
            return true;
        }
        Bson replace = Updates.combine(Updates.set(CONFIRMED_KEY, key),
                Updates.set(PLACES, new ArrayList<>(new TreeSet<>(places))),
                Updates.set(PHASE, Phase.QUERYABLE.name()), Updates.set(CONFIRMED_AT, now));
        if (collection().updateOne(and(confirmable, ne(CONFIRMED_KEY, key)), replace).getMatchedCount() == 1) {
            return true;
        }
        return collection().updateOne(and(confirmable, eq(CONFIRMED_KEY, key)), add).getMatchedCount() == 1;
    }

    private MongoCollection<Document> collection() {
        return databaseFactory.getMongoDatabase().getCollection(collectionName);
    }

    private static String id(String fieldName, String keyScope) {
        return Objects.requireNonNull(keyScope, "keyScope") + "/" + Objects.requireNonNull(fieldName, "fieldName");
    }

    private static FieldState fromDocument(Document document) {
        String key = document.getString(CONFIRMED_KEY);
        List<String> places = document.getList(PLACES, String.class, List.of());
        return new FieldState(Phase.valueOf(document.getString(PHASE)), document.getDate(SINCE).toInstant(),
                document.getBoolean(FRESH, false), key == null ? null : UUID.fromString(key), Set.copyOf(places));
    }
}
