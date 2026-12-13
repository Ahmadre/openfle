/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.crypto;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.AuthenticationFailedException;
import com.ahmadre.openfle.core.Hex;
import org.junit.jupiter.api.Test;

/** Vectors from https://c2sp.org/XAES-256-GCM. */
class Xaes256GcmTest {

    private static final byte[] NONCE = "ABCDEFGHIJKLMNOPQRSTUVWX".getBytes(US_ASCII);
    private static final byte[] MESSAGE = "XAES-256-GCM".getBytes(US_ASCII);
    private static final byte[] KEY_1 = Hex.decode("01".repeat(32));
    private static final byte[] CIPHERTEXT_1 = Hex.decode("ce546ef63c9cc60765923609b33a9a1974e96e52daf2fcf7075e2271");

    @Test
    void deriveKey_vector1_matchesSpec() {
        var aead = new Xaes256Gcm(KEY_1);
        assertThat(Hex.encode(aead.deriveKey(NONCE)))
            .isEqualTo("c8612c9ed53fe43e8e005b828a1631a0bbcb6ab2f46514ec4f439fcfd0fa969b");
    }

    @Test
    void seal_vector1_msbOfLClear_matchesSpec() {
        var aead = new Xaes256Gcm(KEY_1);
        assertThat(Hex.encode(aead.seal(NONCE, MESSAGE, new byte[0])))
            .isEqualTo("ce546ef63c9cc60765923609b33a9a1974e96e52daf2fcf7075e2271");
    }

    @Test
    void deriveKey_vector2_matchesSpec() {
        var aead = new Xaes256Gcm(Hex.decode("03".repeat(32)));
        assertThat(Hex.encode(aead.deriveKey(NONCE)))
            .isEqualTo("e9c621d4cdd9b11b00a6427ad7e559aeedd66b3857646677748f8ca796cb3fd8");
    }

    @Test
    void seal_vector2_msbOfLSet_matchesSpec() {
        var aead = new Xaes256Gcm(Hex.decode("03".repeat(32)));
        assertThat(Hex.encode(aead.seal(NONCE, MESSAGE, "c2sp.org/XAES-256-GCM".getBytes(US_ASCII))))
            .isEqualTo("986ec1832593df5443a179437fd083bf3fdb41abd740a21f71eb769d");
    }

    @Test
    void open_ofSealedValue_returnsPlaintext() {
        var aead = new Xaes256Gcm(KEY_1);
        assertThat(aead.open(NONCE, CIPHERTEXT_1, new byte[0])).isEqualTo(MESSAGE);
    }

    @Test
    void open_withAnyFlippedBit_fails() {
        var aead = new Xaes256Gcm(KEY_1);
        for (int bit = 0; bit < CIPHERTEXT_1.length * 8; bit++) {
            byte[] tampered = CIPHERTEXT_1.clone();
            tampered[bit / 8] ^= (byte) (1 << (bit % 8));
            assertThatThrownBy(() -> aead.open(NONCE, tampered, new byte[0]))
                .as("bit %d", bit)
                .isInstanceOf(AuthenticationFailedException.class);
        }
    }

    @Test
    void open_withOtherAad_fails() {
        var aead = new Xaes256Gcm(KEY_1);
        assertThatThrownBy(() -> aead.open(NONCE, CIPHERTEXT_1, new byte[] {0}))
            .isInstanceOf(AuthenticationFailedException.class);
    }

    @Test
    void open_withOtherNonce_fails() {
        var aead = new Xaes256Gcm(KEY_1);
        byte[] other = NONCE.clone();
        other[0] ^= 1;
        assertThatThrownBy(() -> aead.open(other, CIPHERTEXT_1, new byte[0]))
            .isInstanceOf(AuthenticationFailedException.class);
    }

    @Test
    void constructor_withKeyOf31Bytes_throws() {
        assertThatThrownBy(() -> new Xaes256Gcm(new byte[31])).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void seal_withNonceOf12Bytes_throws() {
        var aead = new Xaes256Gcm(KEY_1);
        assertThatThrownBy(() -> aead.seal(new byte[12], MESSAGE, new byte[0]))
            .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void deriveKey_withNonceOf23Bytes_throws() {
        var aead = new Xaes256Gcm(KEY_1);
        assertThatThrownBy(() -> aead.deriveKey(new byte[23]))
            .isInstanceOf(IllegalArgumentException.class)
            .hasMessageContaining("24");
    }
}
