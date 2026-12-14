/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static org.assertj.core.api.Assertions.assertThat;

import com.ahmadre.openfle.core.FieldContext;
import com.ahmadre.openfle.core.FieldEncryptor;
import com.ahmadre.openfle.core.format.Envelope;
import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.mongodb.querysample.MemberRepository;
import com.ahmadre.openfle.mongodb.support.MongoIntegrationTest;
import com.ahmadre.openfle.mongodb.support.OpenFleTestApplication;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.IndexOptions;
import com.mongodb.client.model.Indexes;
import com.mongodb.client.model.InsertManyOptions;
import java.util.ArrayList;
import java.util.List;
import org.bson.Document;
import org.bson.types.Binary;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.repository.config.EnableMongoRepositories;

/**
 * A million documents: equality on a unique index reads one entry, a keyset page deep in the collection reads only
 * its own entries, an offset that deep reads everything before it, and a full keyset run misses nothing. The test
 * checks plans and counts, not times.
 */
@Tag("slow")
@SpringBootTest(classes = {OpenFleTestApplication.class, QueryableScaleSlowTest.Wiring.class})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class QueryableScaleSlowTest extends MongoIntegrationTest {

    static final int MEMBERS = 1_000_000;
    static final FieldContext EMAIL = new FieldContext("member.email", "default", true);
    static final FieldContext STATUS = new FieldContext("member.status", "default", true);

    @Configuration(proxyBeanMethods = false)
    @EnableMongoRepositories(basePackageClasses = MemberRepository.class)
    static class Wiring {
    }

    @Autowired
    MongoTemplate template;

    @Autowired
    FieldEncryptor encryptor;

    @Autowired
    DataKeys dataKeys;

    private MongoCollection<Document> members;

    @BeforeAll
    void seed() {
        template.dropCollection("members");
        QueryablePagingIntegrationTest.confirm(encryptor, dataKeys, "member.email", "members:email");
        QueryablePagingIntegrationTest.confirm(encryptor, dataKeys, "member.status", "members:status");
        members = template.getCollection("members");
        Binary[] statuses = {value("ACTIVE", STATUS), value("BLOCKED", STATUS), value("DELETED", STATUS)};
        List<Document> batch = new ArrayList<>(10_000);
        for (int i = 0; i < MEMBERS; i++) {
            int kind = i % 5 < 3 ? 0 : i % 5 - 2;
            batch.add(new Document("_id", "m" + i).append("seq", (long) i)
                    .append("email", value("user" + i + "@example.org", EMAIL)).append("status", statuses[kind]));
            if (batch.size() == 10_000) {
                members.insertMany(batch, new InsertManyOptions().ordered(false));
                batch.clear();
            }
        }
        members.createIndex(Indexes.ascending("email"), new IndexOptions().unique(true));
        members.createIndex(Indexes.ascending("status", "seq"));
    }

    private Binary value(String plaintext, FieldContext context) {
        return new Binary(Envelope.BSON_SUBTYPE, encryptor.searchValue(plaintext, context));
    }

    private Document stats(Document find) {
        return template.getDb().runCommand(new Document("explain", find).append("verbosity", "executionStats"))
                .get("executionStats", Document.class);
    }

    private static long count(Document stats, String name) {
        return stats.get(name, Number.class).longValue();
    }

    @Test
    void equalityOnAUniqueIndex_readsOneEntry() {
        Document stats = stats(new Document("find", "members")
                .append("filter", new Document("email", value("user777777@example.org", EMAIL))));

        assertThat(count(stats, "nReturned")).isEqualTo(1);
        assertThat(count(stats, "totalKeysExamined")).isEqualTo(1);
        assertThat(count(stats, "totalDocsExamined")).isEqualTo(1);
    }

    @Test
    void keysetPageDeepInTheCollection_readsOnlyItsOwnEntries() {
        Document stats = stats(new Document("find", "members")
                .append("filter", new Document("status", value("ACTIVE", STATUS))
                        .append("seq", new Document("$gt", 900_000L)))
                .append("sort", new Document("seq", 1)).append("limit", 50));

        assertThat(count(stats, "nReturned")).isEqualTo(50);
        assertThat(count(stats, "totalKeysExamined")).isEqualTo(50);
        assertThat(count(stats, "totalDocsExamined")).isEqualTo(50);
    }

    @Test
    void offsetThatDeep_readsEverythingBeforeIt() {
        Document stats = stats(new Document("find", "members")
                .append("filter", new Document("status", value("ACTIVE", STATUS)))
                .append("sort", new Document("seq", 1)).append("skip", 200_000).append("limit", 50));

        assertThat(count(stats, "nReturned")).isEqualTo(50);
        assertThat(count(stats, "totalKeysExamined")).isGreaterThan(200_000);
    }

    @Test
    void fullKeysetRun_missesNothingAndStaysInOrder() {
        Binary active = value("ACTIVE", STATUS);
        long last = -1;
        long found = 0;
        while (true) {
            List<Document> page = members.find(new Document("status", active)
                            .append("seq", new Document("$gt", last)))
                    .sort(new Document("seq", 1)).limit(5_000).projection(new Document("seq", 1))
                    .into(new ArrayList<>());
            if (page.isEmpty()) {
                break;
            }
            for (Document member : page) {
                long seq = member.getLong("seq");
                long expected = nextActive(last);
                assertThat(seq).isEqualTo(expected);
                last = seq;
                found++;
            }
        }

        assertThat(found).isEqualTo(600_000);
    }

    /** The next seq after {@code last} whose status is ACTIVE (i % 5 in 0..2). */
    private static long nextActive(long last) {
        long next = last + 1;
        while (next % 5 >= 3) {
            next++;
        }
        return next;
    }
}
