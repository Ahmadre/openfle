/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static com.mongodb.client.model.Filters.eq;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import com.ahmadre.openfle.core.FieldContext;
import com.ahmadre.openfle.core.FieldEncryptor;
import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.mongodb.querysample.Member;
import com.ahmadre.openfle.mongodb.querysample.MemberRepository;
import com.ahmadre.openfle.mongodb.support.MongoIntegrationTest;
import com.ahmadre.openfle.mongodb.support.OpenFleTestApplication;
import com.mongodb.client.MongoClient;
import com.mongodb.event.CommandListener;
import com.mongodb.event.CommandStartedEvent;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.bson.Document;
import org.bson.types.Binary;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.config.BeanPostProcessor;
import org.springframework.boot.mongodb.autoconfigure.MongoClientSettingsBuilderCustomizer;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.domain.Example;
import org.springframework.data.domain.ExampleMatcher;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.data.mongodb.core.FindAndModifyOptions;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.aggregation.Aggregation;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.data.mongodb.repository.config.EnableMongoRepositories;

/**
 * Which query forms work on a queryable field and which are refused. Every form checks its result and that no
 * plaintext of a queryable field leaves the application; a refused form sends nothing.
 */
@SpringBootTest(classes = {OpenFleTestApplication.class, QueryableOperatorsIntegrationTest.Wiring.class})
class QueryableOperatorsIntegrationTest extends MongoIntegrationTest {

    static final List<String> SENT = new CopyOnWriteArrayList<>();
    private static final List<String> PLAINTEXTS =
            List.of("example.org", "ACTIVE", "BLOCKED", "DELETED", "4780", "+49");
    private static final String E3 = "user3@example.org";
    private static final String E4 = "user4@example.org";

    @Configuration(proxyBeanMethods = false)
    @EnableMongoRepositories(basePackageClasses = MemberRepository.class)
    static class Wiring {

        /** Hands out the client behind the guard, as the Spring Boot starter does. */
        @Bean
        static BeanPostProcessor guardTheClient(ObjectProvider<MongoMappingContext> mappingContext) {
            return new BeanPostProcessor() {
                @Override
                public Object postProcessAfterInitialization(Object bean, String beanName) {
                    if (bean instanceof MongoClient client) {
                        return new EncryptedFieldWriteGuard(
                                () -> new EncryptedFieldScanner().scan(mappingContext.getObject())).guard(client);
                    }
                    return bean;
                }
            };
        }

        @Bean
        MongoClientSettingsBuilderCustomizer recordCommands() {
            return builder -> builder.addCommandListener(new CommandListener() {
                @Override
                public void commandStarted(CommandStartedEvent event) {
                    if (Set.of("find", "update", "findAndModify", "insert", "aggregate", "count", "delete",
                            "distinct").contains(event.getCommandName())) {
                        SENT.add(event.getCommand().toJson());
                    }
                }
            });
        }
    }

    @Autowired
    MongoTemplate template;

    @Autowired
    MemberRepository repo;

    @Autowired
    FieldEncryptor encryptor;

    @Autowired
    DataKeys dataKeys;

    @BeforeEach
    void seed() {
        template.dropCollection(Member.class);
        confirm("member.email", "members:email");
        confirm("member.status", "members:status");
        confirm("member.badge", "members:badge");
        confirm("address.zip", "members:address.zip");
        confirm("contact.phone", "members:contacts.phone");
        for (int i = 0; i < 10; i++) {
            var m = new Member("m" + i, "t" + (i % 2), i, "user" + i + "@example.org", i % 3 == 0 ? "ACTIVE" : "BLOCKED");
            m.badge = new byte[] {(byte) i, 1, 2};
            m.address = new Member.Address("4780" + (i % 2));
            m.contacts = List.of(new Member.Contact("mobile", "+49-170-" + i), new Member.Contact("home", "+49-2151-" + i));
            m.byKind = Map.of("mobile", new Member.Contact("mobile", "+49-170-" + i));
            if (i == 9) {
                m.email = null;
            }
            template.save(m);
        }
    }

    private void confirm(String field, String place) {
        var context = new FieldContext(field, "default", true);
        encryptor.modes().declare(context, Set.of(place));
        assertThat(encryptor.modes().confirmSearchable(context, dataKeys.active(context.dataKeyScope()).id(),
                encryptor.modes().clock().instant()))
                .isTrue();
    }

    @Test
    void equality_findsTheRightDocuments() {
        allowed(List.of("m3"), () -> ids(template.find(query(where("email").is(E3)), Member.class)));
        allowed(List.of("m0", "m1", "m2", "m4", "m5", "m6", "m7", "m8", "m9"),
                () -> ids(template.find(query(where("email").ne(E3)), Member.class)));
        allowed(List.of("m3", "m4"), () -> ids(template.find(query(where("email").in(E3, E4)), Member.class)));
        allowed(List.of("m3", "m4"),
                () -> ids(template.find(query(where("email").in(List.of(E3, E4))), Member.class)));
        allowed(List.of("m0", "m1", "m2", "m5", "m6", "m7", "m8", "m9"),
                () -> ids(template.find(query(where("email").nin(E3, E4)), Member.class)));
        allowed(List.of("m0", "m1", "m2", "m5", "m6", "m7", "m8", "m9"),
                () -> ids(template.find(query(where("email").not().in(E3, E4)), Member.class)));
        allowed(List.of("m3", "m9"),
                () -> ids(template.find(query(where("email").in(Arrays.asList(E3, null))), Member.class)));
        allowed(List.of(), () -> ids(template.find(query(where("email").in(List.of())), Member.class)));
        allowed(List.of("m9"), () -> ids(template.find(query(where("email").is(null)), Member.class)));
        allowed(9L, () -> template.count(query(where("email").exists(true)), Member.class));
        allowed(List.of("m2"),
                () -> ids(template.find(query(where("badge").is(new byte[] {2, 1, 2})), Member.class)));
        allowed(1L, () -> template.count(query(where("email").is(E3)), Member.class));
        allowed(true, () -> template.exists(query(where("email").is(E3)), Member.class));
    }

    @Test
    void emptyValue_isFound() {
        var empty = new Member("e", "t0", 99, "", "ACTIVE");
        template.save(empty);

        allowed(List.of("e"), () -> ids(template.find(query(where("email").is("")), Member.class)));
    }

    @Test
    void combinations_findTheRightDocuments() {
        allowed(List.of("m0", "m1", "m3", "m6", "m9"), () -> ids(template.find(query(new Criteria().orOperator(
                where("email").is("user1@example.org"), where("status").is("ACTIVE"))), Member.class)));
        allowed(List.of("m0", "m6"),
                () -> ids(template.find(query(where("tenant").is("t0").and("status").is("ACTIVE")), Member.class)));
        allowed(List.of("m9", "m6", "m3", "m0"), () -> template.find(
                query(where("status").is("ACTIVE")).with(Sort.by(Sort.Direction.DESC, "seq")), Member.class)
                .stream().map(m -> m.id).toList());
        allowed(List.of("m3"), () -> {
            var probe = new Member();
            probe.email = E3;
            return ids(template.find(query(Criteria.byExample(
                    Example.of(probe, ExampleMatcher.matching().withIgnorePaths("seq")))), Member.class));
        });
        allowed(List.of(new Document("_id", "t0").append("n", 2), new Document("_id", "t1").append("n", 2)),
                () -> template.aggregate(Aggregation.newAggregation(Member.class,
                        Aggregation.match(where("status").is("ACTIVE")), Aggregation.group("tenant").count().as("n"),
                        Aggregation.sort(Sort.by("_id"))), Document.class).getMappedResults());
    }

    @Test
    void nestedListAndMapPaths_findTheRightDocuments() {
        allowed(List.of("m0", "m2", "m4", "m6", "m8"),
                () -> ids(template.find(query(where("address.zip").is("47800")), Member.class)));
        allowed(List.of("m5"), () -> ids(template.find(query(where("contacts.phone").is("+49-170-5")), Member.class)));
        allowed(List.of("m5"), () -> ids(template.find(query(where("contacts").elemMatch(
                where("kind").is("mobile").and("phone").is("+49-170-5"))), Member.class)));
    }

    /**
     * Spring Data does not resolve a path through a map key to the property behind it, so the converter is not
     * called for it. The guard refuses the query before the value is sent.
     */
    @Test
    void mapKeyPath_isRefusedByTheGuard_withoutSendingAnything() {
        refused(EncryptedFieldNotQueryableException.class, "contact.phone",
                () -> template.find(query(where("byKind.mobile.phone").is("+49-170-4")), Member.class));
        refused(EncryptedFieldNotQueryableException.class, "contact.phone",
                () -> template.count(query(where("byKind.mobile.phone").is("+49-170-4")), Member.class));
        refused(EncryptedFieldNotQueryableException.class, "contact.phone",
                () -> template.remove(query(where("byKind.mobile.phone").is("+49-170-4")), Member.class));
        refused(EncryptedFieldNotQueryableException.class, "contact.phone",
                () -> template.updateMulti(query(where("byKind.mobile.phone").is("+49-170-4")),
                        new Update().set("tenant", "x"), Member.class));
        refused(EncryptedFieldNotQueryableException.class, "contact.phone",
                () -> template.aggregate(Aggregation.newAggregation(Member.class,
                        Aggregation.match(where("byKind.mobile.phone").is("+49-170-4"))), Document.class));
        refused(EncryptedFieldNotQueryableException.class, "contact.phone",
                () -> template.findDistinct(query(where("byKind.mobile.phone").is("+49-170-4")), "tenant",
                        Member.class, String.class));
    }

    @Test
    void updates_filterAndWriteQueryableFields() {
        allowed(List.of("m3"), () -> {
            template.updateFirst(query(where("email").is(E3)), new Update().set("status", "DELETED"), Member.class);
            return ids(template.find(query(where("status").is("DELETED")), Member.class));
        });
        allowed("ACTIVE", () -> template.findAndModify(query(where("email").is(E3)),
                new Update().set("status", "ACTIVE"), FindAndModifyOptions.options().returnNew(true), Member.class)
                .status);
        allowed("t9 new@example.org", () -> {
            template.upsert(query(where("email").is("new@example.org")), new Update().set("tenant", "t9"),
                    Member.class);
            Member m = template.findOne(query(where("email").is("new@example.org")), Member.class);
            return m.tenant + " " + m.email;
        });
        allowed(1L, () -> template.remove(query(where("email").is("new@example.org")), Member.class)
                .getDeletedCount());
        allowed("ACTIVE", () -> {
            template.upsert(query(where("email").is("other@example.org")),
                    new Update().setOnInsert("status", "ACTIVE").set("tenant", "t9"), Member.class);
            return template.findOne(query(where("email").is("other@example.org")), Member.class).status;
        });
        Object stored = template.getCollection("members").find(eq("tenant", "t9")).first().get("status");
        assertThat(stored).isInstanceOfSatisfying(Binary.class, b -> assertThat(b.getType()).isEqualTo((byte) 0x80));
        allowed(List.of("m3"), () -> {
            template.updateFirst(query(where("_id").is("m3")),
                    new Update().push("contacts", new Member.Contact("work", "+49-30-3")), Member.class);
            return ids(template.find(query(where("contacts.phone").is("+49-30-3")), Member.class));
        });
        allowed(List.of("m4"), () -> {
            template.updateFirst(query(where("_id").is("m4")),
                    new Update().addToSet("contacts", new Member.Contact("work", "+49-30-4")), Member.class);
            return ids(template.find(query(where("contacts.phone").is("+49-30-4")), Member.class));
        });
    }

    @Test
    void repositories_findTheRightDocuments() {
        allowed("m3", () -> repo.findByEmail(E3).map(m -> m.id).orElse(null));
        allowed(List.of("m3", "m4"), () -> ids(repo.findByEmailIn(List.of(E3, E4))));
        allowed(9, () -> repo.findByEmailNot(E3).size());
        allowed(true, () -> repo.existsByEmail(E3));
        allowed(4L, () -> repo.countByStatus("ACTIVE"));
        allowed(List.of("m1", "m3", "m5", "m7", "m9"), () -> ids(repo.findByAddressZip("47801")));
        allowed(List.of("m9"), () -> ids(repo.findByEmailIsNull()));
        allowed("[m1, m2] 6", () -> {
            var page = repo.findByStatus("BLOCKED", PageRequest.of(0, 2, Sort.by("seq")));
            return page.getContent().stream().map(m -> m.id).toList() + " " + page.getTotalElements();
        });
        allowed("[m4, m5] true", () -> {
            var slice = repo.findSliceByStatus("BLOCKED", PageRequest.of(1, 2, Sort.by("seq")));
            return slice.getContent().stream().map(m -> m.id).toList() + " " + slice.hasNext();
        });
        allowed(6, () -> repo.findByStatusOrderByEmailAsc("BLOCKED").size());
        allowed(1L, () -> repo.deleteByEmail("user8@example.org"));
    }

    @Test
    void orderingAndPatternForms_areRefusedWithoutSendingAnything() {
        refused(EncryptedFieldNotQueryableException.class, "$gt",
                () -> template.find(query(where("email").gt("a")), Member.class));
        refused(EncryptedFieldNotQueryableException.class, "$gte",
                () -> template.find(query(where("email").gte("a")), Member.class));
        refused(EncryptedFieldNotQueryableException.class, "$lt",
                () -> template.find(query(where("email").lt("z")), Member.class));
        refused(EncryptedFieldNotQueryableException.class, "$lte",
                () -> template.find(query(where("email").lte("z")), Member.class));
        refused(EncryptedFieldNotQueryableException.class, "$regex",
                () -> template.find(query(where("email").regex("^user")), Member.class));
        refused(EncryptedFieldNotQueryableException.class, "$regex",
                () -> template.find(query(where("email").is(Pattern.compile("^user"))), Member.class));
        refused(EncryptedFieldNotQueryableException.class, "$all",
                () -> template.find(query(where("email").all(E3)), Member.class));
        refused(EncryptedFieldNotQueryableException.class, "$size",
                () -> template.find(query(where("email").size(1)), Member.class));
        refused(EncryptedFieldNotQueryableException.class, "$mod",
                () -> template.find(query(where("email").mod(2, 0)), Member.class));
        refused(EncryptedFieldNotQueryableException.class, "", () -> repo.findByEmailStartingWith("user"));
        refused(EncryptedFieldNotQueryableException.class, "", () -> repo.findByEmailEndingWith(".org"));
        refused(EncryptedFieldNotQueryableException.class, "", () -> repo.findByEmailContaining("user"));
        refused(EncryptedFieldNotQueryableException.class, "", () -> repo.findByEmailIgnoreCase(E3));
        refused(EncryptedFieldNotQueryableException.class, "$gt", () -> repo.findByEmailGreaterThan("a"));
        refused(EncryptedFieldNotQueryableException.class, "", () -> repo.findByEmailBetween("a", "z"));
    }

    @Test
    void wrongOperandsAndFieldsThatAreNotQueryable_areRefusedWithoutSendingAnything() {
        refused(IllegalArgumentException.class, "member.email",
                () -> template.find(query(where("email").is(42)), Member.class));
        refused(IllegalArgumentException.class, "Integer",
                () -> template.find(query(where("email").in(E3, 42)), Member.class));
        refused(EncryptedFieldNotQueryableException.class, "member.note",
                () -> template.find(query(where("note").is("note of m1")), Member.class));
        Throwable wrongType = rootOf(catchThrowable(
                () -> template.find(query(where("email").is(42)), Member.class)));
        assertThat(wrongType.getMessage()).doesNotContain("42");
    }


    /**
     * Spring Data converts a document or list given as an object, but sends one given as such unchanged, also on a
     * path it resolves. The guard refuses it before anything is sent when it holds an encrypted field.
     */
    @Test
    void literalDocumentsAndLists_holdingAnEncryptedField_areRefusedByTheGuard_objectsAreConverted() {
        refused(EncryptedFieldNotQueryableException.class, "contact.phone",
                () -> template.find(query(where("byKind").is(new Document("mobile",
                        new Document("kind", "mobile").append("phone", "+49-170-4")))), Member.class));
        refused(EncryptedFieldNotQueryableException.class, "contact.phone",
                () -> template.find(query(where("contacts").is(List.of(
                        new Document("kind", "mobile").append("phone", "+49-170-5"),
                        new Document("kind", "home").append("phone", "+49-2151-5")))), Member.class));

        refused(EncryptedFieldNotQueryableException.class, "member.email",
                () -> template.find(query(where("email").is(E3)), Document.class, "members"));
        refused(EncryptedFieldNotQueryableException.class, "member.email",
                () -> template.aggregate(Aggregation.newAggregation(Aggregation.match(where("email").is(E3))),
                        "members", Document.class));
        refused(EncryptedFieldNotQueryableException.class, "contact.phone",
                () -> template.updateMulti(query(where("tenant").is("t0")),
                        new Update().set("contacts.$[c].kind", "x").filterArray(where("c.phone").is("+49-170-4")),
                        Member.class));

        allowed(List.of("m4"), () -> ids(template.find(query(where("byKind").is(Map.of("mobile",
                new Member.Contact("mobile", "+49-170-4")))), Member.class)));
        allowed(List.of("m4"), () -> ids(template.find(query(where("byKind.mobile").is(
                new Member.Contact("mobile", "+49-170-4"))), Member.class)));
        allowed(List.of("m5"), () -> ids(template.find(query(where("contacts").is(List.of(
                new Member.Contact("mobile", "+49-170-5"), new Member.Contact("home", "+49-2151-5")))),
                Member.class)));
        allowed(List.of("m0", "m2", "m4", "m6", "m8"), () -> ids(template.find(query(where("address").is(
                new Document("zip", "47800"))), Member.class)));
        allowed(List.of("m1", "m3", "m5", "m7", "m9"), () -> ids(template.find(query(where("address").in(
                new Member.Address("47801"))), Member.class)));
    }

    private void allowed(Object expected, Supplier<Object> action) {
        SENT.clear();
        Object result = action.get();
        assertThat(result).isEqualTo(expected);
        assertThat(SENT).isNotEmpty();
        for (String command : SENT) {
            for (String plaintext : PLAINTEXTS) {
                assertThat(command).doesNotContain(plaintext);
            }
        }
    }

    private void refused(Class<? extends Throwable> type, String inMessage, Runnable action) {
        SENT.clear();
        Throwable root = rootOf(catchThrowable(action::run));
        assertThat(root).isInstanceOf(type).hasMessageContaining(inMessage);
        assertThat(SENT).isEmpty();
    }

    private static Throwable rootOf(Throwable thrown) {
        assertThat(thrown).as("expected the query to be refused").isNotNull();
        Throwable root = thrown;
        while (root.getCause() != null && root.getCause() != root) {
            root = root.getCause();
        }
        return root;
    }

    private static List<String> ids(Collection<Member> members) {
        return members.stream().map(m -> m.id).sorted().toList();
    }
}
