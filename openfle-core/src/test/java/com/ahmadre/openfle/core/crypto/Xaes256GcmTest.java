/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.crypto;

import static java.nio.charset.StandardCharsets.US_ASCII;
import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.AuthenticationFailedException;
import com.ahmadre.openfle.core.Hex;
import java.util.Arrays;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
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

    // Algorithm 0x02: synthetic nonce, vector from the queryable-encryption design (section 4.4)
    private static final byte[] KEY_DET = Hex.decode("000102030405060708090a0b0c0d0e0f101112131415161718191a1b1c1d1e1f");
    private static final byte[] AAD_DET = Hex.decode("464c01020100112233445566778899aabbccddeeff637573746f6d65722e656d61696c");

    @Test
    void nonceKey_matchesTheSpecVector() {
        assertThat(Hex.encode(new Xaes256Gcm(KEY_DET).nonceKey()))
            .isEqualTo("8c12ef134de648f87275777b31d6e0ccdde4078abe7f536eb1c590407a2ec5f3");
    }

    @Test
    void syntheticNonce_matchesTheSpecVector() {
        byte[] nonce = new Xaes256Gcm(KEY_DET).syntheticNonce(AAD_DET, "alice@example.org".getBytes(UTF_8));
        assertThat(Hex.encode(nonce)).isEqualTo("95868e36aac1c813334833988cd5fead990aa27a2c18fe5d");
    }

    @Test
    void syntheticNonce_isStable() {
        var aead = new Xaes256Gcm(KEY_DET);
        byte[] p = "alice@example.org".getBytes(UTF_8);
        assertThat(aead.syntheticNonce(AAD_DET, p)).isEqualTo(aead.syntheticNonce(AAD_DET, p))
            .isEqualTo(new Xaes256Gcm(KEY_DET).syntheticNonce(AAD_DET, p));
    }

    @Test
    void syntheticNonce_dependsOnAadLengthPrefix() {
        var aead = new Xaes256Gcm(KEY_DET);
        assertThat(aead.syntheticNonce(new byte[] {'a', 'b'}, new byte[] {'c'}))
            .isNotEqualTo(aead.syntheticNonce(new byte[] {'a'}, new byte[] {'b', 'c'}));
    }

    @Test
    void syntheticNonce_dependsOnKeyAadAndPlaintext() {
        var aead = new Xaes256Gcm(KEY_DET);
        byte[] p = "alice@example.org".getBytes(UTF_8);
        byte[] n = aead.syntheticNonce(AAD_DET, p);
        assertThat(n).hasSize(Xaes256Gcm.NONCE_BYTES);
        assertThat(new Xaes256Gcm(KEY_1).syntheticNonce(AAD_DET, p)).isNotEqualTo(n);
        byte[] otherAad = AAD_DET.clone();
        otherAad[otherAad.length - 1] ^= 1;
        assertThat(aead.syntheticNonce(otherAad, p)).isNotEqualTo(n);
        assertThat(aead.syntheticNonce(AAD_DET, "alice@example.orh".getBytes(UTF_8))).isNotEqualTo(n);
        assertThat(aead.syntheticNonce(AAD_DET, new byte[0])).hasSize(Xaes256Gcm.NONCE_BYTES);
    }

    @Test
    void sealWithSyntheticNonce_matchesTheSpecVector() {
        var aead = new Xaes256Gcm(KEY_DET);
        byte[] p = "alice@example.org".getBytes(UTF_8);
        assertThat(Hex.encode(aead.seal(aead.syntheticNonce(AAD_DET, p), p, AAD_DET)))
            .isEqualTo("78afba23cf9bec78fcb42fbfe82e34b2a017fb179bf4fe0a055ef25563543f0e01");
    }

    @Test
    void syntheticNonce_prefixesTheAadLengthAsFourBytesBigEndian() throws Exception {
        var aead = new Xaes256Gcm(KEY_DET);
        byte[] aad = new byte[0x01_02_03];
        aad[7] = 9;
        byte[] p = {1, 2, 3};
        var mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(aead.nonceKey(), "HmacSHA256"));
        mac.update(new byte[] {0x00, 0x01, 0x02, 0x03});
        mac.update(aad);
        byte[] expected = Arrays.copyOf(mac.doFinal(p), Xaes256Gcm.NONCE_BYTES);
        assertThat(aead.syntheticNonce(aad, p)).isEqualTo(expected);
    }
}
