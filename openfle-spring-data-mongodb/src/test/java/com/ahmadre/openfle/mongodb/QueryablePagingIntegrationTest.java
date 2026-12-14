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
import com.ahmadre.openfle.mongodb.querysample.Member;
import com.ahmadre.openfle.mongodb.querysample.MemberRepository;
import com.ahmadre.openfle.mongodb.support.MongoIntegrationTest;
import com.ahmadre.openfle.mongodb.support.OpenFleTestApplication;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;
import org.bson.Document;
import org.bson.types.Binary;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.ScrollPosition;
import org.springframework.data.domain.Sort;
import org.springframework.data.domain.Window;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.repository.config.EnableMongoRepositories;

/**
 * Paging through the matches of a queryable field: by offset and by keyset, with one value and with {@code $in}.
 * Every page holds only matches, no match is missing or twice, and a keyset page reads only its own entries.
 */
@SpringBootTest(classes = {OpenFleTestApplication.class, QueryablePagingIntegrationTest.Wiring.class})
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class QueryablePagingIntegrationTest extends MongoIntegrationTest {

    static final int MEMBERS = 30_000;

    @Configuration(proxyBeanMethods = false)
    @EnableMongoRepositories(basePackageClasses = MemberRepository.class)
    static class Wiring {
    }

    @Autowired
    MongoTemplate template;

    @Autowired
    MemberRepository repo;

    @Autowired
    FieldEncryptor encryptor;

    @Autowired
    DataKeys dataKeys;

    /** ACTIVE for i % 5 in 0..2, BLOCKED for 3, DELETED for 4. */
    static String status(int i) {
        return switch (i % 5) {
            case 3 -> "BLOCKED";
            case 4 -> "DELETED";
            default -> "ACTIVE";
        };
    }

    @BeforeAll
    void seed() {
        template.dropCollection(Member.class);
        confirm(encryptor, dataKeys, "member.status", "members:status");
        confirm(encryptor, dataKeys, "member.email", "members:email");
        template.indexOps(Member.class).createIndex(new Index().on("status", Sort.Direction.ASC)
                .on("seq", Sort.Direction.ASC));
        for (int from = 0; from < MEMBERS; from += 5_000) {
            List<Member> batch = IntStream.range(from, from + 5_000)
                    .mapToObj(i -> new Member("m" + i, "t", i, "user" + i + "@example.org", status(i))).toList();
            template.insert(batch, Member.class);
        }
    }

    static void confirm(FieldEncryptor encryptor, DataKeys dataKeys, String field, String place) {
        var context = new FieldContext(field, "default", true);
        encryptor.modes().declare(context, Set.of(place));
        assertThat(encryptor.modes().confirmSearchable(context, dataKeys.active(context.dataKeyScope()).id(),
                encryptor.modes().clock().instant()))
                .isTrue();
    }

    private static Set<String> expected(Set<String> statuses) {
        Set<String> ids = new HashSet<>();
        for (int i = 0; i < MEMBERS; i++) {
            if (statuses.contains(status(i))) {
                ids.add("m" + i);
            }
        }
        return ids;
    }

    private Binary searchValue(String status) {
        return new Binary(Envelope.BSON_SUBTYPE,
                encryptor.searchValue(status, new FieldContext("member.status", "default", true)));
    }

    @Test
    void offsetPaging_findsEveryMatchOnce() {
        List<String> found = new ArrayList<>();
        int pages = 0;
        Page<Member> page = repo.findByStatus("ACTIVE", PageRequest.of(0, 500, Sort.by("seq")));
        while (true) {
            pages++;
            page.forEach(member -> found.add(member.id));
            assertThat(page.getContent()).allSatisfy(member -> assertThat(member.status).isEqualTo("ACTIVE"));
            if (!page.hasNext()) {
                break;
            }
            page = repo.findByStatus("ACTIVE", page.nextPageable());
        }

        assertThat(pages).isEqualTo(36);
        assertThat(page.getTotalElements()).isEqualTo(18_000);
        assertThat(found).hasSize(18_000).doesNotHaveDuplicates();
        assertThat(new HashSet<>(found)).isEqualTo(expected(Set.of("ACTIVE")));
    }

    @Test
    void keysetPaging_findsEveryMatchOnceInOrder() {
        List<Long> seqs = new ArrayList<>();
        List<String> ids = new ArrayList<>();
        int pages = 0;
        Window<Member> window = repo.findTop50ByStatusOrderBySeqAsc("ACTIVE", ScrollPosition.keyset());
        while (true) {
            pages++;
            window.forEach(member -> {
                seqs.add(member.seq);
                ids.add(member.id);
            });
            if (!window.hasNext()) {
                break;
            }
            window = repo.findTop50ByStatusOrderBySeqAsc("ACTIVE", window.positionAt(window.size() - 1));
        }

        assertThat(pages).isEqualTo(360);
        assertThat(seqs).isSorted().doesNotHaveDuplicates();
        assertThat(new HashSet<>(ids)).isEqualTo(expected(Set.of("ACTIVE")));
    }

    @Test
    void keysetPaging_withIn_findsAsManyAsCount() {
        List<String> statuses = List.of("BLOCKED", "DELETED");
        List<String> ids = new ArrayList<>();
        Window<Member> window = repo.findTop50ByStatusInOrderBySeqAsc(statuses, ScrollPosition.keyset());
        while (true) {
            window.forEach(member -> ids.add(member.id));
            if (!window.hasNext()) {
                break;
            }
            window = repo.findTop50ByStatusInOrderBySeqAsc(statuses, window.positionAt(window.size() - 1));
        }

        assertThat(repo.countByStatusIn(statuses)).isEqualTo(12_000);
        assertThat(ids).hasSize(12_000).doesNotHaveDuplicates();
        assertThat(new HashSet<>(ids)).isEqualTo(expected(Set.copyOf(statuses)));
    }

    @Test
    void keysetPage_readsOnlyItsOwnEntries() {
        Document stats = executionStats(new Document("status", searchValue("ACTIVE"))
                .append("seq", new Document("$gt", 15_000L)), 50);

        assertThat(stats.get("nReturned", Number.class).longValue()).isEqualTo(50);
        assertThat(stats.get("totalKeysExamined", Number.class).longValue()).isEqualTo(50);
        assertThat(stats.get("totalDocsExamined", Number.class).longValue()).isEqualTo(50);
    }

    @Test
    void inWithSort_mergesTheSortedRangesOfTheIndex() {
        Document explain = explain(new Document("status", new Document("$in",
                List.of(searchValue("BLOCKED"), searchValue("DELETED")))), 50, "queryPlanner");

        assertThat(explain.toJson()).contains("SORT_MERGE").doesNotContain("\"stage\": \"SORT\"");
    }

    private Document executionStats(Document filter, int limit) {
        return explain(filter, limit, "executionStats").get("executionStats", Document.class);
    }

    private Document explain(Document filter, int limit, String verbosity) {
        Document find = new Document("find", "members").append("filter", filter)
                .append("sort", new Document("seq", 1)).append("limit", limit);
        return template.getDb().runCommand(new Document("explain", find).append("verbosity", verbosity));
    }
}
