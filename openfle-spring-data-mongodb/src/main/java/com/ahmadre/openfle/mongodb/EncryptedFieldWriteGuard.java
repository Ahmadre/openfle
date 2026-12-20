/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import com.ahmadre.openfle.core.format.Envelope;
import com.mongodb.client.ClientSession;
import com.mongodb.client.DistinctIterable;
import com.mongodb.client.FindIterable;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCluster;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.MongoDatabase;
import com.mongodb.client.model.DeleteManyModel;
import com.mongodb.client.model.DeleteOneModel;
import com.mongodb.client.model.FindOneAndUpdateOptions;
import com.mongodb.client.model.IndexModel;
import com.mongodb.client.model.IndexOptions;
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
 * value of BSON binary subtype {@code 0x80}, {@code null} and the removing operators ({@code $unset}, {@code $pop},
 * and {@code $pull} and {@code $pullAll} with conditions it would let through in a filter); anything else ends in
 * {@link UnencryptedWriteException}. It checks inserts, replacements, updates with operators, update pipelines, the
 * filters of upserts and bulk writes. It refuses bulk writes of the client, whose models do not show what they
 * write, while encrypted fields are known. It does not check {@code runCommand}, aggregations with {@code $out} or
 * {@code $merge}, or expressions in update pipelines that compute a value from other fields.
 *
 * <p>It also checks filters, which hold plaintext wherever Spring Data's converter did not see them: a path through a
 * map key or a nested list, a document or list given as such, a query on a collection name only, a filter written
 * for the driver. In the filters of reads, counts, deletes and updates, in filters set later with
 * {@code filter(Bson)}, in the {@code $elemMatch} of a projection, in {@code min} and {@code max}, in array filters,
 * in the partial filters of indexes and in the leading {@code $match} stages of aggregations and views, a condition
 * on an encrypted field may hold an OpenFLE value or {@code null}, compared with {@code $eq}, {@code $ne},
 * {@code $in} or {@code $nin}, or ask for {@code $exists} or {@code $type}; a document or list compared as a whole
 * may hold only OpenFLE values or {@code null} at the paths of encrypted fields inside it; anything else ends in
 * {@link EncryptedFieldNotQueryableException} before the filter is sent. Not checked: conditions inside
 * {@code $expr}, {@code $text}, {@code $where} and {@code $jsonSchema}, aggregation expressions in projections,
 * later aggregation stages, the pipelines of {@code watch}, the query of {@code $geoNear}, and reads through a view,
 * which the guard knows only by its own name.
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
     * @throws EncryptedFieldNotQueryableException if {@code $pull} or {@code $pullAll} compares an encrypted field
     *     like a filter that {@link #checkFilter(String, BsonDocument)} refuses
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
            if (!operation.getValue().isDocument()) {
                continue;
            }
            if (operator.equals("$pull") || operator.equals("$pullAll")) {
                checkPulled(collection, operator, operation.getValue().asDocument());
                continue;
            }
            if (REMOVING.contains(operator)) {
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
     * Checks the conditions of a filter on encrypted fields. Spring Data hands the driver a converted filter, in
     * which a condition on an encrypted field holds only OpenFLE values; anything else was not converted: a path
     * through a map key or a nested list, a document or list given as such, a filter on a collection name only, a
     * filter written for the driver.
     *
     * @param collection the collection queried
     * @param filter the filter of a read, count, delete or update
     * @throws EncryptedFieldNotQueryableException if a condition compares an encrypted field with something other
     *     than an OpenFLE value or {@code null}, or uses an operator the field does not support
     */
    public void checkFilter(String collection, BsonDocument filter) {
        List<Target> targets = targets(collection);
        if (!targets.isEmpty()) {
            conditions(scopedAll(targets), filter);
        }
    }

    /**
     * Checks the array filters of an update. Spring Data does not convert them. A filter on identifier {@code c}
     * applies to the elements the update names with {@code $[c]}.
     *
     * @param collection the collection written to
     * @param update the update with operators
     * @param arrayFilters the array filters
     * @throws EncryptedFieldNotQueryableException if an array filter compares an encrypted field with something
     *     other than an OpenFLE value or {@code null}
     */
    public void checkArrayFilters(String collection, BsonDocument update, List<BsonDocument> arrayFilters) {
        List<Target> targets = targets(collection);
        if (targets.isEmpty() || arrayFilters.isEmpty()) {
            return;
        }
        Map<String, List<List<String>>> elements = new LinkedHashMap<>();
        for (Map.Entry<String, BsonValue> operation : update.entrySet()) {
            if (operation.getKey().startsWith("$") && operation.getValue().isDocument()) {
                for (String path : operation.getValue().asDocument().keySet()) {
                    List<String> segments = segments(path);
                    for (int i = 0; i < segments.size(); i++) {
                        String segment = segments.get(i);
                        if (segment.startsWith("$[") && segment.endsWith("]") && segment.length() > 3) {
                            elements.computeIfAbsent(segment.substring(2, segment.length() - 1),
                                    id -> new ArrayList<>()).add(segments.subList(0, i));
                        }
                    }
                }
            }
        }
        for (BsonDocument filter : arrayFilters) {
            arrayFilter(scopedAll(targets), elements, filter);
        }
    }

    private void arrayFilter(List<Scoped> targets, Map<String, List<List<String>>> elements, BsonDocument filter) {
        for (Map.Entry<String, BsonValue> condition : filter.entrySet()) {
            String key = condition.getKey();
            if (LOGICAL.contains(key)) {
                if (condition.getValue().isArray()) {
                    for (BsonValue part : condition.getValue().asArray()) {
                        if (part.isDocument()) {
                            arrayFilter(targets, elements, part.asDocument());
                        }
                    }
                }
                continue;
            }
            List<String> segments = segments(key);
            for (List<String> prefix : elements.getOrDefault(segments.get(0), List.of())) {
                List<String> path = new ArrayList<>(prefix);
                path.addAll(segments.subList(1, segments.size()));
                condition(targets, path, condition.getValue());
            }
        }
    }

    private static List<Scoped> scopedAll(List<Target> targets) {
        List<Scoped> scoped = new ArrayList<>();
        for (Target target : targets) {
            scoped.add(new Scoped(target, target.segments()));
        }
        return scoped;
    }

    /** An encrypted field and the rest of its path, relative to the document a condition applies to. */
    private record Scoped(Target target, List<String> segments) {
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
                // $expr, $text, $where and $comment are not checked
                continue;
            }
            condition(targets, segments(key), value);
        }
    }

    private void condition(List<Scoped> targets, List<String> path, BsonValue value) {
        for (Scoped outer : targets) {
            for (Relation relation : relations(path, outer.segments())) {
                if (relation.inside()) {
                    throw notQueryable(outer, "a path inside the field");
                }
                if (relation.remaining().isEmpty()) {
                    operand(outer, value);
                } else {
                    above(outer, value, relation.remaining());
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
                default -> throw notQueryable(scoped, name.startsWith("$") ? name : "$eq");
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
        BsonDocument document = value.asDocument();
        if (document.keySet().stream().anyMatch(key -> !key.startsWith("$"))) {
            // operators mixed with fields: whatever MongoDB makes of it, the fields are sent as they are
            literal(scoped, document, remaining);
        }
        for (Map.Entry<String, BsonValue> operator : document.entrySet()) {
            BsonValue argument = operator.getValue();
            switch (operator.getKey()) {
                case "$exists", "$type", "$size" -> {
                    // says nothing about the encrypted value
                }
                case "$elemMatch" -> elemMatch(scoped, argument, remaining);
                case "$not" -> above(scoped, argument, remaining);
                default -> {
                    if (operator.getKey().startsWith("$")) {
                        literal(scoped, argument, remaining);
                    }
                }
            }
        }
    }

    /** The conditions on the fields of an element, and the operators on the element as a whole. */
    private void elemMatch(Scoped scoped, BsonValue argument, List<String> remaining) {
        if (!argument.isDocument()) {
            literal(scoped, argument, remaining);
            return;
        }
        BsonDocument fields = new BsonDocument();
        BsonDocument operators = new BsonDocument();
        argument.asDocument().forEach((key, value) ->
                (key.startsWith("$") && !LOGICAL.contains(key) ? operators : fields).put(key, value));
        conditions(List.of(new Scoped(scoped.target(), remaining)), fields);
        if (!operators.isEmpty()) {
            above(scoped, operators, remaining);
        }
    }

    /**
     * A literal document, list or value compared as a whole: the encrypted field in it must hold OpenFLE values.
     * Operators inside it are looked through, so nothing that reaches the encrypted field's path is missed.
     */
    private void literal(Scoped scoped, BsonValue value, List<String> remaining) {
        if (remaining.isEmpty()) {
            if (value.isDocument() && isExpression(value)) {
                operand(scoped, value);
            } else {
                compared(scoped, "$eq", value);
            }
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
        for (Map.Entry<String, BsonValue> entry : value.asDocument().entrySet()) {
            if (entry.getKey().startsWith("$")) {
                literal(scoped, entry.getValue(), remaining);
                continue;
            }
            for (Relation relation : relations(segments(entry.getKey()), remaining)) {
                if (!relation.inside()) {
                    literal(scoped, entry.getValue(), relation.remaining());
                }
            }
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
        return proxy(MongoClient.class, Objects.requireNonNull(client, "client"), clusterCheck());
    }

    /**
     * {@code $pull} removes the elements that match a condition, {@code $pullAll} those equal to one of its values:
     * both compare the field like a filter does.
     */
    private void checkPulled(String collection, String operator, BsonDocument fields) {
        for (Map.Entry<String, BsonValue> field : fields.entrySet()) {
            BsonValue condition = operator.equals("$pullAll") && field.getValue().isArray()
                    ? new BsonDocument("$in", field.getValue())
                    : field.getValue();
            checkFilter(collection, new BsonDocument(field.getKey(), condition));
        }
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
            List<BsonValue> copied = new ArrayList<>();
            if (!isExpression(value)) {
                copied.add(value);
            } else if (value.isDocument()) {
                // MongoDB copies $eq into the new document, and a $in or $all with one element; every element of
                // them is checked, whatever their number
                for (String operator : List.of("$eq", "$in", "$all")) {
                    BsonValue argument = value.asDocument().get(operator);
                    if (argument != null) {
                        if (operator.equals("$eq") || !argument.isArray()) {
                            copied.add(argument);
                        } else {
                            copied.addAll(argument.asArray().getValues());
                        }
                    }
                }
            }
            for (BsonValue one : copied) {
                for (Target target : targets) {
                    for (Relation relation : relations(segments(key), target.segments())) {
                        if (relation.inside()) {
                            throw new UnencryptedWriteException(collection, target.location());
                        }
                        walk(collection, target, one, relation.remaining(), false);
                    }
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
        return proxy(type, target, check, null, null);
    }

    private <T> T proxy(Class<T> type, T target, Check check, String collection, CodecRegistry registry) {
        Enhancer enhancer = new Enhancer();
        enhancer.setInterfaces(new Class<?>[] {type, Guarded.class});
        enhancer.setClassLoader(EncryptedFieldWriteGuard.class.getClassLoader());
        enhancer.setContextClass(EncryptedFieldWriteGuard.class);
        enhancer.setNamingPolicy(NAMING);
        enhancer.setUseFactory(false);
        enhancer.setCallback((InvocationHandler) (proxy, method, args) -> {
            check.before(method, args);
            try {
                return guarded(method.invoke(target, args), collection, registry);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        });
        return type.cast(enhancer.create());
    }

    private Object guarded(Object result, String collection, CodecRegistry registry) {
        if (result == null || result instanceof Guarded) {
            return result;
        }
        if (collection != null && result instanceof FindIterable<?> find) {
            return proxy(FindIterable.class, find, filterCheck(collection, registry), collection, registry);
        }
        if (collection != null && result instanceof DistinctIterable<?> distinct) {
            return proxy(DistinctIterable.class, distinct, filterCheck(collection, registry), collection, registry);
        }
        if (result instanceof MongoCollection<?> other) {
            return guardCollection(other);
        }
        if (result instanceof MongoDatabase database) {
            return proxy(MongoDatabase.class, database, databaseCheck(database.getCodecRegistry()));
        }
        // withWriteConcern, withTimeout and the other with... methods of the client
        if (result instanceof MongoClient client) {
            return proxy(MongoClient.class, client, clusterCheck());
        }
        if (result instanceof MongoCluster cluster) {
            return proxy(MongoCluster.class, cluster, clusterCheck());
        }
        return result;
    }

    /**
     * The client and its with... copies. A bulk write of the client names its collections in models that do not show
     * them; it is refused while encrypted fields are known.
     */
    private Check clusterCheck() {
        return (method, args) -> {
            if (method.getName().equals("bulkWrite")) {
                Collection<EncryptedFieldLocation> known = locations.get();
                if (!known.isEmpty()) {
                    throw new UnencryptedWriteException(known.iterator().next());
                }
            }
        };
    }

    /** A view reads its collection through its pipeline: its leading {@code $match} stages are filters. */
    private Check databaseCheck(CodecRegistry registry) {
        return (method, args) -> {
            if (!method.getName().equals("createView") || args == null || args.length == 0) {
                return;
            }
            int first = args[0] instanceof ClientSession ? 1 : 0;
            if (args.length > first + 2 && args[first + 1] instanceof String viewOn
                    && args[first + 2] instanceof List<?> stages && !targets(viewOn).isEmpty()) {
                checkMatches(viewOn, stages, registry);
            }
        };
    }

    /**
     * What a find or distinct is given after the call: a filter with {@code filter(Bson)}, a projection whose
     * {@code $elemMatch} is a condition, and the index bounds of {@code min} and {@code max}.
     */
    private Check filterCheck(String collection, CodecRegistry registry) {
        return (method, args) -> {
            if (args == null || args.length != 1 || !(args[0] instanceof Bson given) || targets(collection).isEmpty()) {
                return;
            }
            switch (method.getName()) {
                case "filter" -> checkFilter(collection, bson(given, registry));
                case "projection" -> {
                    for (Map.Entry<String, BsonValue> field : bson(given, registry).entrySet()) {
                        if (field.getValue().isDocument() && field.getValue().asDocument().containsKey("$elemMatch")) {
                            checkFilter(collection, new BsonDocument(field.getKey(),
                                    new BsonDocument("$elemMatch", field.getValue().asDocument().get("$elemMatch"))));
                        }
                    }
                }
                case "min", "max" -> {
                    for (Map.Entry<String, BsonValue> bound : bson(given, registry).entrySet()) {
                        checkFilter(collection,
                                new BsonDocument(bound.getKey(), new BsonDocument("$gte", bound.getValue())));
                    }
                }
                default -> {
                    // sort, limit and the other options hold no values of a field
                }
            }
        };
    }

    private void checkMatches(String collection, List<?> stages, CodecRegistry registry) {
        for (Object stage : stages) {
            BsonDocument document = bson(stage, registry);
            if (!document.containsKey("$match")) {
                break;
            }
            if (document.get("$match").isDocument()) {
                checkFilter(collection, document.getDocument("$match"));
            }
        }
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
                    if (args.length > first + 2) {
                        checkArrayFilters(name, args[first + 1], arrayFiltersOf(args[first + 2]), registry);
                    }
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
        }, name, registry);
    }

    private void checkPartialFilter(String name, IndexOptions options, CodecRegistry registry) {
        if (options.getPartialFilterExpression() != null) {
            checkFilter(name, bson(options.getPartialFilterExpression(), registry));
        }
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
                    checkMatches(name, stages, registry);
                }
            }
            case "createIndex" -> {
                if (args.length > first + 1 && args[first + 1] instanceof IndexOptions options) {
                    checkPartialFilter(name, options, registry);
                }
            }
            case "createIndexes" -> {
                if (args[first] instanceof List<?> indexes) {
                    for (Object index : indexes) {
                        if (index instanceof IndexModel model) {
                            checkPartialFilter(name, model.getOptions(), registry);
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
            checkArrayFilters(name, update.getUpdate(), update.getOptions().getArrayFilters(), registry);
        } else if (model instanceof UpdateManyModel<?> update) {
            if (update.getOptions().isUpsert()) {
                checkUpsertFilter(name, bson(update.getFilter(), registry));
            }
            checkAnyUpdate(name, update.getUpdate() != null ? update.getUpdate() : update.getUpdatePipeline(),
                    registry);
            checkArrayFilters(name, update.getUpdate(), update.getOptions().getArrayFilters(), registry);
        }
    }

    private static List<? extends Bson> arrayFiltersOf(Object options) {
        if (options instanceof UpdateOptions update && update.getArrayFilters() != null) {
            return update.getArrayFilters();
        }
        if (options instanceof FindOneAndUpdateOptions findAndUpdate && findAndUpdate.getArrayFilters() != null) {
            return findAndUpdate.getArrayFilters();
        }
        return List.of();
    }

    private void checkArrayFilters(String name, Object update, List<? extends Bson> arrayFilters,
            CodecRegistry registry) {
        if (arrayFilters == null || arrayFilters.isEmpty() || update == null || update instanceof List<?>) {
            return;
        }
        List<BsonDocument> filters = new ArrayList<>();
        for (Bson filter : arrayFilters) {
            filters.add(bson(filter, registry));
        }
        checkArrayFilters(name, bson(update, registry), filters);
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
