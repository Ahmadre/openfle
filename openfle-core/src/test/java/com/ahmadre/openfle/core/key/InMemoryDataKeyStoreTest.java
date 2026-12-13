/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class InMemoryDataKeyStoreTest {

    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00Z");

    private final InMemoryDataKeyStore store = new InMemoryDataKeyStore();

    @Test
    void insertActive_secondKeyOfSameScope_isRefused() {
        assertThat(store.insertActive(key("a"))).isTrue();
        assertThat(store.insertActive(key("a"))).isFalse();
        assertThat(store.insertActive(key("b"))).isTrue();
        assertThat(store.findAll()).hasSize(2);
    }

    @Test
    void insertActive_ofSameIdTwice_isRefused() {
        var key = key("a");
        store.insertActive(key);
        store.demote(key.id());

        assertThat(store.insertActive(key)).isFalse();
    }

    @Test
    void insertActive_ofDecryptOnlyKey_throws() {
        assertThatThrownBy(() -> store.insertActive(key("a").withState(StoredDataKey.State.DECRYPT_ONLY)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void demote_onlyChangesActiveKeys() {
        var key = key("a");
        store.insertActive(key);

        assertThat(store.demote(key.id())).isTrue();
        assertThat(store.demote(key.id())).isFalse();
        assertThat(store.demote(UUID.randomUUID())).isFalse();
        assertThat(store.findActive("a")).isEmpty();
        assertThat(store.findById(key.id()).orElseThrow().state()).isEqualTo(StoredDataKey.State.DECRYPT_ONLY);
    }

    @Test
    void replaceWrapping_withStaleExpectation_isRefused() {
        var key = key("a");
        store.insertActive(key);
        Instant later = T0.plusSeconds(60);

        assertThat(store.replaceWrapping(key.id(), new byte[72], "m2", filled(9), later)).isFalse();
        assertThat(store.replaceWrapping(key.id(), key.wrapped(), "m2", filled(9), later)).isTrue();
        assertThat(store.replaceWrapping(key.id(), key.wrapped(), "m3", filled(8), later)).isFalse();
        assertThat(store.replaceWrapping(UUID.randomUUID(), key.wrapped(), "m3", filled(8), later)).isFalse();

        var stored = store.findById(key.id()).orElseThrow();
        assertThat(stored.masterKeyId()).isEqualTo("m2");
        assertThat(stored.wrapped()).isEqualTo(filled(9));
        assertThat(stored.rewrappedAt()).isEqualTo(later);
    }

    @Test
    void delete_onlyRemovesDecryptOnlyKeys() {
        var key = key("a");
        store.insertActive(key);

        assertThat(store.delete(key.id())).isFalse();
        store.demote(key.id());
        assertThat(store.delete(key.id())).isTrue();
        assertThat(store.delete(key.id())).isFalse();
        assertThat(store.findById(key.id())).isEmpty();
    }

    private static StoredDataKey key(String scope) {
        return new StoredDataKey(UUID.randomUUID(), scope, StoredDataKey.State.ACTIVE, "m1", filled(72), T0, null);
    }

    private static byte[] filled(int length) {
        byte[] bytes = new byte[length];
        java.util.Arrays.fill(bytes, (byte) length);
        return bytes;
    }
}
