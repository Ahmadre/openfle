/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.openbao;

import com.ahmadre.openfle.core.AuthenticationFailedException;
import com.ahmadre.openfle.core.FieldEncryptionException;
import com.ahmadre.openfle.core.key.KeyEncryptor;
import com.ahmadre.openfle.core.key.UnknownMasterKeyException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import tools.jackson.databind.JsonNode;

/**
 * Wraps data keys with a key in OpenBao's Transit engine. The master key never leaves OpenBao. The associated data
 * of OpenFLE goes to Transit as {@code associated_data}, so a wrapped key only unwraps for its own id and scope.
 *
 * <p>The master key id is {@code openbao:<mount>/<key>}. After the Transit key gets a new version,
 * {@link #isCurrent} reports keys wrapped under older versions, and {@code DataKeys.rewrapAll()} wraps them again.
 *
 * <p>The Transit key must be of type {@code aes256-gcm96} (or {@code chacha20-poly1305}); the policy needs
 * {@code update} on {@code <mount>/encrypt/<key>} and {@code <mount>/decrypt/<key>} and {@code read} on
 * {@code <mount>/keys/<key>}.
 */
public final class OpenBaoKeyEncryptor implements KeyEncryptor {

    /** The prefix of every master key id of this encryptor. */
    public static final String ID_PREFIX = "openbao:";

    private static final Pattern CIPHERTEXT = Pattern.compile("vault:v([1-9][0-9]{0,8}):[A-Za-z0-9+/]+={0,2}");
    private static final int DATA_KEY_BYTES = 32;
    /** Transit key types with a 256-bit key that take associated data. No 128-bit key, no asymmetric key. */
    private static final List<String> KEY_TYPES = List.of("aes256-gcm96", "chacha20-poly1305", "xchacha20-poly1305");

    private final OpenBaoClient client;
    private final String mount;
    private final String keyName;
    private final String id;
    private final Duration versionCacheTtl;
    private final Clock clock;

    private int latestVersion;
    private Instant latestVersionUntil;

    /**
     * Creates the encryptor; the newest key version is looked up at most once a minute.
     *
     * @param client the client
     * @param mount where Transit is mounted, usually {@code transit}
     * @param keyName the Transit key
     */
    public OpenBaoKeyEncryptor(OpenBaoClient client, String mount, String keyName) {
        this(client, mount, keyName, Duration.ofSeconds(60), Clock.systemUTC());
    }

    /**
     * Creates the encryptor.
     *
     * @param client the client
     * @param mount where Transit is mounted
     * @param keyName the Transit key
     * @param versionCacheTtl how long the newest key version is kept before it is looked up again
     * @param clock the time source
     */
    public OpenBaoKeyEncryptor(OpenBaoClient client, String mount, String keyName, Duration versionCacheTtl,
            Clock clock) {
        this.client = Objects.requireNonNull(client, "client");
        this.mount = OpenBaoClient.requireName(mount, "mount", true);
        this.keyName = OpenBaoClient.requireName(keyName, "key name", false);
        this.versionCacheTtl = Objects.requireNonNull(versionCacheTtl, "versionCacheTtl");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (versionCacheTtl.isNegative()) {
            throw new IllegalArgumentException("versionCacheTtl must not be negative");
        }
        this.id = ID_PREFIX + mount + "/" + keyName;
    }

    @Override
    public String activeId() {
        return id;
    }

    @Override
    public Set<String> knownIds() {
        return Set.of(id);
    }

    /**
     * Wraps a data key with the Transit key, after checking that the key is of one of the 256-bit AEAD types.
     *
     * @throws FieldEncryptionException if the Transit key is of another type
     */
    @Override
    public byte[] wrap(byte[] dataKey, byte[] aad) {
        Objects.requireNonNull(dataKey, "dataKey");
        Objects.requireNonNull(aad, "aad");
        latestVersion();
        Base64.Encoder base64 = Base64.getEncoder();
        JsonNode answer = client.post(mount + "/encrypt/" + keyName,
                Map.of("plaintext", base64.encodeToString(dataKey), "associated_data", base64.encodeToString(aad)));
        JsonNode ciphertext = answer.path("data").path("ciphertext");
        if (!ciphertext.isString() || !CIPHERTEXT.matcher(ciphertext.asString()).matches()) {
            throw new FieldEncryptionException("OpenBao at " + client.address() + " gave no ciphertext for " + id);
        }
        return ciphertext.asString().getBytes(StandardCharsets.US_ASCII);
    }

    @Override
    public byte[] unwrap(String masterKeyId, byte[] wrapped, byte[] aad) {
        Objects.requireNonNull(wrapped, "wrapped");
        Objects.requireNonNull(aad, "aad");
        if (!id.equals(masterKeyId)) {
            throw new UnknownMasterKeyException(masterKeyId);
        }
        String ciphertext = new String(wrapped, StandardCharsets.US_ASCII);
        if (!CIPHERTEXT.matcher(ciphertext).matches()) {
            throw new AuthenticationFailedException();
        }
        JsonNode answer;
        try {
            answer = client.post(mount + "/decrypt/" + keyName,
                    Map.of("ciphertext", ciphertext, "associated_data", Base64.getEncoder().encodeToString(aad)));
        } catch (OpenBaoException e) {
            if (e.status() == 400) {
                throw new AuthenticationFailedException();
            }
            throw e;
        }
        JsonNode plaintext = answer.path("data").path("plaintext");
        byte[] dataKey;
        try {
            dataKey = plaintext.isString() ? Base64.getDecoder().decode(plaintext.asString()) : new byte[0];
        } catch (IllegalArgumentException e) {
            dataKey = new byte[0];
        }
        if (dataKey.length != DATA_KEY_BYTES) {
            Arrays.fill(dataKey, (byte) 0);
            throw new AuthenticationFailedException();
        }
        return dataKey;
    }

    @Override
    public boolean isCurrent(String masterKeyId, byte[] wrapped) {
        if (!id.equals(masterKeyId)) {
            return true;
        }
        Matcher matcher = CIPHERTEXT.matcher(new String(wrapped, StandardCharsets.US_ASCII));
        if (!matcher.matches()) {
            return true;
        }
        return Integer.parseInt(matcher.group(1)) >= latestVersion();
    }

    private synchronized int latestVersion() {
        Instant now = clock.instant();
        if (latestVersionUntil == null || !now.isBefore(latestVersionUntil)) {
            JsonNode key = client.get(mount + "/keys/" + keyName).path("data");
            JsonNode type = key.path("type");
            if (!type.isString() || !KEY_TYPES.contains(type.asString())) {
                throw new FieldEncryptionException("OpenBao key " + id + " at " + client.address() + " is of type "
                        + (type.isString() ? type.asString() : "unknown") + "; OpenFLE wraps data keys only with a"
                        + " 256-bit key of type " + String.join(", ", KEY_TYPES));
            }
            JsonNode version = key.path("latest_version");
            if (!version.canConvertToInt() || version.asInt() < 1) {
                throw new FieldEncryptionException("OpenBao at " + client.address() + " gave no key version for "
                        + id);
            }
            latestVersion = version.asInt();
            latestVersionUntil = now.plus(versionCacheTtl);
        }
        return latestVersion;
    }
}
