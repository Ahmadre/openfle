/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.crypto;

import com.ahmadre.openfle.core.AuthenticationFailedException;
import com.ahmadre.openfle.core.FieldEncryptionException;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Objects;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * XAES-256-GCM as specified in <a href="https://c2sp.org/XAES-256-GCM">C2SP XAES-256-GCM</a>: AES-256-GCM with
 * a 192-bit nonce. A subkey is derived from the key and the first 12 bytes of the nonce with the NIST SP 800-108r1
 * counter KDF on CMAC-AES-256; the last 12 bytes of the nonce are the GCM nonce. Random nonces are safe for a
 * practically unlimited number of messages under one key.
 *
 * <p>Instances are immutable and thread-safe.
 */
public final class Xaes256Gcm {

    /** Key length in bytes. */
    public static final int KEY_BYTES = 32;
    /** Nonce length in bytes. */
    public static final int NONCE_BYTES = 24;
    /** Authentication tag length in bytes. */
    public static final int TAG_BYTES = 16;

    private static final int BLOCK = 16;
    private static final int HALF_NONCE = 12;

    private final SecretKeySpec key;
    private final byte[] k1;

    /**
     * Creates the cipher for one key.
     *
     * @param key 32 bytes; copied
     * @throws IllegalArgumentException if the key is not 32 bytes long
     */
    public Xaes256Gcm(byte[] key) {
        if (key == null || key.length != KEY_BYTES) {
            throw new IllegalArgumentException("XAES-256-GCM needs a key of " + KEY_BYTES + " bytes");
        }
        this.key = new SecretKeySpec(key, "AES");
        byte[] l = encryptBlock(new byte[BLOCK]);
        this.k1 = shiftLeftOne(l);
        if ((l[0] & 0x80) != 0) {
            k1[BLOCK - 1] ^= (byte) 0x87;
        }
        Arrays.fill(l, (byte) 0);
    }

    /**
     * Encrypts and authenticates.
     *
     * @param nonce 24 bytes, never reused with this key (random is fine)
     * @param plaintext the message
     * @param aad associated data, authenticated but not encrypted
     * @return ciphertext followed by the 16-byte tag
     * @throws IllegalArgumentException if the nonce is not 24 bytes long
     */
    public byte[] seal(byte[] nonce, byte[] plaintext, byte[] aad) {
        Objects.requireNonNull(plaintext, "plaintext");
        Objects.requireNonNull(aad, "aad");
        return gcm(Cipher.ENCRYPT_MODE, nonce, plaintext, aad);
    }

    /**
     * Checks and decrypts.
     *
     * @param nonce the 24-byte nonce used to seal
     * @param ciphertext ciphertext followed by the tag
     * @param aad the associated data used to seal
     * @return the plaintext
     * @throws AuthenticationFailedException if anything does not match
     * @throws IllegalArgumentException if the nonce is not 24 bytes long
     */
    public byte[] open(byte[] nonce, byte[] ciphertext, byte[] aad) {
        Objects.requireNonNull(ciphertext, "ciphertext");
        Objects.requireNonNull(aad, "aad");
        if (ciphertext.length < TAG_BYTES) {
            throw new AuthenticationFailedException();
        }
        return gcm(Cipher.DECRYPT_MODE, nonce, ciphertext, aad);
    }

    /** Derived AES-256-GCM key {@code Kx} for a nonce. Package-private for the vector test. */
    byte[] deriveKey(byte[] nonce) {
        checkNonce(nonce);
        byte[] kx = new byte[KEY_BYTES];
        for (int counter = 1; counter <= 2; counter++) {
            byte[] m = new byte[BLOCK];
            m[1] = (byte) counter;
            m[2] = 0x58; // label "X"
            System.arraycopy(nonce, 0, m, 4, HALF_NONCE);
            for (int i = 0; i < BLOCK; i++) {
                m[i] ^= k1[i];
            }
            byte[] half = encryptBlock(m);
            System.arraycopy(half, 0, kx, (counter - 1) * BLOCK, BLOCK);
            Arrays.fill(half, (byte) 0);
            Arrays.fill(m, (byte) 0);
        }
        return kx;
    }

    private byte[] gcm(int mode, byte[] nonce, byte[] input, byte[] aad) {
        byte[] kx = deriveKey(nonce);
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, new SecretKeySpec(kx, "AES"), new GCMParameterSpec(TAG_BYTES * 8, nonce, HALF_NONCE, HALF_NONCE));
            cipher.updateAAD(aad);
            return cipher.doFinal(input);
        } catch (GeneralSecurityException e) {
            if (mode == Cipher.DECRYPT_MODE) {
                throw new AuthenticationFailedException();
            }
            throw new FieldEncryptionException("AES-256-GCM is not available", e);
        } finally {
            Arrays.fill(kx, (byte) 0);
        }
    }

    private byte[] encryptBlock(byte[] block) {
        try {
            Cipher aes = Cipher.getInstance("AES/ECB/NoPadding");
            aes.init(Cipher.ENCRYPT_MODE, key);
            return aes.doFinal(block);
        } catch (GeneralSecurityException e) {
            throw new FieldEncryptionException("AES-256 is not available", e);
        }
    }

    private static byte[] shiftLeftOne(byte[] in) {
        byte[] out = new byte[in.length];
        for (int i = 0; i < in.length; i++) {
            int next = i + 1 < in.length ? (in[i + 1] & 0xff) >>> 7 : 0;
            out[i] = (byte) ((in[i] << 1) | next);
        }
        return out;
    }

    private static void checkNonce(byte[] nonce) {
        if (nonce == null || nonce.length != NONCE_BYTES) {
            throw new IllegalArgumentException("XAES-256-GCM needs a nonce of " + NONCE_BYTES + " bytes");
        }
    }
}
