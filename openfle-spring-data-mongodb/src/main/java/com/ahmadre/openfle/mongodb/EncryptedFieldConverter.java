/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import com.ahmadre.openfle.core.FieldContext;
import com.ahmadre.openfle.core.FieldEncryptor;
import com.ahmadre.openfle.core.LegacyValueReader;
import com.ahmadre.openfle.core.format.Envelope;
import com.ahmadre.openfle.core.format.MalformedEnvelopeException;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import org.bson.BsonBinarySubType;
import org.bson.types.Binary;
import org.springframework.data.mongodb.core.convert.MongoConversionContext;
import org.springframework.data.mongodb.core.convert.MongoConversionContext.OperatorContext;
import org.springframework.data.mongodb.core.convert.MongoValueConverter;

/**
 * Encrypts one annotated property on the way to MongoDB and decrypts it on the way back. Created by
 * {@link EncryptedFieldConverterFactory} with everything it needs; there is deliberately no constructor without
 * arguments, so Spring Data cannot create it on its own.
 */
public final class EncryptedFieldConverter implements MongoValueConverter<Object, Object> {

    private static final Set<String> PASS_THROUGH_QUERY_OPERATORS = Set.of("$exists", "$type");
    private static final Set<String> EQUALITY_OPERATORS = Set.of("$eq", "$ne", "$in", "$nin");

    private final FieldEncryptor encryptor;
    private final FieldContext context;
    private final Class<?> javaType;
    private final PlaintextRead plaintextRead;
    private final List<LegacyValueReader> legacyReaders;

    EncryptedFieldConverter(FieldEncryptor encryptor, FieldContext context, Class<?> javaType,
            PlaintextRead plaintextRead, List<LegacyValueReader> legacyReaders) {
        this.encryptor = Objects.requireNonNull(encryptor, "encryptor");
        this.context = Objects.requireNonNull(context, "context");
        this.javaType = Objects.requireNonNull(javaType, "javaType");
        this.plaintextRead = Objects.requireNonNull(plaintextRead, "plaintextRead");
        this.legacyReaders = List.copyOf(legacyReaders);
        if (javaType != String.class && javaType != byte[].class) {
            throw new IllegalArgumentException(
                    "Field " + context.name() + " is of type " + javaType.getTypeName()
                            + "; only String and byte[] can be encrypted");
        }
    }

    /** @return the field this converter encrypts */
    public FieldContext fieldContext() {
        return context;
    }

    @Override
    public Object write(Object value, MongoConversionContext conversionContext) {
        OperatorContext operator = conversionContext.getOperatorContext();
        if (operator != null && !operator.isWriteOperation()) {
            return query(operator.operator(), value);
        }
        if (javaType == String.class && value instanceof String text) {
            return new Binary(Envelope.BSON_SUBTYPE, encryptor.encrypt(text, context));
        }
        if (javaType == byte[].class && value instanceof byte[] bytes) {
            return new Binary(Envelope.BSON_SUBTYPE, encryptor.encrypt(bytes, context));
        }
        if (operator != null && isUnsetOperand(value)) {
            return value;
        }
        throw new IllegalArgumentException("Field " + context.name() + " of type " + javaType.getSimpleName()
                + " cannot store a value of type " + (value == null ? "null" : value.getClass().getTypeName())
                + "; it would be stored unencrypted");
    }

    /**
     * A value in a query: {@code $exists} and {@code $type} pass unchanged; a queryable field compared for equality
     * gets the stored form of the value; everything else is refused before anything is sent.
     */
    private Object query(String operator, Object value) {
        if (PASS_THROUGH_QUERY_OPERATORS.contains(operator)) {
            return value;
        }
        if (value instanceof Pattern) {
            throw new EncryptedFieldNotQueryableException(context.name(), "$regex", context.queryable());
        }
        if (!context.queryable() || !EQUALITY_OPERATORS.contains(operator)) {
            throw new EncryptedFieldNotQueryableException(context.name(), operator, context.queryable());
        }
        if (value == null) {
            return null;
        }
        if (javaType == String.class && value instanceof String text) {
            return new Binary(Envelope.BSON_SUBTYPE, encryptor.searchValue(text, context));
        }
        if (javaType == byte[].class && value instanceof byte[] bytes) {
            return new Binary(Envelope.BSON_SUBTYPE, encryptor.searchValue(bytes, context));
        }
        throw new IllegalArgumentException("Field " + context.name() + " of type " + javaType.getSimpleName()
                + " cannot be compared with a value of type " + value.getClass().getTypeName());
    }

    @Override
    public Object read(Object value, MongoConversionContext conversionContext) {
        if (value instanceof Binary binary && binary.getType() == Envelope.BSON_SUBTYPE) {
            return javaType == String.class
                    ? encryptor.decryptString(binary.getData(), context)
                    : encryptor.decryptBytes(binary.getData(), context);
        }
        for (LegacyValueReader reader : legacyReaders) {
            if (reader.supports(value, context)) {
                return checked(reader.read(value, context));
            }
        }
        Object plaintext = plaintext(value);
        if (plaintext == null) {
            throw new MalformedEnvelopeException("Field " + context.name() + " holds a value of type "
                    + value.getClass().getTypeName() + " that is neither format 1 nor plaintext");
        }
        if (plaintextRead == PlaintextRead.REJECT) {
            throw new PlaintextRejectedException(context.name());
        }
        return plaintext;
    }

    /**
     * In an update Spring Data names the path but not the operator, so {@code $unset} cannot be told from
     * {@code $set}. Only the operand {@code Update.unset} sends ({@code 1}) and the {@code true} common in
     * hand-written updates pass; any other number or boolean would be stored in the clear by {@code $set}.
     */
    private static boolean isUnsetOperand(Object value) {
        return Integer.valueOf(1).equals(value) || Boolean.TRUE.equals(value);
    }

    private Object plaintext(Object value) {
        if (javaType == String.class && value instanceof String text) {
            return text;
        }
        if (javaType == byte[].class && value instanceof byte[] bytes) {
            return bytes;
        }
        if (javaType == byte[].class && value instanceof Binary binary
                && binary.getType() == BsonBinarySubType.BINARY.getValue()) {
            return binary.getData();
        }
        return null;
    }

    private Object checked(Object value) {
        if (!javaType.isInstance(value)) {
            throw new MalformedEnvelopeException("Legacy reader returned a value of type "
                    + (value == null ? "null" : value.getClass().getTypeName()) + " for field " + context.name());
        }
        return value;
    }
}
