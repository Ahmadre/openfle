/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.exists;
import static com.mongodb.client.model.Filters.or;

import com.ahmadre.openfle.core.FieldContext;
import com.ahmadre.openfle.core.FieldEncryptionException;
import com.ahmadre.openfle.core.FieldEncryptor;
import com.ahmadre.openfle.core.LegacyValueReader;
import com.ahmadre.openfle.core.format.Envelope;
import com.mongodb.client.MongoCollection;
import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoCursor;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.Projections;
import com.mongodb.client.model.Sorts;
import com.mongodb.client.model.Updates;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.stream.Collectors;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;
import org.bson.BsonArray;
import org.bson.BsonBinary;
import org.bson.BsonBinarySubType;
import org.bson.BsonDocument;
import org.bson.BsonString;
import org.bson.BsonValue;
import org.bson.conversions.Bson;
import org.bson.types.Binary;
import org.springframework.data.mongodb.MongoDatabaseFactory;

/**
 * Brings stored values into their target state: plaintext encrypted, legacy values converted to format 1, values
 * of a data key that is no longer active encrypted again with the active key.
 *
 * <p>Plaintext is encrypted only while {@link PlaintextRead#ACCEPT} is in effect. With {@link PlaintextRead#REJECT}
 * a plaintext value is left as it is and counted as failed, just as reading it fails.
 *
 * <p>Works on raw documents, one cursor per collection sorted by {@code _id} and read in batches, with only the
 * top-level fields that hold encrypted fields. Each change is written with {@code $set} of the top-level field and
 * a filter on {@code _id} and the value read before; if someone wrote in between, the filter does not match and the
 * value counts as skipped. A run touches only values not yet in their target state, so it can be repeated at any
 * time and by several instances at once. It never changes a value it could not read. The log line holds only field
 * names and counts.
 *
 * <p>While the data key of queryable fields is being replaced, a run leaves their values under the old key and counts
 * them as skipped, until the time {@code beginQueryableRekey} returned ({@code settledAt});
 * {@code finishQueryableRekey} moves them.
 *
 * <p>For queryable fields a run first declares every field in the register of field modes, so that it works in the
 * mode the register names. A value whose write a unique index refuses, because another document holds the same value
 * in searchable form, stays as it is and counts as failed. A run without failed and without skipped values for a
 * field confirms its places as searchable. Values found not current in a place that was already confirmed count as
 * stray as well: they come from an instance that does not follow the register.
 */
public final class FieldMigrator {

    private static final Log LOG = LogFactory.getLog(FieldMigrator.class);
    private static final int ENCRYPTED = 0;
    private static final int CONVERTED = 1;
    private static final int REENCRYPTED = 2;
    private static final int SKIPPED = 3;
    private static final int FAILED = 4;
    private static final int REFUSED = 5;
    private static final int STRAY = 6;
    private static final int SLOTS = 7;

    private final MongoDatabaseFactory databaseFactory;
    private final Map<String, Map<String, List<EncryptedFieldLocation>>> byCollectionAndTop;
    private final List<String> fieldNames;
    private final List<EncryptedFieldLocation> locations;
    private final FieldEncryptor encryptor;
    private final List<LegacyValueReader> legacyReaders;
    private final int batchSize;
    private final PlaintextRead plaintextRead;
    private volatile BiConsumer<String, BsonValue> beforeWrite = (collection, id) -> {
    };

    /**
     * Creates a migrator that leaves plaintext alone, as with {@link PlaintextRead#REJECT}.
     *
     * @param databaseFactory the database
     * @param locations the encrypted fields, from {@link EncryptedFieldScanner}
     * @param encryptor the field encryptor
     * @param legacyReaders readers for values encrypted before OpenFLE
     * @param batchSize documents per batch read
     */
    public FieldMigrator(MongoDatabaseFactory databaseFactory, List<EncryptedFieldLocation> locations,
            FieldEncryptor encryptor, List<LegacyValueReader> legacyReaders, int batchSize) {
        this(databaseFactory, locations, encryptor, legacyReaders, batchSize, PlaintextRead.REJECT);
    }

    /**
     * @param databaseFactory the database
     * @param locations the encrypted fields, from {@link EncryptedFieldScanner}
     * @param encryptor the field encryptor
     * @param legacyReaders readers for values encrypted before OpenFLE
     * @param batchSize documents per batch read
     * @param plaintextRead what reading plaintext does; plaintext is encrypted only with
     *     {@link PlaintextRead#ACCEPT}
     */
    public FieldMigrator(MongoDatabaseFactory databaseFactory, List<EncryptedFieldLocation> locations,
            FieldEncryptor encryptor, List<LegacyValueReader> legacyReaders, int batchSize,
            PlaintextRead plaintextRead) {
        this.plaintextRead = Objects.requireNonNull(plaintextRead, "plaintextRead");
        this.databaseFactory = Objects.requireNonNull(databaseFactory, "databaseFactory");
        this.encryptor = Objects.requireNonNull(encryptor, "encryptor");
        this.legacyReaders = List.copyOf(legacyReaders);
        if (batchSize < 1) {
            throw new IllegalArgumentException("batchSize must be at least 1");
        }
        this.batchSize = batchSize;
        Map<String, Map<String, List<EncryptedFieldLocation>>> grouped = new TreeMap<>();
        for (EncryptedFieldLocation location : locations) {
            grouped.computeIfAbsent(location.collection(), c -> new TreeMap<>())
                    .computeIfAbsent(top(location), t -> new ArrayList<>())
                    .add(location);
        }
        this.byCollectionAndTop = grouped;
        this.fieldNames = locations.stream().map(l -> l.context().name()).distinct().sorted().toList();
        this.locations = List.copyOf(locations);
    }

    /** @return the encrypted fields this migrator works on */
    List<EncryptedFieldLocation> locations() {
        return locations;
    }

    /** Test hook, called before each write with collection and document id. */
    void beforeWrite(BiConsumer<String, BsonValue> hook) {
        this.beforeWrite = Objects.requireNonNull(hook, "hook");
    }

    /** @return what this run did */
    public MigrationReport run() {
        Instant startedAt = encryptor.modes().clock().instant();
        Map<String, long[]> counts = new TreeMap<>();
        fieldNames.forEach(name -> counts.put(name, new long[SLOTS]));
        Set<String> confirmedBefore = new TreeSet<>();
        for (EncryptedFieldLocation location : locations) {
            String place = FieldModeReconciler.place(location);
            encryptor.modes().declare(location.context(), Set.of(place));
            if (encryptor.isConfirmedAt(location.context(), place)) {
                confirmedBefore.add(place);
            }
        }
        Set<String> held = fieldsHeldByKeyChange();
        byCollectionAndTop.forEach((collection, byTop) -> migrate(collection, byTop, counts, confirmedBefore, held));
        var report = new MigrationReport(counts.entrySet().stream().collect(Collectors.toMap(Map.Entry::getKey,
                e -> new MigrationReport.Counts(e.getValue()[ENCRYPTED], e.getValue()[CONVERTED],
                        e.getValue()[REENCRYPTED], e.getValue()[SKIPPED], e.getValue()[FAILED],
                        e.getValue()[STRAY]))));
        LOG.info("OpenFLE migration: " + report);
        String stray = counts.entrySet().stream()
                .filter(e -> e.getValue()[STRAY] > 0)
                .map(e -> e.getKey() + "=" + e.getValue()[STRAY])
                .collect(Collectors.joining(", "));
        if (!stray.isEmpty()) {
            LOG.warn("OpenFLE migration: stray values in queryable fields that were confirmed as searchable: " + stray
                    + ". They were not in searchable form, so a search could miss them until now. Check that every"
                    + " instance writing these fields runs a version of OpenFLE that follows the register of field"
                    + " modes.");
        }
        confirmClean(counts, startedAt);
        String refused = counts.entrySet().stream()
                .filter(e -> e.getValue()[REFUSED] > 0)
                .map(e -> e.getKey() + "=" + e.getValue()[REFUSED])
                .collect(Collectors.joining(", "));
        if (!refused.isEmpty()) {
            LOG.warn("OpenFLE migration: encrypted fields hold plaintext that was not encrypted, because"
                    + " plaintext-read is reject (counted as failed): " + refused + ". Reading these values fails."
                    + " If they are left from before the migration, run it with plaintext-read=accept; otherwise"
                    + " check where they come from.");
        }
        return report;
    }

    /**
     * The queryable fields whose values a run leaves under the old key now, because their data key is being replaced
     * and the replacement has not settled yet. A run decides this once at its start; it counts their values that
     * are not current as skipped.
     *
     * @return the names of these fields
     */
    public Set<String> fieldsHeldByKeyChange() {
        Set<String> held = new TreeSet<>();
        Map<String, Boolean> byScope = new HashMap<>();
        for (EncryptedFieldLocation location : locations) {
            FieldContext context = location.context();
            if (byScope.computeIfAbsent(context.keyScope() + "/" + context.name(),
                    key -> !encryptor.mayMoveToActiveKey(context))) {
                held.add(context.name());
            }
        }
        return held;
    }

    private void confirmClean(Map<String, long[]> counts, Instant startedAt) {
        Set<String> done = new TreeSet<>();
        for (EncryptedFieldLocation location : locations) {
            long[] c = counts.get(location.context().name());
            if (location.context().queryable() && c[FAILED] == 0 && c[SKIPPED] == 0
                    && done.add(location.context().keyScope() + "/" + location.context().name())) {
                encryptor.confirmSearchable(location.context(), startedAt);
            }
        }
    }

    /** @return how many plaintext values the encrypted fields still hold */
    public long countPlaintext() {
        long[] count = {0};
        visitLeaves((location, value) -> {
            if (plaintext(value, location) != null && legacyReaderFor(value, location) == null) {
                count[0]++;
            }
        });
        return count[0];
    }

    /**
     * Counts the values in format 1 that carry a data key. Unlike the migration this looks at every collection of
     * the database and at every value at any depth, so it also finds values the encrypted fields do not lead to:
     * fields removed from the model, types below a type that contains itself, subtypes a field does not declare.
     * It reads the whole database.
     *
     * @param dataKeyId a data key
     * @return how many values in format 1 carry this key
     */
    public long countValuesUsingKey(UUID dataKeyId) {
        Objects.requireNonNull(dataKeyId, "dataKeyId");
        long[] count = {0};
        MongoDatabase database = databaseFactory.getMongoDatabase();
        for (String name : database.listCollections().filter(eq("type", "collection")).map(info -> info
                .getString("name")).into(new ArrayList<>())) {
            if (name.startsWith("system.")) {
                continue;
            }
            try (MongoCursor<BsonDocument> cursor = database.getCollection(name, BsonDocument.class).find()
                    .batchSize(batchSize).cursor()) {
                while (cursor.hasNext()) {
                    visitAll(cursor.next(), value -> {
                        if (carriesKey(value, dataKeyId)) {
                            count[0]++;
                        }
                    });
                }
            }
        }
        return count[0];
    }

    private boolean carriesKey(BsonValue value, UUID dataKeyId) {
        if (!isFormat1(value)) {
            return false;
        }
        try {
            return encryptor.keyIdOf(value.asBinary().getData()).equals(dataKeyId);
        } catch (FieldEncryptionException e) {
            return false; // a malformed value carries no key
        }
    }

    private static void visitAll(BsonValue value, Consumer<BsonValue> visitor) {
        if (value.isDocument()) {
            value.asDocument().values().forEach(child -> visitAll(child, visitor));
        } else if (value.isArray()) {
            value.asArray().forEach(element -> visitAll(element, visitor));
        } else {
            visitor.accept(value);
        }
    }

    private void migrate(String collectionName, Map<String, List<EncryptedFieldLocation>> byTop,
            Map<String, long[]> counts, Set<String> confirmedBefore, Set<String> held) {
        MongoCollection<BsonDocument> collection = collection(collectionName);
        try (MongoCursor<BsonDocument> cursor = documents(collection, byTop)) {
            while (cursor.hasNext()) {
                BsonDocument document = cursor.next();
                BsonValue id = document.get("_id");
                byTop.forEach((top, locations) -> {
                    BsonValue original = document.get(top);
                    if (original == null) {
                        return;
                    }
                    Map<String, long[]> tally = new LinkedHashMap<>();
                    BsonValue updated = original;
                    for (EncryptedFieldLocation location : locations) {
                        updated = transform(updated, rest(location), 0, location, tally, held);
                        if (confirmedBefore.contains(FieldModeReconciler.place(location))) {
                            long[] t = tally.get(location.context().name());
                            if (t != null) {
                                t[STRAY] = t[ENCRYPTED] + t[CONVERTED] + t[REENCRYPTED] + t[FAILED];
                            }
                        }
                    }
                    if (updated != original) {
                        beforeWrite.accept(collectionName, id);
                        int moveTo = -1;
                        try {
                            if (collection.updateOne(and(eq("_id", id), unchanged(top, original)),
                                    Updates.set(top, updated)).getMatchedCount() != 1) {
                                moveTo = SKIPPED;
                            }
                        } catch (MongoWriteException e) {
                            if (ErrorCategory.fromErrorCode(e.getCode()) != ErrorCategory.DUPLICATE_KEY) {
                                throw e;
                            }
                            moveTo = FAILED;
                            LOG.warn("OpenFLE migration: a unique index refused the value of "
                                    + String.join(", ", tally.keySet()) + " in " + collectionName + " (_id "
                                    + describe(id) + "); another document holds the same value. The value stays as"
                                    + " it is and counts as failed.");
                        } catch (UnencryptedWriteException e) {
                            // a guarded client: another value in the same field stays unencrypted, for example
                            // plaintext that may not be read
                            moveTo = FAILED;
                            LOG.warn("OpenFLE migration: " + top + " in " + collectionName + " (_id " + describe(id)
                                    + ") still holds a value that is not encrypted, so the write guard refused to"
                                    + " write it back. The field stays as it is and counts as failed.");
                        }
                        if (moveTo >= 0) {
                            int target = moveTo;
                            tally.values().forEach(t -> {
                                t[target] += t[ENCRYPTED] + t[CONVERTED] + t[REENCRYPTED];
                                t[ENCRYPTED] = 0;
                                t[CONVERTED] = 0;
                                t[REENCRYPTED] = 0;
                            });
                        }
                    }
                    tally.forEach((name, t) -> {
                        long[] total = counts.get(name);
                        for (int i = 0; i < total.length; i++) {
                            total[i] += t[i];
                        }
                    });
                });
            }
        }
    }

    private BsonValue transform(BsonValue value, String[] segments, int index, EncryptedFieldLocation location,
            Map<String, long[]> tally, Set<String> held) {
        if (value == null || value.isNull()) {
            return value;
        }
        if (index == segments.length) {
            return leaf(value, location, tally, held);
        }
        if (value.isArray()) {
            List<BsonValue> elements = new ArrayList<>();
            boolean changed = false;
            for (BsonValue element : value.asArray()) {
                BsonValue next = transform(element, segments, index, location, tally, held);
                changed |= next != element;
                elements.add(next);
            }
            return changed ? new BsonArray(elements) : value;
        }
        if (!value.isDocument()) {
            return value;
        }
        BsonDocument document = value.asDocument();
        BsonDocument copy = null;
        for (Map.Entry<String, BsonValue> entry : document.entrySet()) {
            boolean selected = segments[index].equals(EncryptedFieldLocation.MAP_KEYS)
                    || segments[index].equals(entry.getKey());
            if (!selected) {
                continue;
            }
            BsonValue next = transform(entry.getValue(), segments, index + 1, location, tally, held);
            if (next != entry.getValue()) {
                if (copy == null) {
                    copy = shallowCopy(document);
                }
                copy.put(entry.getKey(), next);
            }
        }
        return copy == null ? value : copy;
    }

    private BsonValue leaf(BsonValue value, EncryptedFieldLocation location, Map<String, long[]> tally,
            Set<String> held) {
        long[] t = tally.computeIfAbsent(location.context().name(), name -> new long[SLOTS]);
        if (isFormat1(value)) {
            byte[] stored = value.asBinary().getData();
            try {
                if (encryptor.isCurrent(stored, location.context())) {
                    return value;
                }
                if (held.contains(location.context().name())) {
                    t[SKIPPED]++;
                    return value;
                }
                byte[] fresh = encryptor.reencrypt(stored, location.context());
                t[REENCRYPTED]++;
                return new BsonBinary(Envelope.BSON_SUBTYPE, fresh);
            } catch (FieldEncryptionException e) {
                t[FAILED]++;
                return value;
            }
        }
        LegacyValueReader reader = legacyReaderFor(value, location);
        if (reader != null) {
            try {
                BsonValue converted = encrypt(reader.read(javaValue(value), location.context()), location);
                if (converted != null) {
                    t[CONVERTED]++;
                    return converted;
                }
            } catch (RuntimeException e) {
                // counted as failed below, the value stays as it is
            }
            t[FAILED]++;
            return value;
        }
        Object plaintext = plaintext(value, location);
        if (plaintext != null && plaintextRead == PlaintextRead.ACCEPT) {
            t[ENCRYPTED]++;
            return encrypt(plaintext, location);
        }
        if (plaintext != null) {
            t[REFUSED]++;
        }
        t[FAILED]++;
        return value;
    }

    private BsonValue encrypt(Object plaintext, EncryptedFieldLocation location) {
        if (location.javaType() == String.class && plaintext instanceof String text) {
            return new BsonBinary(Envelope.BSON_SUBTYPE, encryptor.encrypt(text, location.context()));
        }
        if (location.javaType() == byte[].class && plaintext instanceof byte[] bytes) {
            return new BsonBinary(Envelope.BSON_SUBTYPE, encryptor.encrypt(bytes, location.context()));
        }
        return null;
    }

    private static Object plaintext(BsonValue value, EncryptedFieldLocation location) {
        if (location.javaType() == String.class && value.isString()) {
            return value.asString().getValue();
        }
        if (location.javaType() == byte[].class && value.isBinary()
                && value.asBinary().getType() == BsonBinarySubType.BINARY.getValue()) {
            return value.asBinary().getData();
        }
        return null;
    }

    private LegacyValueReader legacyReaderFor(BsonValue value, EncryptedFieldLocation location) {
        Object javaValue = javaValue(value);
        if (javaValue == null) {
            return null;
        }
        for (LegacyValueReader reader : legacyReaders) {
            if (reader.supports(javaValue, location.context())) {
                return reader;
            }
        }
        return null;
    }

    /** The value as the converter sees it when Spring Data reads the document. */
    private static Object javaValue(BsonValue value) {
        if (value.isString()) {
            return value.asString().getValue();
        }
        if (value.isBinary()) {
            return new Binary(value.asBinary().getType(), value.asBinary().getData());
        }
        return null;
    }

    /** The id of a document for the log: its type and, for an ObjectId, its value, never field content. */
    private static String describe(BsonValue id) {
        return id.isObjectId() ? id.asObjectId().getValue().toHexString() : id.getBsonType().name().toLowerCase();
    }

    private static boolean isFormat1(BsonValue value) {
        return value.isBinary() && value.asBinary().getType() == Envelope.BSON_SUBTYPE;
    }

    private void visitLeaves(BiConsumer<EncryptedFieldLocation, BsonValue> visitor) {
        byCollectionAndTop.forEach((collectionName, byTop) -> {
            try (MongoCursor<BsonDocument> cursor = documents(collection(collectionName), byTop)) {
                while (cursor.hasNext()) {
                    BsonDocument document = cursor.next();
                    byTop.forEach((top, locations) -> {
                        BsonValue value = document.get(top);
                        if (value != null) {
                            for (EncryptedFieldLocation location : locations) {
                                visit(value, rest(location), 0, leaf -> visitor.accept(location, leaf));
                            }
                        }
                    });
                }
            }
        });
    }

    private static void visit(BsonValue value, String[] segments, int index, Consumer<BsonValue> visitor) {
        if (value == null || value.isNull()) {
            return;
        }
        if (index == segments.length) {
            visitor.accept(value);
        } else if (value.isArray()) {
            value.asArray().forEach(element -> visit(element, segments, index, visitor));
        } else if (value.isDocument()) {
            value.asDocument().forEach((key, child) -> {
                if (segments[index].equals(EncryptedFieldLocation.MAP_KEYS) || segments[index].equals(key)) {
                    visit(child, segments, index + 1, visitor);
                }
            });
        }
    }

    private MongoCursor<BsonDocument> documents(MongoCollection<BsonDocument> collection,
            Map<String, List<EncryptedFieldLocation>> byTop) {
        List<Bson> present = byTop.keySet().stream().map(top -> exists(top)).toList();
        Bson filter = present.size() == 1 ? present.get(0) : or(present);
        return collection.find(filter)
                .projection(Projections.include(List.copyOf(byTop.keySet())))
                .sort(Sorts.ascending("_id"))
                .batchSize(batchSize)
                .cursor();
    }

    /**
     * Matches a document whose field still holds the value read, compared as a whole. Written with {@code $expr}, so
     * that a guarded client lets the old value through: it is what is stored, plaintext included.
     */
    private static Bson unchanged(String top, BsonValue original) {
        return new BsonDocument("$expr", new BsonDocument("$eq",
                new BsonArray(List.of(new BsonString("$" + top), new BsonDocument("$literal", original)))));
    }

    private MongoCollection<BsonDocument> collection(String name) {
        return databaseFactory.getMongoDatabase().getCollection(name, BsonDocument.class);
    }

    private static BsonDocument shallowCopy(BsonDocument document) {
        var copy = new BsonDocument();
        document.forEach(copy::put);
        return copy;
    }

    private static String top(EncryptedFieldLocation location) {
        int dot = location.path().indexOf('.');
        return dot < 0 ? location.path() : location.path().substring(0, dot);
    }

    private static String[] rest(EncryptedFieldLocation location) {
        String[] segments = location.path().split("\\.");
        String[] rest = new String[segments.length - 1];
        System.arraycopy(segments, 1, rest, 0, rest.length);
        return rest;
    }
}
