/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import com.ahmadre.openfle.core.format.Envelope;
import com.mongodb.client.ClientSession;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.DeleteManyModel;
import com.mongodb.client.model.DeleteOneModel;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.InsertOneModel;
import com.mongodb.client.model.ReplaceOneModel;
import com.mongodb.client.model.UpdateManyModel;
import com.mongodb.client.model.UpdateOneModel;
import com.mongodb.client.model.UpdateOptions;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;
import org.bson.BsonDocument;
import org.bson.BsonDocumentWrapper;
import org.bson.BsonValue;
import org.bson.codecs.configuration.CodecRegistry;
import org.bson.conversions.Bson;
import org.springframework.cglib.core.NamingPolicy;
import org.springframework.cglib.proxy.Enhancer;
import org.springframework.cglib.proxy.InvocationHandler;

/**
 * Refuses writes that would store something other than an OpenFLE value at the path of an encrypted field, before
 * anything is sent to MongoDB.
 *
 * <p>The guard works on the documents the driver sends, with the stored field names: {@code @Field} names, the
 * prefixes of {@code @Unwrapped}, map keys and array positions. At the path of an encrypted field it lets through a
 * value of BSON binary subtype {@code 0x80}, {@code null} and the removing operators ({@code $unset}, {@code $pull},
 * {@code $pullAll}, {@code $pop}); anything else ends in {@link UnencryptedWriteException}. It checks inserts,
 * replacements, updates with operators, update pipelines, the filters of upserts and bulk writes. It does not check {@code runCommand},
 * aggregations with {@code $out} or {@code $merge}, or client-level bulk writes.
 *
 * <p>It also checks the conditions that the converter does not see: Spring Data does not resolve a path through a
 * map key ({@code byKind.mobile.phone}) to the property behind it, and passes a document or list given as such, not as
 * an object, to MongoDB as it is ({@code {byKind: {mobile: {phone: ...}}}}). In the filters of reads, counts, deletes
 * and updates and in the leading {@code $match} stages of aggregations, a condition on an encrypted field reached
 * through a map key may hold an OpenFLE value or {@code null}, compared with {@code $eq}, {@code $ne}, {@code $in} or
 * {@code $nin}, or ask for {@code $exists} or {@code $type}; a document or list compared as a whole may hold only
 * OpenFLE values or {@code null} at the paths of encrypted fields inside it; anything else ends in
 * {@link EncryptedFieldNotQueryableException} before the filter is sent. Conditions inside {@code $expr} are not
 * checked.
 *
 * <p>{@link #guard(MongoClient)} wraps a client so that every collection obtained from it checks its writes. The
 * Spring Boot starter does that for the application's {@code MongoClient}. Thread-safe.
 */
public final class EncryptedFieldWriteGuard {

    private static final List<String> REMOVING = List.of("$unset", "$pull", "$pullAll", "$pop");
    private static final List<String> SETTING = List.of("$set", "$setOnInsert", "$min", "$max");
    private static final List<String> APPENDING = List.of("$push", "$addToSet");
    private static final List<String> LOGICAL = List.of("$and", "$or", "$nor");
    private static final List<String> EXISTENCE = List.of("$exists", "$type");
    private static final Check NONE = (method, args) -> {
    };

    private final Supplier<? extends Collection<EncryptedFieldLocation>> locations;
    private volatile Snapshot snapshot = new Snapshot(null, Map.of());

    /**
     * Creates the guard.
     *
     * @param locations the encrypted fields, as {@link EncryptedFieldScanner} finds them; asked on every write, so
     *     it should hand out the same collection until the fields change
     */
    public EncryptedFieldWriteGuard(Supplier<? extends Collection<EncryptedFieldLocation>> locations) {
        this.locations = Objects.requireNonNull(locations, "locations");
    }

    /**
     * Checks an update. A document without operators is checked as a replacement.
     *
     * @param collection the collection written to
     * @param update the update, for example {@code {"$set": {...}}}
     * @throws UnencryptedWriteException if it would store an unencrypted value in an encrypted field
     */
    public void checkUpdate(String collection, BsonDocument update) {
        List<Target> targets = targets(collection);
        if (targets.isEmpty()) {
            return;
        }
        for (Map.Entry<String, BsonValue> operation : update.entrySet()) {
            String operator = operation.getKey();
            if (!operator.startsWith("$")) {
                checkDocument(collection, update);
                return;
            }
            if (REMOVING.contains(operator) || !operation.getValue().isDocument()) {
                continue;
            }
            for (Map.Entry<String, BsonValue> field : operation.getValue().asDocument().entrySet()) {
                checkOperator(collection, targets, operator, field.getKey(), field.getValue());
            }
        }
    }

    /**
     * Checks an update pipeline. {@code $set} and {@code $addFields} may set an encrypted field only to an OpenFLE
     * value or {@code null}, also inside {@code $literal}; {@code $project} may only keep or drop it; {@code
     * $replaceRoot} and {@code $replaceWith} are refused on a collection with encrypted fields.
     *
     * @param collection the collection written to
     * @param stages the stages of the pipeline
     * @throws UnencryptedWriteException if a stage could store an unencrypted value in an encrypted field
     */
    public void checkPipeline(String collection, List<BsonDocument> stages) {
        List<Target> targets = targets(collection);
        if (targets.isEmpty()) {
            return;
        }
        for (BsonDocument stage : stages) {
            for (Map.Entry<String, BsonValue> entry : stage.entrySet()) {
                switch (entry.getKey()) {
                    case "$set", "$addFields" -> expressions(collection, targets, entry.getValue(), false);
                    case "$project" -> expressions(collection, targets, entry.getValue(), true);
                    case "$replaceRoot", "$replaceWith" ->
                        throw new UnencryptedWriteException(collection, targets.get(0).location());
                    default -> {
                        // $unset only removes
                    }
                }
            }
        }
    }

    /**
     * Checks a whole document, as inserted or as a replacement.
     *
     * @param collection the collection written to
     * @param document the document
     * @throws UnencryptedWriteException if an encrypted field holds an unencrypted value
     */
    public void checkDocument(String collection, BsonDocument document) {
        for (Target target : targets(collection)) {
            walk(collection, target, document, target.segments(), false);
        }
    }

    /**
     * Checks the filter of an update with upsert. When the update inserts, MongoDB copies the equality conditions
     * of the filter into the new document, so they may name an encrypted field only with an OpenFLE value or
     * {@code null}.
     *
     * @param collection the collection written to
     * @param filter the filter of the update
     * @throws UnencryptedWriteException if an insert would take an unencrypted value for an encrypted field from it
     */
    public void checkUpsertFilter(String collection, BsonDocument filter) {
        List<Target> targets = targets(collection);
        if (!targets.isEmpty()) {
            equalities(collection, targets, filter);
        }
    }

    /**
     * Checks the conditions of a filter that reach an encrypted field through a map key.
     *
     * @param collection the collection queried
     * @param filter the filter of a read, count, delete or update
     * @throws EncryptedFieldNotQueryableException if such a condition compares the field with something other than
     *     an OpenFLE value or {@code null}, or uses an operator the field does not support
     */
    public void checkFilter(String collection, BsonDocument filter) {
        List<Target> targets = targets(collection);
        if (!targets.isEmpty()) {
            List<Scoped> scoped = new ArrayList<>();
            for (Target target : targets) {
                scoped.add(new Scoped(target, target.segments(), false));
            }
            conditions(scoped, filter);
        }
    }

    /**
     * An encrypted field and the rest of its path, relative to the document a condition applies to.
     *
     * @param viaMapKey whether the path so far went through a map key
     */
    private record Scoped(Target target, List<String> segments, boolean viaMapKey) {
    }

    private void conditions(List<Scoped> targets, BsonDocument filter) {
        for (Map.Entry<String, BsonValue> condition : filter.entrySet()) {
            String key = condition.getKey();
            BsonValue value = condition.getValue();
            if (LOGICAL.contains(key)) {
                if (value.isArray()) {
                    for (BsonValue part : value.asArray()) {
                        if (part.isDocument()) {
                            conditions(targets, part.asDocument());
                        }
                    }
                }
                continue;
            }
            if (key.startsWith("$")) {
                continue;
            }
            for (Scoped outer : targets) {
                for (Relation relation : relations(segments(key), outer.segments())) {
                    var scoped = new Scoped(outer.target(), outer.segments(),
                            outer.viaMapKey() || relation.viaMapKey());
                    if (!relation.inside() && !relation.remaining().isEmpty()) {
                        // A document or list holding the field: Spring Data converts objects, but passes a document
                        // or list given as such on unchanged, also on a path it resolves.
                        above(scoped, value, relation.remaining());
                    } else if (scoped.viaMapKey()) {
                        if (relation.inside()) {
                            throw notQueryable(scoped, "a path inside the field");
                        }
                        operand(scoped, value);
                    }
                }
            }
        }
    }

    /** A condition on the encrypted field itself. */
    private void operand(Scoped scoped, BsonValue value) {
        if (!value.isDocument() || !isExpression(value)) {
            compared(scoped, "$eq", value);
            return;
        }
        for (Map.Entry<String, BsonValue> operator : value.asDocument().entrySet()) {
            String name = operator.getKey();
            BsonValue argument = operator.getValue();
            switch (name) {
                case "$exists", "$type" -> {
                    // says nothing about the value
                }
                case "$eq", "$ne" -> compared(scoped, name, argument);
                case "$in", "$nin" -> {
                    if (!argument.isArray()) {
                        throw notQueryable(scoped, name);
                    }
                    for (BsonValue element : argument.asArray()) {
                        compared(scoped, name, element);
                    }
                }
                case "$not" -> operand(scoped, argument);
                default -> throw notQueryable(scoped, name);
            }
        }
    }

    private void compared(Scoped scoped, String operator, BsonValue value) {
        if (value.isRegularExpression()) {
            throw notQueryable(scoped, "$regex");
        }
        if (!isOpenFleValue(value)) {
            throw notQueryable(scoped, operator);
        }
    }

    /** A condition on a document or list that holds the encrypted field further down. */
    private void above(Scoped scoped, BsonValue value, List<String> remaining) {
        if (!value.isDocument() || !isExpression(value)) {
            literal(scoped, value, remaining);
            return;
        }
        for (Map.Entry<String, BsonValue> operator : value.asDocument().entrySet()) {
            BsonValue argument = operator.getValue();
            switch (operator.getKey()) {
                case "$exists", "$type", "$size" -> {
                    // says nothing about the encrypted value
                }
                case "$elemMatch" -> {
                    if (argument.isDocument()) {
                        conditions(List.of(new Scoped(scoped.target(), remaining, scoped.viaMapKey())),
                                argument.asDocument());
                    }
                }
                case "$not" -> above(scoped, argument, remaining);
                default -> literal(scoped, argument, remaining);
            }
        }
    }

    /** A literal document, list or value compared as a whole: the encrypted field in it must hold OpenFLE values. */
    private void literal(Scoped scoped, BsonValue value, List<String> remaining) {
        if (remaining.isEmpty()) {
            compared(scoped, "$eq", value);
            return;
        }
        if (value.isArray()) {
            for (BsonValue element : value.asArray()) {
                literal(scoped, element, remaining);
            }
            return;
        }
        if (!value.isDocument()) {
            return;
        }
        String segment = remaining.get(0);
        List<String> rest = remaining.subList(1, remaining.size());
        BsonDocument document = value.asDocument();
        if (segment.equals(EncryptedFieldLocation.MAP_KEYS)) {
            for (BsonValue entry : document.values()) {
                literal(scoped, entry, rest);
            }
        } else if (document.containsKey(segment)) {
            literal(scoped, document.get(segment), rest);
        }
    }

    private static EncryptedFieldNotQueryableException notQueryable(Scoped scoped, String operator) {
        var context = scoped.target().location().context();
        return new EncryptedFieldNotQueryableException(context.name(), operator, context.queryable());
    }

    /**
     * Wraps a client so that every database and collection obtained from it checks its writes with this guard.
     *
     * @param client the client
     * @return the guarded client
     */
    public MongoClient guard(MongoClient client) {
        return proxy(MongoClient.class, Objects.requireNonNull(client, "client"), NONE);
    }

    private void checkOperator(String collection, List<Target> targets, String operator, String path,
            BsonValue value) {
        if (operator.equals("$rename")) {
            if (value.isString()) {
                List<String> to = segments(value.asString().getValue());
                for (Target target : targets) {
                    if (!relations(to, target.segments()).isEmpty()) {
                        throw new UnencryptedWriteException(collection, target.location());
                    }
                }
            }
            return;
        }
        List<String> segments = segments(path);
        for (Target target : targets) {
            for (Relation relation : relations(segments, target.segments())) {
                if (relation.inside()) {
                    throw new UnencryptedWriteException(collection, target.location());
                }
                if (SETTING.contains(operator)) {
                    walk(collection, target, value, relation.remaining(), false);
                } else if (APPENDING.contains(operator) && !relation.remaining().isEmpty()) {
                    for (BsonValue element : appended(value)) {
                        walk(collection, target, element, relation.remaining(), false);
                    }
                } else if (relation.remaining().isEmpty()) {
                    // $push onto the field itself, $inc, $mul, $bit, $currentDate and operators not known here
                    throw new UnencryptedWriteException(collection, target.location());
                }
            }
        }
    }

    private void equalities(String collection, List<Target> targets, BsonDocument filter) {
        for (Map.Entry<String, BsonValue> condition : filter.entrySet()) {
            String key = condition.getKey();
            BsonValue value = condition.getValue();
            // MongoDB reads an $or of one condition as that condition
            if (value.isArray() && (key.equals("$and") || key.equals("$or") && value.asArray().size() == 1)) {
                for (BsonValue part : value.asArray()) {
                    if (part.isDocument()) {
                        equalities(collection, targets, part.asDocument());
                    }
                }
                continue;
            }
            if (key.startsWith("$")) {
                continue;
            }
            if (isExpression(value)) {
                value = value.asDocument().get("$eq");
                if (value == null) {
                    continue;
                }
            }
            for (Target target : targets) {
                for (Relation relation : relations(segments(key), target.segments())) {
                    if (relation.inside()) {
                        throw new UnencryptedWriteException(collection, target.location());
                    }
                    walk(collection, target, value, relation.remaining(), false);
                }
            }
        }
    }

    private void expressions(String collection, List<Target> targets, BsonValue spec, boolean projection) {
        if (!spec.isDocument()) {
            return;
        }
        for (Map.Entry<String, BsonValue> field : spec.asDocument().entrySet()) {
            BsonValue value = field.getValue();
            if (projection && (value.isNumber() || value.isBoolean())) {
                continue;
            }
            for (Target target : targets) {
                for (Relation relation : relations(segments(field.getKey()), target.segments())) {
                    if (relation.inside()) {
                        throw new UnencryptedWriteException(collection, target.location());
                    }
                    walk(collection, target, value, relation.remaining(), true);
                }
            }
        }
    }

    /**
     * Follows the rest of an encrypted field's path into a value and checks what is there. Arrays are crossed
     * without a segment of their own, {@link EncryptedFieldLocation#MAP_KEYS} stands for every key of a document.
     * In a pipeline an expression ({@code "$field"} or an operator document) is refused wherever it could produce
     * the encrypted field.
     */
    private void walk(String collection, Target target, BsonValue value, List<String> remaining, boolean pipeline) {
        if (pipeline && isExpression(value)) {
            BsonDocument literal = value.isDocument() ? value.asDocument() : null;
            if (remaining.isEmpty() && literal != null && literal.size() == 1 && literal.containsKey("$literal")) {
                walk(collection, target, literal.get("$literal"), remaining, false);
                return;
            }
            throw new UnencryptedWriteException(collection, target.location());
        }
        if (remaining.isEmpty()) {
            if (!isOpenFleValue(value)) {
                throw new UnencryptedWriteException(collection, target.location());
            }
            return;
        }
        if (value.isArray()) {
            for (BsonValue element : value.asArray()) {
                walk(collection, target, element, remaining, pipeline);
            }
            return;
        }
        if (!value.isDocument()) {
            return;
        }
        String segment = remaining.get(0);
        List<String> rest = remaining.subList(1, remaining.size());
        BsonDocument document = value.asDocument();
        if (segment.equals(EncryptedFieldLocation.MAP_KEYS)) {
            for (BsonValue entry : document.values()) {
                walk(collection, target, entry, rest, pipeline);
            }
        } else if (document.containsKey(segment)) {
            walk(collection, target, document.get(segment), rest, pipeline);
        }
    }

    private static boolean isOpenFleValue(BsonValue value) {
        return value.isNull() || value.isBinary() && value.asBinary().getType() == Envelope.BSON_SUBTYPE;
    }

    private static boolean isExpression(BsonValue value) {
        return value.isString() && value.asString().getValue().startsWith("$")
                || value.isDocument() && value.asDocument().keySet().stream().anyMatch(key -> key.startsWith("$"));
    }

    private static List<BsonValue> appended(BsonValue value) {
        if (value.isDocument() && value.asDocument().isArray("$each")) {
            return value.asDocument().getArray("$each").getValues();
        }
        return List.of(value);
    }

    /**
     * How a written path relates to the path of an encrypted field. One path can relate in more than one way,
     * since a number is an array position or a map key.
     *
     * @param remaining the segments of the encrypted field below the written path; empty when both are the same
     * @param inside whether the written path goes below the encrypted field
     * @param viaMapKey whether the written path names a key of a map on the way
     */
    private record Relation(List<String> remaining, boolean inside, boolean viaMapKey) {
    }

    private static List<Relation> relations(List<String> written, List<String> field) {
        List<Relation> found = new ArrayList<>();
        relate(written, 0, field, 0, false, found);
        return found;
    }

    private static void relate(List<String> written, int i, List<String> field, int j, boolean viaMapKey,
            List<Relation> found) {
        if (i == written.size()) {
            found.add(new Relation(field.subList(j, field.size()), false, viaMapKey));
            return;
        }
        if (j == field.size()) {
            found.add(new Relation(List.of(), true, viaMapKey));
            return;
        }
        String segment = written.get(i);
        if (isPositional(segment)) {
            relate(written, i + 1, field, j, viaMapKey, found);
            return;
        }
        if (isIndex(segment)) {
            relate(written, i + 1, field, j, viaMapKey, found);
        }
        String expected = field.get(j);
        if (expected.equals(EncryptedFieldLocation.MAP_KEYS)) {
            relate(written, i + 1, field, j + 1, true, found);
        } else if (expected.equals(segment)) {
            relate(written, i + 1, field, j + 1, viaMapKey, found);
        }
    }

    private static boolean isPositional(String segment) {
        return segment.equals("$") || segment.startsWith("$[") && segment.endsWith("]");
    }

    private static boolean isIndex(String segment) {
        return !segment.isEmpty() && segment.chars().allMatch(Character::isDigit);
    }

    private static List<String> segments(String path) {
        return Arrays.asList(path.split("\\.", -1));
    }

    private record Target(EncryptedFieldLocation location, List<String> segments) {
    }

    private record Snapshot(Collection<EncryptedFieldLocation> source, Map<String, List<Target>> byCollection) {
    }

    private List<Target> targets(String collection) {
        Collection<EncryptedFieldLocation> current = locations.get();
        Snapshot seen = snapshot;
        if (seen.source() != current) {
            Map<String, List<Target>> byCollection = new LinkedHashMap<>();
            for (EncryptedFieldLocation location : current) {
                byCollection.computeIfAbsent(location.collection(), name -> new ArrayList<>())
                        .add(new Target(location, segments(location.path())));
            }
            seen = new Snapshot(current, byCollection);
            snapshot = seen;
        }
        return seen.byCollection().getOrDefault(collection, List.of());
    }

    // The driver proxies: the client and the database hand out guarded databases and collections, a guarded
    // collection checks each write before it passes it on. They are CGLIB classes, not java.lang.reflect.Proxy:
    // Spring Data takes a JDK proxy for its own session proxy and would then leave out the session of a transaction.

    /** Marks the objects handed out by the guard; package-private, so that the generated classes can see it. */
    interface Guarded {
    }

    /** Names the generated classes after this class, so that they live in its package and can be defined there. */
    private static final NamingPolicy NAMING = (prefix, source, key, names) -> {
        String base = EncryptedFieldWriteGuard.class.getName() + "$$" + prefix.substring(prefix.lastIndexOf('.') + 1)
                + "$$Guarded";
        String name = base;
        for (int i = 1; names.evaluate(name); i++) {
            name = base + i;
        }
        return name;
    };

    @FunctionalInterface
    private interface Check {
        void before(Method method, Object[] args);
    }

    private <T> T proxy(Class<T> type, T target, Check check) {
        Enhancer enhancer = new Enhancer();
        enhancer.setInterfaces(new Class<?>[] {type, Guarded.class});
        enhancer.setClassLoader(EncryptedFieldWriteGuard.class.getClassLoader());
        enhancer.setContextClass(EncryptedFieldWriteGuard.class);
        enhancer.setNamingPolicy(NAMING);
        enhancer.setUseFactory(false);
        enhancer.setCallback((InvocationHandler) (proxy, method, args) -> {
            check.before(method, args);
            try {
                return guarded(method.invoke(target, args));
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        });
        return type.cast(enhancer.create());
    }

    private Object guarded(Object result) {
        if (result == null || result instanceof Guarded) {
            return result;
        }
        if (result instanceof MongoCollection<?> collection) {
            return guardCollection(collection);
        }
        if (result instanceof MongoDatabase database) {
            return proxy(MongoDatabase.class, database, NONE);
        }
        return result;
    }

    private MongoCollection<?> guardCollection(MongoCollection<?> collection) {
        String name = collection.getNamespace().getCollectionName();
        CodecRegistry registry = collection.getCodecRegistry();
        return proxy(MongoCollection.class, collection, (method, args) -> {
            if (args == null || args.length == 0 || targets(name).isEmpty()) {
                return;
            }
            int first = args[0] instanceof ClientSession ? 1 : 0;
            switch (method.getName()) {
                case "insertOne" -> checkDocument(name, bson(args[first], registry));
                case "insertMany" -> {
                    for (Object document : (List<?>) args[first]) {
                        checkDocument(name, bson(document, registry));
                    }
                }
                case "updateOne", "updateMany", "findOneAndUpdate" -> {
                    if (args.length > first + 2 && isUpsert(args[first + 2])) {
                        checkUpsertFilter(name, bson(args[first], registry));
                    }
                    checkAnyUpdate(name, args[first + 1], registry);
                }
                case "replaceOne", "findOneAndReplace" -> checkDocument(name, bson(args[first + 1], registry));
                case "bulkWrite" -> {
                    for (Object model : (List<?>) args[first]) {
                        checkModel(name, model, registry);
                    }
                }
                default -> {
                    // reads, deletes, indexes and the with... methods
                }
            }
            checkReadFilter(name, method.getName(), args, first, registry);
        });
    }

    private void checkReadFilter(String name, String method, Object[] args, int first, CodecRegistry registry) {
        if (args.length <= first) {
            return;
        }
        switch (method) {
            case "find", "countDocuments", "deleteOne", "deleteMany", "findOneAndDelete", "updateOne", "updateMany",
                    "findOneAndUpdate", "replaceOne", "findOneAndReplace" -> {
                if (args[first] instanceof Bson filter) {
                    checkFilter(name, bson(filter, registry));
                }
            }
            case "distinct" -> {
                if (args.length > first + 1 && args[first + 1] instanceof Bson filter) {
                    checkFilter(name, bson(filter, registry));
                }
            }
            case "aggregate" -> {
                if (args[first] instanceof List<?> stages) {
                    for (Object stage : stages) {
                        BsonDocument document = bson(stage, registry);
                        if (!document.containsKey("$match")) {
                            break;
                        }
                        if (document.get("$match").isDocument()) {
                            checkFilter(name, document.getDocument("$match"));
                        }
                    }
                }
            }
            case "bulkWrite" -> {
                if (args[first] instanceof List<?> models) {
                    for (Object model : models) {
                        Bson filter = filterOf(model);
                        if (filter != null) {
                            checkFilter(name, bson(filter, registry));
                        }
                    }
                }
            }
            default -> {
                // no filter
            }
        }
    }

    private static Bson filterOf(Object model) {
        if (model instanceof UpdateOneModel<?> update) {
            return update.getFilter();
        }
        if (model instanceof UpdateManyModel<?> update) {
            return update.getFilter();
        }
        if (model instanceof ReplaceOneModel<?> replace) {
            return replace.getFilter();
        }
        if (model instanceof DeleteOneModel<?> delete) {
            return delete.getFilter();
        }
        if (model instanceof DeleteManyModel<?> delete) {
            return delete.getFilter();
        }
        return null;
    }

    private void checkModel(String name, Object model, CodecRegistry registry) {
        if (model instanceof InsertOneModel<?> insert) {
            checkDocument(name, bson(insert.getDocument(), registry));
        } else if (model instanceof ReplaceOneModel<?> replace) {
            checkDocument(name, bson(replace.getReplacement(), registry));
        } else if (model instanceof UpdateOneModel<?> update) {
            if (update.getOptions().isUpsert()) {
                checkUpsertFilter(name, bson(update.getFilter(), registry));
            }
            checkAnyUpdate(name, update.getUpdate() != null ? update.getUpdate() : update.getUpdatePipeline(),
                    registry);
        } else if (model instanceof UpdateManyModel<?> update) {
            if (update.getOptions().isUpsert()) {
                checkUpsertFilter(name, bson(update.getFilter(), registry));
            }
            checkAnyUpdate(name, update.getUpdate() != null ? update.getUpdate() : update.getUpdatePipeline(),
                    registry);
        }
    }

    private static boolean isUpsert(Object options) {
        return options instanceof UpdateOptions update && update.isUpsert()
                || options instanceof FindOneAndUpdateOptions findAndUpdate && findAndUpdate.isUpsert();
    }

    private void checkAnyUpdate(String name, Object update, CodecRegistry registry) {
        if (update instanceof List<?> stages) {
            List<BsonDocument> documents = new ArrayList<>();
            for (Object stage : stages) {
                documents.add(bson(stage, registry));
            }
            checkPipeline(name, documents);
        } else if (update != null) {
            checkUpdate(name, bson(update, registry));
        }
    }

    private static BsonDocument bson(Object document, CodecRegistry registry) {
        if (document instanceof BsonDocument bson) {
            return bson;
        }
        if (document instanceof Bson bson) {
            return bson.toBsonDocument(BsonDocument.class, registry);
        }
        return BsonDocumentWrapper.asBsonDocument(document, registry);
    }
}
