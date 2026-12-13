/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.crypto;

import static org.assertj.core.api.Assertions.assertThat;

import com.ahmadre.openfle.core.Hex;
import org.bouncycastle.crypto.digests.SHAKEDigest;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Accumulated randomized test from https://c2sp.org/XAES-256-GCM, with the procedure of the test in the reference
 * implementation filippo.io/xaes256gcm: key, nonce, plaintext and AAD come from one SHAKE-128 stream with empty
 * input, every ciphertext goes into a second SHAKE-128 instance, and its first 32 bytes are compared.
 */
class Xaes256GcmAccumulatedTest {

    @Test
    void accumulated_10000Iterations_matchesSpec() {
        assertThat(Hex.encode(accumulate(10_000)))
            .isEqualTo("e6b9edf2df6cec60c8cbd864e2211b597fb69a529160cd040d56c0c210081939");
    }

    @Test
    @Tag("slow")
    void accumulated_1000000Iterations_matchesSpec() {
        assertThat(Hex.encode(accumulate(1_000_000)))
            .isEqualTo("2163ae1445985a30b60585ee67daa55674df06901b890593e824b8a7c885ab15");
    }

    @Test
    void rngStream_startsAsInTheSpec() {
        var rng = new SHAKEDigest(128);
        assertThat(Hex.encode(read(rng, 16))).isEqualTo("7f9c2ba4e88f827d616045507605853e");
    }

    private static byte[] accumulate(int iterations) {
        var rng = new SHAKEDigest(128);
        var hash = new SHAKEDigest(128);
        for (int i = 0; i < iterations; i++) {
            byte[] key = read(rng, Xaes256Gcm.KEY_BYTES);
            byte[] nonce = read(rng, Xaes256Gcm.NONCE_BYTES);
            byte[] plaintext = read(rng, read(rng, 1)[0] & 0xff);
            byte[] aad = read(rng, read(rng, 1)[0] & 0xff);
            var aead = new Xaes256Gcm(key);
            byte[] ciphertext = aead.seal(nonce, plaintext, aad);
            assertThat(aead.open(nonce, ciphertext, aad)).isEqualTo(plaintext);
            hash.update(ciphertext, 0, ciphertext.length);
        }
        byte[] out = new byte[32];
        hash.doFinal(out, 0, out.length);
        return out;
    }

    private static byte[] read(SHAKEDigest rng, int length) {
        byte[] out = new byte[length];
        if (length > 0) {
            rng.doOutput(out, 0, length);
        }
        return out;
    }
}
