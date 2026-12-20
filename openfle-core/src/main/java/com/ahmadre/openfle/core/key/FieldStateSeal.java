/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import com.ahmadre.openfle.core.AuthenticationFailedException;
import com.ahmadre.openfle.core.crypto.Xaes256Gcm;
import com.ahmadre.openfle.core.key.FieldModeStore.FieldState;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/**
 * Seals the entries of the register of field modes, so that an entry changed by anyone without the master key is
 * recognised. The seal is an XAES-256-GCM tag over the field, its key scope and its whole state, under a data key of
 * the scope {@value #SCOPE}, which the master key wraps like every other data key. Thread-safe.
 *
 * <p>The seal shows that an instance of the application wrote the entry; it cannot show that the entry is the latest
 * one. Someone who can write to the database can put back an older sealed entry of the same field.
 */
public final class FieldStateSeal {

    /** The key scope of the data keys that seal the register. */
    public static final String SCOPE = "openfle/register";

    private static final String DOMAIN = "openfle-field-state/1";
    private static final byte[] NOTHING = new byte[0];
    private static final int TAG_LENGTH = Xaes256Gcm.NONCE_BYTES + Xaes256Gcm.TAG_BYTES;

    private final DataKeys keys;
    private final SecureRandom random = new SecureRandom();

    /**
     * A seal as stored with an entry.
     *
     * @param keyId the data key of {@value FieldStateSeal#SCOPE} it was made with
     * @param tag the nonce followed by the authentication tag; copied
     */
    public record Seal(UUID keyId, byte[] tag) {

        /** Checks and copies. */
        public Seal {
            Objects.requireNonNull(keyId, "keyId");
            tag = Objects.requireNonNull(tag, "tag").clone();
        }

        /** @return a copy of the nonce followed by the authentication tag */
        @Override
        public byte[] tag() {
            return tag.clone();
        }

        @Override
        public boolean equals(Object other) {
            return other instanceof Seal seal && keyId.equals(seal.keyId) && Arrays.equals(tag, seal.tag);
        }

        @Override
        public int hashCode() {
            return 31 * keyId.hashCode() + Arrays.hashCode(tag);
        }

        @Override
        public String toString() {
            return "Seal[keyId=" + keyId + "]";
        }
    }

    /**
     * Creates the seal.
     *
     * @param keys the data keys; the first seal creates the key of {@value #SCOPE} if there is none
     */
    public FieldStateSeal(DataKeys keys) {
        this.keys = Objects.requireNonNull(keys, "keys");
    }

    /**
     * Seals an entry with the active key of {@value #SCOPE}.
     *
     * @param fieldName the field name
     * @param keyScope the key scope of the field
     * @param state the state to store; {@code since} is sealed in milliseconds, as MongoDB stores a date
     * @return the seal
     */
    public Seal seal(String fieldName, String keyScope, FieldState state) {
        DataKeys.Resolved key = keys.active(SCOPE);
        byte[] nonce = new byte[Xaes256Gcm.NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] tag = key.aead().seal(nonce, NOTHING, associatedData(fieldName, keyScope, state));
        byte[] stored = Arrays.copyOf(nonce, TAG_LENGTH);
        System.arraycopy(tag, 0, stored, Xaes256Gcm.NONCE_BYTES, Xaes256Gcm.TAG_BYTES);
        return new Seal(key.id(), stored);
    }

    /**
     * Checks a seal.
     *
     * @param fieldName the field name
     * @param keyScope the key scope of the field
     * @param state the state as stored
     * @param seal the seal as stored
     * @return whether the seal was made for exactly this field, key scope and state with a key of {@value #SCOPE}
     */
    public boolean verify(String fieldName, String keyScope, FieldState state, Seal seal) {
        Objects.requireNonNull(seal, "seal");
        byte[] stored = seal.tag();
        if (stored.length != TAG_LENGTH) {
            return false;
        }
        Optional<DataKeys.Resolved> key;
        try {
            key = keys.byId(seal.keyId(), Set.of(SCOPE));
        } catch (UnknownDataKeyException | RevokedDataKeyException | AuthenticationFailedException e) {
            return false;
        }
        if (key.isEmpty()) {
            return false;
        }
        try {
            key.get().aead().open(Arrays.copyOf(stored, Xaes256Gcm.NONCE_BYTES),
                    Arrays.copyOfRange(stored, Xaes256Gcm.NONCE_BYTES, TAG_LENGTH),
                    associatedData(fieldName, keyScope, state));
            return true;
        } catch (AuthenticationFailedException e) {
            return false;
        }
    }

    static byte[] associatedData(String fieldName, String keyScope, FieldState state) {
        Objects.requireNonNull(fieldName, "fieldName");
        Objects.requireNonNull(keyScope, "keyScope");
        Objects.requireNonNull(state, "state");
        var bytes = new ByteArrayOutputStream();
        try (var out = new DataOutputStream(bytes)) {
            out.writeUTF(DOMAIN);
            out.writeUTF(keyScope);
            out.writeUTF(fieldName);
            out.writeUTF(state.phase().name());
            out.writeLong(state.since().toEpochMilli());
            out.writeBoolean(state.fresh());
            out.writeUTF(state.confirmedKey() == null ? "" : state.confirmedKey().toString());
            Set<String> places = new TreeSet<>(state.places());
            out.writeInt(places.size());
            for (String place : places) {
                out.writeUTF(place);
            }
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        return bytes.toByteArray();
    }
}
