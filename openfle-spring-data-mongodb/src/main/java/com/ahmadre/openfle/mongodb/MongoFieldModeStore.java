/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static com.mongodb.client.model.Filters.and;
import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Filters.in;
import static com.mongodb.client.model.Filters.ne;

import com.ahmadre.openfle.core.key.AlteredFieldModeException;
import com.ahmadre.openfle.core.key.FieldModeStore;
import com.ahmadre.openfle.core.key.FieldStateSeal;
import com.ahmadre.openfle.core.key.FieldStateSeal.Seal;
import com.ahmadre.openfle.core.key.UnsealedFieldModeException;
import com.mongodb.ErrorCategory;
import com.mongodb.MongoWriteException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Filters;
import com.mongodb.client.model.Updates;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.UnaryOperator;
import org.bson.Document;
import org.bson.types.Binary;
import org.bson.conversions.Bson;
import org.springframework.data.mongodb.MongoDatabaseFactory;

/**
 * The register of field modes in a MongoDB collection, shared by every instance of every application that uses the
 * database. One document per field and key scope:
 * {@code {_id: "<keyScope>/<field>", field, keyScope, phase, since, fresh, confirmedKey, places, confirmedAt}},
 * with the confirmed key as text. Every change is one atomic update of that document.
 *
 * <p>With a {@link FieldStateSeal}, every document also carries {@code seal: {key, tag}} over the field, its key
 * scope and its state. {@link #find(String, String)} refuses a document whose seal does not match with
 * {@link AlteredFieldModeException}, and one without a seal with {@link UnsealedFieldModeException}; a change
 * replaces state and seal together, only if the seal is still the one read. Thread-safe.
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
    private static final String SEAL = "seal";
    private static final String SEAL_KEY = "key";
    private static final String SEAL_TAG = "tag";
    private static final int ATTEMPTS = 32;
    private static final List<String> CONFIRMABLE = List.of(Phase.TO_QUERYABLE.name(), Phase.QUERYABLE.name());

    private final MongoDatabaseFactory databaseFactory;
    private final String collectionName;
    private final FieldStateSeal seal;

    /**
     * Creates the store without seals. Nothing touches the database before the first call.
     *
     * @param databaseFactory the database to use
     * @param collectionName the collection for the register, for example {@code openfle_fields}
     */
    public MongoFieldModeStore(MongoDatabaseFactory databaseFactory, String collectionName) {
        this(databaseFactory, collectionName, null);
    }

    /**
     * Creates the store. Nothing touches the database before the first call.
     *
     * @param databaseFactory the database to use
     * @param collectionName the collection for the register, for example {@code openfle_fields}
     * @param seal seals every entry and checks the seal on every read; {@code null} for none
     */
    public MongoFieldModeStore(MongoDatabaseFactory databaseFactory, String collectionName, FieldStateSeal seal) {
        this.databaseFactory = Objects.requireNonNull(databaseFactory, "databaseFactory");
        this.collectionName = Objects.requireNonNull(collectionName, "collectionName");
        if (collectionName.isBlank()) {
            throw new IllegalArgumentException("collectionName must not be blank");
        }
        this.seal = seal;
    }

    @Override
    public Optional<FieldState> find(String fieldName, String keyScope) {
        Document document = collection().find(eq(ID, id(fieldName, keyScope))).first();
        return document == null ? Optional.empty() : Optional.of(checked(fieldName, keyScope, document));
    }

    @Override
    public FieldState register(String fieldName, String keyScope, boolean queryable, Instant now) {
        Objects.requireNonNull(now, "now");
        String id = id(fieldName, keyScope);
        Phase phase = queryable ? Phase.TO_QUERYABLE : Phase.RANDOM;
        Instant since = now.truncatedTo(ChronoUnit.MILLIS);
        Document entry = new Document(ID, id)
                .append(FIELD, fieldName)
                .append(KEY_SCOPE, keyScope)
                .append(PHASE, phase.name())
                .append(SINCE, Date.from(since))
                .append(FRESH, queryable)
                .append(CONFIRMED_KEY, null)
                .append(PLACES, List.of())
                .append(CONFIRMED_AT, null);
        if (seal != null) {
            entry.append(SEAL, sealOf(fieldName, keyScope, new FieldState(phase, since, queryable, null, Set.of())));
        }
        try {
            collection().insertOne(entry);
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
        if (seal != null) {
            Instant since = now.truncatedTo(ChronoUnit.MILLIS);
            return change(fieldName, keyScope, old -> old.phase() != from ? null
                    : to == Phase.RANDOM ? new FieldState(to, since, false, null, Set.of())
                    : new FieldState(to, since, false, old.confirmedKey(), old.places()), to == Phase.RANDOM);
        }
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
        if (seal != null) {
            return change(fieldName, keyScope, old -> {
                if (!CONFIRMABLE.contains(old.phase().name())) {
                    return null;
                }
                Set<String> all = new TreeSet<>(places);
                if (keyId.equals(old.confirmedKey())) {
                    all.addAll(old.places());
                }
                return new FieldState(Phase.QUERYABLE, old.since(), old.fresh(), keyId, all);
            }, true);
        }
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

    /**
     * Seals an entry without a seal if it names exactly the state given; the update matches the stored fields, so
     * that a change in between is not sealed.
     */
    @Override
    public boolean adopt(String fieldName, String keyScope, FieldState state) {
        Objects.requireNonNull(state, "state");
        if (seal == null) {
            return false;
        }
        Document document = collection().find(eq(ID, id(fieldName, keyScope))).first();
        if (document == null || document.containsKey(SEAL) || !state.equals(parsed(fieldName, keyScope, document))) {
            return false;
        }
        Bson unchanged = and(eq(ID, id(fieldName, keyScope)), Filters.exists(SEAL, false),
                eq(PHASE, document.get(PHASE)), eq(SINCE, document.get(SINCE)), eq(FRESH, document.get(FRESH)),
                eq(CONFIRMED_KEY, document.get(CONFIRMED_KEY)), eq(PLACES, document.get(PLACES)));
        return collection().updateOne(unchanged, Updates.set(SEAL, sealOf(fieldName, keyScope, state)))
                .getMatchedCount() == 1;
    }

    /**
     * Reads the entry, checks its seal, and replaces state and seal if the change gives a new state; only if the seal
     * is still the one read, else it reads again after a short pause. A change that leaves the state as it is writes
     * nothing. Gives up with {@code false} if other instances keep changing the entry.
     *
     * @param change the new state for the state read, or {@code null} to leave it
     * @param stamp whether to set {@code confirmedAt}: to now for a confirmed field, else to null
     */
    private boolean change(String fieldName, String keyScope, UnaryOperator<FieldState> change, boolean stamp) {
        String id = id(fieldName, keyScope);
        for (int attempt = 0; attempt < ATTEMPTS; attempt++) {
            Document document = collection().find(eq(ID, id)).first();
            if (document == null) {
                return false;
            }
            FieldState next = change.apply(checked(fieldName, keyScope, document));
            if (next == null) {
                return false;
            }
            if (next.equals(fromDocument(document))) {
                // nothing changes, confirmedAt included: it keeps the first confirmation of this state
                return true;
            }
            List<Bson> sets = new ArrayList<>(List.of(Updates.set(PHASE, next.phase().name()),
                    Updates.set(SINCE, Date.from(next.since())), Updates.set(FRESH, next.fresh()),
                    Updates.set(CONFIRMED_KEY, next.confirmedKey() == null ? null : next.confirmedKey().toString()),
                    Updates.set(PLACES, new ArrayList<>(new TreeSet<>(next.places()))),
                    Updates.set(SEAL, sealOf(fieldName, keyScope, next))));
            if (stamp) {
                sets.add(Updates.set(CONFIRMED_AT, next.phase() == Phase.QUERYABLE ? new Date() : null));
            }
            Bson sameSeal = and(eq(ID, id), eq(SEAL + "." + SEAL_TAG, document.get(SEAL, Document.class).get(SEAL_TAG)));
            if (collection().updateOne(sameSeal, Updates.combine(sets)).getMatchedCount() == 1) {
                return true;
            }
            pause(attempt);
        }
        return false;
    }

    private static void pause(int attempt) {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(1, 2L + Math.min(attempt, 10) * 5L));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** The state of a document, with its seal checked if this store seals. */
    private FieldState checked(String fieldName, String keyScope, Document document) {
        if (seal == null) {
            return fromDocument(document);
        }
        FieldState state = parsed(fieldName, keyScope, document);
        if (!document.containsKey(SEAL)) {
            throw new UnsealedFieldModeException(fieldName, keyScope, state);
        }
        Seal stored = storedSeal(document.get(SEAL));
        if (stored == null || !seal.verify(fieldName, keyScope, state, stored)) {
            throw new AlteredFieldModeException(fieldName, keyScope, "its seal does not match");
        }
        return state;
    }

    private static FieldState parsed(String fieldName, String keyScope, Document document) {
        try {
            return fromDocument(document);
        } catch (RuntimeException e) {
            throw new AlteredFieldModeException(fieldName, keyScope, "it cannot be read");
        }
    }

    private Document sealOf(String fieldName, String keyScope, FieldState state) {
        Seal made = seal.seal(fieldName, keyScope, state);
        return new Document(SEAL_KEY, made.keyId().toString()).append(SEAL_TAG, new Binary(made.tag()));
    }

    private static Seal storedSeal(Object value) {
        if (value instanceof Document document && document.get(SEAL_KEY) instanceof String key
                && document.get(SEAL_TAG) instanceof Binary tag && tag.getType() == 0) {
            try {
                return new Seal(UUID.fromString(key), tag.getData());
            } catch (IllegalArgumentException e) {
                return null;
            }
        }
        return null;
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
