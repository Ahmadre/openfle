/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core;

import com.ahmadre.openfle.core.crypto.Xaes256Gcm;
import com.ahmadre.openfle.core.format.Algorithm;
import com.ahmadre.openfle.core.format.Envelope;
import com.ahmadre.openfle.core.format.MalformedEnvelopeException;
import com.ahmadre.openfle.core.format.ValueType;
import com.ahmadre.openfle.core.key.DataKeys;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Encrypts and decrypts single field values in format 1. The field name is bound into every value: a value copied
 * into a field with another name does not decrypt. A queryable field ({@link FieldContext#queryable()}) is encrypted
 * with algorithm {@code 0x02} under the data keys of {@link FieldContext#dataKeyScope()}, so the same value gives the
 * same bytes; every field reads values of both algorithms. Thread-safe.
 *
 * <p>A failed check gives the same message for a wrong field, a changed value and a wrong key. Messages name the
 * field and the key id, never a value.
 */
public final class FieldEncryptor {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final DataKeys keys;
    private final Supplier<byte[]> nonceSource;

    /**
     * Creates the encryptor.
     *
     * @param keys the data keys
     */
    public FieldEncryptor(DataKeys keys) {
        this(keys, FieldEncryptor::randomNonce);
    }

    /** For fixed test vectors only. */
    FieldEncryptor(DataKeys keys, Supplier<byte[]> nonceSource) {
        this.keys = Objects.requireNonNull(keys, "keys");
        this.nonceSource = Objects.requireNonNull(nonceSource, "nonceSource");
    }

    /**
     * Encrypts text.
     *
     * @param value the text
     * @param context the field
     * @return the value in format 1
     * @throws IllegalArgumentException if the text cannot be written as UTF-8 without loss (lone surrogates)
     */
    public byte[] encrypt(String value, FieldContext context) {
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(context, "context");
        byte[] plaintext = utf8(value, context);
        try {
            return seal(ValueType.STRING, plaintext, context);
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    /**
     * Encrypts bytes.
     *
     * @param value the bytes
     * @param context the field
     * @return the value in format 1
     */
    public byte[] encrypt(byte[] value, FieldContext context) {
        Objects.requireNonNull(value, "value");
        Objects.requireNonNull(context, "context");
        return seal(ValueType.BYTES, value, context);
    }

    /**
     * Decrypts text.
     *
     * @param stored a value in format 1
     * @param context the field it was read from
     * @return the text
     * @throws MalformedEnvelopeException if the value is not format 1 or holds bytes
     * @throws AuthenticationFailedException if the value was changed, belongs to another field or the key is wrong
     */
    public String decryptString(byte[] stored, FieldContext context) {
        byte[] plaintext = open(ValueType.STRING, stored, context);
        try {
            return new String(plaintext, StandardCharsets.UTF_8);
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    /**
     * Decrypts bytes.
     *
     * @param stored a value in format 1
     * @param context the field it was read from
     * @return the bytes
     * @throws MalformedEnvelopeException if the value is not format 1 or holds text
     * @throws AuthenticationFailedException if the value was changed, belongs to another field or the key is wrong
     */
    public byte[] decryptBytes(byte[] stored, FieldContext context) {
        return open(ValueType.BYTES, stored, context);
    }

    /**
     * @param stored a value in format 1
     * @return the id of the data key it was encrypted with
     */
    public UUID keyIdOf(byte[] stored) {
        return Envelope.parse(stored).keyId();
    }

    /**
     * @param stored a value in format 1
     * @param context the field
     * @return whether the value uses the field's algorithm (deterministic for a queryable field, random otherwise)
     *     and the active data key of {@link FieldContext#dataKeyScope()}
     */
    public boolean isCurrent(byte[] stored, FieldContext context) {
        Objects.requireNonNull(context, "context");
        Envelope envelope = Envelope.parse(stored);
        return envelope.algorithm() == algorithmOf(context)
                && envelope.keyId().equals(keys.active(context.dataKeyScope()).id());
    }

    private byte[] seal(ValueType type, byte[] plaintext, FieldContext context) {
        Algorithm algorithm = algorithmOf(context);
        DataKeys.Resolved key = keys.active(context.dataKeyScope());
        byte[] header = Envelope.header(algorithm, type, key.id());
        byte[] aad = aad(header, context);
        byte[] nonce = context.queryable() ? key.aead().syntheticNonce(aad, plaintext) : nonceSource.get();
        byte[] ciphertext = key.aead().seal(nonce, plaintext, aad);
        return new Envelope(algorithm, type, key.id(), nonce, ciphertext).toBytes();
    }

    private static Algorithm algorithmOf(FieldContext context) {
        return context.queryable() ? Algorithm.XAES_256_GCM_DET : Algorithm.XAES_256_GCM;
    }

    private byte[] open(ValueType expected, byte[] stored, FieldContext context) {
        Objects.requireNonNull(context, "context");
        Envelope envelope = Envelope.parse(stored);
        if (envelope.type() != expected) {
            throw new MalformedEnvelopeException("Field " + context.name() + " holds a value of type "
                    + envelope.type() + " where " + expected + " is expected");
        }
        DataKeys.Resolved key = keys.byId(envelope.keyId());
        try {
            return key.aead().open(envelope.nonce(), envelope.ciphertext(), aad(envelope.header(), context));
        } catch (AuthenticationFailedException e) {
            throw new AuthenticationFailedException(
                    "Authentication failed for field " + context.name() + " with data key " + envelope.keyId());
        }
    }

    /** Header (21 bytes) followed by the field name in UTF-8. */
    private static byte[] aad(byte[] header, FieldContext context) {
        byte[] name = context.name().getBytes(StandardCharsets.UTF_8);
        byte[] aad = Arrays.copyOf(header, header.length + name.length);
        System.arraycopy(name, 0, aad, header.length, name.length);
        return aad;
    }

    private static byte[] utf8(String value, FieldContext context) {
        try {
            ByteBuffer buffer = StandardCharsets.UTF_8.newEncoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .encode(CharBuffer.wrap(value));
            byte[] bytes = new byte[buffer.remaining()];
            buffer.get(bytes);
            if (buffer.hasArray()) {
                Arrays.fill(buffer.array(), (byte) 0);
            }
            return bytes;
        } catch (CharacterCodingException e) {
            throw new IllegalArgumentException(
                    "Field " + context.name() + " holds text that cannot be written as UTF-8 (lone surrogate)");
        }
    }

    private static byte[] randomNonce() {
        byte[] nonce = new byte[Xaes256Gcm.NONCE_BYTES];
        RANDOM.nextBytes(nonce);
        return nonce;
    }
}
