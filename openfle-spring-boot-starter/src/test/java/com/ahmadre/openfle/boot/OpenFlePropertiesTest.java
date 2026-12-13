/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.key.KeyEncryptor;
import com.ahmadre.openfle.mongodb.FieldEncryptionConfigurationException;
import com.ahmadre.openfle.mongodb.PlaintextRead;
import java.time.Duration;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.MapConfigurationPropertySource;

class OpenFlePropertiesTest {

    private static final String K1 = key((byte) 0x11);
    private static final String K2 = key((byte) 0x22);

    @Test
    void bind_withoutAnything_usesTheDefaultsOfTheSpec() {
        OpenFleProperties properties = bind(Map.of());

        assertThat(properties.getMasterKeys()).isEmpty();
        assertThat(properties.getActiveMasterKey()).isNull();
        assertThat(properties.getKeyCollection()).isEqualTo("openfle_keys");
        assertThat(properties.getKeyCacheTtl()).isEqualTo(Duration.ofMinutes(5));
        assertThat(properties.getPlaintextRead()).isEqualTo(PlaintextRead.REJECT);
        assertThat(properties.isMigrateOnStartup()).isTrue();
        assertThat(properties.isRewrapOnStartup()).isTrue();
        assertThat(properties.getMigrationBatchSize()).isEqualTo(200);
    }

    @Test
    void bind_withEveryProperty_takesThem() {
        OpenFleProperties properties = bind(Map.of("openfle.master-keys[0].id", "k1",
                "openfle.master-keys[0].value", K1, "openfle.active-master-key", "k1",
                "openfle.key-collection", "keys", "openfle.key-cache-ttl", "30s", "openfle.plaintext-read", "accept",
                "openfle.migrate-on-startup", "false", "openfle.rewrap-on-startup", "false",
                "openfle.migration-batch-size", "50"));

        assertThat(properties.getMasterKeys()).extracting(OpenFleProperties.MasterKey::getId).containsExactly("k1");
        assertThat(properties.getActiveMasterKey()).isEqualTo("k1");
        assertThat(properties.getKeyCollection()).isEqualTo("keys");
        assertThat(properties.getKeyCacheTtl()).isEqualTo(Duration.ofSeconds(30));
        assertThat(properties.getPlaintextRead()).isEqualTo(PlaintextRead.ACCEPT);
        assertThat(properties.isMigrateOnStartup()).isFalse();
        assertThat(properties.isRewrapOnStartup()).isFalse();
        assertThat(properties.getMigrationBatchSize()).isEqualTo(50);
    }

    @Test
    void keyEncryptor_withSpacesAndNewlineAroundTheValue_decodesIt() {
        KeyEncryptor encryptor = bind(Map.of("openfle.master-keys[0].id", "k1",
                "openfle.master-keys[0].value", "  " + K1 + "\r\n")).keyEncryptor();

        assertThat(encryptor.activeId()).isEqualTo("k1");
        byte[] aad = {1};
        assertThat(encryptor.unwrap("k1", encryptor.wrap(new byte[32], aad), aad)).isEqualTo(new byte[32]);
    }

    @Test
    void keyEncryptor_withTwoKeysAndAnActiveOne_usesIt() {
        KeyEncryptor encryptor = bind(Map.of("openfle.master-keys[0].id", "k1", "openfle.master-keys[0].value", K1,
                "openfle.master-keys[1].id", "k2", "openfle.master-keys[1].value", K2,
                "openfle.active-master-key", "k2")).keyEncryptor();

        assertThat(encryptor.activeId()).isEqualTo("k2");
        assertThat(encryptor.knownIds()).containsExactlyInAnyOrder("k1", "k2");
    }

    @Test
    void keyEncryptor_withKeyOf33Bytes_fails_withoutQuotingTheValue() {
        String bad = Base64.getEncoder().encodeToString(new byte[33]);
        OpenFleProperties properties = bind(Map.of("openfle.master-keys[0].id", "k1",
                "openfle.master-keys[0].value", bad));

        assertThatThrownBy(properties::keyEncryptor).isInstanceOf(FieldEncryptionConfigurationException.class)
                .hasMessageContaining("k1").hasMessageContaining("32").hasMessageNotContaining(bad).hasNoCause();
    }

    @Test
    void keyEncryptor_withoutValue_fails_namingTheId() {
        OpenFleProperties properties = bind(Map.of("openfle.master-keys[0].id", "k1"));

        assertThatThrownBy(properties::keyEncryptor).isInstanceOf(FieldEncryptionConfigurationException.class)
                .hasMessageContaining("k1");
    }

    @Test
    void keyEncryptor_withoutId_fails() {
        OpenFleProperties properties = bind(Map.of("openfle.master-keys[0].value", K1));

        assertThatThrownBy(properties::keyEncryptor).isInstanceOf(FieldEncryptionConfigurationException.class)
                .hasMessageContaining("openfle.master-keys[0].id").hasMessageNotContaining(K1);
    }

    @Test
    void keyEncryptor_withUnresolvedPlaceholder_saysSo() {
        OpenFleProperties properties = bind(Map.of("openfle.master-keys[0].id", "k1",
                "openfle.master-keys[0].value", "${OPENFLE_MASTER_KEY}"));

        assertThatThrownBy(properties::keyEncryptor).isInstanceOf(FieldEncryptionConfigurationException.class)
                .hasMessageContaining("k1").hasMessageContaining("placeholder");
    }

    @Test
    void masterKey_hasNoPublicGetterForTheValue() {
        assertThat(Arrays.stream(OpenFleProperties.MasterKey.class.getMethods()).map(m -> m.getName()))
                .contains("getId", "setId", "setValue").doesNotContain("getValue", "value");
    }

    @Test
    void toString_hidesKeyValues() {
        OpenFleProperties properties = bind(Map.of("openfle.master-keys[0].id", "k1",
                "openfle.master-keys[0].value", K1));

        assertThat(properties.toString()).contains("k1").doesNotContain(K1);
        assertThat(properties.getMasterKeys().get(0).toString()).contains("k1").doesNotContain(K1);
    }

    @Test
    void bind_theRevokedDataKeysExampleOfTheDocs() throws java.io.IOException {
        assertThat(bind(example("revoked-data-keys.properties")).getRevokedDataKeys())
                .containsExactly(java.util.UUID.fromString("1b4e28ba-2fa1-41d2-883f-0016d3cca427"));
    }

    @Test
    void bind_theOpenBaoExamplesOfTheDocs() throws java.io.IOException {
        OpenFleProperties plain = bind(example("openbao.properties"));
        OpenFleProperties move = bind(example("openbao-move.properties"));

        for (OpenFleProperties properties : java.util.List.of(plain, move)) {
            assertThat(properties.getOpenbao().getAddress()).isEqualTo("https://openbao.internal:8200");
            assertThat(properties.getOpenbao().getKey()).isEqualTo("my-app");
            assertThat(properties.getOpenbao().getMount()).isEqualTo("transit");
            assertThat(properties.getOpenbao().getTimeout()).isEqualTo(Duration.ofSeconds(5));
            assertThat(properties.getOpenbao().getAuth().getMethod()).isEqualTo(OpenFleProperties.AuthMethod.KUBERNETES);
            assertThat(properties.getOpenbao().getAuth().getRole()).isEqualTo("my-app");
            assertThat(properties.getOpenbao().getAuth().getJwtFile())
                    .isEqualTo(java.nio.file.Path.of("/var/run/secrets/kubernetes.io/serviceaccount/token"));
        }
        assertThat(plain.getOpenbao().getCaCert()).isEqualTo(java.nio.file.Path.of("/etc/openbao/ca.pem"));
        assertThat(move.getMasterKeys()).extracting(OpenFleProperties.MasterKey::getId).containsExactly("2026-12");
        assertThat(move.toString()).doesNotContain("OPENFLE_MASTER_KEY");
    }

    private static Map<String, String> example(String name) throws java.io.IOException {
        var properties = new java.util.Properties();
        try (var in = OpenFlePropertiesTest.class.getResourceAsStream("/examples/" + name)) {
            properties.load(in);
        }
        var values = new java.util.HashMap<String, String>();
        properties.stringPropertyNames().forEach(key -> values.put(key, properties.getProperty(key)));
        return values;
    }

    private static OpenFleProperties bind(Map<String, String> values) {
        return new Binder(new MapConfigurationPropertySource(values))
                .bindOrCreate("openfle", OpenFleProperties.class);
    }

    private static String key(byte fill) {
        byte[] bytes = new byte[32];
        Arrays.fill(bytes, fill);
        return Base64.getEncoder().encodeToString(bytes);
    }
}
