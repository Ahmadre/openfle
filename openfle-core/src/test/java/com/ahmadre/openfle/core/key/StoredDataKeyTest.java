/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class StoredDataKeyTest {

    private static final UUID ID = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");
    private static final Instant T0 = Instant.parse("2026-12-13T10:00:00Z");

    @Test
    void wrapped_isCopiedOnTheWayInAndOut() {
        byte[] wrapped = new byte[72];
        var key = key(wrapped, null);
        wrapped[0] = 1;
        key.wrapped()[1] = 1;

        assertThat(key.wrapped()).isEqualTo(new byte[72]);
    }

    @Test
    void equalsAndHashCode_compareContent() {
        var key = key(new byte[72], null);
        var same = key(new byte[72], null);

        assertThat(key).isEqualTo(same).hasSameHashCodeAs(same);
        assertThat(key)
                .isNotEqualTo(new StoredDataKey(UUID.randomUUID(), "s", StoredDataKey.State.ACTIVE, "m", new byte[72], T0, null))
                .isNotEqualTo(new StoredDataKey(ID, "t", StoredDataKey.State.ACTIVE, "m", new byte[72], T0, null))
                .isNotEqualTo(key.withState(StoredDataKey.State.DECRYPT_ONLY))
                .isNotEqualTo(new StoredDataKey(ID, "s", StoredDataKey.State.ACTIVE, "n", new byte[72], T0, null))
                .isNotEqualTo(key(new byte[71], null))
                .isNotEqualTo(new StoredDataKey(ID, "s", StoredDataKey.State.ACTIVE, "m", new byte[72], T0.plusSeconds(1), null))
                .isNotEqualTo(key(new byte[72], T0))
                .isNotEqualTo("not a key");
    }

    @Test
    void toString_showsNoWrappedKey() {
        byte[] wrapped = new byte[72];
        java.util.Arrays.fill(wrapped, (byte) 0x7e);

        assertThat(key(wrapped, null).toString())
                .contains(ID.toString()).contains("s").contains("ACTIVE")
                .doesNotContain("7e7e").doesNotContain("126");
    }

    private static StoredDataKey key(byte[] wrapped, Instant rewrappedAt) {
        return new StoredDataKey(ID, "s", StoredDataKey.State.ACTIVE, "m", wrapped, T0, rewrappedAt);
    }
}
