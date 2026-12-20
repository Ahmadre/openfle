/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.openbao;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.AuthenticationFailedException;
import com.ahmadre.openfle.core.FieldEncryptionException;
import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.core.key.InMemoryDataKeyStore;
import com.ahmadre.openfle.core.key.UnknownMasterKeyException;
import com.ahmadre.openfle.openbao.support.DevOpenBao;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OpenBaoKeyEncryptorTest {

    private static final byte[] DATA_KEY = filled(32, 0x11);
    private static final byte[] AAD = DataKeys.wrapAad(UUID.fromString("00112233-4455-6677-8899-aabbccddeeff"),
            "default");

    @TempDir
    Path dir;

    private final String key = DevOpenBao.newKey();
    private final String token = DevOpenBao.tokenWithPolicy(DevOpenBao.transitPolicy(key));

    @Test
    void wrapThenUnwrap_roundTrips() {
        var encryptor = encryptor(key, OpenBaoAuth.token(DevOpenBao.file(dir, token)));

        byte[] wrapped = encryptor.wrap(DATA_KEY, AAD);

        assertThat(encryptor.activeId()).isEqualTo("openbao:transit/" + key);
        assertThat(encryptor.knownIds()).containsExactly("openbao:transit/" + key);
        assertThat(new String(wrapped, StandardCharsets.UTF_8)).startsWith("vault:v1:");
        assertThat(encryptor.unwrap(encryptor.activeId(), wrapped, AAD)).isEqualTo(DATA_KEY);
    }

    @Test
    void unwrap_withOtherAssociatedData_fails() {
        var encryptor = encryptor(key, OpenBaoAuth.token(DevOpenBao.file(dir, token)));
        byte[] wrapped = encryptor.wrap(DATA_KEY, AAD);
        byte[] otherScope = DataKeys.wrapAad(UUID.fromString("00112233-4455-6677-8899-aabbccddeeff"), "other");

        assertThatThrownBy(() -> encryptor.unwrap(encryptor.activeId(), wrapped, otherScope))
                .isInstanceOf(AuthenticationFailedException.class);
        assertThatThrownBy(() -> encryptor.unwrap(encryptor.activeId(), wrapped, new byte[0]))
                .isInstanceOf(AuthenticationFailedException.class);
    }

    @Test
    void ciphertext_isBoundToTheKeyName() {
        String other = DevOpenBao.newKey();
        String both = DevOpenBao.tokenWithPolicy(DevOpenBao.transitPolicy(key) + DevOpenBao.transitPolicy(other));
        var first = encryptor(key, OpenBaoAuth.token(DevOpenBao.file(dir, both)));
        var second = encryptor(other, OpenBaoAuth.token(DevOpenBao.file(dir, both)));
        byte[] wrapped = first.wrap(DATA_KEY, AAD);

        assertThatThrownBy(() -> second.unwrap(second.activeId(), wrapped, AAD))
                .isInstanceOf(AuthenticationFailedException.class);
        assertThatThrownBy(() -> second.unwrap(first.activeId(), wrapped, AAD))
                .isInstanceOf(UnknownMasterKeyException.class);
    }

    @Test
    void unwrap_ofSomethingThatIsNoTransitCiphertext_fails() {
        var encryptor = encryptor(key, OpenBaoAuth.token(DevOpenBao.file(dir, token)));

        assertThatThrownBy(() -> encryptor.unwrap(encryptor.activeId(), filled(72, 0x01), AAD))
                .isInstanceOf(AuthenticationFailedException.class);
    }

    @Test
    void policyWithoutDecrypt_failsWithAClearMessage() {
        String encryptOnly = DevOpenBao.tokenWithPolicy(
                "path \"transit/encrypt/" + key + "\" { capabilities = [\"update\"] }\n"
                        + "path \"transit/keys/" + key + "\" { capabilities = [\"read\"] }\n");
        var encryptor = encryptor(key, OpenBaoAuth.token(DevOpenBao.file(dir, encryptOnly)));
        byte[] wrapped = encryptor.wrap(DATA_KEY, AAD);

        assertThatThrownBy(() -> encryptor.unwrap(encryptor.activeId(), wrapped, AAD))
                .isInstanceOf(OpenBaoException.class)
                .hasMessageContaining("transit/decrypt/" + key)
                .hasMessageContaining("403")
                .hasMessageContaining("permission denied")
                .satisfies(e -> assertNoSecrets(e, encryptOnly))
                .satisfies(e -> assertThat(((OpenBaoException) e).status()).isEqualTo(403));
    }

    @Test
    void revokedToken_isReadAgainFromItsFile_once() throws IOException {
        Path file = DevOpenBao.file(dir, token);
        var encryptor = encryptor(key, OpenBaoAuth.token(file));
        byte[] wrapped = encryptor.wrap(DATA_KEY, AAD);
        String next = DevOpenBao.tokenWithPolicy(DevOpenBao.transitPolicy(key));
        Files.writeString(file, next);
        DevOpenBao.revoke(token);

        assertThat(encryptor.unwrap(encryptor.activeId(), wrapped, AAD)).isEqualTo(DATA_KEY);

        DevOpenBao.revoke(next);
        assertThatThrownBy(() -> encryptor.wrap(DATA_KEY, AAD))
                .isInstanceOf(OpenBaoException.class)
                .hasMessageContaining("403")
                .satisfies(e -> assertNoSecrets(e, token, next));
    }

    @Test
    void appRole_logsIn_andLogsInAgainWhenTheTokenRunsOut() throws InterruptedException {
        var role = DevOpenBao.appRole(DevOpenBao.transitPolicy(key), "2s", 0);
        var encryptor = encryptor(key, OpenBaoAuth.appRole("approle", role.roleId(),
                DevOpenBao.file(dir, role.secretId())));
        byte[] wrapped = encryptor.wrap(DATA_KEY, AAD);

        Thread.sleep(2_500);

        assertThat(encryptor.unwrap(encryptor.activeId(), wrapped, AAD)).isEqualTo(DATA_KEY);
    }

    @Test
    void appRole_whoseSecretIdIsUsedUp_failsAfterOneMoreLogin_withoutTheSecretId() throws InterruptedException {
        var role = DevOpenBao.appRole(DevOpenBao.transitPolicy(key), "2s", 1);
        var encryptor = encryptor(key, OpenBaoAuth.appRole("approle", role.roleId(),
                DevOpenBao.file(dir, role.secretId())));
        encryptor.wrap(DATA_KEY, AAD);

        Thread.sleep(2_500);

        assertThatThrownBy(() -> encryptor.wrap(DATA_KEY, AAD))
                .isInstanceOf(OpenBaoException.class)
                .hasMessageContaining("auth/approle/login")
                .satisfies(e -> assertNoSecrets(e, role.secretId()));
    }

    @Test
    void appRole_withAWrongSecretId_failsWithoutTheSecretId() {
        var role = DevOpenBao.appRole(DevOpenBao.transitPolicy(key), "1h", 0);
        String wrong = UUID.randomUUID().toString();
        var encryptor = encryptor(key, OpenBaoAuth.appRole("approle", role.roleId(), DevOpenBao.file(dir, wrong)));

        assertThatThrownBy(() -> encryptor.wrap(DATA_KEY, AAD))
                .isInstanceOf(OpenBaoException.class)
                .hasMessageContaining("auth/approle/login")
                .satisfies(e -> assertNoSecrets(e, wrong, role.secretId()));
    }

    @Test
    void afterRotate_isCurrentIsFalse_andRewrapAllMovesTheKey() {
        var clock = new MutableClock(Instant.parse("2026-12-13T10:00:00Z"));
        var client = client(OpenBaoAuth.token(DevOpenBao.file(dir, token)));
        var encryptor = new OpenBaoKeyEncryptor(client, "transit", key, Duration.ofSeconds(60), clock);
        var store = new InMemoryDataKeyStore();
        var keys = new DataKeys(store, encryptor, Duration.ofMinutes(5), clock);
        UUID id = keys.active("default").id();
        byte[] v1 = store.findById(id).orElseThrow().wrapped();
        assertThat(encryptor.isCurrent(encryptor.activeId(), v1)).isTrue();

        DevOpenBao.rotate(key);
        assertThat(encryptor.isCurrent(encryptor.activeId(), v1)).isTrue();
        clock.advance(Duration.ofSeconds(61));

        assertThat(encryptor.isCurrent(encryptor.activeId(), v1)).isFalse();
        assertThat(keys.rewrapAll()).isEqualTo(1);
        byte[] v2 = store.findById(id).orElseThrow().wrapped();
        assertThat(new String(v2, StandardCharsets.UTF_8)).startsWith("vault:v2:");
        assertThat(keys.rewrapAll()).isZero();
        assertThat(new DataKeys(store, encryptor, Duration.ofMinutes(5), clock).byId(id)).isNotNull();
        assertThat(encryptor.isCurrent("openbao:transit/elsewhere", v1)).isTrue();
        assertThat(encryptor.isCurrent(encryptor.activeId(), "no version".getBytes(StandardCharsets.UTF_8)))
                .isTrue();
    }

    @Test
    void isCurrent_withAKeyOfAType_otherThanThe256BitAeadTypes_fails_namingTypeAndAllowedTypes() {
        String weak = DevOpenBao.newKey("aes128-gcm96");
        var encryptor = encryptor(weak, OpenBaoAuth.token(DevOpenBao.file(dir,
                DevOpenBao.tokenWithPolicy(DevOpenBao.transitPolicy(weak)))));

        assertThatThrownBy(() -> encryptor.isCurrent(encryptor.activeId(), "vault:v1:AAAA".getBytes(
                StandardCharsets.UTF_8)))
                .isInstanceOf(FieldEncryptionException.class)
                .hasMessageContaining("aes128-gcm96")
                .hasMessageContaining("aes256-gcm96, chacha20-poly1305, xchacha20-poly1305");
    }

    @Test
    void wrap_withAKeyOfAType_otherThanThe256BitAeadTypes_fails_beforeSendingTheDataKey() {
        String weak = DevOpenBao.newKey("aes128-gcm96");
        String readOnly = DevOpenBao.tokenWithPolicy(
                "path \"transit/keys/" + weak + "\" { capabilities = [\"read\"] }\n");
        var encryptor = encryptor(weak, OpenBaoAuth.token(DevOpenBao.file(dir, readOnly)));

        assertThatThrownBy(() -> encryptor.wrap(DATA_KEY, AAD))
                .isInstanceOf(FieldEncryptionException.class)
                .hasMessageContaining("aes128-gcm96")
                .hasMessageContaining("aes256-gcm96, chacha20-poly1305, xchacha20-poly1305");
    }

    @Test
    void isCurrent_withAChaCha20Key_isAccepted() {
        String chacha = DevOpenBao.newKey("chacha20-poly1305");
        var encryptor = encryptor(chacha, OpenBaoAuth.token(DevOpenBao.file(dir,
                DevOpenBao.tokenWithPolicy(DevOpenBao.transitPolicy(chacha)))));

        assertThat(encryptor.isCurrent(encryptor.activeId(), "vault:v1:AAAA".getBytes(StandardCharsets.UTF_8)))
                .isTrue();
    }

    @Test
    void health_ofARunningServer_isInitializedAndUnsealed() {
        var health = client(OpenBaoAuth.token(DevOpenBao.file(dir, token))).health();

        assertThat(health.initialized()).isTrue();
        assertThat(health.sealed()).isFalse();
        assertThat(health.version()).isEqualTo("2.7.3");
    }

    @Test
    void serviceDown_failsWithAddressNotToken() throws IOException {
        int port;
        try (var socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        URI address = URI.create("http://127.0.0.1:" + port);
        var encryptor = new OpenBaoKeyEncryptor(OpenBaoClient.builder(address)
                .auth(OpenBaoAuth.token(DevOpenBao.file(dir, token)))
                .timeout(Duration.ofSeconds(2))
                .build(), "transit", key);

        assertThatThrownBy(() -> encryptor.wrap(DATA_KEY, AAD))
                .isInstanceOf(OpenBaoException.class)
                .hasMessageContaining(address.toString())
                .satisfies(e -> assertNoSecrets(e, token));
    }

    @Test
    void tls_withTheCaCertificate_works_andWithoutItIsRefused() {
        var tls = DevOpenBao.tls(dir);
        try {
            Path rootToken = DevOpenBao.file(dir, "root-token-for-tests-only");
            var trusting = OpenBaoClient.builder(tls.address())
                    .auth(OpenBaoAuth.token(rootToken))
                    .caCertificate(tls.caCertificate())
                    .build();
            var distrusting = OpenBaoClient.builder(tls.address()).auth(OpenBaoAuth.token(rootToken)).build();

            assertThat(trusting.health().initialized()).isTrue();
            assertThatThrownBy(distrusting::health)
                    .isInstanceOf(OpenBaoException.class)
                    .hasMessageContaining(tls.address().toString());
        } finally {
            tls.container().stop();
        }
    }

    private OpenBaoKeyEncryptor encryptor(String keyName, OpenBaoAuth auth) {
        return new OpenBaoKeyEncryptor(client(auth), "transit", keyName);
    }

    private static OpenBaoClient client(OpenBaoAuth auth) {
        return OpenBaoClient.builder(DevOpenBao.address()).auth(auth).build();
    }

    static void assertNoSecrets(Throwable thrown, String... secrets) {
        for (Throwable t = thrown; t != null; t = t.getCause()) {
            for (String secret : secrets) {
                assertThat(String.valueOf(t.getMessage())).doesNotContain(secret);
                assertThat(t.toString()).doesNotContain(secret);
            }
        }
    }

    private static byte[] filled(int length, int value) {
        byte[] bytes = new byte[length];
        Arrays.fill(bytes, (byte) value);
        return bytes;
    }

    /** A clock that tests move forward by hand. */
    static final class MutableClock extends Clock {

        private volatile Instant now;

        MutableClock(Instant start) {
            this.now = start;
        }

        void advance(Duration by) {
            now = now.plus(by);
        }

        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
