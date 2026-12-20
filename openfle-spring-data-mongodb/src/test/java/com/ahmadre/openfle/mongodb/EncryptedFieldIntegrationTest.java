/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static com.mongodb.client.model.Filters.eq;
import static java.nio.charset.StandardCharsets.ISO_8859_1;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.assertj.core.api.Assertions.tuple;
import static org.springframework.data.mongodb.core.query.Criteria.where;
import static org.springframework.data.mongodb.core.query.Query.query;

import com.ahmadre.openfle.core.AuthenticationFailedException;
import com.ahmadre.openfle.core.format.Envelope;
import com.ahmadre.openfle.mongodb.sample.Account;
import com.ahmadre.openfle.mongodb.sample.AccountSummary;
import com.ahmadre.openfle.mongodb.sample.Device;
import com.ahmadre.openfle.mongodb.sample.Profile;
import com.ahmadre.openfle.mongodb.support.MongoIntegrationTest;
import com.ahmadre.openfle.mongodb.support.OpenFleTestApplication;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Updates;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.bson.Document;
import org.bson.types.Binary;
import org.bson.types.Decimal128;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.test.context.TestPropertySource;

@SpringBootTest(classes = OpenFleTestApplication.class)
class EncryptedFieldIntegrationTest extends MongoIntegrationTest {

    @Autowired
    MongoTemplate template;

    @Autowired
    MongoDataKeyStore keyStore;

    @BeforeEach
    void clean() {
        rawAccounts().drop();
    }

    @Test
    void save_storesBinaryWithSubtype0x80_andNoPlaintext() {
        template.save(new Account("a1", "s3cret-value"));

        Document raw = rawAccounts().find(eq("_id", "a1")).first();
        Binary stored = raw.get("secret", Binary.class);
        assertThat(stored.getType()).isEqualTo((byte) 0x80);
        assertThat(new String(stored.getData(), ISO_8859_1)).doesNotContain("s3cret-value");
    }

    @Test
    void save_intoACollectionNamedByTheCaller_encryptsTheSame_andReadsBack() {
        var other = template.getDb().getCollection("accounts_archive");
        other.drop();
        template.insert(new Account("c1", "s3cret-value"), "accounts_archive");
        template.updateFirst(query(where("_id").is("c1")), new Update().set("secret", "new-value"), Account.class,
                "accounts_archive");

        Binary stored = other.find(eq("_id", "c1")).first().get("secret", Binary.class);
        assertThat(stored.getType()).isEqualTo((byte) 0x80);
        assertThat(new String(stored.getData(), ISO_8859_1)).doesNotContain("value");
        assertThat(template.findById("c1", Account.class, "accounts_archive").getSecret()).isEqualTo("new-value");
        other.drop();
    }

    @Test
    void findById_returnsThePlaintext() {
        template.save(new Account("a2", "s3cret-value"));

        assertThat(template.findById("a2", Account.class).getSecret()).isEqualTo("s3cret-value");
    }

    @Test
    void bootSettingForBigDecimal_staysInEffect() {
        template.save(new Account("a3", "x").withBalance(new BigDecimal("12.50")));

        assertThat(rawAccounts().find(eq("_id", "a3")).first().get("balance")).isInstanceOf(Decimal128.class);
    }

    @Test
    void save_encryptsNestedField() {
        template.save(new Account("n1", "s").withProfile(new Profile("private note")));

        Binary stored = rawAccount("n1").get("profile", Document.class).get("note", Binary.class);
        assertThat(stored.getType()).isEqualTo((byte) 0x80);
        assertThat(template.findById("n1", Account.class).getProfile().getNote()).isEqualTo("private note");
    }

    @Test
    void save_encryptsFieldInsideList_withItsOwnKeyScope() {
        template.save(new Account("l1", "s").withDevices(List.of(new Device("phone", "tok-1"), new Device("tablet", "tok-2"))));

        List<Document> devices = rawAccount("l1").getList("devices", Document.class);
        UUID devicesKey = keyStore.findActive("devices").orElseThrow().id();
        for (Document device : devices) {
            Binary token = device.get("token", Binary.class);
            assertThat(token.getType()).isEqualTo((byte) 0x80);
            assertThat(Envelope.parse(token.getData()).keyId()).isEqualTo(devicesKey);
        }
        assertThat(devicesKey).isNotEqualTo(keyStore.findActive("default").orElseThrow().id());
        assertThat(template.findById("l1", Account.class).getDevices())
                .extracting(Device::getName, Device::getToken)
                .containsExactly(tuple("phone", "tok-1"), tuple("tablet", "tok-2"));
    }

    @Test
    void save_ofByteArray_roundTrips() {
        byte[] blob = {0, 1, 2, (byte) 0xff};
        template.save(new Account("b1", "s").withBlob(blob));

        assertThat(rawAccount("b1").get("blob", Binary.class).getType()).isEqualTo((byte) 0x80);
        assertThat(template.findById("b1", Account.class).getBlob()).isEqualTo(blob);
    }

    @Test
    void save_withNullSecret_storesNoValue() {
        template.save(new Account("z1", null));

        assertThat(rawAccount("z1").get("secret")).isNull();
        assertThat(template.findById("z1", Account.class).getSecret()).isNull();
    }

    @Test
    void updateSet_encrypts() {
        template.save(new Account("u1", "old"));

        template.updateFirst(query(where("_id").is("u1")), new Update().set("secret", "new-value"), Account.class);

        Binary stored = rawAccount("u1").get("secret", Binary.class);
        assertThat(stored.getType()).isEqualTo((byte) 0x80);
        assertThat(new String(stored.getData(), ISO_8859_1)).doesNotContain("new-value");
        assertThat(template.findById("u1", Account.class).getSecret()).isEqualTo("new-value");
    }

    @Test
    void updateUnset_removesTheField() {
        template.save(new Account("u2", "old"));

        template.updateFirst(query(where("_id").is("u2")), new Update().unset("secret"), Account.class);

        assertThat(rawAccount("u2")).doesNotContainKey("secret");
    }

    @Test
    void updateSet_ofANumberOrBoolean_throws_andLeavesTheDocumentAsItWas() {
        template.save(new Account("u3", "old"));
        Object before = rawAccount("u3").get("secret");

        for (Object value : new Object[] {1234, 1234L, 0, 2.5, false}) {
            Throwable error = catchThrowable(() -> template.updateFirst(query(where("_id").is("u3")),
                    new Update().set("secret", value), Account.class));
            assertThat(error).as("set(secret, %s)", value).isNotNull();
            assertThat(rawAccount("u3").get("secret")).isEqualTo(before);
        }
        Throwable onInsert = catchThrowable(() -> template.upsert(query(where("_id").is("u4")),
                new Update().setOnInsert("secret", 99), Account.class));
        assertThat(onInsert).isNotNull();
        assertThat(rawAccount("u4")).isNull();
    }

    @Test
    void query_byValue_throwsNotQueryable_namingFieldAndOperator() {
        template.save(new Account("q1", "x"));

        Throwable error = catchThrowable(() -> template.find(query(where("secret").is("x")), Account.class));

        assertThat(causeOf(error, EncryptedFieldNotQueryableException.class).getMessage())
                .contains("account.secret").contains("$eq");
    }

    @Test
    void query_withIn_throwsNotQueryable() {
        Throwable error = catchThrowable(() -> template.find(query(where("secret").in("a", "b")), Account.class));

        assertThat(causeOf(error, EncryptedFieldNotQueryableException.class).getMessage()).contains("$in");
    }

    @Test
    void query_exists_works() {
        template.save(new Account("e1", "x"));
        template.save(new Account("e2", null));

        assertThat(template.find(query(where("secret").exists(true)), Account.class))
                .extracting(Account::getId).containsExactly("e1");
    }

    @Test
    void query_isNull_works() {
        template.save(new Account("e3", "x"));
        template.save(new Account("e4", null));

        assertThat(template.find(query(where("secret").isNull()), Account.class))
                .extracting(Account::getId).containsExactly("e4");
    }

    @Test
    void read_ofPlaintext_isRejectedByDefault() {
        rawAccounts().insertOne(new Document("_id", "p1").append("secret", "plain"));

        Throwable error = catchThrowable(() -> template.findById("p1", Account.class));

        assertThat(causeOf(error, PlaintextRejectedException.class).getMessage()).contains("account.secret");
    }

    @Test
    void read_ofLegacyValue_goesThroughTheReader() {
        rawAccounts().insertOne(new Document("_id", "g1").append("secret", "legacy:cba"));

        assertThat(template.findById("g1", Account.class).getSecret()).isEqualTo("abc");
    }

    @Test
    void read_intoProjectionWithSameAnnotation_decrypts() {
        template.save(new Account("s1", "visible-in-summary"));

        assertThat(template.findById("s1", AccountSummary.class, "accounts").getSecret()).isEqualTo("visible-in-summary");
    }

    @Test
    void read_ofValueCopiedFromAnotherField_fails() {
        template.save(new Account("c1", "copied").withProfile(new Profile("note")));
        Binary secret = rawAccount("c1").get("secret", Binary.class);
        rawAccounts().updateOne(eq("_id", "c1"), Updates.set("profile.note", secret));

        Throwable error = catchThrowable(() -> template.findById("c1", Account.class));

        assertThat(causeOf(error, AuthenticationFailedException.class).getMessage()).contains("profile.note");
    }

    @Nested
    @TestPropertySource(properties = "openfle.test.plaintext-read=ACCEPT")
    class WithPlaintextAccepted {

        @Test
        void read_ofPlaintext_isAcceptedWhenConfigured() {
            rawAccounts().insertOne(new Document("_id", "p2").append("secret", "plain")
                    .append("blob", new Binary(new byte[] {7, 8})));

            Account account = template.findById("p2", Account.class);

            assertThat(account.getSecret()).isEqualTo("plain");
            assertThat(account.getBlob()).containsExactly(7, 8);
        }
    }

    static <T extends Throwable> T causeOf(Throwable error, Class<T> type) {
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (type.isInstance(current)) {
                return type.cast(current);
            }
        }
        throw new AssertionError("expected " + type.getSimpleName() + " in the cause chain of " + error);
    }

    private Document rawAccount(String id) {
        return rawAccounts().find(eq("_id", id)).first();
    }

    private MongoCollection<Document> rawAccounts() {
        return template.getDb().getCollection("accounts");
    }
}
