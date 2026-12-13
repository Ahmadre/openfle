/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;

import com.ahmadre.openfle.core.key.DataKeyStore;
import com.ahmadre.openfle.core.key.StoredDataKey;
import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Updates;
import java.nio.ByteBuffer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.bson.BsonBinary;
import org.bson.BsonBinarySubType;
import org.bson.BsonDateTime;
import org.bson.BsonDocument;
import org.bson.BsonString;
import org.bson.conversions.Bson;
import org.springframework.data.mongodb.MongoDatabaseFactory;

/**
 * Keeps wrapped data keys in a MongoDB collection, one raw document per key.
 *
 * <p>It works on raw BSON through the driver, not through {@code MongoTemplate}, because the template itself depends
 * on the converters that need the keys. Key ids are written as binary subtype 4 whatever UUID setting the client
 * has. A unique partial index on {@code scope} for {@code state: "ACTIVE"} keeps at most one active key per scope;
 * it is created before the first insert. Times are stored with millisecond precision.
 */
public final class MongoDataKeyStore implements DataKeyStore {

    private static final String ID = "_id";
    private static final String SCOPE = "scope";
    private static final String STATE = "state";
    private static final String MASTER_KEY_ID = "masterKeyId";
    private static final String WRAPPED = "wrapped";
    private static final String CREATED_AT = "createdAt";
    private static final String REWRAPPED_AT = "rewrappedAt";
    private static final String ACTIVE_INDEX = "openfle_active_scope";

    private final MongoDatabaseFactory databaseFactory;
    private final String collectionName;
    private volatile boolean indexesEnsured;

    /**
     * Creates the store. Nothing touches the database before the first call.
     *
     * @param databaseFactory the database to use
     * @param collectionName the collection for the keys, for example {@code openfle_keys}
     */
    public MongoDataKeyStore(MongoDatabaseFactory databaseFactory, String collectionName) {
        this.databaseFactory = Objects.requireNonNull(databaseFactory, "databaseFactory");
        this.collectionName = Objects.requireNonNull(collectionName, "collectionName");
        if (collectionName.isBlank()) {
            throw new IllegalArgumentException("collectionName must not be blank");
        }
    }

    /** Creates the unique partial index on {@code scope} for active keys, if it does not exist yet. */
    public void ensureIndexes() {
        collection().createIndex(Indexes.ascending(SCOPE), new IndexOptions()
                .name(ACTIVE_INDEX)
                .unique(true)
                .partialFilterExpression(eq(STATE, StoredDataKey.State.ACTIVE.name())));
        indexesEnsured = true;
    }

    @Override
    public Optional<StoredDataKey> findById(UUID id) {
        return Optional.ofNullable(collection().find(byId(id)).first()).map(MongoDataKeyStore::fromDocument);
    }

    @Override
    public Optional<StoredDataKey> findActive(String scope) {
        Objects.requireNonNull(scope, "scope");
        return Optional.ofNullable(collection()
                        .find(and(eq(SCOPE, scope), eq(STATE, StoredDataKey.State.ACTIVE.name())))
                        .first())
                .map(MongoDataKeyStore::fromDocument);
    }

    @Override
    public List<StoredDataKey> findAll() {
        List<StoredDataKey> keys = new ArrayList<>();
        for (BsonDocument document : collection().find()) {
            keys.add(fromDocument(document));
        }
        return keys;
    }

    @Override
    public boolean insertActive(StoredDataKey key) {
        Objects.requireNonNull(key, "key");
        if (key.state() != StoredDataKey.State.ACTIVE) {
            throw new IllegalArgumentException("Only active keys can be inserted");
        }
        if (!indexesEnsured) {
            ensureIndexes();
        }
        try {
            collection().insertOne(toDocument(key));
            return true;
        } catch (MongoWriteException e) {
            if (ErrorCategory.fromErrorCode(e.getError().getCode()) == ErrorCategory.DUPLICATE_KEY) {
                return false;
            }
            throw e;
        }
    }

    @Override
    public boolean demote(UUID id) {
        return collection().updateOne(
                        and(byId(id), eq(STATE, StoredDataKey.State.ACTIVE.name())),
                        Updates.set(STATE, StoredDataKey.State.DECRYPT_ONLY.name()))
                .getModifiedCount() == 1;
    }

    @Override
    public boolean replaceWrapping(UUID id, byte[] expectedWrapped, String masterKeyId, byte[] wrapped, Instant at) {
        Objects.requireNonNull(expectedWrapped, "expectedWrapped");
        Objects.requireNonNull(masterKeyId, "masterKeyId");
        Objects.requireNonNull(wrapped, "wrapped");
        Objects.requireNonNull(at, "at");
        return collection().updateOne(
                        and(byId(id), eq(WRAPPED, new BsonBinary(expectedWrapped))),
                        Updates.combine(
                                Updates.set(MASTER_KEY_ID, new BsonString(masterKeyId)),
                                Updates.set(WRAPPED, new BsonBinary(wrapped)),
                                Updates.set(REWRAPPED_AT, new BsonDateTime(at.toEpochMilli()))))
                .getModifiedCount() == 1;
    }

    @Override
    public boolean delete(UUID id) {
        return collection().deleteOne(and(byId(id), eq(STATE, StoredDataKey.State.DECRYPT_ONLY.name())))
                .getDeletedCount() == 1;
    }

    private MongoCollection<BsonDocument> collection() {
        return databaseFactory.getMongoDatabase().getCollection(collectionName, BsonDocument.class);
    }

    private static Bson byId(UUID id) {
        return eq(ID, uuid(Objects.requireNonNull(id, "id")));
    }

    private static BsonDocument toDocument(StoredDataKey key) {
        var document = new BsonDocument()
                .append(ID, uuid(key.id()))
                .append(SCOPE, new BsonString(key.scope()))
                .append(STATE, new BsonString(key.state().name()))
                .append(MASTER_KEY_ID, new BsonString(key.masterKeyId()))
                .append(WRAPPED, new BsonBinary(key.wrapped()))
                .append(CREATED_AT, new BsonDateTime(key.createdAt().toEpochMilli()));
        if (key.rewrappedAt() != null) {
            document.append(REWRAPPED_AT, new BsonDateTime(key.rewrappedAt().toEpochMilli()));
        }
        return document;
    }

    private static StoredDataKey fromDocument(BsonDocument document) {
        BsonBinary id = document.getBinary(ID);
        if (id.getType() != BsonBinarySubType.UUID_STANDARD.getValue() || id.getData().length != 16) {
            throw new IllegalStateException("Key document with an id that is not a UUID of subtype 4");
        }
        ByteBuffer idBytes = ByteBuffer.wrap(id.getData());
        Instant rewrappedAt = document.containsKey(REWRAPPED_AT)
                ? Instant.ofEpochMilli(document.getDateTime(REWRAPPED_AT).getValue())
                : null;
        return new StoredDataKey(
                new UUID(idBytes.getLong(), idBytes.getLong()),
                document.getString(SCOPE).getValue(),
                StoredDataKey.State.valueOf(document.getString(STATE).getValue()),
                document.getString(MASTER_KEY_ID).getValue(),
                document.getBinary(WRAPPED).getData(),
                Instant.ofEpochMilli(document.getDateTime(CREATED_AT).getValue()),
                rewrappedAt);
    }

    private static BsonBinary uuid(UUID id) {
        byte[] bytes = ByteBuffer.allocate(16)
                .putLong(id.getMostSignificantBits())
                .putLong(id.getLeastSignificantBits())
                .array();
        return new BsonBinary(BsonBinarySubType.UUID_STANDARD, bytes);
    }
}
