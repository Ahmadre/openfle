/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.key;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.key.FieldModeStore.FieldState;
import com.ahmadre.openfle.core.key.FieldModeStore.Phase;
import com.ahmadre.openfle.core.key.FieldStateSeal.Seal;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class FieldStateSealTest {

    private static final Instant T0 = Instant.parse("2026-12-21T10:00:00.123456Z");
    private static final UUID KEY = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final FieldState STATE =
            new FieldState(Phase.QUERYABLE, T0, false, KEY, Set.of("members:email", "archive:email"));

    private final InMemoryDataKeyStore store = new InMemoryDataKeyStore();
    private final DataKeys keys = new DataKeys(store, new LocalKeyEncryptor(Map.of("m", new byte[32]), "m"),
            Duration.ofMinutes(5), Clock.systemUTC());
    private final FieldStateSeal seal = new FieldStateSeal(keys);

    @Test
    void aSeal_verifiesForExactlyTheFieldScopeAndState_itWasMadeFor() {
        Seal made = seal.seal("member.email", "default", STATE);

        assertThat(made.keyId()).isEqualTo(keys.active(FieldStateSeal.SCOPE).id());
        assertThat(made.tag()).hasSize(40);
        assertThat(seal.verify("member.email", "default", STATE, made)).isTrue();
        assertThat(seal.verify("member.email", "default",
                new FieldState(Phase.QUERYABLE, T0.truncatedTo(java.time.temporal.ChronoUnit.MILLIS), false, KEY,
                        Set.of("archive:email", "members:email")), made)).as("since in milliseconds, places as a set")
                .isTrue();
        for (FieldState other : List.of(
                new FieldState(Phase.TO_QUERYABLE, T0, false, KEY, STATE.places()),
                new FieldState(Phase.QUERYABLE, T0.plusMillis(1), false, KEY, STATE.places()),
                new FieldState(Phase.QUERYABLE, T0, true, KEY, STATE.places()),
                new FieldState(Phase.QUERYABLE, T0, false, null, STATE.places()),
                new FieldState(Phase.QUERYABLE, T0, false, UUID.randomUUID(), STATE.places()),
                new FieldState(Phase.QUERYABLE, T0, false, KEY, Set.of("members:email")))) {
            assertThat(seal.verify("member.email", "default", other, made)).as(other.toString()).isFalse();
        }
        assertThat(seal.verify("member.phone", "default", STATE, made)).isFalse();
        assertThat(seal.verify("member.email", "other", STATE, made)).isFalse();
    }

    @Test
    void aChangedTag_aKeyOfAnotherScope_anUnknownKey_orAnotherLength_doNotVerify() {
        Seal made = seal.seal("member.email", "default", STATE);
        byte[] flipped = made.tag();
        flipped[flipped.length - 1] ^= 1;
        byte[] nonce = made.tag();
        nonce[0] ^= 1;

        assertThat(seal.verify("member.email", "default", STATE, new Seal(made.keyId(), flipped))).isFalse();
        assertThat(seal.verify("member.email", "default", STATE, new Seal(made.keyId(), nonce))).isFalse();
        assertThat(seal.verify("member.email", "default", STATE,
                new Seal(keys.active("default").id(), made.tag()))).isFalse();
        assertThat(seal.verify("member.email", "default", STATE, new Seal(UUID.randomUUID(), made.tag()))).isFalse();
        assertThat(seal.verify("member.email", "default", STATE, new Seal(made.keyId(), new byte[39]))).isFalse();
        assertThat(seal.verify("member.email", "default", STATE, new Seal(made.keyId(), new byte[41]))).isFalse();
    }

    @Test
    void aSealMadeWithAnOlderKeyOfTheScope_stillVerifies_newSealsUseTheActiveKey() {
        Seal old = seal.seal("member.email", "default", STATE);
        keys.rotate(FieldStateSeal.SCOPE);
        Seal current = seal.seal("member.email", "default", STATE);

        assertThat(current.keyId()).isNotEqualTo(old.keyId());
        assertThat(seal.verify("member.email", "default", STATE, old)).isTrue();
        assertThat(seal.verify("member.email", "default", STATE, current)).isTrue();
    }

    @Test
    void theSealedBytes_nameDomainScopeFieldAndEveryPartOfTheState_inThisOrder() throws Exception {
        var expected = new java.io.ByteArrayOutputStream();
        try (var out = new java.io.DataOutputStream(expected)) {
            out.writeUTF("openfle-field-state/1");
            out.writeUTF("default");
            out.writeUTF("member.email");
            out.writeUTF("QUERYABLE");
            out.writeLong(T0.toEpochMilli());
            out.writeBoolean(false);
            out.writeUTF(KEY.toString());
            out.writeInt(2);
            out.writeUTF("archive:email");
            out.writeUTF("members:email");
        }
        assertThat(FieldStateSeal.associatedData("member.email", "default", STATE))
                .isEqualTo(expected.toByteArray());
        var none = new java.io.ByteArrayOutputStream();
        try (var out = new java.io.DataOutputStream(none)) {
            out.writeUTF("openfle-field-state/1");
            out.writeUTF("s");
            out.writeUTF("f");
            out.writeUTF("RANDOM");
            out.writeLong(T0.toEpochMilli());
            out.writeBoolean(true);
            out.writeUTF("");
            out.writeInt(0);
        }
        assertThat(FieldStateSeal.associatedData("f", "s", new FieldState(Phase.RANDOM, T0, true, null, Set.of())))
                .isEqualTo(none.toByteArray());
    }

    @Test
    void theExceptions_nameTheField_andTheDefaultStoreAdoptsNothing() {
        var altered = new AlteredFieldModeException("member.email", "default", "its seal does not match");
        assertThat(altered.fieldName()).isEqualTo("member.email");
        assertThat(altered.keyScope()).isEqualTo("default");
        assertThat(altered).hasMessageContaining("member.email").hasMessageContaining("default")
                .hasMessageContaining("its seal does not match");
        assertThat(new UnsealedFieldModeException("f", "s", STATE).state()).isEqualTo(STATE);
        assertThat(new InMemoryFieldModeStore().adopt("f", "s", STATE)).isFalse();
    }

    @Test
    void twoSealsOfTheSameState_differ_andTheTagIsCopied() {
        Seal first = seal.seal("member.email", "default", STATE);
        Seal second = seal.seal("member.email", "default", STATE);

        assertThat(first).isNotEqualTo(second);
        assertThat(first).isEqualTo(new Seal(first.keyId(), first.tag())).hasSameHashCodeAs(
                new Seal(first.keyId(), first.tag()));
        assertThat(first.toString()).isEqualTo("Seal[keyId=" + first.keyId() + "]");
        assertThat(first.hashCode()).isEqualTo(31 * first.keyId().hashCode() + java.util.Arrays.hashCode(first.tag()))
                .isNotEqualTo(second.hashCode());
        byte[] tag = first.tag();
        tag[0] ^= 1;
        assertThat(seal.verify("member.email", "default", STATE, first)).isTrue();
        assertThatThrownBy(() -> new Seal(null, tag)).isInstanceOf(NullPointerException.class);
        assertThatThrownBy(() -> new FieldStateSeal(null)).isInstanceOf(NullPointerException.class);
    }
}
