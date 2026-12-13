/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.AuthenticationFailedException;
import com.ahmadre.openfle.core.Hex;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class LocalKeyEncryptorTest {

    private static final byte[] MASTER = filled(32, 0x5a);
    private static final byte[] DATA_KEY = filled(32, 0x11);
    private static final byte[] AAD = "aad".getBytes(StandardCharsets.UTF_8);

    private final LocalKeyEncryptor encryptor = new LocalKeyEncryptor(Map.of("m1", MASTER), "m1");

    @Test
    void wrap_thenUnwrap_returnsKey() {
        byte[] wrapped = encryptor.wrap(DATA_KEY, AAD);

        assertThat(encryptor.unwrap("m1", wrapped, AAD)).isEqualTo(DATA_KEY);
    }

    @Test
    void wrap_yields72Bytes() {
        assertThat(encryptor.wrap(DATA_KEY, AAD)).hasSize(72);
    }

    @Test
    void wrap_twice_usesFreshNonces() {
        assertThat(encryptor.wrap(DATA_KEY, AAD)).isNotEqualTo(encryptor.wrap(DATA_KEY, AAD));
    }

    @Test
    void unwrap_withOtherAad_fails() {
        byte[] wrapped = encryptor.wrap(DATA_KEY, AAD);

        assertThatThrownBy(() -> encryptor.unwrap("m1", wrapped, "other".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(AuthenticationFailedException.class);
    }

    @Test
    void unwrap_ofTruncatedValue_fails() {
        byte[] wrapped = encryptor.wrap(DATA_KEY, AAD);

        assertThatThrownBy(() -> encryptor.unwrap("m1", Arrays.copyOf(wrapped, 30), AAD))
                .isInstanceOf(AuthenticationFailedException.class);
    }

    @Test
    void unwrap_withUnknownMasterKeyId_throwsUnknownMasterKey() {
        byte[] wrapped = encryptor.wrap(DATA_KEY, AAD);

        assertThatThrownBy(() -> encryptor.unwrap("m2", wrapped, AAD))
                .isInstanceOf(UnknownMasterKeyException.class)
                .hasMessageContaining("m2")
                .satisfies(e -> assertThat(((UnknownMasterKeyException) e).masterKeyId()).isEqualTo("m2"));
    }

    @Test
    void isCurrent_isTrueForEveryWrapping_becauseLocalKeysHaveNoVersions() {
        assertThat(encryptor.isCurrent("m1", encryptor.wrap(DATA_KEY, AAD))).isTrue();
        assertThat(encryptor.isCurrent("m2", new byte[0])).isTrue();
    }

    @Test
    void activeIdAndKnownIds_reflectConstructor() {
        var two = new LocalKeyEncryptor(Map.of("m1", MASTER, "m2", filled(32, 0x22)), "m2");

        assertThat(two.activeId()).isEqualTo("m2");
        assertThat(two.knownIds()).containsExactlyInAnyOrder("m1", "m2");
    }

    @Test
    void constructor_withKeyOf16Bytes_throws() {
        assertThatThrownBy(() -> new LocalKeyEncryptor(Map.of("m1", filled(16, 1)), "m1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("m1");
    }

    @Test
    void constructor_withUnknownActiveId_throws() {
        assertThatThrownBy(() -> new LocalKeyEncryptor(Map.of("m1", MASTER), "m9"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("m9");
    }

    @Test
    void constructor_withoutKeys_throws() {
        assertThatThrownBy(() -> new LocalKeyEncryptor(Map.of(), "m1"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void constructor_copiesKeys() {
        byte[] master = filled(32, 0x33);
        var copy = new LocalKeyEncryptor(Map.of("m1", master), "m1");
        byte[] wrapped = copy.wrap(DATA_KEY, AAD);

        Arrays.fill(master, (byte) 0);

        assertThat(copy.unwrap("m1", wrapped, AAD)).isEqualTo(DATA_KEY);
    }

    @Test
    void exceptionMessages_neverContainKeyMaterial() {
        byte[] shortKey = filled(16, 0x5a);
        byte[] wrapped = encryptor.wrap(DATA_KEY, AAD);
        List<Throwable> errors = new ArrayList<>();
        errors.add(catchAny(() -> new LocalKeyEncryptor(Map.of("m1", shortKey), "m1")));
        errors.add(catchAny(() -> new LocalKeyEncryptor(Map.of("m1", MASTER), "m9")));
        errors.add(catchAny(() -> encryptor.unwrap("m2", wrapped, AAD)));
        errors.add(catchAny(() -> encryptor.unwrap("m1", wrapped, new byte[0])));
        errors.add(catchAny(() -> encryptor.wrap(filled(31, 1), AAD)));

        for (Throwable error : errors) {
            assertThat(error).isNotNull();
            String text = String.valueOf(error.getMessage()) + error;
            for (byte[] secret : List.of(MASTER, shortKey, DATA_KEY, wrapped)) {
                assertThat(text).doesNotContainIgnoringCase(Hex.encode(secret).substring(0, 16));
                assertThat(text).doesNotContain(Base64.getEncoder().encodeToString(secret).substring(0, 12));
                assertThat(text).doesNotContain(Arrays.toString(secret).substring(0, 20));
            }
        }
    }

    private static Throwable catchAny(Runnable action) {
        try {
            action.run();
            return null;
        } catch (RuntimeException e) {
            return e;
        }
    }

    private static byte[] filled(int length, int value) {
        byte[] bytes = new byte[length];
        Arrays.fill(bytes, (byte) value);
        return bytes;
    }
}
