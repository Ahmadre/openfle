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
import com.ahmadre.openfle.core.key.KeyChangeInProgressException;
import com.ahmadre.openfle.core.key.LocalKeyEncryptor;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * Replacing the data key of queryable fields with two instances that share the key store and the register of field
 * modes. Instance A serves requests; on instance B the operator replaces the key.
 */
class QueryableRekeyTest {

    private static final Duration TTL = Duration.ofMinutes(5);
    private static final FieldContext EMAIL = new FieldContext("customer.email", "default", true);
    private static final FieldContext NOTE = new FieldContext("customer.note", "default");
    private static final Set<String> PLACES = Set.of("customers:email");

    private final TestTime time = new TestTime();
    private final InMemoryDataKeyStore keyStore = new InMemoryDataKeyStore();
    private final FieldModeStore register = new InMemoryFieldModeStore();
    private final DataKeys keysA = keys();
    private final DataKeys keysB = keys();
    private final FieldEncryptor a = encryptor(keysA);
    private final FieldEncryptor b = encryptor(keysB);

    private DataKeys keys() {
        return new DataKeys(keyStore, new LocalKeyEncryptor(Map.of("m", new byte[32]), "m"), TTL, time.clock,
                Set.of(), time.nanoTime);
    }

    private FieldEncryptor encryptor(DataKeys keys) {
        var modes = new FieldModes(register, TTL, time.clock, time.nanoTime);
        modes.declare(EMAIL, PLACES);
        return new FieldEncryptor(keys, modes);
    }

    private void confirm(FieldEncryptor encryptor, DataKeys keys) {
        assertThat(encryptor.modes().confirmSearchable(EMAIL, keys.active(EMAIL.dataKeyScope()).id(),
                encryptor.modes().clock().instant())).isTrue();
    }

    @Test
    void twoInstances_neverMixKeys() {
        confirm(a, keysA);
        confirm(b, keysB);
        byte[] x1 = a.encrypt("x", EMAIL);
        UUID k1 = a.keyIdOf(x1);
        assertThat(b.searchValue("x", EMAIL)).isEqualTo(x1);

        UUID k2 = keysB.rotate(EMAIL.dataKeyScope());
        Instant settled = keysB.settledAt(EMAIL.dataKeyScope());
        assertThat(settled).isEqualTo(time.now().plus(TTL).plus(TTL));
        assertThatThrownBy(() -> b.encrypt("z", EMAIL))
                .isInstanceOfSatisfying(KeyChangeInProgressException.class, e -> {
                    assertThat(e.fieldName()).isEqualTo("customer.email");
                    assertThat(e.keyScope()).isEqualTo("default");
                })
                .hasMessageContaining("customer.email");
        assertThatThrownBy(() -> b.searchValue("x", EMAIL)).isInstanceOf(QueryableFieldNotReadyException.class);
        assertThat(b.decryptString(x1, EMAIL)).isEqualTo("x");

        time.advance(TTL.minusMinutes(1));
        byte[] y1 = a.encrypt("y", EMAIL);
        assertThat(a.keyIdOf(y1)).isEqualTo(k1);
        assertThat(a.searchValue("x", EMAIL)).isEqualTo(x1);

        time.advance(Duration.ofMinutes(1).plusSeconds(1));
        assertThatThrownBy(() -> a.encrypt("x", EMAIL)).isInstanceOf(KeyChangeInProgressException.class);
        assertThatThrownBy(() -> a.searchValue("x", EMAIL)).isInstanceOf(QueryableFieldNotReadyException.class);
        assertThat(a.decryptString(y1, EMAIL)).isEqualTo("y");
        assertThat(a.encrypt("a note", NOTE)).isNotEmpty();

        assertThat(time.now()).isBefore(settled);
        time.setTo(settled.plusSeconds(1));
        assertThat(keysB.inactiveKeys(EMAIL.dataKeyScope())).containsExactly(k1);
        byte[] x2 = b.reencrypt(x1, EMAIL);
        byte[] y2 = b.reencrypt(y1, EMAIL);
        assertThat(b.keyIdOf(x2)).isEqualTo(k2);
        assertThat(x2).isNotEqualTo(x1);
        assertThat(b.reencrypt(x1, EMAIL)).isEqualTo(x2);
        assertThat(y2).isNotEqualTo(x2);
        assertThat(keysB.delete(k1)).isTrue();
        confirm(b, keysB);

        time.advance(TTL.plusSeconds(1));
        assertThat(a.encrypt("x", EMAIL)).isEqualTo(x2);
        assertThat(a.searchValue("x", EMAIL)).isEqualTo(x2);
        assertThat(b.searchValue("y", EMAIL)).isEqualTo(y2);
        assertThat(b.encrypt("y", EMAIL)).isEqualTo(y2);
    }

    @Test
    void reencrypt_onlyAcceptsAuthenticValues() {
        confirm(a, keysA);
        byte[] stored = a.encrypt("x", EMAIL);
        keysA.rotate(EMAIL.dataKeyScope());
        byte[] changed = stored.clone();
        changed[changed.length - 1] ^= 0x01;

        assertThatThrownBy(() -> a.reencrypt(changed, EMAIL)).isInstanceOf(AuthenticationFailedException.class);
        assertThatThrownBy(() -> a.reencrypt(stored, new FieldContext("customer.phone", "default", true)))
                .isInstanceOf(AuthenticationFailedException.class);
    }

    @Test
    void reencrypt_worksWhileEncryptIsRefused() {
        confirm(a, keysA);
        byte[] stored = a.encrypt("x", EMAIL);
        byte[] bytes = a.encrypt(new byte[] {1, 2, 3}, EMAIL);
        UUID k2 = keysA.rotate(EMAIL.dataKeyScope());

        assertThatThrownBy(() -> a.encrypt("x", EMAIL)).isInstanceOf(KeyChangeInProgressException.class);
        assertThatThrownBy(() -> a.encrypt(new byte[] {1}, EMAIL)).isInstanceOf(KeyChangeInProgressException.class);
        byte[] moved = a.reencrypt(stored, EMAIL);
        byte[] movedBytes = a.reencrypt(bytes, EMAIL);
        assertThat(a.keyIdOf(moved)).isEqualTo(k2);
        assertThat(a.decryptString(moved, EMAIL)).isEqualTo("x");
        assertThat(a.decryptBytes(movedBytes, EMAIL)).containsExactly(1, 2, 3);
        assertThat(a.isCurrent(moved, EMAIL)).isTrue();
    }

    @Test
    void searchValue_whileTheOldKeyRemains_isRefused() {
        confirm(a, keysA);
        byte[] stored = a.encrypt("x", EMAIL);
        keysA.rotate(EMAIL.dataKeyScope());
        time.advance(TTL.plus(TTL).plusSeconds(1));
        a.reencrypt(stored, EMAIL);
        confirm(a, keysA);

        assertThatThrownBy(() -> a.searchValue("x", EMAIL)).isInstanceOf(QueryableFieldNotReadyException.class);
        assertThatThrownBy(() -> a.searchValue(new byte[] {1}, EMAIL))
                .isInstanceOf(QueryableFieldNotReadyException.class);
    }

    @Test
    void randomFields_areNotAffectedByAChangingScope() {
        confirm(a, keysA);
        a.encrypt("first", NOTE);
        keysA.rotate(EMAIL.dataKeyScope());

        assertThat(a.decryptString(a.encrypt("a note", NOTE), NOTE)).isEqualTo("a note");
        assertThat(keysA.isChanging(NOTE.dataKeyScope())).isFalse();
    }

    @Test
    void queryableFields_areNotAffectedByARotationOfTheRandomScope() {
        confirm(a, keysA);
        a.encrypt("first", NOTE);
        keysA.rotate(NOTE.dataKeyScope());

        assertThat(keysA.isChanging(NOTE.dataKeyScope())).isTrue();
        assertThat(a.encrypt("x", EMAIL)).isEqualTo(a.searchValue("x", EMAIL));
    }
}
