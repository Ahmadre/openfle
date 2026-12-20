/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import com.ahmadre.openfle.boot.querysample.after.Contact;
import com.ahmadre.openfle.core.QueryableFieldNotReadyException;
import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.core.key.FieldModeStore;
import com.ahmadre.openfle.core.key.FieldModeStore.FieldState;
import com.ahmadre.openfle.core.key.FieldStateSeal;
import com.ahmadre.openfle.core.key.FieldStateSeal.Seal;
import com.ahmadre.openfle.core.key.InMemoryFieldModeStore;
import com.ahmadre.openfle.mongodb.FieldMigrator;
import com.mongodb.client.MongoClient;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Date;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.bson.types.Binary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.autoconfigure.AutoConfigurationPackage;
import org.springframework.boot.autoconfigure.AutoConfigurations;
import org.springframework.boot.data.mongodb.autoconfigure.DataMongoAutoConfiguration;
import org.springframework.boot.health.contributor.Health;
import org.springframework.boot.mongodb.autoconfigure.MongoAutoConfiguration;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.context.ConfigurableApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.data.mongodb.core.MongoTemplate;

@ExtendWith(OutputCaptureExtension.class)
class QueryableStarterTest {

    private static final String KEY = key();
    private static final String ANN = "ann@example.org";

    private final String uri = MongoContainer.freshUri();
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withConfiguration(AutoConfigurations.of(MongoAutoConfiguration.class, DataMongoAutoConfiguration.class,
                    OpenFleAutoConfiguration.class))
            .withPropertyValues("spring.mongodb.uri=" + uri, "openfle.master-keys[0].id=k1",
                    "openfle.master-keys[0].value=" + KEY);

    private ApplicationContextRunner before() {
        return runner.withUserConfiguration(Before.class);
    }

    private ApplicationContextRunner after() {
        return runner.withUserConfiguration(After.class);
    }

    /** Stores ann and bob in a field that is not queryable yet. */
    private void existingField() {
        before().run(ctx -> {
            MongoTemplate template = ctx.getBean(MongoTemplate.class);
            template.save(new com.ahmadre.openfle.boot.querysample.before.Contact("a", ANN));
            template.save(new com.ahmadre.openfle.boot.querysample.before.Contact("b", "bob@example.org"));
        });
    }

    private static List<String> search(ConfigurableApplicationContext ctx, String email) {
        return ctx.getBean(MongoTemplate.class).find(query(where("email").is(email)), Contact.class).stream()
                .map(contact -> contact.id).sorted().toList();
    }

    private static Throwable searchFailure(ConfigurableApplicationContext ctx, String email) {
        return NestedExceptionUtils.getMostSpecificCause(catchThrowable(() -> search(ctx, email)));
    }

    private Document register() {
        return MongoContainer.client().getDatabase(databaseName()).getCollection("openfle_fields")
                .find(new Document("_id", "default/contact.email")).first();
    }

    /** Moves the announcement back, as if the wait were over, and seals the entry again as an instance would. */
    private void waitIsOver(ConfigurableApplicationContext ctx) {
        FieldState state = ctx.getBean(FieldModeStore.class).find("contact.email", "default").orElseThrow();
        FieldState earlier = new FieldState(state.phase(), state.since().minus(Duration.ofMinutes(11)),
                state.fresh(), state.confirmedKey(), state.places());
        Seal seal = new FieldStateSeal(ctx.getBean(DataKeys.class)).seal("contact.email", "default", earlier);
        MongoContainer.client().getDatabase(databaseName()).getCollection("openfle_fields").updateOne(
                new Document("_id", "default/contact.email"),
                new Document("$set", new Document("since", Date.from(earlier.since())).append("seal",
                        new Document("key", seal.keyId().toString()).append("tag", new Binary(seal.tag())))));
    }

    private String databaseName() {
        return MongoContainer.database(uri);
    }

    @Test
    void newApplication_canSearchRightAfterStartup() {
        after().run(ctx -> {
            ctx.getBean(MongoTemplate.class).save(new Contact("a", ANN));

            assertThat(search(ctx, ANN)).containsExactly("a");
        });
    }

    @Test
    void migrateOnStartupOff_searchIsRefusedUntilMigratorRuns() {
        after().withUserConfiguration(RecordingScheduler.class)
                .withPropertyValues("openfle.migrate-on-startup=false").run(ctx -> {
                    ctx.getBean(MongoTemplate.class).save(new Contact("a", ANN));

                    assertThat(searchFailure(ctx, ANN)).isInstanceOf(QueryableFieldNotReadyException.class);
                    assertThat(ctx.getBean(RecordingScheduler.class).delays).isEmpty();

                    ctx.getBean(FieldMigrator.class).run();

                    assertThat(search(ctx, ANN)).containsExactly("a");
                });
    }

    @Test
    void existingField_isConfirmedByTheScheduledRun() {
        existingField();
        after().withUserConfiguration(RecordingScheduler.class).run(ctx -> {
            RecordingScheduler scheduler = ctx.getBean(RecordingScheduler.class);
            assertThat(searchFailure(ctx, ANN)).isInstanceOf(QueryableFieldNotReadyException.class);
            assertThat(scheduler.delays).singleElement().satisfies(delay -> assertThat(delay)
                    .isBetween(Duration.ofMinutes(10).minusSeconds(30), Duration.ofMinutes(10).plusSeconds(31)));

            waitIsOver(ctx);
            scheduler.runAll();

            assertThat(search(ctx, ANN)).containsExactly("a");
            assertThat(register().getString("phase")).isEqualTo("QUERYABLE");
        });
    }

    @Test
    void completeModeChangesOff_nothingIsScheduled() {
        existingField();
        after().withUserConfiguration(RecordingScheduler.class)
                .withPropertyValues("openfle.complete-mode-changes=false")
                .run(ctx -> assertThat(ctx.getBean(RecordingScheduler.class).delays).isEmpty());
    }

    @Test
    void twoInstances_scheduleTheSameRun_andOneConfirmationResults() {
        existingField();
        after().withUserConfiguration(RecordingScheduler.class).run(first ->
                after().withUserConfiguration(RecordingScheduler.class).run(second -> {
                    RecordingScheduler one = first.getBean(RecordingScheduler.class);
                    RecordingScheduler two = second.getBean(RecordingScheduler.class);
                    assertThat(one.delays).hasSize(1);
                    assertThat(two.delays).hasSize(1);
                    assertThat(Duration.between(one.at.get(0), two.at.get(0)).abs())
                            .isLessThanOrEqualTo(Duration.ofSeconds(31));

                    waitIsOver(first);
                    one.runAll();
                    two.runAll();

                    Document state = register();
                    assertThat(state.getString("phase")).isEqualTo("QUERYABLE");
                    assertThat(state.getList("places", String.class)).containsExactly("contacts:email");
                    assertThat(search(first, ANN)).containsExactly("a");
                    assertThat(search(second, ANN)).containsExactly("a");
                }));
    }

    @Test
    @SuppressWarnings("unchecked")
    void health_showsPhaseSearchableAndMismatch() {
        after().run(ctx -> {
            ctx.getBean(MongoTemplate.class).save(new Contact("a", ANN));
            Health health = ctx.getBean(OpenFleHealthIndicator.class).health(true);

            assertThat((Map<String, Object>) health.getDetails().get("fields")).containsEntry("contact.email",
                    Map.of("phase", "QUERYABLE", "searchable", true, "configuredDiffers", false));
            assertThat((Map<String, Object>) health.getDetails().get("keyChange"))
                    .containsEntry("default/det", false);
            assertThat(health.toString()).doesNotContain(KEY).doesNotContain(ANN);
        });
        before().run(ctx -> {
            Health health = ctx.getBean(OpenFleHealthIndicator.class).health(true);

            assertThat((Map<String, Object>) health.getDetails().get("fields")).containsEntry("contact.email",
                    Map.of("phase", "QUERYABLE", "searchable", false, "configuredDiffers", true));
        });
    }

    @Test
    void mismatch_isLoggedAtStartup_withClassPropertyAndPhase(CapturedOutput output) {
        after().run(ctx -> ctx.getBean(MongoTemplate.class).save(new Contact("a", ANN)));

        before().run(ctx -> assertThat(ctx).hasNotFailed());

        assertThat(output.getAll())
                .contains(com.ahmadre.openfle.boot.querysample.before.Contact.class.getName() + ".email")
                .contains("QUERYABLE");
    }

    @Test
    void ownFieldModeStoreBean_replacesTheDefault() {
        after().withUserConfiguration(OwnFieldModeStore.class).run(ctx -> {
            ctx.getBean(MongoTemplate.class).save(new Contact("a", ANN));

            assertThat(search(ctx, ANN)).containsExactly("a");
            assertThat(((InMemoryFieldModeStore) ctx.getBean(FieldModeStore.class))
                    .find("contact.email", "default")).isPresent();
            assertThat(collections()).doesNotContain("openfle_fields");
        });
    }

    @Test
    void startupLogLine_namesFieldsAndTheirPhase(CapturedOutput output) {
        after().run(ctx -> assertThat(ctx).hasNotFailed());

        assertThat(output.getAll()).contains("OpenFLE started: encrypted fields [contact.email: QUERYABLE]");
    }

    /**
     * An application with data from 1.1 has values and data keys but no register. Starting it with 1.2.0 changes no
     * stored byte and records each field as random.
     */
    @Test
    void upgradeFrom110_withoutQueryableFields_onlyAddsTheRegister() {
        ApplicationContextRunner app = runner.withUserConfiguration(BeforeWithAccounts.class);
        app.run(ctx -> {
            MongoTemplate template = ctx.getBean(MongoTemplate.class);
            template.save(new com.ahmadre.openfle.boot.querysample.before.Contact("a", ANN));
            var account = new com.ahmadre.openfle.boot.sample.Account();
            account.id = "x";
            account.secret = "s3cret";
            template.save(account);
        });
        var database = MongoContainer.client().getDatabase(databaseName());
        database.getCollection("openfle_fields").drop();
        Map<String, List<Document>> stored = Map.of(
                "contacts", database.getCollection("contacts").find().into(new ArrayList<>()),
                "accounts", database.getCollection("accounts").find().into(new ArrayList<>()),
                "openfle_keys", database.getCollection("openfle_keys").find().into(new ArrayList<>()));

        app.run(ctx -> assertThat(ctx).hasNotFailed());

        stored.forEach((collection, documents) -> assertThat(
                database.getCollection(collection).find().into(new ArrayList<>())).as(collection)
                .isEqualTo(documents));
        assertThat(database.getCollection("openfle_fields").find().into(new ArrayList<>()))
                .extracting(entry -> entry.getString("_id") + "=" + entry.getString("phase"))
                .containsExactlyInAnyOrder("default/contact.email=RANDOM", "default/account.secret=RANDOM");
    }

    @Test
    void withoutEncryptedFields_fieldsCollectionIsNotCreated() {
        runner.run(ctx -> assertThat(ctx).hasNotFailed());

        assertThat(collections()).doesNotContain("openfle_fields");
    }

    @Test
    void scheduler_leavesNoThreadAfterTheContextCloses() throws InterruptedException {
        existingField();
        after().run(ctx -> assertThat(modeChangeThreads()).isNotEmpty());

        assertThat(modeChangeThreadsAfterAWhile()).isEmpty();
    }

    private static List<Thread> modeChangeThreads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().startsWith("openfle-mode-change") && thread.isAlive()).toList();
    }

    private static List<Thread> modeChangeThreadsAfterAWhile() throws InterruptedException {
        for (int i = 0; i < 50 && !modeChangeThreads().isEmpty(); i++) {
            Thread.sleep(20);
        }
        return modeChangeThreads();
    }

    private List<String> collections() {
        MongoClient client = MongoContainer.client();
        return client.getDatabase(databaseName()).listCollectionNames().into(new ArrayList<>());
    }

    private static String key() {
        byte[] bytes = new byte[32];
        Arrays.fill(bytes, (byte) 0x31);
        return Base64.getEncoder().encodeToString(bytes);
    }

    @Configuration(proxyBeanMethods = false)
    @AutoConfigurationPackage(basePackageClasses = com.ahmadre.openfle.boot.querysample.before.Contact.class)
    static class Before {
    }

    @Configuration(proxyBeanMethods = false)
    @AutoConfigurationPackage(basePackageClasses = Contact.class)
    static class After {
    }

    @Configuration(proxyBeanMethods = false)
    @AutoConfigurationPackage(basePackageClasses = {com.ahmadre.openfle.boot.querysample.before.Contact.class,
            com.ahmadre.openfle.boot.sample.Account.class})
    static class BeforeWithAccounts {
    }

    /** Records what the application schedules and runs it when the test says so. */
    @Configuration(proxyBeanMethods = false)
    static class RecordingScheduler implements ModeChangeCompletion.Scheduler {

        final List<Duration> delays = new ArrayList<>();
        final List<Instant> at = new ArrayList<>();
        private final List<Runnable> tasks = new ArrayList<>();

        @Override
        public synchronized void schedule(Runnable task, Duration delay) {
            delays.add(delay);
            at.add(Instant.now().plus(delay));
            tasks.add(task);
        }

        synchronized void runAll() {
            List<Runnable> due = List.copyOf(tasks);
            tasks.clear();
            due.forEach(Runnable::run);
        }
    }

    @Configuration(proxyBeanMethods = false)
    static class OwnFieldModeStore {

        @Bean
        FieldModeStore ownFieldModeStore() {
            return new InMemoryFieldModeStore();
        }
    }
}
