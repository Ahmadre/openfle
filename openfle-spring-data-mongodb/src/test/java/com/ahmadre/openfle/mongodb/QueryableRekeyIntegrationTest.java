/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static com.mongodb.client.model.Filters.eq;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.FieldContext;
import com.ahmadre.openfle.core.QueryableFieldNotReadyException;
import com.ahmadre.openfle.core.format.Envelope;
import com.ahmadre.openfle.core.key.KeyChangeInProgressException;
import com.ahmadre.openfle.core.key.LocalKeyEncryptor;
import com.ahmadre.openfle.mongodb.QueryableFixture.GuestQueryable;
import com.ahmadre.openfle.mongodb.QueryableFixture.Member;
import com.ahmadre.openfle.mongodb.QueryableFixture.PersonQueryable;
import com.ahmadre.openfle.mongodb.QueryableFixture.PersonRandom;
import com.mongodb.MongoWriteException;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.Updates;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.bson.Document;
import org.bson.types.Binary;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;

@ExtendWith(OutputCaptureExtension.class)
class QueryableRekeyIntegrationTest {

    private static final String EMAIL = "member.email";
    private static final String STATUS = "member.status";
    private static final String DET = "default" + FieldContext.QUERYABLE_SUFFIX;

    private final QueryableFixture fixture = new QueryableFixture();

    private static Map<String, String> member(int i) {
        return Map.of(EMAIL, "user" + i + "@example.org", STATUS, i % 2 == 0 ? "ACTIVE" : "BLOCKED");
    }

    @Test
    void twoInstances_uniqueIndex_noDuplicatesNoMisses() {
        fixture.collection("members").createIndex(Indexes.ascending("email"), new IndexOptions().unique(true));
        var a = fixture.new Instance(Member.class);
        var b = fixture.new Instance(Member.class);
        a.start();
        b.start();
        for (int i = 0; i < 200; i++) {
            a.insert("members", "m" + i, member(i));
        }
        a.migrator().run();
        // b learns of the confirmation within the cache time
        fixture.time.advance(QueryableFixture.TTL.plusSeconds(1));
        Instant begun = fixture.time.clock.instant();
        assertThat(a.search("members", EMAIL, "user7@example.org")).containsExactly("m7");
        assertThat(b.search("members", EMAIL, "user7@example.org")).containsExactly("m7");
        UUID oldKey = a.keys.active(DET).id();

        Instant settled = b.rotation().beginQueryableRekey("default");

        assertThat(settled).isEqualTo(begun.plus(Duration.ofMinutes(10)));
        assertThatThrownBy(() -> b.search("members", EMAIL, "user7@example.org"))
                .isInstanceOf(QueryableFieldNotReadyException.class);
        assertThatThrownBy(() -> b.insert("members", "x0", member(1000)))
                .isInstanceOf(KeyChangeInProgressException.class);
        assertThat(b.read("members", "m7", EMAIL)).isEqualTo("user7@example.org");
        assertThatThrownBy(() -> b.rotation().finishQueryableRekey("default"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining(settled.toString());

        fixture.time.advance(Duration.ofMinutes(3));
        assertThat(a.search("members", EMAIL, "user7@example.org")).containsExactly("m7");
        a.insert("members", "x1", member(1000));
        assertThatThrownBy(() -> a.insert("members", "x9", member(7))).isInstanceOf(MongoWriteException.class);

        fixture.time.advance(Duration.ofMinutes(2).plusSeconds(30));
        assertThatThrownBy(() -> a.search("members", EMAIL, "user7@example.org"))
                .isInstanceOf(QueryableFieldNotReadyException.class);
        assertThatThrownBy(() -> a.insert("members", "x2", member(1002)))
                .isInstanceOf(KeyChangeInProgressException.class);
        assertThat(a.read("members", "m7", EMAIL)).isEqualTo("user7@example.org");
        assertThat(fixture.collection("members").updateOne(eq("_id", "m7"), Updates.set("nickname", "seven"))
                .getModifiedCount()).isEqualTo(1);

        fixture.time.setTo(settled.plusSeconds(1));
        MigrationReport report = b.rotation().finishQueryableRekey("default");

        assertThat(report.byField().get(EMAIL).reencrypted()).isEqualTo(201);
        assertThat(report.byField().get(STATUS).reencrypted()).isEqualTo(201);
        assertThat(report.byField().get(EMAIL).failed()).isZero();
        assertThat(fixture.keyStore.findById(oldKey)).isEmpty();
        assertThat(b.search("members", EMAIL, "user7@example.org")).containsExactly("m7");
        assertThat(b.search("members", EMAIL, "user1000@example.org")).containsExactly("x1");
        assertThatThrownBy(() -> b.insert("members", "x9", member(7))).isInstanceOf(MongoWriteException.class);

        fixture.time.advance(Duration.ofSeconds(1));
        assertThatThrownBy(() -> a.search("members", EMAIL, "user7@example.org"))
                .isInstanceOf(QueryableFieldNotReadyException.class);
        fixture.time.advance(Duration.ofMinutes(5));
        assertThat(a.search("members", EMAIL, "user7@example.org")).containsExactly("m7");
        assertThat(a.search("members", STATUS, "ACTIVE")).hasSize(101);
    }

    @Test
    void migrationDuringTheKeyChange_leavesQueryableValuesOnTheOldKeyUntilFinish() {
        var a = fixture.new Instance(PersonQueryable.class);
        var b = fixture.new Instance(PersonQueryable.class);
        a.start();
        b.start();
        a.store("people", "p", "ann@example.org");
        a.migrate();
        fixture.time.advance(QueryableFixture.TTL.plusSeconds(1));
        UUID oldKey = a.keys.active(DET).id();
        Instant settled = b.rotation().beginQueryableRekey("default");

        // a startup migration on the instance that began, before the others have seen the new key
        assertThat(b.migrator().fieldsHeldByKeyChange()).containsExactly("person.email");
        MigrationReport early = b.migrator().run();

        assertThat(early.byField().get("person.email").reencrypted()).isZero();
        assertThat(early.byField().get("person.email").skipped()).isEqualTo(1);
        assertThat(fixture.keyIds("people")).containsExactly(oldKey);
        assertThat(a.search("people", "ann@example.org")).containsExactly("p");

        fixture.time.setTo(settled.plusSeconds(1));
        MigrationReport report = b.rotation().finishQueryableRekey("default");

        assertThat(report.byField().get("person.email").reencrypted()).isEqualTo(1);
        assertThat(b.migrator().fieldsHeldByKeyChange()).isEmpty();
        assertThat(fixture.keyIds("people")).containsExactly(b.keys.active(DET).id());
        assertThat(fixture.keyStore.findById(oldKey)).isEmpty();
    }

    @Test
    void rekey_withAFollowerInstance() {
        var leader = fixture.new Instance(PersonQueryable.class);
        leader.start();
        leader.store("people", "a", "ann@example.org");
        leader.migrate();
        var follower = fixture.new Instance(PersonRandom.class);
        follower.start();

        Instant settled = leader.rotation().beginQueryableRekey("default");
        fixture.time.advance(Duration.ofMinutes(5).plusSeconds(1));
        assertThatThrownBy(() -> follower.store("people", "b", "bob@example.org"))
                .isInstanceOf(KeyChangeInProgressException.class);

        fixture.time.setTo(settled.plusSeconds(1));
        leader.rotation().finishQueryableRekey("default");
        fixture.time.advance(Duration.ofMinutes(5).plusSeconds(1));
        follower.store("people", "b", "bob@example.org");

        UUID newKey = leader.keys.active(DET).id();
        assertThat(fixture.keyIds("people")).containsExactly(newKey, newKey);
        assertThat(fixture.algorithms("people")).containsExactly("a=02", "b=02");
        assertThat(leader.search("people", "bob@example.org")).containsExactly("b");
    }

    @Test
    void finish_withFailedValues_keepsOldKeyAndStaysRefused() {
        var app = fixture.new Instance(PersonQueryable.class);
        app.start();
        app.store("people", "a", "ann@example.org");
        // a value of another field under the same key: it cannot be opened in this field
        byte[] foreign = app.encryptor.encrypt("x", new FieldContext("other.field", "default", true));
        fixture.collection("people").insertOne(new Document("_id", "b").append("email",
                new Binary(Envelope.BSON_SUBTYPE, foreign)));
        app.migrate();
        UUID oldKey = app.keys.active(DET).id();
        Instant settled = app.rotation().beginQueryableRekey("default");
        fixture.time.setTo(settled.plusSeconds(1));

        MigrationReport report = app.rotation().finishQueryableRekey("default");

        assertThat(report.byField().get("person.email").failed()).isEqualTo(1);
        assertThat(fixture.keyStore.findById(oldKey)).isPresent();
        fixture.time.advance(Duration.ofMinutes(10));
        assertThatThrownBy(() -> app.search("people", "ann@example.org"))
                .isInstanceOf(QueryableFieldNotReadyException.class);
    }

    @Test
    void beginTwice_isRefused() {
        var a = fixture.new Instance(PersonQueryable.class);
        var b = fixture.new Instance(PersonQueryable.class);
        a.start();
        b.start();
        a.store("people", "a", "ann@example.org");
        a.migrate();

        a.rotation().beginQueryableRekey("default");

        assertThatThrownBy(() -> b.rotation().beginQueryableRekey("default"))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void finish_whenAnotherApplicationsCollectionStillUsesTheOldKey_keepsIt(CapturedOutput output) {
        var people = fixture.new Instance(PersonQueryable.class);
        var guests = fixture.new Instance(GuestQueryable.class);
        people.start();
        guests.start();
        people.store("people", "p", "ann@example.org");
        guests.store("guests", "g", "ann@example.org");
        people.migrate();
        guests.migrate();
        UUID oldKey = people.keys.active(DET).id();
        Instant settled = people.rotation().beginQueryableRekey("default");
        fixture.time.setTo(settled.plusSeconds(1));

        people.rotation().finishQueryableRekey("default");

        assertThat(fixture.keyStore.findById(oldKey)).isPresent();
        assertThat(output.getAll()).contains(oldKey.toString()).contains("1 value");

        guests.rotation().finishQueryableRekey("default");
        fixture.time.advance(Duration.ofMinutes(5).plusSeconds(1));

        assertThat(fixture.keyStore.findById(oldKey)).isEmpty();
        assertThat(people.search("people", "ann@example.org")).containsExactly("p");
        assertThat(guests.search("guests", "ann@example.org")).containsExactly("g");
    }

    @Test
    void rewrapDataKeys_keepsQueryableFieldsSearchable() {
        var app = fixture.new Instance(PersonQueryable.class);
        app.start();
        app.store("people", "a", "ann@example.org");
        app.migrate();
        Document before = fixture.collection("people").find(eq("_id", "a")).first();
        var rewrapped = fixture.new Instance(new LocalKeyEncryptor(Map.of("m", new byte[32], "m2",
                filled((byte) 7)), "m2"), PersonQueryable.class);

        assertThat(rewrapped.rotation().rewrapDataKeys()).isPositive();

        assertThat(app.search("people", "ann@example.org")).containsExactly("a");
        assertThat(rewrapped.search("people", "ann@example.org")).containsExactly("a");
        assertThat(fixture.collection("people").find(eq("_id", "a")).first()).isEqualTo(before);
    }

    @Test
    void rotateDataKey_onRandomScope_leavesQueryableSearchesWorking() {
        var app = fixture.new Instance(PersonQueryable.class);
        app.start();
        app.store("people", "a", "ann@example.org");
        app.migrate();

        app.rotation().rotateDataKey("default");

        assertThat(app.search("people", "ann@example.org")).containsExactly("a");
        app.store("people", "b", "bob@example.org");
        assertThat(app.search("people", "bob@example.org")).containsExactly("b");
    }

    @Test
    void rotateDataKey_onQueryableScope_isRefused() {
        var app = fixture.new Instance(PersonQueryable.class);

        assertThatThrownBy(() -> app.rotation().rotateDataKey(DET))
                .isInstanceOf(IllegalArgumentException.class).hasMessageContaining("beginQueryableRekey");
        assertThat(fixture.keyStore.findAll()).isEmpty();
    }

    private static byte[] filled(byte value) {
        byte[] key = new byte[32];
        java.util.Arrays.fill(key, value);
        return key;
    }
}
