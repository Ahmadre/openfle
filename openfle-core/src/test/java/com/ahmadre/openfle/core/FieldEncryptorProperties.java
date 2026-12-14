/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.core.key.InMemoryDataKeyStore;
import com.ahmadre.openfle.core.key.LocalKeyEncryptor;
import java.time.Clock;
import java.time.Duration;
import java.util.Arrays;
import java.util.Map;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Assume;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.IntRange;
import net.jqwik.api.constraints.Size;

class FieldEncryptorProperties {

    private static final String NAME_CHARS =
            "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789._-";

    private final FieldEncryptor encryptor = new FieldEncryptor(new DataKeys(new InMemoryDataKeyStore(),
            new LocalKeyEncryptor(Map.of("m", filled(32, 0x24)), "m"), Duration.ofMinutes(5), Clock.systemUTC()));

    @Property(tries = 300)
    void encryptThenDecrypt_ofAnyValidText_roundTrips(@ForAll("texts") String value, @ForAll("names") String name) {
        var ctx = FieldContext.of(name);

        assertThat(encryptor.decryptString(encryptor.encrypt(value, ctx), ctx)).isEqualTo(value);
    }

    @Property(tries = 300)
    void encryptThenDecrypt_ofAnyBytes_roundTrips(@ForAll @Size(max = 512) byte[] value) {
        var ctx = FieldContext.of("bytes");

        assertThat(encryptor.decryptBytes(encryptor.encrypt(value, ctx), ctx)).isEqualTo(value);
    }

    @Property(tries = 1000)
    void decrypt_withAnyFlippedBit_throwsFieldEncryptionException(@ForAll("texts") String value,
            @ForAll @IntRange(min = 0, max = Integer.MAX_VALUE) int position) {
        var ctx = FieldContext.of("f");
        byte[] stored = encryptor.encrypt(value, ctx);
        int bit = position % (stored.length * 8);
        stored[bit / 8] ^= (byte) (1 << (bit % 8));

        assertThatThrownBy(() -> encryptor.decryptString(stored, ctx)).isInstanceOf(FieldEncryptionException.class);
    }

    @Property(tries = 300)
    void decrypt_underAnyOtherFieldName_fails(@ForAll("texts") String value, @ForAll("names") String written,
            @ForAll("names") String read) {
        Assume.that(!written.equals(read));
        byte[] stored = encryptor.encrypt(value, FieldContext.of(written));

        assertThatThrownBy(() -> encryptor.decryptString(stored, FieldContext.of(read)))
                .isInstanceOf(AuthenticationFailedException.class);
    }

    @Property(tries = 300)
    void queryable_ofAnyText_roundTripsAndIsDeterministic(@ForAll("texts") String value, @ForAll("names") String name) {
        var ctx = new FieldContext(name, "default", true);
        byte[] stored = encryptor.encrypt(value, ctx);

        assertThat(encryptor.encrypt(value, ctx)).isEqualTo(stored);
        assertThat(encryptor.decryptString(stored, ctx)).isEqualTo(value);
    }

    @Property(tries = 300)
    void queryable_ofAnyBytes_roundTripsAndIsDeterministic(@ForAll @Size(max = 512) byte[] value,
            @ForAll("names") String name) {
        var ctx = new FieldContext(name, "default", true);
        byte[] stored = encryptor.encrypt(value, ctx);

        assertThat(encryptor.encrypt(value, ctx)).isEqualTo(stored);
        assertThat(encryptor.decryptBytes(stored, ctx)).isEqualTo(value);
    }

    @Property(tries = 1000)
    void queryable_withAnyFlippedBit_throwsFieldEncryptionException(@ForAll("texts") String value,
            @ForAll @IntRange(min = 0, max = Integer.MAX_VALUE) int position) {
        var ctx = new FieldContext("f", "default", true);
        byte[] stored = encryptor.encrypt(value, ctx);
        int bit = position % (stored.length * 8);
        stored[bit / 8] ^= (byte) (1 << (bit % 8));

        assertThatThrownBy(() -> encryptor.decryptString(stored, ctx)).isInstanceOf(FieldEncryptionException.class);
    }

    @Provide
    Arbitrary<String> texts() {
        Arbitrary<Integer> codePoints = Arbitraries.oneOf(
                Arbitraries.integers().between(0, 0x7F),
                Arbitraries.integers().between(0x80, 0xD7FF),
                Arbitraries.integers().between(0xE000, 0x10FFFF));
        return codePoints.list().ofMaxSize(64).map(list -> {
            var builder = new StringBuilder();
            list.forEach(builder::appendCodePoint);
            return builder.toString();
        });
    }

    @Provide
    Arbitrary<String> names() {
        return Arbitraries.strings().withChars(NAME_CHARS).ofMinLength(1).ofMaxLength(128);
    }

    private static byte[] filled(int length, int value) {
        byte[] bytes = new byte[length];
        Arrays.fill(bytes, (byte) value);
        return bytes;
    }
}
