/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.FieldEncryptor;
import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.mongodb.querysample.Guest;
import com.ahmadre.openfle.mongodb.querysample.Member;
import com.ahmadre.openfle.mongodb.querysample.MemberRepository;
import com.ahmadre.openfle.mongodb.support.MongoIntegrationTest;
import com.ahmadre.openfle.mongodb.support.OpenFleTestApplication;
import java.util.List;
import org.bson.Document;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.index.Index;
import org.springframework.data.mongodb.core.index.PartialIndexFilter;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.repository.config.EnableMongoRepositories;

/** Indexes on queryable fields: a unique index sees equal values as equal, and a join matches them. */
@SpringBootTest(classes = {OpenFleTestApplication.class, QueryableIndexIntegrationTest.Wiring.class})
class QueryableIndexIntegrationTest extends MongoIntegrationTest {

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

    @BeforeEach
    void clean() {
        template.dropCollection(Member.class);
        template.dropCollection(Guest.class);
        QueryablePagingIntegrationTest.confirm(encryptor, dataKeys, "member.email", "members:email");
        QueryablePagingIntegrationTest.confirm(encryptor, dataKeys, "member.status", "members:status");
    }

    @Test
    void uniquePartialIndex_refusesTheSameValueTwice_andAllowsMissingValues() {
        template.indexOps(Member.class).createIndex(new Index().on("email", Sort.Direction.ASC).unique()
                .partial(PartialIndexFilter.of(Criteria.where("email").exists(true))));
        template.insert(new Member("a", "t", 1, "ann@example.org", "ACTIVE"));

        assertThatThrownBy(() -> template.insert(new Member("b", "t", 2, "ann@example.org", "BLOCKED")))
                .isInstanceOf(DuplicateKeyException.class);

        template.insert(new Member("c", "t", 3, null, "ACTIVE"));
        template.insert(new Member("d", "t", 4, null, "ACTIVE"));
        assertThat(template.count(new org.springframework.data.mongodb.core.query.Query(), Member.class))
                .isEqualTo(3);
    }

    @Test
    void lookup_joinsTwoCollectionsOnTheSameQueryableField() {
        template.insert(new Member("a", "t", 1, "ann@example.org", "ACTIVE"));
        template.insert(new Member("b", "t", 2, "bob@example.org", "ACTIVE"));
        template.insert(new Guest("g1", "ann@example.org"));
        template.insert(new Guest("g2", "eve@example.org"));

        List<Document> joined = template.getCollection("members").aggregate(List.of(
                new Document("$lookup", new Document("from", "guests").append("localField", "email")
                        .append("foreignField", "email").append("as", "guests")),
                new Document("$sort", new Document("_id", 1)))).into(new java.util.ArrayList<>());

        assertThat(joined).extracting(d -> d.getString("_id")).containsExactly("a", "b");
        assertThat(joined.get(0).getList("guests", Document.class)).extracting(d -> d.getString("_id"))
                .containsExactly("g1");
        assertThat(joined.get(1).getList("guests", Document.class)).isEmpty();
    }
}
