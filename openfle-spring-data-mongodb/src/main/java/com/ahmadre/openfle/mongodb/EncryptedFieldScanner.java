/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import com.ahmadre.openfle.core.FieldContext;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import org.springframework.data.core.TypeInformation;
import org.springframework.data.mapping.PropertyHandler;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;
import org.springframework.data.mongodb.core.mapping.MongoPersistentEntity;
import org.springframework.data.mongodb.core.mapping.MongoPersistentProperty;
import org.springframework.data.mongodb.core.mapping.Unwrapped;

/**
 * Finds every property annotated with {@link EncryptedField}, starting from the {@code @Document} types of a mapping
 * context and following embedded types, lists and maps, also nested ones such as {@code List<List<Device>>} or
 * {@code Map<String, List<Device>>}. References to other documents are not followed. A type that refers to itself is
 * followed once: its encrypted fields are found where the type first appears.
 *
 * <p>A stored field name that cannot be told apart from a path is refused on an encrypted field and on every field
 * that leads to one: a dot in a name stored as one key ({@code @Field(name = "a.b", nameType = KEY)}), a part
 * {@code *} or a part starting with {@code $}.
 */
public final class EncryptedFieldScanner {

    /**
     * @param mappingContext the mapping context with the document types
     * @return every encrypted field, sorted by collection and path
     * @throws FieldEncryptionConfigurationException if a field name or key scope breaks the naming rule
     */
    public List<EncryptedFieldLocation> scan(MongoMappingContext mappingContext) {
        List<EncryptedFieldLocation> found = new ArrayList<>();
        for (MongoPersistentEntity<?> entity : List.copyOf(mappingContext.getPersistentEntities())) {
            if (entity.isAnnotationPresent(Document.class)) {
                Set<Class<?>> onPath = new HashSet<>();
                onPath.add(entity.getType());
                walk(mappingContext, entity, entity.getCollection(), "", "", null, onPath, found);
            }
        }
        found.sort(Comparator.comparing(EncryptedFieldLocation::collection).thenComparing(EncryptedFieldLocation::path));
        return List.copyOf(found);
    }

    /**
     * @param prefix the path of the document that holds the entity's fields, empty for the root
     * @param namePrefix what Spring Data puts in front of every field name of the entity: the prefixes of the
     *     {@code @Unwrapped} properties that lead to it, empty otherwise
     * @param unclear the first property on the way here whose stored name cannot be told apart from a path, or
     *     {@code null}
     */
    private void walk(MongoMappingContext mappingContext, MongoPersistentEntity<?> entity, String collection,
            String prefix, String namePrefix, String unclear, Set<Class<?>> onPath,
            List<EncryptedFieldLocation> found) {
        entity.doWithProperties((PropertyHandler<MongoPersistentProperty>) property -> {
            if (property.isAssociation() || property.isDbReference() || property.isDocumentReference()) {
                return;
            }
            if (property.isUnwrapped()) {
                // An unwrapped type has no document of its own: its fields are stored next to this one's,
                // each with the prefix from the annotation.
                TypeInformation<?> unwrappedType = property.getTypeInformation().getRequiredActualType();
                MongoPersistentEntity<?> unwrapped = mappingContext.getPersistentEntity(unwrappedType);
                Unwrapped annotation = property.findAnnotation(Unwrapped.class);
                if (unwrapped != null && annotation != null && onPath.add(unwrappedType.getType())) {
                    walk(mappingContext, unwrapped, collection, prefix, namePrefix + annotation.prefix(), unclear,
                            onPath, found);
                    onPath.remove(unwrappedType.getType());
                }
                return;
            }
            String name = namePrefix + property.getFieldName();
            String path = prefix.isEmpty() ? name : prefix + "." + name;
            String here = unclear != null || !isUnclear(name, property) ? unclear : describe(entity, property);
            EncryptedField annotation = property.findAnnotation(EncryptedField.class);
            if (annotation != null) {
                if (here != null) {
                    throw new FieldEncryptionConfigurationException("@EncryptedField on " + describe(entity, property)
                            + ": the stored name of " + here + " cannot be told apart from a path (a dot in a"
                            + " name of type KEY, a part \"*\" or a part starting with \"$\"); rename it");
                }
                found.add(new EncryptedFieldLocation(collection, path, context(annotation, entity, property),
                        property.getType(), entity.getType(), property.getName()));
                return;
            }
            if (!property.isEntity()) {
                return;
            }
            // Lists, arrays and maps, also nested: a map adds a level of keys, a list or array does not.
            TypeInformation<?> type = property.getTypeInformation();
            String nestedPath = path;
            while (type.isCollectionLike() || type.isMap()) {
                if (type.isMap()) {
                    nestedPath = nestedPath + "." + EncryptedFieldLocation.MAP_KEYS;
                }
                TypeInformation<?> element = type.getActualType();
                if (element == null || element.equals(type)) {
                    return;
                }
                type = element;
            }
            if (onPath.contains(type.getType())) {
                return;
            }
            // By its type information, not its class, so that the type arguments of a generic type are known.
            MongoPersistentEntity<?> nested = mappingContext.getPersistentEntity(type);
            if (nested == null) {
                return;
            }
            onPath.add(type.getType());
            walk(mappingContext, nested, collection, nestedPath, "", here, onPath, found);
            onPath.remove(type.getType());
        });
    }

    /**
     * Whether a stored name could be read as another path: a dot in a name that Spring Data stores as one key, or a
     * part that the guard and the migration read as "every map key" ({@code *}) or as an operator ({@code $...}).
     */
    private static boolean isUnclear(String name, MongoPersistentProperty property) {
        if (name.contains(".") && property.getMongoField().getName().isKey()) {
            return true;
        }
        for (String part : name.split("\\.", -1)) {
            if (part.equals(EncryptedFieldLocation.MAP_KEYS) || part.startsWith("$")) {
                return true;
            }
        }
        return false;
    }

    private static String describe(MongoPersistentEntity<?> entity, MongoPersistentProperty property) {
        return entity.getType().getName() + "." + property.getName();
    }

    private static FieldContext context(EncryptedField annotation, MongoPersistentEntity<?> entity,
            MongoPersistentProperty property) {
        try {
            return new FieldContext(annotation.value(), annotation.key(), annotation.queryable());
        } catch (IllegalArgumentException e) {
            throw new FieldEncryptionConfigurationException(
                    "@EncryptedField on " + entity.getType().getName() + "." + property.getName() + ": " + e.getMessage());
        }
    }
}
