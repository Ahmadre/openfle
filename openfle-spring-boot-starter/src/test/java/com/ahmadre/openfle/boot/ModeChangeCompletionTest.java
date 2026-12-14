/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import static org.assertj.core.api.Assertions.assertThat;

import com.ahmadre.openfle.boot.querysample.after.Contact;
import com.ahmadre.openfle.core.FieldContext;
import com.ahmadre.openfle.core.FieldEncryptor;
import com.ahmadre.openfle.core.FieldModes;
import com.ahmadre.openfle.core.format.Envelope;
import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.core.key.FieldModeStore.Phase;
import com.ahmadre.openfle.core.key.InMemoryDataKeyStore;
import com.ahmadre.openfle.core.key.InMemoryFieldModeStore;
import com.ahmadre.openfle.core.key.LocalKeyEncryptor;
import com.ahmadre.openfle.mongodb.EncryptedFieldLocation;
import com.ahmadre.openfle.mongodb.EncryptedFieldScanner;
import com.ahmadre.openfle.mongodb.FieldMigrator;
import com.ahmadre.openfle.mongodb.PlaintextRead;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.bson.Document;
import org.bson.types.Binary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.data.mongodb.core.SimpleMongoClientDatabaseFactory;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;

@ExtendWith(OutputCaptureExtension.class)
class ModeChangeCompletionTest {

    private static final Duration TTL = Duration.ofMinutes(5);
    private static final FieldContext FIELD = new FieldContext("contact.email", "default", true);

    private final MutableClock clock = new MutableClock();
    private final String uri = MongoContainer.freshUri();
    private final SimpleMongoClientDatabaseFactory factory =
            new SimpleMongoClientDatabaseFactory(MongoContainer.client(), MongoContainer.database(uri));
    private final InMemoryFieldModeStore register = new InMemoryFieldModeStore();
    private final FieldModes modes = new FieldModes(register, TTL, clock, clock::nanos);
    private final DataKeys keys = new DataKeys(new InMemoryDataKeyStore(),
            new LocalKeyEncryptor(Map.of("m", new byte[32]), "m"), TTL, clock, Set.of(), clock::nanos);
    private final FieldEncryptor encryptor = new FieldEncryptor(keys, modes);
    private final List<EncryptedFieldLocation> locations = scan();
    private final FieldMigrator migrator =
            new FieldMigrator(factory, locations, encryptor, List.of(), 100, PlaintextRead.REJECT);
    private final Recording scheduler = new Recording();
    private final ModeChangeCompletion completion = new ModeChangeCompletion(modes, migrator, clock, TTL, scheduler);

    private static List<EncryptedFieldLocation> scan() {
        var context = new MongoMappingContext();
        context.setInitialEntitySet(Set.of(Contact.class));
        context.initialize();
        return new EncryptedFieldScanner().scan(context);
    }

    /** The field was random and this instance has just announced the change. */
    private Instant announced() {
        register.register(FIELD.name(), FIELD.keyScope(), false, clock.instant().minus(Duration.ofDays(1)));
        modes.declare(FIELD, Set.of("contacts:email"));
        return modes.settledAt(FIELD);
    }

    @Test
    void schedulesAtTheEndOfTheWait_plusUpToThirtySeconds() {
        Instant settled = announced();

        completion.schedule(locations);

        assertThat(settled).isEqualTo(clock.instant().plus(Duration.ofMinutes(10)));
        assertThat(scheduler.delays).singleElement().satisfies(delay -> assertThat(delay)
                .isBetween(Duration.ofMinutes(10), Duration.ofMinutes(10).plusSeconds(30)));
    }

    @Test
    void aRunThatConfirms_isNotRepeated() {
        announced();
        completion.schedule(locations);
        clock.advance(scheduler.delays.get(0));

        scheduler.runNext();

        assertThat(modes.state(FIELD).phase()).isEqualTo(Phase.QUERYABLE);
        assertThat(scheduler.tasks).isEmpty();
    }

    @Test
    void aRunThatDoesNotConfirm_repeatsAfterTheCacheTime_atMostThreeTimes(CapturedOutput output) {
        announced();
        // a value that cannot be opened in this field: every run counts it as failed
        byte[] foreign = encryptor.encrypt("x", new FieldContext("other.field", "default"));
        factory.getMongoDatabase().getCollection("contacts").insertOne(new Document("_id", "z")
                .append("email", new Binary(Envelope.BSON_SUBTYPE, foreign)));
        completion.schedule(locations);
        clock.advance(scheduler.delays.get(0));

        for (int run = 0; run < 4; run++) {
            scheduler.runNext();
        }

        assertThat(scheduler.delays).hasSize(4).endsWith(TTL, TTL, TTL);
        assertThat(scheduler.tasks).isEmpty();
        assertThat(modes.state(FIELD).phase()).isEqualTo(Phase.TO_QUERYABLE);
        assertThat(output.getAll()).contains("contact.email").contains("not searchable");
    }

    @Test
    void fieldsThatAreNotChanging_areNotScheduled() {
        modes.declare(FIELD, Set.of("contacts:email"));
        migrator.run();
        assertThat(modes.state(FIELD).phase()).isEqualTo(Phase.QUERYABLE);

        completion.schedule(locations);

        assertThat(scheduler.delays).isEmpty();
    }

    @Test
    void close_endsTheOwnThread() throws InterruptedException {
        announced();
        var own = new ModeChangeCompletion(modes, migrator, clock, TTL);
        own.schedule(locations);
        assertThat(threads()).isNotEmpty();

        own.close();

        for (int i = 0; i < 50 && !threads().isEmpty(); i++) {
            Thread.sleep(20);
        }
        assertThat(threads()).isEmpty();
    }

    private static List<Thread> threads() {
        return Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.getName().startsWith("openfle-mode-change") && thread.isAlive()).toList();
    }

    private static final class Recording implements ModeChangeCompletion.Scheduler {

        final List<Duration> delays = new ArrayList<>();
        final List<Runnable> tasks = new ArrayList<>();

        @Override
        public void schedule(Runnable task, Duration delay) {
            delays.add(delay);
            tasks.add(task);
        }

        void runNext() {
            if (!tasks.isEmpty()) {
                tasks.remove(0).run();
            }
        }
    }

    private static final class MutableClock extends Clock {

        private Instant now = Instant.parse("2026-12-14T12:00:00Z");
        private long nanos = 1_000_000_000L;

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

        long nanos() {
            return nanos;
        }

        void advance(Duration by) {
            now = now.plus(by);
            nanos += by.toNanos();
        }
    }
}
