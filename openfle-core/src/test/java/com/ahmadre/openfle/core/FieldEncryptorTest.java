/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowable;

import com.ahmadre.openfle.core.format.Algorithm;
import com.ahmadre.openfle.core.format.Envelope;
import com.ahmadre.openfle.core.format.MalformedEnvelopeException;
import com.ahmadre.openfle.core.format.ValueType;
import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.core.key.InMemoryDataKeyStore;
import com.ahmadre.openfle.core.key.LocalKeyEncryptor;
import com.ahmadre.openfle.core.key.StoredDataKey;
import com.ahmadre.openfle.core.key.UnknownDataKeyException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FieldEncryptorTest {

    private static final byte[] MASTER = filled(32, 0x42);

    private final InMemoryDataKeyStore store = new InMemoryDataKeyStore();
    private final DataKeys keys = keysOver(store);
    private final FieldEncryptor encryptor = new FieldEncryptor(keys);

    @Test
    void encryptThenDecrypt_ofText_roundTrips() {
        var ctx = FieldContext.of("user.totpSecret");

        assertThat(encryptor.decryptString(encryptor.encrypt("s3cret", ctx), ctx)).isEqualTo("s3cret");
    }

    @Test
    void encrypt_writesFormat1WithTheActiveKey() {
        var ctx = new FieldContext("customer.iban", "payment");

        var envelope = Envelope.parse(encryptor.encrypt("DE00", ctx));

        assertThat(envelope.type()).isEqualTo(ValueType.STRING);
        assertThat(envelope.keyId()).isEqualTo(keys.active("payment").id());
    }

    @Test
    void decryptString_underAnotherFieldName_fails() {
        byte[] stored = encryptor.encrypt("s3cret", FieldContext.of("user.totpSecret"));

        assertThatThrownBy(() -> encryptor.decryptString(stored, FieldContext.of("user.recoveryCode")))
                .isInstanceOf(AuthenticationFailedException.class);
    }

    @Test
    void decryptString_underAnotherKeyScope_failsLikeAnyOtherCheck() {
        byte[] random = encryptor.encrypt("s3cret", new FieldContext("customer.iban", "payment"));
        byte[] queryable = new FieldEncryptor(keys).encrypt("s3cret", new FieldContext("customer.iban", "payment", true));
        assertThat(Envelope.parse(queryable).algorithm()).isEqualTo(Algorithm.XAES_256_GCM_DET);
        var otherScope = new FieldContext("customer.iban", "crm");

        Throwable a = catchThrowable(() -> encryptor.decryptString(random, otherScope));
        Throwable b = catchThrowable(() -> encryptor.decryptString(queryable, otherScope));
        Throwable c = catchThrowable(() -> encryptor.decryptString(queryable,
                new FieldContext("customer.iban", "crm", true)));

        assertThat(List.of(a, b, c)).allSatisfy(e -> assertThat(e).isInstanceOf(AuthenticationFailedException.class)
                .hasMessage("Authentication failed for field customer.iban with data key " + encryptor.keyIdOf(
                        e == a ? random : queryable)));
    }

    @Test
    void decryptString_inOwnScope_readsRandomAndQueryableValues() {
        var random = new FieldContext("customer.iban", "payment");
        var queryable = new FieldContext("customer.iban", "payment", true);

        byte[] det = new FieldEncryptor(keys).encrypt("a", queryable);
        byte[] rnd = encryptor.encrypt("b", random);

        assertThat(Envelope.parse(det).algorithm()).isEqualTo(Algorithm.XAES_256_GCM_DET);
        assertThat(encryptor.decryptString(det, random)).isEqualTo("a");
        assertThat(encryptor.decryptString(rnd, queryable)).isEqualTo("b");
    }

    @Test
    void encrypt_ofTextWithLoneSurrogate_throws_insteadOfAlteringIt() {
        assertThatThrownBy(() -> encryptor.encrypt("a\uD800b", FieldContext.of("f")))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("f")
                .hasMessageNotContaining("a\uD800b");
    }

    @Test
    void encryptThenDecrypt_of5MegabyteValue_roundTrips() {
        byte[] big = new byte[5 * 1024 * 1024];
        new Random(1).nextBytes(big);
        var ctx = FieldContext.of("blob");

        assertThat(encryptor.decryptBytes(encryptor.encrypt(big, ctx), ctx)).isEqualTo(big);
    }

    @Test
    void failureMessages_areTheSame_forWrongFieldTamperedValueAndWrongKey() {
        var ctx = FieldContext.of("f");
        byte[] wrongField = encryptor.encrypt("value", FieldContext.of("g"));
        byte[] tampered = encryptor.encrypt("value", ctx);
        tampered[tampered.length - 1] ^= 1;
        byte[] good = encryptor.encrypt("value", ctx);
        UUID keyId = encryptor.keyIdOf(good);
        var otherStore = new InMemoryDataKeyStore();
        var otherMaster = new LocalKeyEncryptor(Map.of("m", MASTER), "m");
        otherStore.insertActive(new StoredDataKey(keyId, "default", StoredDataKey.State.ACTIVE, "m",
                otherMaster.wrap(filled(32, 0x77), DataKeys.wrapAad(keyId, "default")),
                java.time.Instant.EPOCH, null));
        var withWrongKey = new FieldEncryptor(keysOver(otherStore));

        Throwable a = catchThrowable(() -> encryptor.decryptString(wrongField, ctx));
        Throwable b = catchThrowable(() -> encryptor.decryptString(tampered, ctx));
        Throwable c = catchThrowable(() -> withWrongKey.decryptString(good, ctx));

        assertThat(List.of(a, b, c)).allSatisfy(e -> assertThat(e).isInstanceOf(AuthenticationFailedException.class));
        assertThat(a.getMessage()).isEqualTo(b.getMessage()).isEqualTo(c.getMessage())
                .contains("f").contains(keyId.toString());
    }

    @Test
    void encrypt_ofSameValueTwice_differs() {
        var ctx = FieldContext.of("f");

        assertThat(encryptor.encrypt("same", ctx)).isNotEqualTo(encryptor.encrypt("same", ctx));
    }

    @Test
    void encrypt_ofEmptyString_roundTrips() {
        var ctx = FieldContext.of("f");

        assertThat(encryptor.decryptString(encryptor.encrypt("", ctx), ctx)).isEmpty();
    }

    @Test
    void encrypt_yieldsValue61BytesLongerThanPlaintext() {
        var ctx = FieldContext.of("f");

        assertThat(encryptor.encrypt("äbc", ctx)).hasSize("äbc".getBytes(StandardCharsets.UTF_8).length + 61);
        assertThat(encryptor.encrypt(new byte[7], ctx)).hasSize(7 + 61);
    }

    @Test
    void decryptString_ofBytesValue_throws() {
        var ctx = FieldContext.of("f");
        byte[] stored = encryptor.encrypt(new byte[] {1, 2}, ctx);

        assertThatThrownBy(() -> encryptor.decryptString(stored, ctx))
                .isInstanceOf(MalformedEnvelopeException.class)
                .hasMessageContaining("f");
    }

    @Test
    void decryptBytes_ofStringValue_throws() {
        var ctx = FieldContext.of("f");
        byte[] stored = encryptor.encrypt("x", ctx);

        assertThatThrownBy(() -> encryptor.decryptBytes(stored, ctx)).isInstanceOf(MalformedEnvelopeException.class);
    }

    @Test
    void decrypt_ofMalformedValue_throws() {
        assertThatThrownBy(() -> encryptor.decryptString(new byte[60], FieldContext.of("f")))
                .isInstanceOf(MalformedEnvelopeException.class);
    }

    @Test
    void decrypt_afterRotation_stillReadsOldValue() {
        var ctx = FieldContext.of("f");
        byte[] stored = encryptor.encrypt("old", ctx);

        keys.rotate("default");

        assertThat(encryptor.decryptString(stored, ctx)).isEqualTo("old");
    }

    @Test
    void isCurrent_afterRotation_isFalse() {
        var ctx = FieldContext.of("f");
        byte[] stored = encryptor.encrypt("old", ctx);
        assertThat(encryptor.isCurrent(stored, ctx)).isTrue();

        keys.rotate("default");

        assertThat(encryptor.isCurrent(stored, ctx)).isFalse();
        assertThat(encryptor.isCurrent(encryptor.encrypt("new", ctx), ctx)).isTrue();
    }

    @Test
    void isCurrent_ofValueFromOtherScope_isFalse() {
        byte[] stored = encryptor.encrypt("x", new FieldContext("f", "a"));

        assertThat(encryptor.isCurrent(stored, new FieldContext("f", "b"))).isFalse();
    }

    @Test
    void keyIdOf_returnsTheIdInTheValue() {
        var ctx = FieldContext.of("f");

        assertThat(encryptor.keyIdOf(encryptor.encrypt("x", ctx))).isEqualTo(keys.active("default").id());
    }

    @Test
    void decrypt_ofValueWithUnknownKeyId_throwsWithTheId() {
        var ctx = FieldContext.of("f");
        var original = Envelope.parse(encryptor.encrypt("x", ctx));
        UUID unknown = UUID.fromString("11111111-2222-3333-4444-555555555555");
        byte[] stored = new Envelope(original.algorithm(), original.type(), unknown, original.nonce(),
                original.ciphertext()).toBytes();

        assertThatThrownBy(() -> encryptor.decryptString(stored, ctx))
                .isInstanceOf(UnknownDataKeyException.class)
                .hasMessageContaining(unknown.toString());
    }

    @Test
    void exceptionMessages_neverContainPlaintext() {
        String plaintext = "Top-Secret-Plaintext-4711";
        var ctx = FieldContext.of("f");
        byte[] stored = encryptor.encrypt(plaintext, ctx);
        byte[] tampered = stored.clone();
        tampered[50] ^= 1;
        byte[] bytesValue = encryptor.encrypt(plaintext.getBytes(StandardCharsets.UTF_8), ctx);

        List<Throwable> errors = List.of(
                catchThrowable(() -> encryptor.decryptString(stored, FieldContext.of("g"))),
                catchThrowable(() -> encryptor.decryptString(tampered, ctx)),
                catchThrowable(() -> encryptor.decryptString(bytesValue, ctx)),
                catchThrowable(() -> encryptor.encrypt(plaintext + "\uDC00", ctx)));

        for (Throwable error : errors) {
            String text = error.getMessage() + error;
            assertThat(text).doesNotContain(plaintext)
                    .doesNotContainIgnoringCase(Hex.encode(stored).substring(42, 90))
                    .doesNotContain(Base64.getEncoder().encodeToString(stored).substring(30, 60));
        }
    }

    @Test
    void fieldContext_withInvalidName_throws() {
        for (String name : List.of("", "a".repeat(129), "with space", "umläut", "slash/no")) {
            assertThatThrownBy(() -> FieldContext.of(name)).isInstanceOf(IllegalArgumentException.class);
        }
        assertThatThrownBy(() -> new FieldContext("f", "s".repeat(65))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new FieldContext("f", "")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fieldContext_atTheLimits_isAccepted() {
        assertThat(FieldContext.of("a".repeat(128)).name()).hasSize(128);
        assertThat(new FieldContext("A-z_0.9", "s".repeat(64)).keyScope()).hasSize(64);
        assertThat(FieldContext.of("x").keyScope()).isEqualTo("default");
    }

    // Queryable fields: algorithm 0x02 under the key scope <scope>/det

    private static final FieldContext Q = new FieldContext("customer.email", "default", true);
    private static final FieldContext R = new FieldContext("customer.email", "default");

    /** An instance with its own register of field modes, where customer.email stays random. */
    private final FieldEncryptor randomOnly = new FieldEncryptor(keys);

    @Test
    void fieldContext_twoArgumentConstructor_isNotQueryable() {
        assertThat(R.queryable()).isFalse();
        assertThat(R.dataKeyScope()).isEqualTo("default");
        assertThat(Q.dataKeyScope()).isEqualTo("default" + FieldContext.QUERYABLE_SUFFIX).isEqualTo("default/det");
        assertThatThrownBy(() -> new FieldContext("f", "default/det", true)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void queryable_sameValueSameField_givesIdenticalBytes() {
        byte[] a = encryptor.encrypt("ann@example.org", Q);
        byte[] b = encryptor.encrypt("ann@example.org", Q);

        assertThat(a).isEqualTo(b);
        assertThat(a[3]).isEqualTo((byte) 0x02);
        assertThat(encryptor.decryptString(a, Q)).isEqualTo("ann@example.org");
    }

    @Test
    void queryable_otherValue_otherField_otherScope_otherType_differ() {
        byte[] base = encryptor.encrypt("ann", Q);

        assertThat(encryptor.encrypt("anne", Q)).isNotEqualTo(base);
        assertThat(encryptor.encrypt("ann", new FieldContext("customer.mail", "default", true))).isNotEqualTo(base);
        assertThat(encryptor.encrypt("ann", new FieldContext("customer.email", "crm", true))).isNotEqualTo(base);
        assertThat(encryptor.encrypt("ann".getBytes(StandardCharsets.UTF_8), Q)).isNotEqualTo(base);
        // the nonce itself differs, not only the tag: one data key never sees one nonce with two messages
        byte[] nonce = Envelope.parse(base).nonce();
        assertThat(Envelope.parse(encryptor.encrypt("anne", Q)).nonce()).isNotEqualTo(nonce);
        assertThat(Envelope.parse(encryptor.encrypt("ann", new FieldContext("customer.mail", "default", true))).nonce())
                .isNotEqualTo(nonce);
        assertThat(Envelope.parse(encryptor.encrypt("ann".getBytes(StandardCharsets.UTF_8), Q)).nonce())
                .isNotEqualTo(nonce);
    }

    @Test
    void queryable_valueCopiedToAnotherField_isRejected() {
        byte[] stored = encryptor.encrypt("ann", Q);

        assertThatThrownBy(() -> encryptor.decryptString(stored, new FieldContext("customer.mail", "default", true)))
                .isInstanceOf(AuthenticationFailedException.class);
    }

    @Test
    void queryable_usesItsOwnDataKeyScope() {
        randomOnly.encrypt("a", R);
        encryptor.encrypt("a", Q);

        assertThat(store.findAll()).extracting(StoredDataKey::scope).containsExactlyInAnyOrder("default", "default/det");
        assertThat(encryptor.keyIdOf(encryptor.encrypt("a", Q))).isEqualTo(keys.active("default/det").id());
    }

    @Test
    void rotatingTheRandomScope_leavesQueryableValuesCurrent() {
        byte[] queryable = encryptor.encrypt("ann", Q);
        byte[] random = randomOnly.encrypt("ann", R);

        keys.rotate("default");

        assertThat(encryptor.isCurrent(queryable, Q)).isTrue();
        assertThat(encryptor.encrypt("ann", Q)).isEqualTo(queryable);
        assertThat(randomOnly.isCurrent(random, R)).isFalse();
    }

    @Test
    void eachModeReadsTheOther_butIsNotCurrent() {
        byte[] queryable = encryptor.encrypt("ann", Q);
        byte[] random = randomOnly.encrypt("ann", R);

        assertThat(randomOnly.decryptString(queryable, R)).isEqualTo("ann");
        assertThat(encryptor.decryptString(random, Q)).isEqualTo("ann");
        assertThat(randomOnly.isCurrent(queryable, R)).isFalse();
        assertThat(encryptor.isCurrent(random, Q)).isFalse();
        assertThat(encryptor.isCurrent(queryable, Q)).isTrue();
        assertThat(randomOnly.isCurrent(random, R)).isTrue();
    }

    @Test
    void isCurrent_ofQueryableValueWithTheRandomKeyId_isFalse() {
        byte[] random = randomOnly.encrypt("ann", R);
        byte[] forged = random.clone();
        forged[3] = 0x02;

        assertThat(randomOnly.isCurrent(forged, R)).isFalse();
    }

    @Test
    void emptyValue_roundTripsDeterministically() {
        byte[] text = encryptor.encrypt("", Q);
        byte[] bytes = encryptor.encrypt(new byte[0], Q);

        assertThat(text).hasSize(61).isEqualTo(encryptor.encrypt("", Q)).isNotEqualTo(bytes);
        assertThat(bytes).hasSize(61).isEqualTo(encryptor.encrypt(new byte[0], Q));
        assertThat(encryptor.decryptString(text, Q)).isEmpty();
        assertThat(encryptor.decryptBytes(bytes, Q)).isEmpty();
    }

    @Test
    void fiveMegabytes_roundTrips() {
        byte[] big = new byte[5 * 1024 * 1024];
        new Random(2).nextBytes(big);

        byte[] stored = encryptor.encrypt(big, Q);

        assertThat(stored).isEqualTo(encryptor.encrypt(big, Q));
        assertThat(encryptor.decryptBytes(stored, Q)).isEqualTo(big);
    }

    private static DataKeys keysOver(InMemoryDataKeyStore store) {
        return new DataKeys(store, new LocalKeyEncryptor(Map.of("m", MASTER), "m"), Duration.ofMinutes(5),
                Clock.systemUTC());
    }

    private static byte[] filled(int length, int value) {
        byte[] bytes = new byte[length];
        Arrays.fill(bytes, (byte) value);
        return bytes;
    }
}
