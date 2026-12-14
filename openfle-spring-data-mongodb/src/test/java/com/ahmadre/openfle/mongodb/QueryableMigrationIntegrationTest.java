/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static com.mongodb.client.model.Filters.eq;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.FieldEncryptor;
import com.ahmadre.openfle.core.QueryableFieldNotReadyException;
import com.ahmadre.openfle.core.format.Envelope;
import com.ahmadre.openfle.core.key.FieldModeStore.Phase;
import com.ahmadre.openfle.mongodb.QueryableFixture.GuestQueryable;
import com.ahmadre.openfle.mongodb.QueryableFixture.PersonQueryable;
import com.ahmadre.openfle.mongodb.QueryableFixture.PersonRandom;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Updates;
import java.util.List;
import org.bson.Document;
import org.bson.types.Binary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class QueryableMigrationIntegrationTest {

    private final QueryableFixture fixture = new QueryableFixture();

    private void settle(QueryableFixture.Instance instance) {
        fixture.time.setTo(instance.encryptor.modes().settledAt(QueryableFixture.QUERYABLE).plusSeconds(1));
    }

    @Test
    void enablingQueryableOnExistingField_isRefusedUntilMigrated() {
        var before = fixture.new Instance(PersonRandom.class);
        before.start();
        before.store("people", "a", "ann@example.org");
        before.store("people", "b", "ann@example.org");
        var after = fixture.new Instance(PersonQueryable.class);
        after.start();

        assertThatThrownBy(() -> after.search("people", "ann@example.org"))
                .isInstanceOf(QueryableFieldNotReadyException.class);
        assertThat(after.migrate().reencrypted()).isEqualTo(2);
        assertThatThrownBy(() -> after.search("people", "ann@example.org"))
                .isInstanceOf(QueryableFieldNotReadyException.class);

        settle(after);
        after.migrate();

        assertThat(after.search("people", "ann@example.org")).containsExactly("a", "b");
        assertThat(fixture.algorithms("people")).containsExactly("a=02", "b=02");
    }

    @Test
    void uniqueIndexWithDuplicates_countsFailedAndStaysRefused(CapturedOutput output) {
        fixture.collection("people").createIndex(Indexes.ascending("email"), new IndexOptions().unique(true));
        var before = fixture.new Instance(PersonRandom.class);
        before.start();
        before.store("people", "a", "zq7@example.org");
        before.store("people", "b", "zq7@example.org");
        var after = fixture.new Instance(PersonQueryable.class);
        after.start();
        settle(after);

        MigrationReport.Counts counts = after.migrate();

        assertThat(counts.reencrypted()).isEqualTo(1);
        assertThat(counts.failed()).isEqualTo(1);
        assertThat(fixture.register.find("person.email", "default").orElseThrow().phase())
                .isEqualTo(Phase.TO_QUERYABLE);
        assertThatThrownBy(() -> after.search("people", "zq7@example.org"))
                .isInstanceOf(QueryableFieldNotReadyException.class);
        assertThat(output.getAll()).contains("person.email").doesNotContain("zq7").doesNotContain("dup key");
    }

    @Test
    void newField_isConfirmedByTheFirstRun() {
        var app = fixture.new Instance(PersonQueryable.class);
        app.start();
        app.store("people", "a", "ann@example.org");

        app.migrate();

        assertThat(app.search("people", "ann@example.org")).containsExactly("a");
    }

    @Test
    void followerMigration_doesNotConvertBack() {
        var leader = fixture.new Instance(PersonQueryable.class);
        leader.start();
        leader.store("people", "a", "ann@example.org");
        leader.migrate();
        var follower = fixture.new Instance(PersonRandom.class);
        follower.start();

        assertThat(follower.migrate().reencrypted()).isZero();
        assertThat(fixture.algorithms("people")).containsExactly("a=02");
        assertThat(leader.search("people", "ann@example.org")).containsExactly("a");
    }

    @Test
    void run_inConfirmedField_reportsStrayValues(CapturedOutput output) {
        var app = fixture.new Instance(PersonQueryable.class);
        app.start();
        app.store("people", "a", "ann@example.org");
        app.migrate();
        // a value in the random form, as an instance of OpenFLE 1.1 writes it
        var older = new FieldEncryptor(app.keys);
        fixture.collection("people").insertOne(new Document("_id", "b").append("email",
                new Binary(Envelope.BSON_SUBTYPE, older.encrypt("bob@example.org", QueryableFixture.RANDOM))));

        MigrationReport.Counts counts = app.migrate();

        assertThat(counts.stray()).isEqualTo(1);
        assertThat(counts.reencrypted()).isEqualTo(1);
        assertThat(output.getAll()).contains("person.email").contains("stray").doesNotContain("bob@");
        assertThat(fixture.algorithms("people")).containsExactly("a=02", "b=02");
        assertThat(app.search("people", "bob@example.org")).containsExactly("b");
    }

    @Test
    void runWithSkippedValues_doesNotConfirm_secondRunDoes() {
        var before = fixture.new Instance(PersonRandom.class);
        before.start();
        before.store("people", "a", "ann@example.org");
        var after = fixture.new Instance(PersonQueryable.class);
        after.start();
        settle(after);
        FieldMigrator migrator = after.migrator();
        // another instance writes the value again in between, in the random form of OpenFLE 1.1
        byte[] rewritten = new FieldEncryptor(after.keys).encrypt("ann@example.org", QueryableFixture.RANDOM);
        migrator.beforeWrite((collection, id) -> fixture.collection("people").updateOne(eq("_id", "a"),
                Updates.set("email", new Binary(Envelope.BSON_SUBTYPE, rewritten))));

        assertThat(migrator.run().byField().get("person.email").skipped()).isEqualTo(1);
        assertThatThrownBy(() -> after.search("people", "ann@example.org"))
                .isInstanceOf(QueryableFieldNotReadyException.class);

        after.migrate();
        assertThat(after.search("people", "ann@example.org")).containsExactly("a");
    }

    /**
     * A run that begins before the wait is over can pass documents that an instance which has not read the
     * announcement yet writes in random form afterwards; it must not confirm, even when it ends after the wait.
     */
    @Test
    void runStartedBeforeTheWait_doesNotConfirm_evenIfItEndsAfterIt() {
        var before = fixture.new Instance(PersonRandom.class);
        before.start();
        before.store("people", "b", "bob@example.org");
        var after = fixture.new Instance(PersonQueryable.class);
        after.start();
        FieldMigrator migrator = after.migrator();
        byte[] random = new FieldEncryptor(after.keys).encrypt("ann@example.org", QueryableFixture.RANDOM);
        migrator.beforeWrite((collection, id) -> {
            // behind the run's position, an instance that still knows the field as random stores a value
            fixture.collection("people").insertOne(new Document("_id", "a")
                    .append("email", new Binary(Envelope.BSON_SUBTYPE, random)));
            settle(after);
        });

        migrator.run();

        assertThatThrownBy(() -> after.search("people", "ann@example.org"))
                .isInstanceOf(QueryableFieldNotReadyException.class);
        after.migrate();
        assertThat(after.search("people", "ann@example.org")).containsExactly("a");
    }

    @Test
    void twoApplications_eachConfirmsItsOwnPlaces() {
        var people = fixture.new Instance(PersonQueryable.class);
        var guests = fixture.new Instance(GuestQueryable.class);
        people.start();
        guests.start();
        people.store("people", "p", "ann@example.org");
        guests.store("guests", "g", "ann@example.org");

        people.migrate();
        assertThat(people.search("people", "ann@example.org")).containsExactly("p");
        assertThatThrownBy(() -> guests.search("guests", "ann@example.org"))
                .isInstanceOf(QueryableFieldNotReadyException.class);

        guests.migrate();
        assertThat(guests.search("guests", "ann@example.org")).containsExactly("g");
        assertThat(people.search("people", "ann@example.org")).containsExactly("p");
        assertThat(fixture.register.find("person.email", "default").orElseThrow().places())
                .containsExactlyInAnyOrder("people:email", "guests:email");
    }

    @Test
    void reconcile_reportsFieldsThatDifferFromTheRegister(CapturedOutput output) {
        var leader = fixture.new Instance(PersonQueryable.class);
        assertThat(leader.start()).isEmpty();
        var follower = fixture.new Instance(PersonRandom.class);

        List<FieldModeReconciler.Mismatch> mismatches = follower.start();

        assertThat(mismatches).singleElement().satisfies(mismatch -> {
            assertThat(mismatch.location().path()).isEqualTo("email");
            assertThat(mismatch.phase()).isEqualTo(Phase.TO_QUERYABLE);
        });
        assertThat(output.getAll()).contains(PersonRandom.class.getName() + ".email").contains("TO_QUERYABLE");
    }
}
