/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import static org.assertj.core.api.Assertions.assertThat;

import com.ahmadre.openfle.boot.sample.Account;
import com.ahmadre.openfle.core.key.CompositeKeyEncryptor;
import com.ahmadre.openfle.core.key.KeyEncryptor;
import com.ahmadre.openfle.openbao.OpenBaoKeyEncryptor;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.ServerSocket;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Base64;
import java.util.Map;
import java.util.TreeMap;
import java.util.stream.Collectors;
import org.bson.BsonDocument;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.data.mongodb.autoconfigure.DataMongoAutoConfiguration;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.HealthIndicator;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.mongodb.autoconfigure.MongoAutoConfiguration;
import org.springframework.boot.test.context.FilteredClassLoader;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.data.mongodb.core.MongoTemplate;

class OpenFleOpenBaoConfigurationTest {

    private static final String K1 = key((byte) 0x11);

    @TempDir
    Path dir;

    private final OpenBaoContainer bao = OpenBaoContainer.shared();
    private final String transitKey = bao.newKey();
    private final String token = bao.tokenFor(transitKey);
    private final String openBaoId = "openbao:transit/" + transitKey;

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(MongoAutoConfiguration.class, DataMongoAutoConfiguration.class,
                    OpenFleAutoConfiguration.class))
            .withUserConfiguration(WithAccount.class);

    @Test
    void onlyOpenBao_buildsTheOpenBaoEncryptor_andValuesAreStoredEncrypted() {
        String uri = MongoContainer.freshUri();
        runner.withPropertyValues(openBao(token)).withPropertyValues("spring.mongodb.uri=" + uri).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            KeyEncryptor encryptor = ctx.getBean(KeyEncryptor.class);
            assertThat(encryptor).isInstanceOf(OpenBaoKeyEncryptor.class);
            assertThat(encryptor.activeId()).isEqualTo(openBaoId);
            saveAndRead(ctx.getBean(MongoTemplate.class));
            var stored = database(uri).getCollection("accounts", BsonDocument.class).find().first();
            assertThat(stored.get("secret").isBinary()).isTrue();
            assertThat(masterKeysOfDataKeys(uri)).containsOnlyKeys(openBaoId);
        });
    }

    @Test
    void openBaoAndMasterKeys_buildAComposite_withOpenBaoActiveUnlessSetOtherwise() {
        runner.withPropertyValues(openBao(token)).withPropertyValues(local())
                .withPropertyValues("spring.mongodb.uri=" + MongoContainer.freshUri()).run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    KeyEncryptor encryptor = ctx.getBean(KeyEncryptor.class);
                    assertThat(encryptor).isInstanceOf(CompositeKeyEncryptor.class);
                    assertThat(encryptor.activeId()).isEqualTo(openBaoId);
                    assertThat(encryptor.knownIds()).containsExactlyInAnyOrder("k1", openBaoId);
                });
        runner.withPropertyValues(openBao(token)).withPropertyValues(local())
                .withPropertyValues("openfle.active-master-key=k1", "spring.mongodb.uri=" + MongoContainer.freshUri())
                .run(ctx -> assertThat(ctx.getBean(KeyEncryptor.class).activeId()).isEqualTo("k1"));
    }

    @Test
    void switchingFromLocalToOpenBao_andBack_keepsEveryValueReadable() {
        String uri = MongoContainer.freshUri();
        ApplicationContextRunner same = runner.withPropertyValues("spring.mongodb.uri=" + uri);

        same.withPropertyValues(local()).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            saveAndRead(ctx.getBean(MongoTemplate.class));
        });
        assertThat(masterKeysOfDataKeys(uri)).containsOnlyKeys("k1");

        same.withPropertyValues(openBao(token)).withPropertyValues(local()).run(ctx -> assertThat(ctx).hasNotFailed());
        assertThat(masterKeysOfDataKeys(uri)).containsOnlyKeys(openBaoId);

        same.withPropertyValues(openBao(token)).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(MongoTemplate.class).findById("a1", Account.class).secret).isEqualTo("secret");
        });

        same.withPropertyValues(openBao(token)).withPropertyValues(local())
                .withPropertyValues("openfle.active-master-key=k1").run(ctx -> assertThat(ctx).hasNotFailed());
        assertThat(masterKeysOfDataKeys(uri)).containsOnlyKeys("k1");

        same.withPropertyValues(local()).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx.getBean(MongoTemplate.class).findById("a1", Account.class).secret).isEqualTo("secret");
        });
    }

    @Test
    void unreachableAtStartup_refusesToStart_namingTheAddressButNotTheToken() throws IOException {
        int port;
        try (var socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }
        runner.withPropertyValues(openBao(token)).withPropertyValues("openfle.openbao.address=http://127.0.0.1:" + port,
                "openfle.openbao.timeout=2s", "spring.mongodb.uri=" + MongoContainer.freshUri()).run(ctx -> {
                    assertThat(ctx).hasFailed();
                    assertThat(rootOf(ctx.getStartupFailure()).getMessage())
                            .contains("http://127.0.0.1:" + port);
                    assertThat(stackTrace(ctx.getStartupFailure())).doesNotContain(token);
                });
    }

    @Test
    void aPolicyWithoutReadOnTheKey_refusesToStart_namingThePath() {
        String limited = bao.tokenWithoutKeyRead(transitKey);
        runner.withPropertyValues(openBao(limited)).withPropertyValues("spring.mongodb.uri=" + MongoContainer.freshUri())
                .run(ctx -> {
                    assertThat(ctx).hasFailed();
                    assertThat(stackTrace(ctx.getStartupFailure())).contains("transit/keys/" + transitKey)
                            .contains("403").doesNotContain(limited);
                });
    }

    @Test
    void missingSettings_refuseToStart_namingTheProperty() {
        String uri = "spring.mongodb.uri=" + MongoContainer.freshUri();
        runner.withPropertyValues(uri, "openfle.openbao.address=" + bao.address()).run(ctx ->
                assertThat(rootOf(ctx.getStartupFailure())).hasMessageContaining("openfle.openbao.key"));
        runner.withPropertyValues(uri, "openfle.openbao.address=" + bao.address(), "openfle.openbao.key=" + transitKey)
                .run(ctx -> assertThat(rootOf(ctx.getStartupFailure())).hasMessageContaining("openfle.openbao.auth"));
        runner.withPropertyValues(uri, "openfle.openbao.address=" + bao.address(), "openfle.openbao.key=" + transitKey,
                "openfle.openbao.auth.method=approle").run(ctx ->
                assertThat(rootOf(ctx.getStartupFailure())).hasMessageContaining("openfle.openbao.auth.role-id"));
        runner.withPropertyValues(uri, "openfle.openbao.address=" + bao.address(), "openfle.openbao.key=" + transitKey,
                "openfle.openbao.auth.method=kubernetes").run(ctx ->
                assertThat(rootOf(ctx.getStartupFailure())).hasMessageContaining("openfle.openbao.auth.role"));
        runner.withPropertyValues(uri, "openfle.openbao.address=http://bao.example.com:8200",
                "openfle.openbao.key=" + transitKey, "openfle.openbao.auth.method=token",
                "openfle.openbao.auth.token-file=/nonexistent").run(ctx ->
                assertThat(rootOf(ctx.getStartupFailure())).hasMessageContaining("https"));
    }

    @Test
    void health_isUpWithVersion_andDownOnceOpenBaoIsSealed() {
        OpenBaoContainer own = OpenBaoContainer.own();
        try {
            String ownKey = own.newKey();
            runner.withPropertyValues("openfle.openbao.address=" + own.address(), "openfle.openbao.key=" + ownKey,
                    "openfle.openbao.auth.method=token",
                    "openfle.openbao.auth.token-file=" + OpenBaoContainer.file(dir, own.tokenFor(ownKey)),
                    "spring.mongodb.uri=" + MongoContainer.freshUri()).run(ctx -> {
                        assertThat(ctx).hasNotFailed();
                        HealthIndicator indicator = ctx.getBean("openfleKmsHealthIndicator", HealthIndicator.class);
                        Health up = indicator.health(true);
                        assertThat(up.getStatus()).isEqualTo(Status.UP);
                        assertThat(up.getDetails()).containsEntry("version", "2.7.3")
                                .containsEntry("sealed", false).containsEntry("address", own.address())
                                .containsEntry("masterKey", "openbao:transit/" + ownKey);

                        own.seal();

                        Health down = indicator.health(true);
                        assertThat(down.getStatus()).isEqualTo(Status.DOWN);
                        assertThat(down.getDetails()).containsEntry("sealed", true);
                    });
        } finally {
            own.stop();
        }
    }

    @Test
    void withoutOpenFleOpenBaoOnTheClasspath_theAddressIsIgnored_andTheLocalKeyIsUsed() {
        runner.withClassLoader(new FilteredClassLoader(OpenBaoKeyEncryptor.class))
                .withPropertyValues(openBao(token)).withPropertyValues(local())
                .withPropertyValues("spring.mongodb.uri=" + MongoContainer.freshUri()).run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx.getBean(KeyEncryptor.class).activeId()).isEqualTo("k1");
                    assertThat(ctx).doesNotHaveBean("openfleKmsHealthIndicator");
                });
    }

    @Test
    void ownKeyEncryptorBean_stillWins() {
        runner.withPropertyValues(openBao(token))
                .withUserConfiguration(OpenFleAutoConfigurationTest.OwnKeyEncryptor.class)
                .withPropertyValues("spring.mongodb.uri=" + MongoContainer.freshUri())
                .run(ctx -> assertThat(ctx.getBean(KeyEncryptor.class).activeId()).isEqualTo("own"));
    }

    private String[] openBao(String withToken) {
        return new String[] {"openfle.openbao.address=" + bao.address(), "openfle.openbao.key=" + transitKey,
            "openfle.openbao.auth.method=token",
            "openfle.openbao.auth.token-file=" + OpenBaoContainer.file(dir, withToken)};
    }

    private static String[] local() {
        return new String[] {"openfle.master-keys[0].id=k1", "openfle.master-keys[0].value=" + K1};
    }

    private static void saveAndRead(MongoTemplate template) {
        var account = new Account();
        account.id = "a1";
        account.secret = "secret";
        template.save(account);
        assertThat(template.findById("a1", Account.class).secret).isEqualTo("secret");
    }

    private static com.mongodb.client.MongoDatabase database(String uri) {
        return MongoContainer.client().getDatabase(MongoContainer.database(uri));
    }

    private static Map<String, Long> masterKeysOfDataKeys(String uri) {
        return database(uri).getCollection("openfle_keys").find().into(new java.util.ArrayList<Document>()).stream()
                .collect(Collectors.groupingBy(doc -> doc.getString("masterKeyId"), TreeMap::new,
                        Collectors.counting()));
    }

    private static String key(byte fill) {
        byte[] bytes = new byte[32];
        Arrays.fill(bytes, fill);
        return Base64.getEncoder().encodeToString(bytes);
    }

    private static Throwable rootOf(Throwable failure) {
        assertThat(failure).isNotNull();
        return NestedExceptionUtils.getMostSpecificCause(failure);
    }

    private static String stackTrace(Throwable failure) {
        var out = new StringWriter();
        failure.printStackTrace(new PrintWriter(out));
        return out.toString();
    }

    @Configuration(proxyBeanMethods = false)
    @AutoConfigurationPackage(basePackageClasses = Account.class)
    static class WithAccount {
    }
}
