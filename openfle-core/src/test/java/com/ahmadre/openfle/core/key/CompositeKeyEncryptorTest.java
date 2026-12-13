/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.AuthenticationFailedException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

class CompositeKeyEncryptorTest {

    private static final byte[] DATA_KEY = filled(32, 0x11);
    private static final byte[] AAD = "aad".getBytes(StandardCharsets.UTF_8);

    private final LocalKeyEncryptor local = new LocalKeyEncryptor(Map.of("local-v1", filled(32, 0x01)), "local-v1");
    private final LocalKeyEncryptor service = new LocalKeyEncryptor(
            Map.of("service-v1", filled(32, 0x02), "service-v0", filled(32, 0x03)), "service-v1");

    @Test
    void wrap_usesTheActiveEncryptor_andUnwrapFindsTheOwnerById() {
        var composite = new CompositeKeyEncryptor(List.of(local, service), "service-v1");
        byte[] underLocal = local.wrap(DATA_KEY, AAD);

        byte[] underService = composite.wrap(DATA_KEY, AAD);

        assertThat(composite.activeId()).isEqualTo("service-v1");
        assertThat(service.unwrap("service-v1", underService, AAD)).isEqualTo(DATA_KEY);
        assertThat(composite.unwrap("service-v1", underService, AAD)).isEqualTo(DATA_KEY);
        assertThat(composite.unwrap("local-v1", underLocal, AAD)).isEqualTo(DATA_KEY);
    }

    @Test
    void knownIds_isTheUnionOfAllEncryptors() {
        var composite = new CompositeKeyEncryptor(List.of(local, service), "local-v1");

        assertThat(composite.knownIds()).containsExactlyInAnyOrder("local-v1", "service-v1", "service-v0");
        assertThat(composite.wrap(DATA_KEY, AAD)).hasSize(LocalKeyEncryptor.WRAPPED_BYTES);
        assertThat(local.unwrap("local-v1", composite.wrap(DATA_KEY, AAD), AAD)).isEqualTo(DATA_KEY);
    }

    @Test
    void unwrap_withUnknownId_throwsUnknownMasterKey() {
        var composite = new CompositeKeyEncryptor(List.of(local, service), "local-v1");

        assertThatThrownBy(() -> composite.unwrap("elsewhere", new byte[72], AAD))
                .isInstanceOf(UnknownMasterKeyException.class)
                .satisfies(e -> assertThat(((UnknownMasterKeyException) e).masterKeyId()).isEqualTo("elsewhere"));
    }

    @Test
    void unwrap_underTheWrongOwnersKey_failsAuthentication() {
        var composite = new CompositeKeyEncryptor(List.of(local, service), "local-v1");
        byte[] underLocal = local.wrap(DATA_KEY, AAD);

        assertThatThrownBy(() -> composite.unwrap("service-v1", underLocal, AAD))
                .isInstanceOf(AuthenticationFailedException.class);
    }

    @Test
    void isCurrent_asksTheOwner_andIsTrueForUnknownIds() {
        var versioned = new DataKeysTest.VersionedEncryptor(service, new byte[] {1, 2, 3});
        var composite = new CompositeKeyEncryptor(List.of(local, versioned), "local-v1");

        assertThat(composite.isCurrent("service-v1", new byte[] {1, 2, 3})).isFalse();
        assertThat(composite.isCurrent("service-v1", new byte[] {4})).isTrue();
        assertThat(composite.isCurrent("local-v1", new byte[] {1, 2, 3})).isTrue();
        assertThat(composite.isCurrent("elsewhere", new byte[] {1, 2, 3})).isTrue();
    }

    @Test
    void constructor_withAnIdKnownTwice_throws() {
        var other = new LocalKeyEncryptor(Map.of("local-v1", filled(32, 0x09)), "local-v1");

        assertThatThrownBy(() -> new CompositeKeyEncryptor(List.of(local, other), "local-v1"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("local-v1");
    }

    @Test
    void constructor_withAnActiveIdNoEncryptorWrapsWith_throws() {
        assertThatThrownBy(() -> new CompositeKeyEncryptor(List.of(local, service), "nobody"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("nobody");
        assertThatThrownBy(() -> new CompositeKeyEncryptor(List.of(local, service), "service-v0"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("service-v0");
    }

    @Test
    void constructor_withoutEncryptors_throws() {
        assertThatThrownBy(() -> new CompositeKeyEncryptor(List.of(), "local-v1"))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void constructor_copiesTheList() {
        var list = new java.util.ArrayList<KeyEncryptor>(List.of(local));
        var composite = new CompositeKeyEncryptor(list, "local-v1");
        list.add(service);

        assertThat(composite.knownIds()).isEqualTo(Set.of("local-v1"));
        assertThatThrownBy(() -> composite.knownIds().add("x")).isInstanceOf(UnsupportedOperationException.class);
    }

    private static byte[] filled(int length, int value) {
        byte[] bytes = new byte[length];
        Arrays.fill(bytes, (byte) value);
        return bytes;
    }
}
