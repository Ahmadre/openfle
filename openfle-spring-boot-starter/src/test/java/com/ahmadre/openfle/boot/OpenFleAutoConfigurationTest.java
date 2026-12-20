/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import com.ahmadre.openfle.boot.sample.Account;
import com.ahmadre.openfle.core.FieldContext;
import com.ahmadre.openfle.core.FieldEncryptor;
import com.ahmadre.openfle.core.LegacyValueReader;
import com.ahmadre.openfle.core.key.DataKeyStore;
import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.core.key.InMemoryDataKeyStore;
import com.ahmadre.openfle.core.key.KeyEncryptor;
import com.ahmadre.openfle.core.key.LocalKeyEncryptor;
import com.ahmadre.openfle.core.key.RevokedDataKeyException;
import com.ahmadre.openfle.mongodb.MongoDataKeyStore;
import com.ahmadre.openfle.mongodb.PlaintextRejectedException;
import com.ahmadre.openfle.mongodb.UnencryptedWriteException;
import com.mongodb.client.MongoClient;
import com.mongodb.client.MongoCollection;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.bson.BsonDocument;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.boot.actuate.context.properties.ConfigurationPropertiesReportEndpoint;
import org.springframework.boot.actuate.endpoint.SanitizableData;
import org.springframework.boot.actuate.endpoint.SanitizingFunction;
import org.springframework.boot.actuate.endpoint.Show;
import org.springframework.boot.actuate.env.EnvironmentEndpoint;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.data.mongodb.autoconfigure.DataMongoAutoConfiguration;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.health.contributor.Status;
import org.springframework.boot.mongodb.autoconfigure.MongoAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.env.MapPropertySource;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.BasicUpdate;
import org.springframework.data.mongodb.core.query.Update;

class OpenFleAutoConfigurationTest {

    private static final String K1 = key((byte) 0x11);
    private static final String K2 = key((byte) 0x22);

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(MongoAutoConfiguration.class, DataMongoAutoConfiguration.class,
                    OpenFleAutoConfiguration.class))
            .withPropertyValues("spring.mongodb.uri=" + MongoContainer.freshUri());

    @Test
    void start_withAnnotatedFieldButNoMasterKey_fails_namingTheProperty() {
        runner.withUserConfiguration(WithAccount.class).run(ctx ->
                assertThat(rootOf(ctx.getStartupFailure())).hasMessageContaining("openfle.master-keys"));
    }

    @Test
    void start_withMasterKeyOf31Bytes_fails_withoutQuotingTheValue() {
        String bad = Base64.getEncoder().encodeToString(new byte[31]);
        runner.withPropertyValues("openfle.master-keys[0].id=k1", "openfle.master-keys[0].value=" + bad).run(ctx -> {
            assertThat(ctx).hasFailed();
            assertThat(rootOf(ctx.getStartupFailure())).hasMessageContaining("32").hasMessageNotContaining(bad);
            assertThat(stackTrace(ctx.getStartupFailure())).doesNotContain(bad);
        });
    }

    @Test
    void start_withMasterKeyThatIsNotBase64_fails_withoutQuotingTheValue() {
        String bad = "not-base64-%%%%-secret";
        runner.withPropertyValues("openfle.master-keys[0].id=k1", "openfle.master-keys[0].value=" + bad).run(ctx -> {
            assertThat(ctx).hasFailed();
            assertThat(rootOf(ctx.getStartupFailure())).hasMessageContaining("k1").hasMessageContaining("Base64");
            assertThat(stackTrace(ctx.getStartupFailure())).doesNotContain(bad).doesNotContain("%");
        });
    }

    @Test
    void start_withMasterKeyEndingInNewline_succeeds() {
        // withPropertyValues would trim the value, so the newline goes in through a property source of its own.
        runner.withUserConfiguration(WithAccount.class)
                .withInitializer(ctx -> ctx.getEnvironment().getPropertySources().addFirst(new MapPropertySource(
                        "file", Map.of("openfle.master-keys[0].id", "k1", "openfle.master-keys[0].value", K1 + "\n"))))
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(ctx.getBean(KeyEncryptor.class).activeId()).isEqualTo("k1");
                });
    }

    @Test
    void start_whenAStoredDataKeyNeedsARemovedMasterKey_fails_namingIdAndCount() {
        String uri = MongoContainer.freshUri();
        ApplicationContextRunner sameDatabase = runner.withUserConfiguration(WithAccount.class)
                .withPropertyValues("spring.mongodb.uri=" + uri);
        sameDatabase.withPropertyValues("openfle.master-keys[0].id=old", "openfle.master-keys[0].value=" + K1)
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    ctx.getBean(DataKeys.class).active("default");
                    ctx.getBean(DataKeys.class).active("other");
                });

        sameDatabase.withPropertyValues("openfle.master-keys[0].id=new", "openfle.master-keys[0].value=" + K2)
                .run(ctx -> {
                    assertThat(ctx).hasFailed();
                    // default, other and the key that seals the register
                    assertThat(rootOf(ctx.getStartupFailure())).hasMessageContaining("old (3 data keys)");
                    assertThat(stackTrace(ctx.getStartupFailure())).doesNotContain(K1).doesNotContain(K2);
                });
    }

    @Test
    void start_withPlaintextInTheDatabase_migratesIt_andCreatesTheKeyStoreIndex() {
        String uri = MongoContainer.freshUri();
        var database = MongoContainer.client().getDatabase(MongoContainer.database(uri));
        database.getCollection("accounts").insertOne(new Document("_id", "a1").append("secret", "plain"));

        runner.withUserConfiguration(WithAccount.class)
                .withPropertyValues("spring.mongodb.uri=" + uri, "openfle.master-keys[0].id=k1",
                        "openfle.master-keys[0].value=" + K1, "openfle.plaintext-read=accept")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(database.getCollection("accounts", BsonDocument.class).find().first().get("secret")
                            .isBinary()).isTrue();
                    assertThat(database.getCollection("openfle_keys").listIndexes())
                            .extracting(index -> index.getString("name")).contains("openfle_active_scope");
                });
    }

    @Test
    void start_withMigrateOnStartupOff_leavesPlaintextAlone() {
        String uri = MongoContainer.freshUri();
        var database = MongoContainer.client().getDatabase(MongoContainer.database(uri));
        database.getCollection("accounts").insertOne(new Document("_id", "a1").append("secret", "plain"));

        runner.withUserConfiguration(WithAccount.class)
                .withPropertyValues("spring.mongodb.uri=" + uri, "openfle.master-keys[0].id=k1",
                        "openfle.master-keys[0].value=" + K1, "openfle.migrate-on-startup=false")
                .run(ctx -> {
                    assertThat(ctx).hasNotFailed();
                    assertThat(database.getCollection("accounts").find().first().getString("secret"))
                            .isEqualTo("plain");
                });
    }

    @Test
    void restart_withPlaintextReadReject_leavesPlaintextWrittenIntoTheDatabaseAlone_andReadingStillFails() {
        String uri = MongoContainer.freshUri();
        var database = MongoContainer.client().getDatabase(MongoContainer.database(uri));
        var app = runner.withUserConfiguration(WithAccount.class).withPropertyValues("spring.mongodb.uri=" + uri,
                "openfle.master-keys[0].id=k1", "openfle.master-keys[0].value=" + K1);
        app.run(ctx -> {
            Account account = new Account();
            account.id = "a1";
            account.secret = "stored-by-the-application";
            ctx.getBean(MongoTemplate.class).save(account);
        });
        database.getCollection("accounts").updateOne(new Document("_id", "a1"),
                new Document("$set", new Document("secret", "written-into-the-database")));

        app.run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(database.getCollection("accounts").find().first().getString("secret"))
                    .isEqualTo("written-into-the-database");
            Throwable error = catchThrowable(() -> ctx.getBean(MongoTemplate.class).findById("a1", Account.class));
            assertThat(rootOf(error)).isInstanceOf(PlaintextRejectedException.class);
        });
    }

    @Test
    void revokedDataKeys_areNeverUsedToEncrypt_norRead_evenWhenTheStoreNamesThemActive() {
        String uri = MongoContainer.freshUri();
        var app = runner.withUserConfiguration(WithAccount.class).withPropertyValues("spring.mongodb.uri=" + uri,
                "openfle.master-keys[0].id=k1", "openfle.master-keys[0].value=" + K1);
        var exposed = new java.util.concurrent.atomic.AtomicReference<java.util.UUID>();
        app.run(ctx -> exposed.set(ctx.getBean(DataKeys.class).active("default").id()));

        app.withPropertyValues("openfle.revoked-data-keys[0]=" + exposed.get()).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            DataKeys keys = ctx.getBean(DataKeys.class);
            assertThat(keys.active("default").id()).isNotEqualTo(exposed.get());
            assertThat(catchThrowable(() -> keys.byId(exposed.get()))).isInstanceOf(RevokedDataKeyException.class);
        });
    }

    @Test
    void start_withoutAnnotatedFieldsAndWithoutKeys_staysIdle() {
        String uri = MongoContainer.freshUri();
        runner.withPropertyValues("spring.mongodb.uri=" + uri).run(ctx -> {
            assertThat(ctx).hasNotFailed();
            assertThat(ctx).doesNotHaveBean(KeyEncryptor.class).doesNotHaveBean(DataKeys.class)
                    .doesNotHaveBean(FieldEncryptor.class);
            assertThat(MongoContainer.client().getDatabase(MongoContainer.database(uri)).listCollectionNames())
                    .isEmpty();
        });
    }

    @Test
    void start_withDuplicateMasterKeyIds_fails() {
        runner.withPropertyValues("openfle.master-keys[0].id=k1", "openfle.master-keys[0].value=" + K1,
                "openfle.master-keys[1].id=k1", "openfle.master-keys[1].value=" + K2).run(ctx -> {
                    assertThat(ctx).hasFailed();
                    assertThat(rootOf(ctx.getStartupFailure())).hasMessageContaining("k1")
                            .hasMessageContaining("more than once");
                    assertThat(stackTrace(ctx.getStartupFailure())).doesNotContain(K1).doesNotContain(K2);
                });
    }

    @Test
    void start_withUnknownActiveMasterKey_fails() {
        runner.withPropertyValues("openfle.master-keys[0].id=k1", "openfle.master-keys[0].value=" + K1,
                "openfle.active-master-key=k9").run(ctx -> {
                    assertThat(ctx).hasFailed();
                    assertThat(rootOf(ctx.getStartupFailure())).hasMessageContaining("k9")
                            .hasMessageContaining("openfle.active-master-key");
                });
    }

    @Test
    void start_withTwoKeysAndNoActiveOne_fails_namingTheProperty() {
        runner.withPropertyValues("openfle.master-keys[0].id=k1", "openfle.master-keys[0].value=" + K1,
                "openfle.master-keys[1].id=k2", "openfle.master-keys[1].value=" + K2).run(ctx -> {
                    assertThat(ctx).hasFailed();
                    assertThat(rootOf(ctx.getStartupFailure()))
                            .hasMessageContaining("openfle.active-master-key");
                });
    }

    @Test
    void start_withSingleKey_makesItActive() {
        runner.withPropertyValues("openfle.master-keys[0].id=k1", "openfle.master-keys[0].value=" + K1)
                .run(ctx -> assertThat(ctx.getBean(KeyEncryptor.class).activeId()).isEqualTo("k1"));
    }

    @Test
    void ownKeyEncryptorBean_replacesTheLocalOne() {
        runner.withUserConfiguration(OwnKeyEncryptor.class)
                .withPropertyValues("openfle.master-keys[0].id=k1", "openfle.master-keys[0].value=" + K1)
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(KeyEncryptor.class);
                    assertThat(ctx.getBean(KeyEncryptor.class).activeId()).isEqualTo("own");
                    assertThat(ctx).hasSingleBean(FieldEncryptor.class);
                });
    }

    @Test
    void ownDataKeyStoreBean_replacesTheMongoOne() {
        runner.withUserConfiguration(OwnStore.class)
                .withPropertyValues("openfle.master-keys[0].id=k1", "openfle.master-keys[0].value=" + K1)
                .run(ctx -> {
                    assertThat(ctx).hasSingleBean(DataKeyStore.class).doesNotHaveBean(MongoDataKeyStore.class);
                    assertThat(ctx.getBean(DataKeyStore.class)).isInstanceOf(InMemoryDataKeyStore.class);
                });
    }

    @Test
    void legacyReaderBeans_areCollected() {
        runner.withUserConfiguration(WithAccount.class, ReversingLegacyReader.class)
                .withPropertyValues("openfle.master-keys[0].id=k1", "openfle.master-keys[0].value=" + K1)
                .run(ctx -> {
                    MongoTemplate template = ctx.getBean(MongoTemplate.class);
                    unguarded(template).insertOne(new Document("_id", "a1").append("secret", "legacy:terces"));

                    assertThat(template.findById("a1", Account.class).secret).isEqualTo("secret");
                });
    }

    @Test
    void writeGuard_refusesAnUnencryptedValueForAnEncryptedField_throughTheTemplateAndTheDriver() {
        runner.withUserConfiguration(WithAccount.class)
                .withPropertyValues("openfle.master-keys[0].id=k1", "openfle.master-keys[0].value=" + K1)
                .run(ctx -> {
                    MongoTemplate template = ctx.getBean(MongoTemplate.class);
                    Account account = new Account();
                    account.id = "a1";
                    account.secret = "s";
                    template.save(account);
                    Object stored = unguarded(template).find().first().get("secret");

                    assertThat(rootOf(catchThrowable(() -> template.updateFirst(query(where("_id").is("a1")),
                            new Update().set("secret", 1), Account.class))))
                            .isInstanceOf(UnencryptedWriteException.class);
                    assertThat(rootOf(catchThrowable(() -> template.updateFirst(query(where("_id").is("a1")),
                            new BasicUpdate("{'$set': {'secret': 'plain'}}"), "accounts"))))
                            .isInstanceOf(UnencryptedWriteException.class);
                    MongoCollection<Document> viaClient = ctx.getBean(MongoClient.class)
                            .getDatabase(template.getDb().getName()).getCollection("accounts");
                    assertThat(catchThrowable(() -> viaClient.insertOne(new Document("_id", "a2")
                            .append("secret", "plain")))).isInstanceOf(UnencryptedWriteException.class);

                    assertThat(unguarded(template).countDocuments()).isEqualTo(1);
                    assertThat(unguarded(template).find().first().get("secret")).isEqualTo(stored);
                });
    }

    @Test
    void writeGuard_switchedOff_letsTheWriteThrough() {
        runner.withUserConfiguration(WithAccount.class)
                .withPropertyValues("openfle.master-keys[0].id=k1", "openfle.master-keys[0].value=" + K1,
                        "openfle.write-guard=false")
                .run(ctx -> {
                    MongoTemplate template = ctx.getBean(MongoTemplate.class);
                    ctx.getBean(MongoClient.class).getDatabase(template.getDb().getName()).getCollection("accounts")
                            .insertOne(new Document("_id", "a2").append("secret", "plain"));

                    assertThat(unguarded(template).find().first().getString("secret")).isEqualTo("plain");
                });
    }

    @Test
    void health_reportsCounts_andNoSecrets() {
        runner.withUserConfiguration(WithAccount.class)
                .withPropertyValues("openfle.master-keys[0].id=k1", "openfle.master-keys[0].value=" + K1)
                .run(ctx -> {
                    DataKeys keys = ctx.getBean(DataKeys.class);
                    keys.active("default");
                    keys.rotate("default");

                    Health health = ctx.getBean(OpenFleHealthIndicator.class).health(true);

                    assertThat(health.getStatus()).isEqualTo(Status.UP);
                    assertThat(health.getDetails()).containsEntry("activeMasterKey", "k1")
                            .containsEntry("dataKeysByMasterKey", Map.of("k1", 3L))
                            .containsEntry("decryptOnlyDataKeys", 1L)
                            .containsEntry("keyChange", Map.of("default", true, "openfle/register", false));
                    assertThat(health.toString()).doesNotContain(K1);

                    ctx.getBean(MongoTemplate.class).getCollection("openfle_fields").updateOne(
                            new Document("_id", "default/account.secret"),
                            new Document("$set", new Document("phase", "TO_QUERYABLE")));
                    assertThat(ctx.getBean(OpenFleHealthIndicator.class).health(true).getDetails().get("fields"))
                            .isEqualTo(Map.of("account.secret", Map.of("phase", "ALTERED", "registerEntry", "ALTERED",
                                    "searchable", false, "configuredDiffers", false)));
                });
    }

    @Test
    void health_canBeSwitchedOff() {
        runner.withPropertyValues("management.health.openfle.enabled=false")
                .run(ctx -> assertThat(ctx).doesNotHaveBean(OpenFleHealthIndicator.class));
    }

    @Test
    void properties_toString_hidesKeyValues() {
        runner.withPropertyValues("openfle.master-keys[0].id=k1", "openfle.master-keys[0].value=" + K1)
                .run(ctx -> assertThat(ctx.getBean(OpenFleProperties.class).toString()).contains("k1")
                        .doesNotContain(K1));
    }

    @Test
    void configprops_endpoint_masksKeyValues() {
        runner.withPropertyValues("openfle.master-keys[0].id=k1", "openfle.master-keys[0].value=" + K1)
                .run(ctx -> {
                    var endpoint = new ConfigurationPropertiesReportEndpoint(
                            ctx.getBeanProvider(SanitizingFunction.class).orderedStream().toList(), Show.ALWAYS);
                    endpoint.setApplicationContext(ctx);

                    var report = endpoint.configurationPropertiesWithPrefix("openfle");
                    String shown = report.getContexts().values().iterator().next().getBeans().values().stream()
                            .map(bean -> bean.getProperties() + " " + bean.getInputs()).toList().toString();

                    assertThat(shown).contains("k1").doesNotContain(K1);
                });
    }

    @Test
    void env_endpoint_masksKeyValues() {
        runner.withPropertyValues("openfle.master-keys[0].id=k1", "openfle.master-keys[0].value=" + K1)
                .run(ctx -> {
                    var endpoint = new EnvironmentEndpoint(ctx.getEnvironment(),
                            ctx.getBeanProvider(SanitizingFunction.class).orderedStream().toList(), Show.ALWAYS);

                    String shown = String.valueOf(endpoint.environmentEntry("openfle.master-keys[0].value")
                            .getProperty().getValue());

                    assertThat(shown).doesNotContain(K1);
                });
    }

    @Test
    void masterKeySanitizer_masksPropertyAndEnvironmentVariableNames_only() {
        runner.run(ctx -> {
            SanitizingFunction sanitizer = ctx.getBean("openfleMasterKeySanitizer", SanitizingFunction.class);

            assertThat(List.of("openfle.master-keys[0].value", "openfle.masterKeys[3].value",
                    "OPENFLE_MASTERKEYS_0_VALUE", "OPENFLE_MASTER_KEY", "OPENFLE_MASTER_KEY_2026_12"))
                    .allSatisfy(name -> assertThat(sanitizer.apply(new SanitizableData(null, name, "v")).getValue())
                            .isEqualTo(SanitizableData.SANITIZED_VALUE));
            assertThat(List.of("openfle.master-keys[0].id", "openfle.active-master-key", "openfle.key-collection"))
                    .allSatisfy(name -> assertThat(sanitizer.apply(new SanitizableData(null, name, "v")).getValue())
                            .isEqualTo("v"));
        });
    }

    private static String key(byte fill) {
        byte[] bytes = new byte[32];
        Arrays.fill(bytes, fill);
        return Base64.getEncoder().encodeToString(bytes);
    }

    /** The collection on a client of its own, for writing what the application never would. */
    private static MongoCollection<Document> unguarded(MongoTemplate template) {
        return MongoContainer.client().getDatabase(template.getDb().getName()).getCollection("accounts");
    }

    /** The innermost cause, or the failure itself when the context got it unwrapped. */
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

    @Configuration(proxyBeanMethods = false)
    static class OwnKeyEncryptor {

        @Bean
        KeyEncryptor ownKeyEncryptor() {
            return new LocalKeyEncryptor(Map.of("own", new byte[32]), "own");
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class OwnStore {

        @Bean
        DataKeyStore ownStore() {
            return new InMemoryDataKeyStore();
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class ReversingLegacyReader {

        @Bean
        LegacyValueReader reversingLegacyReader() {
            return new LegacyValueReader() {
                @Override
                public boolean supports(Object stored, FieldContext context) {
                    return stored instanceof String text && text.startsWith("legacy:");
                }

                @Override
                public Object read(Object stored, FieldContext context) {
                    return new StringBuilder(((String) stored).substring("legacy:".length())).reverse().toString();
                }
            };
        }
    }
}
