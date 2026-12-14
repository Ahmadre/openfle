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
import org.springframework.data.mapping.PropertyHandler;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;
import org.springframework.data.mongodb.core.mapping.MongoPersistentEntity;
import org.springframework.data.mongodb.core.mapping.MongoPersistentProperty;
import org.springframework.data.mongodb.core.mapping.Unwrapped;

/**
 * Finds every property annotated with {@link EncryptedField}, starting from the {@code @Document} types of a mapping
 * context and following embedded types, lists and maps. References to other documents are not followed. A type
 * that refers to itself is followed once: its encrypted fields are found where the type first appears.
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
                walk(mappingContext, entity, entity.getCollection(), "", "", onPath, found);
            }
        }
        found.sort(Comparator.comparing(EncryptedFieldLocation::collection).thenComparing(EncryptedFieldLocation::path));
        return List.copyOf(found);
    }

    /**
     * @param prefix the path of the document that holds the entity's fields, empty for the root
     * @param namePrefix what Spring Data puts in front of every field name of the entity: the prefixes of the
     *     {@code @Unwrapped} properties that lead to it, empty otherwise
     */
    private void walk(MongoMappingContext mappingContext, MongoPersistentEntity<?> entity, String collection,
            String prefix, String namePrefix, Set<Class<?>> onPath, List<EncryptedFieldLocation> found) {
        entity.doWithProperties((PropertyHandler<MongoPersistentProperty>) property -> {
            if (property.isAssociation() || property.isDbReference() || property.isDocumentReference()) {
                return;
            }
            if (property.isUnwrapped()) {
                // An unwrapped type has no document of its own: its fields are stored next to this one's,
                // each with the prefix from the annotation.
                Class<?> unwrappedType = property.getTypeInformation().getRequiredActualType().getType();
                MongoPersistentEntity<?> unwrapped = mappingContext.getPersistentEntity(unwrappedType);
                Unwrapped annotation = property.findAnnotation(Unwrapped.class);
                if (unwrapped != null && annotation != null && onPath.add(unwrappedType)) {
                    walk(mappingContext, unwrapped, collection, prefix, namePrefix + annotation.prefix(), onPath,
                            found);
                    onPath.remove(unwrappedType);
                }
                return;
            }
            String name = namePrefix + property.getFieldName();
            String path = prefix.isEmpty() ? name : prefix + "." + name;
            EncryptedField annotation = property.findAnnotation(EncryptedField.class);
            if (annotation != null) {
                found.add(new EncryptedFieldLocation(collection, path, context(annotation, entity, property),
                        property.getType(), entity.getType(), property.getName()));
                return;
            }
            if (!property.isEntity()) {
                return;
            }
            Class<?> nestedType = property.getTypeInformation().getRequiredActualType().getType();
            if (onPath.contains(nestedType)) {
                return;
            }
            MongoPersistentEntity<?> nested = mappingContext.getPersistentEntity(nestedType);
            if (nested == null) {
                return;
            }
            onPath.add(nestedType);
            walk(mappingContext, nested, collection, property.isMap() ? path + "." + EncryptedFieldLocation.MAP_KEYS : path,
                    "", onPath, found);
            onPath.remove(nestedType);
        });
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
