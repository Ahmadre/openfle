/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.format;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.Hex;
import java.util.Arrays;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

class EnvelopeTest {

    private static final UUID ID = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");

    @Test
    void toBytes_layout_matchesFormat1() {
        var bytes = new Envelope(Algorithm.XAES_256_GCM, ValueType.STRING, ID, new byte[24], new byte[16]).toBytes();
        assertThat(bytes).hasSize(61);
        assertThat(Hex.encode(Arrays.copyOfRange(bytes, 0, 21)))
            .isEqualTo("464c010101" + "00112233445566778899aabbccddeeff");
    }

    @Test
    void toBytes_layout_placesNonceAndCiphertextAfterHeader() {
        byte[] nonce = filled(24, 0x11);
        byte[] ciphertext = filled(20, 0x22);
        var bytes = new Envelope(Algorithm.XAES_256_GCM, ValueType.BYTES, ID, nonce, ciphertext).toBytes();
        assertThat(bytes).hasSize(21 + 24 + 20);
        assertThat(bytes[4]).isEqualTo((byte) 0x02);
        assertThat(Arrays.copyOfRange(bytes, 21, 45)).isEqualTo(nonce);
        assertThat(Arrays.copyOfRange(bytes, 45, 65)).isEqualTo(ciphertext);
    }

    static Stream<Arguments> mutilated() {
        byte[] valid = new Envelope(Algorithm.XAES_256_GCM, ValueType.STRING, ID, new byte[24], new byte[16]).toBytes();
        return Stream.of(
            Arguments.of(Arrays.copyOf(valid, 60)),
            Arguments.of(with(valid, 1, 0x4d)),
            Arguments.of(with(valid, 0, 0x47)),
            Arguments.of(with(valid, 2, 0x02)),
            Arguments.of(with(valid, 3, 0x03)),
            Arguments.of(with(valid, 3, 0x00)),
            Arguments.of(with(valid, 4, 0x03)),
            Arguments.of(with(valid, 4, 0x00)),
            Arguments.of(new byte[0]));
    }

    @ParameterizedTest
    @MethodSource("mutilated")
    void parse_ofMutilatedValue_throws(byte[] stored) {
        assertThatThrownBy(() -> Envelope.parse(stored)).isInstanceOf(MalformedEnvelopeException.class);
    }

    @Test
    void parse_ofAlgorithm2_readsTheDeterministicAlgorithm() {
        var envelope = new Envelope(Algorithm.XAES_256_GCM_DET, ValueType.STRING, ID, filled(24, 0x5a), filled(16, 0xa5));
        byte[] bytes = envelope.toBytes();
        assertThat(bytes[3]).isEqualTo((byte) 0x02);
        assertThat(Envelope.parse(bytes)).isEqualTo(envelope);
        assertThat(Algorithm.of((byte) 0x02)).isEqualTo(Algorithm.XAES_256_GCM_DET);
        assertThat(Algorithm.of((byte) 0x01)).isEqualTo(Algorithm.XAES_256_GCM);
    }

    @Test
    void parse_ofNull_throws() {
        assertThatThrownBy(() -> Envelope.parse(null)).isInstanceOf(MalformedEnvelopeException.class);
    }

    @Test
    void parse_ofToBytes_roundTrips() {
        byte[] nonce = filled(24, 0x5a);
        byte[] ciphertext = filled(33, 0xa5);
        var envelope = new Envelope(Algorithm.XAES_256_GCM, ValueType.BYTES, ID, nonce, ciphertext);
        var parsed = Envelope.parse(envelope.toBytes());
        assertThat(parsed.algorithm()).isEqualTo(Algorithm.XAES_256_GCM);
        assertThat(parsed.type()).isEqualTo(ValueType.BYTES);
        assertThat(parsed.keyId()).isEqualTo(ID);
        assertThat(parsed.nonce()).isEqualTo(nonce);
        assertThat(parsed.ciphertext()).isEqualTo(ciphertext);
        assertThat(parsed).isEqualTo(envelope);
    }

    @Test
    void header_has21Bytes() {
        assertThat(Envelope.header(Algorithm.XAES_256_GCM, ValueType.STRING, ID)).hasSize(Envelope.HEADER_BYTES).hasSize(21);
        var envelope = new Envelope(Algorithm.XAES_256_GCM, ValueType.STRING, ID, new byte[24], new byte[16]);
        assertThat(envelope.header()).isEqualTo(Arrays.copyOfRange(envelope.toBytes(), 0, 21));
    }

    @Test
    void record_copiesArrays_onInputAndOutput() {
        byte[] nonce = new byte[24];
        byte[] ciphertext = new byte[16];
        var envelope = new Envelope(Algorithm.XAES_256_GCM, ValueType.STRING, ID, nonce, ciphertext);
        nonce[0] = 1;
        ciphertext[0] = 1;
        assertThat(envelope.nonce()[0]).isZero();
        assertThat(envelope.ciphertext()[0]).isZero();
        envelope.nonce()[1] = 1;
        envelope.ciphertext()[1] = 1;
        assertThat(envelope.nonce()[1]).isZero();
        assertThat(envelope.ciphertext()[1]).isZero();
    }

    @Test
    void constructor_withNonceOf12Bytes_throws() {
        assertThatThrownBy(() -> new Envelope(Algorithm.XAES_256_GCM, ValueType.STRING, ID, new byte[12], new byte[16]))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void constructor_withCiphertextShorterThanTag_throws() {
        assertThatThrownBy(() -> new Envelope(Algorithm.XAES_256_GCM, ValueType.STRING, ID, new byte[24], new byte[15]))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void toString_showsNoNonceOrCiphertext() {
        var envelope = new Envelope(Algorithm.XAES_256_GCM, ValueType.STRING, ID, filled(24, 0x7b), filled(16, 0x7c));
        assertThat(envelope.toString()).doesNotContain("7b7b").doesNotContain("123").contains(ID.toString());
    }

    @Test
    void codes_matchFormat1() {
        assertThat(Algorithm.XAES_256_GCM.code()).isEqualTo((byte) 0x01);
        assertThat(ValueType.STRING.code()).isEqualTo((byte) 0x01);
        assertThat(ValueType.BYTES.code()).isEqualTo((byte) 0x02);
        assertThat(Algorithm.of((byte) 0x01)).isEqualTo(Algorithm.XAES_256_GCM);
        assertThat(ValueType.of((byte) 0x02)).isEqualTo(ValueType.BYTES);
        assertThat(Envelope.BSON_SUBTYPE).isEqualTo((byte) 0x80);
        assertThat(Envelope.MIN_BYTES).isEqualTo(61);
    }

    @Test
    void parse_ofShortestValidValue_succeeds() {
        var envelope = new Envelope(Algorithm.XAES_256_GCM, ValueType.STRING, ID, new byte[24], new byte[16]);

        assertThat(envelope.toBytes()).hasSize(Envelope.MIN_BYTES);
        assertThat(Envelope.parse(envelope.toBytes())).isEqualTo(envelope);
    }

    @Test
    void parse_ofUnknownCodes_namesThemUnsigned() {
        byte[] valid = new Envelope(Algorithm.XAES_256_GCM, ValueType.STRING, ID, new byte[24], new byte[16]).toBytes();

        assertThatThrownBy(() -> Envelope.parse(with(valid, 2, 0x83))).hasMessageContaining("131");
        assertThatThrownBy(() -> Envelope.parse(with(valid, 3, 0x83))).hasMessageContaining("131");
        assertThatThrownBy(() -> Envelope.parse(with(valid, 4, 0x83))).hasMessageContaining("131");
    }

    @Test
    void equalsAndHashCode_compareContent() {
        var envelope = new Envelope(Algorithm.XAES_256_GCM, ValueType.STRING, ID, filled(24, 1), filled(16, 2));
        var same = new Envelope(Algorithm.XAES_256_GCM, ValueType.STRING, ID, filled(24, 1), filled(16, 2));

        assertThat(envelope).isEqualTo(same).hasSameHashCodeAs(same);
        assertThat(envelope)
            .isNotEqualTo(new Envelope(Algorithm.XAES_256_GCM, ValueType.BYTES, ID, filled(24, 1), filled(16, 2)))
            .isNotEqualTo(new Envelope(Algorithm.XAES_256_GCM, ValueType.STRING, UUID.randomUUID(), filled(24, 1), filled(16, 2)))
            .isNotEqualTo(new Envelope(Algorithm.XAES_256_GCM, ValueType.STRING, ID, filled(24, 9), filled(16, 2)))
            .isNotEqualTo(new Envelope(Algorithm.XAES_256_GCM, ValueType.STRING, ID, filled(24, 1), filled(16, 9)))
            .isNotEqualTo("not an envelope");
    }

    private static byte[] with(byte[] source, int index, int value) {
        byte[] copy = source.clone();
        copy[index] = (byte) value;
        return copy;
    }

    private static byte[] filled(int length, int value) {
        byte[] out = new byte[length];
        Arrays.fill(out, (byte) value);
        return out;
    }
}
