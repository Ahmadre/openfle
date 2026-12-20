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
import com.ahmadre.openfle.core.key.FieldModeStore;
import com.ahmadre.openfle.core.key.InMemoryFieldModeStore;
import com.ahmadre.openfle.core.key.KeyChangeInProgressException;
import java.nio.ByteBuffer;
import java.nio.CharBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.Arrays;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Encrypts and decrypts single field values in format 1. The field name is bound into every value: a value copied
 * into a field with another name does not decrypt. A value decrypts only with a data key of the field's key scope or
 * of its queryable scope, so it does not decrypt in a field with the same name and another key scope either. A queryable field ({@link FieldContext#queryable()}) is encrypted
 * with algorithm {@code 0x02} under the data keys of {@link FieldContext#dataKeyScope()}, so the same value gives the
 * same bytes; every field reads values of both algorithms.
 *
 * <p>Whether a field is written in the searchable form is decided by the register of field modes
 * ({@link FieldModes}), not by the context alone: every instance follows the register, so values written by an
 * instance with another configuration are still found. While the data key of a queryable scope is being replaced, the
 * queryable fields of that scope are readable but neither written nor searched ({@link KeyChangeInProgressException});
 * {@link #reencrypt(byte[], FieldContext)} moves their values to the new key. Thread-safe.
 *
 * <p>A failed check gives the same message for a wrong field, a changed value and a wrong key. Messages name the
 * field and the key id, never a value.
 */
public final class FieldEncryptor {

    private static final SecureRandom RANDOM = new SecureRandom();

    private final DataKeys keys;
    private final FieldModes modes;
    private final Supplier<byte[]> nonceSource;

    /**
     * Creates the encryptor with a register of field modes in memory, for a single instance.
     *
     * @param keys the data keys
     */
    public FieldEncryptor(DataKeys keys) {
        this(keys, FieldEncryptor::randomNonce);
    }

    /**
     * Creates the encryptor.
     *
     * @param keys the data keys
     * @param modes this instance's view of the shared register of field modes
     */
    public FieldEncryptor(DataKeys keys, FieldModes modes) {
        this(keys, modes, FieldEncryptor::randomNonce);
    }

    /** For fixed test vectors only. */
    FieldEncryptor(DataKeys keys, Supplier<byte[]> nonceSource) {
        this(keys, new FieldModes(new InMemoryFieldModeStore(), keys.cacheTtl(), keys.clock(), System::nanoTime),
                nonceSource);
    }

    private FieldEncryptor(DataKeys keys, FieldModes modes, Supplier<byte[]> nonceSource) {
        this.keys = Objects.requireNonNull(keys, "keys");
        this.modes = Objects.requireNonNull(modes, "modes");
        this.nonceSource = Objects.requireNonNull(nonceSource, "nonceSource");
    }

    /**
     * Encrypts text in the mode the register of field modes names for the field.
     *
     * @param value the text
     * @param context the field
     * @return the value in format 1
     * @throws IllegalArgumentException if the text cannot be written as UTF-8 without loss (lone surrogates)
     * @throws KeyChangeInProgressException if the field is written searchable and its data key is being replaced
     */
    public byte[] encrypt(String value, FieldContext context) {
        Objects.requireNonNull(value, "value");
        return sealText(value, writable(context));
    }

    /**
     * Encrypts bytes in the mode the register of field modes names for the field.
     *
     * @param value the bytes
     * @param context the field
     * @return the value in format 1
     * @throws KeyChangeInProgressException if the field is written searchable and its data key is being replaced
     */
    public byte[] encrypt(byte[] value, FieldContext context) {
        Objects.requireNonNull(value, "value");
        return seal(ValueType.BYTES, value, writable(context));
    }

    /**
     * Encrypts a stored value again in the mode the register of field modes names for the field, under the active
     * key of that mode's scope. For migrations: works while the data key of the field is being replaced, and takes
     * only a value that decrypts in this field, so it cannot bring in a new value.
     *
     * @param stored a value in format 1 from this field
     * @param context the field
     * @return the same text or bytes in format 1
     * @throws MalformedEnvelopeException if the value is not format 1
     * @throws AuthenticationFailedException if the value was changed, belongs to another field or the key is wrong
     */
    public byte[] reencrypt(byte[] stored, FieldContext context) {
        Objects.requireNonNull(context, "context");
        ValueType type = Envelope.parse(stored).type();
        byte[] plaintext = open(type, stored, context);
        try {
            return seal(type, plaintext, modes.effective(context));
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
    }

    /**
     * Whether a migration may move a stored value of the field to the active key now. Not for a queryable field
     * whose data key is being replaced, until the moment the replacement settles: until then other instances may
     * still search with the old key and would miss a value already moved.
     *
     * @param context the field
     * @return {@code false} while the value has to stay under the key it has
     */
    public boolean mayMoveToActiveKey(FieldContext context) {
        Objects.requireNonNull(context, "context");
        FieldContext effective = modes.effective(context);
        if (!effective.queryable()) {
            return true;
        }
        String scope = effective.dataKeyScope();
        return !keys.isChanging(scope) || !keys.clock().instant().isBefore(keys.settledAt(scope));
    }

    private FieldContext writable(FieldContext context) {
        Objects.requireNonNull(context, "context");
        FieldContext effective = modes.effective(context);
        if (effective.queryable() && keys.isChanging(effective.dataKeyScope())) {
            throw new KeyChangeInProgressException(context.name(), context.keyScope());
        }
        return effective;
    }

    /**
     * The value to search a queryable field for: byte for byte the stored value of the same text in that field.
     *
     * @param value the text to search for
     * @param context the field, configured queryable
     * @return the search value
     * @throws IllegalArgumentException if the field is not configured queryable
     * @throws QueryableFieldNotReadyException if a search could miss values (see {@link FieldModes#isSearchable}),
     *     also while the scope of the field holds more than one data key
     */
    public byte[] searchValue(String value, FieldContext context) {
        Objects.requireNonNull(value, "value");
        checkSearchable(context);
        return sealText(value, context);
    }

    /**
     * The value to search a queryable field for: byte for byte the stored value of the same bytes in that field.
     *
     * @param value the bytes to search for
     * @param context the field, configured queryable
     * @return the search value
     * @throws IllegalArgumentException if the field is not configured queryable
     * @throws QueryableFieldNotReadyException if a search could miss values (see {@link FieldModes#isSearchable}),
     *     also while the scope of the field holds more than one data key
     */
    public byte[] searchValue(byte[] value, FieldContext context) {
        Objects.requireNonNull(value, "value");
        checkSearchable(context);
        return seal(ValueType.BYTES, value, context);
    }

    /**
     * Records in the register that every value of this application's places of the field is searchable under the
     * active key of its queryable scope. Call it only after a migration run without failed and without skipped values
     * for the field; see {@link FieldModes#confirmSearchable(FieldContext, UUID, Instant)} for when it is refused.
     *
     * @param context the field
     * @param runStartedAt when that migration run began, by the clock of {@link #modes()}
     * @return whether the register recorded the confirmation
     */
    public boolean confirmSearchable(FieldContext context, Instant runStartedAt) {
        Objects.requireNonNull(context, "context");
        if (!modes.state(context).deterministic()) {
            return false;
        }
        return modes.confirmSearchable(context, keys.active(queryable(context).dataKeyScope()).id(), runStartedAt);
    }

    /**
     * @param context the field, configured queryable
     * @return whether {@link #searchValue(String, FieldContext)} would give a value now instead of refusing
     */
    public boolean isSearchable(FieldContext context) {
        Objects.requireNonNull(context, "context");
        String scope = context.dataKeyScope();
        return context.queryable() && modes.isSearchable(context, keys.active(scope).id()) && !keys.isChanging(scope);
    }

    /**
     * @param context the field
     * @param place a place of the field, {@code <collection>:<path>}
     * @return whether the register confirms the place as searchable under the active key, and that key is not being
     *     replaced: every value there should then be current
     */
    public boolean isConfirmedAt(FieldContext context, String place) {
        Objects.requireNonNull(context, "context");
        Objects.requireNonNull(place, "place");
        FieldModeStore.FieldState state = modes.state(context);
        if (state.phase() != FieldModeStore.Phase.QUERYABLE || !state.places().contains(place)) {
            return false;
        }
        String scope = queryable(context).dataKeyScope();
        return keys.active(scope).id().equals(state.confirmedKey()) && !keys.isChanging(scope);
    }

    private static FieldContext queryable(FieldContext context) {
        return context.queryable() ? context : new FieldContext(context.name(), context.keyScope(), true);
    }

    /**
     * @return this instance's view of the register of field modes
     */
    public FieldModes modes() {
        return modes;
    }

    private void checkSearchable(FieldContext context) {
        Objects.requireNonNull(context, "context");
        if (!context.queryable()) {
            throw new IllegalArgumentException("Field " + context.name() + " is not queryable");
        }
        String scope = context.dataKeyScope();
        if (!modes.isSearchable(context, keys.active(scope).id()) || keys.isChanging(scope)) {
            throw new QueryableFieldNotReadyException(context.name());
        }
    }

    private byte[] sealText(String value, FieldContext context) {
        byte[] plaintext = utf8(value, context);
        try {
            return seal(ValueType.STRING, plaintext, context);
        } finally {
            Arrays.fill(plaintext, (byte) 0);
        }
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
     * @return whether the value uses the algorithm of the field's mode in the register (deterministic or random)
     *     and the active data key of that mode's scope
     */
    public boolean isCurrent(byte[] stored, FieldContext context) {
        Objects.requireNonNull(context, "context");
        context = modes.effective(context);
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
        String scope = keys.scopeOf(envelope.keyId());
        if (!scope.equals(context.keyScope()) && !scope.equals(context.keyScope() + FieldContext.QUERYABLE_SUFFIX)) {
            throw authenticationFailed(context, envelope);
        }
        try {
            return key.aead().open(envelope.nonce(), envelope.ciphertext(), aad(envelope.header(), context));
        } catch (AuthenticationFailedException e) {
            throw authenticationFailed(context, envelope);
        }
    }

    private static AuthenticationFailedException authenticationFailed(FieldContext context, Envelope envelope) {
        return new AuthenticationFailedException(
                "Authentication failed for field " + context.name() + " with data key " + envelope.keyId());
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
