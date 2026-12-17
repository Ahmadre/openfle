/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core.crypto;

import com.ahmadre.openfle.core.AuthenticationFailedException;
import com.ahmadre.openfle.core.FieldEncryptionException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.util.Arrays;
import java.util.Objects;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * XAES-256-GCM as specified in <a href="https://c2sp.org/XAES-256-GCM">C2SP XAES-256-GCM</a>: AES-256-GCM with
 * a 192-bit nonce. A subkey is derived from the key and the first 12 bytes of the nonce with the NIST SP 800-108r1
 * counter KDF on CMAC-AES-256; the last 12 bytes of the nonce are the GCM nonce. Random nonces are safe for a
 * practically unlimited number of messages under one key.
 *
 * <p>For algorithm {@code 0x02} the nonce is synthetic instead of random: the first 24 bytes of HMAC-SHA-256 over
 * the length of the associated data, the associated data and the plaintext, under a nonce key {@code Kn} derived
 * from the key with the same KDF (label {@code D}, context {@code OpenFLE-DET1}). The same plaintext with the same
 * associated data then gives the same value; see {@link #syntheticNonce(byte[], byte[])}.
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
    private static final byte LABEL_XAES = 0x58; // "X"
    private static final byte LABEL_NONCE = 0x44; // "D"
    private static final byte[] NONCE_CONTEXT = "OpenFLE-DET1".getBytes(StandardCharsets.US_ASCII);

    private final SecretKeySpec key;
    private final byte[] k1;
    private final SecretKeySpec nonceKey;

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
        byte[] kn = kdf(LABEL_NONCE, NONCE_CONTEXT);
        this.nonceKey = new SecretKeySpec(kn, "HmacSHA256");
        Arrays.fill(kn, (byte) 0);
    }

    /**
     * Synthetic nonce for algorithm {@code 0x02}: the first 24 bytes of
     * {@code HMAC-SHA-256(Kn, be32(len(aad)) || aad || plaintext)}. Equal inputs give equal nonces, so sealing with
     * it is deterministic; different inputs give different nonces unless HMAC-SHA-256 collides in 192 bits.
     *
     * @param aad the associated data the value is sealed with
     * @param plaintext the message
     * @return 24 bytes
     */
    public byte[] syntheticNonce(byte[] aad, byte[] plaintext) {
        Objects.requireNonNull(aad, "aad");
        Objects.requireNonNull(plaintext, "plaintext");
        try {
            Mac hmac = Mac.getInstance("HmacSHA256");
            hmac.init(nonceKey);
            hmac.update(ByteBuffer.allocate(Integer.BYTES).putInt(aad.length).array());
            hmac.update(aad);
            byte[] mac = hmac.doFinal(plaintext);
            byte[] nonce = Arrays.copyOf(mac, NONCE_BYTES);
            Arrays.fill(mac, (byte) 0);
            return nonce;
        } catch (GeneralSecurityException e) {
            throw new FieldEncryptionException("HMAC-SHA-256 is not available", e);
        }
    }

    /** Nonce key {@code Kn}. Package-private for the vector test. */
    byte[] nonceKey() {
        return nonceKey.getEncoded();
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
        return kdf(LABEL_XAES, Arrays.copyOf(nonce, HALF_NONCE));
    }

    /**
     * NIST SP 800-108r1 counter KDF on CMAC-AES-256 with two output blocks, as C2SP XAES-256-GCM uses it:
     * {@code M_i = 00 i label 00 || context}, a one-block message, so CMAC is {@code AES(M_i xor K1)}.
     */
    private byte[] kdf(byte label, byte[] context) {
        byte[] kx = new byte[KEY_BYTES];
        for (int counter = 1; counter <= 2; counter++) {
            byte[] m = new byte[BLOCK];
            m[1] = (byte) counter;
            m[2] = label;
            System.arraycopy(context, 0, m, 4, HALF_NONCE);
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

    /**
     * The AES block cipher on exactly one 16-byte block, the building block of the CMAC key derivation.
     * "AES/ECB/NoPadding" is how the JCA exposes a single block; no message is encrypted this way.
     */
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
