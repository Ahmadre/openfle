/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.core.key.FieldModeStore;
import com.ahmadre.openfle.core.key.InMemoryDataKeyStore;
import com.ahmadre.openfle.core.key.InMemoryFieldModeStore;
import com.ahmadre.openfle.core.key.LocalKeyEncryptor;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class QueryableSearchTest {

    private static final Duration TTL = Duration.ofMinutes(5);
    private static final FieldContext EMAIL = new FieldContext("customer.email", "default", true);

    private final TestTime time = new TestTime();
    private final FieldModeStore register = new InMemoryFieldModeStore();
    private final DataKeys keys = new DataKeys(new InMemoryDataKeyStore(),
            new LocalKeyEncryptor(Map.of("m", new byte[32]), "m"), TTL, time.clock);
    private final FieldModes modes = new FieldModes(register, TTL, time.clock, time.nanoTime);
    private final FieldEncryptor encryptor = new FieldEncryptor(keys, modes);

    private void declareAndConfirm(Set<String> places) {
        modes.declare(EMAIL, places);
        assertThat(modes.confirmSearchable(EMAIL, keys.active(EMAIL.dataKeyScope()).id(),
                modes.clock().instant())).isTrue();
    }

    @Test
    void searchValue_equalsTheStoredValue() {
        declareAndConfirm(Set.of("members:email"));
        byte[] stored = encryptor.encrypt("ann@example.org", EMAIL);
        byte[] storedBytes = encryptor.encrypt("ann".getBytes(StandardCharsets.UTF_8), EMAIL);

        assertThat(encryptor.searchValue("ann@example.org", EMAIL)).isEqualTo(stored);
        assertThat(encryptor.searchValue("ann".getBytes(StandardCharsets.UTF_8), EMAIL)).isEqualTo(storedBytes);
        assertThat(encryptor.searchValue("", EMAIL)).isEqualTo(encryptor.encrypt("", EMAIL));
    }

    @Test
    void searchValue_beforeConfirmation_isRefused() {
        encryptor.encrypt("zq7@example.org", new FieldContext("customer.email", "default"));
        modes.declare(EMAIL, Set.of("members:email"));

        assertThatThrownBy(() -> encryptor.searchValue("zq7@example.org", EMAIL))
                .isInstanceOf(QueryableFieldNotReadyException.class)
                .hasMessageContaining("customer.email")
                .hasMessageNotContaining("zq7");
    }

    @Test
    void searchValue_whenConfirmedKeyIsNotActive_isRefused() {
        modes.declare(EMAIL, Set.of("members:email"));
        modes.confirmSearchable(EMAIL, UUID.randomUUID(), modes.clock().instant());

        assertThatThrownBy(() -> encryptor.searchValue("ann", EMAIL))
                .isInstanceOf(QueryableFieldNotReadyException.class);
    }

    @Test
    void searchValue_whenOwnPlaceIsNotConfirmed_isRefused() {
        declareAndConfirm(Set.of("members:email"));
        modes.declare(EMAIL, Set.of("guests:email"));
        time.advance(TTL.plusSeconds(1));

        assertThatThrownBy(() -> encryptor.searchValue("ann", EMAIL))
                .isInstanceOf(QueryableFieldNotReadyException.class);
    }

    @Test
    void searchValue_forFieldThatIsNotQueryable_throwsIllegalArgument() {
        var plain = new FieldContext("customer.email", "default");

        assertThatThrownBy(() -> encryptor.searchValue("zq7@example.org", plain))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("customer.email")
                .hasMessageNotContaining("zq7");
        assertThatThrownBy(() -> encryptor.searchValue(new byte[] {1}, plain))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void searchValue_ofUndeclaredNewField_isAllowedOnceConfirmed() {
        assertThat(modes.confirmSearchable(EMAIL, keys.active(EMAIL.dataKeyScope()).id(),
                modes.clock().instant())).isTrue();

        assertThat(encryptor.searchValue("ann", EMAIL)).isEqualTo(encryptor.encrypt("ann", EMAIL));
    }

    @Test
    void modes_isTheViewTheEncryptorWasMadeWith() {
        assertThat(encryptor.modes()).isSameAs(modes);
        assertThat(new FieldEncryptor(keys).modes()).isNotNull().isNotSameAs(modes);
    }

    @Test
    void defaultConstructor_keepsAFieldModeRegisterInMemory() {
        var plain = new FieldEncryptor(keys);
        var random = new FieldContext("customer.note", "default");

        assertThat(plain.encrypt("x", random)[3]).isEqualTo((byte) 1);
        assertThat(plain.encrypt("x", new FieldContext("customer.note", "default", true))[3]).isEqualTo((byte) 1);
        assertThat(plain.encrypt("x", EMAIL)[3]).isEqualTo((byte) 2);
    }

    @Test
    void confirmSearchable_usesTheActiveKeyOfTheQueryableScope() {
        modes.declare(EMAIL, Set.of("members:email"));

        assertThat(encryptor.isSearchable(EMAIL)).isFalse();
        assertThat(encryptor.confirmSearchable(EMAIL, modes.clock().instant())).isTrue();
        assertThat(encryptor.isSearchable(EMAIL)).isTrue();
        assertThat(modes.state(EMAIL).confirmedKey()).isEqualTo(keys.active("default/det").id());
    }

    @Test
    void isConfirmedAt_namesTheConfirmedPlacesUnderTheActiveKey() {
        declareAndConfirm(Set.of("members:email"));

        assertThat(encryptor.isConfirmedAt(EMAIL, "members:email")).isTrue();
        assertThat(encryptor.isConfirmedAt(EMAIL, "guests:email")).isFalse();
        keys.rotate(EMAIL.dataKeyScope());
        assertThat(encryptor.isConfirmedAt(EMAIL, "members:email")).isFalse();
    }

    @Test
    void isSearchable_isFalseWhileTheKeyChanges() {
        declareAndConfirm(Set.of("members:email"));
        keys.rotate(EMAIL.dataKeyScope());
        time.advance(TTL.plus(TTL).plusSeconds(1));
        encryptor.confirmSearchable(EMAIL, modes.clock().instant());

        assertThat(encryptor.isSearchable(EMAIL)).isFalse();
    }

    @Test
    void confirmSearchable_ofARandomField_isRefused() {
        var note = new FieldContext("customer.note", "default");
        modes.declare(note, Set.of("members:note"));

        assertThat(encryptor.confirmSearchable(note, modes.clock().instant())).isFalse();
        assertThat(encryptor.isConfirmedAt(note, "members:note")).isFalse();
    }
}
