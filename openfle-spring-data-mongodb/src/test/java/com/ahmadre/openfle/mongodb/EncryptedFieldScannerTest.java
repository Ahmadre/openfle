/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

import com.ahmadre.openfle.core.FieldContext;
import com.ahmadre.openfle.mongodb.sample.Account;
import com.ahmadre.openfle.mongodb.sample.AccountSummary;
import com.ahmadre.openfle.mongodb.sample.Device;
import com.ahmadre.openfle.mongodb.sample.Profile;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;

class EncryptedFieldScannerTest {

    private final EncryptedFieldScanner scanner = new EncryptedFieldScanner();

    @Test
    void scan_findsRootNestedAndListFields() {
        var locations = scanner.scan(context(Account.class));

        assertThat(locations)
                .extracting(EncryptedFieldLocation::collection, EncryptedFieldLocation::path,
                        EncryptedFieldLocation::context, EncryptedFieldLocation::javaType,
                        EncryptedFieldLocation::owner, EncryptedFieldLocation::property)
                .containsExactlyInAnyOrder(
                        tuple("accounts", "secret", FieldContext.of("account.secret"), String.class, Account.class, "secret"),
                        tuple("accounts", "blob", FieldContext.of("account.blob"), byte[].class, Account.class, "blob"),
                        tuple("accounts", "profile.note", FieldContext.of("profile.note"), String.class, Profile.class, "note"),
                        tuple("accounts", "devices.token", new FieldContext("device.token", "devices"), String.class,
                                Device.class, "token"));
    }

    @Test
    void scan_usesTheMongoFieldName_notTheJavaName() {
        assertThat(scanner.scan(context(Renamed.class))).extracting(EncryptedFieldLocation::path).containsExactly("s");
    }

    @Test
    void scan_ofSelfReferencingType_terminates() {
        assertThat(scanner.scan(context(Node.class))).extracting(EncryptedFieldLocation::path).containsExactly("secret");
    }

    @Test
    void scan_followsMapsOfEmbeddedDocuments() {
        assertThat(scanner.scan(context(Holder.class)))
                .extracting(EncryptedFieldLocation::collection, EncryptedFieldLocation::path)
                .containsExactly(tuple("holders", "byName.*.token"));
    }

    @Test
    void scan_ignoresTypesThatAreNotDocuments() {
        assertThat(scanner.scan(context(Profile.class, AccountSummary.class, Device.class))).isEmpty();
    }

    @Test
    void scan_skipsReferencesToOtherDocuments() {
        assertThat(scanner.scan(context(Linking.class)))
                .filteredOn(location -> location.collection().equals("linking"))
                .extracting(EncryptedFieldLocation::path)
                .containsExactly("own");
    }

    static MongoMappingContext context(Class<?>... types) {
        var context = new MongoMappingContext();
        context.setInitialEntitySet(Set.of(types));
        context.initialize();
        return context;
    }

    @Document("renamed")
    static class Renamed {
        @Id
        String id;

        @Field("s")
        @EncryptedField("renamed.secret")
        String secret;
    }

    @Document("nodes")
    static class Node {
        @Id
        String id;

        @EncryptedField("node.secret")
        String secret;

        Node child;

        List<Node> children;
    }

    @Document("holders")
    static class Holder {
        @Id
        String id;

        Map<String, Device> byName;

        Map<String, String> plain;
    }

    @Document("linking")
    static class Linking {
        @Id
        String id;

        @EncryptedField("linking.own")
        String own;

        @org.springframework.data.mongodb.core.mapping.DBRef
        Account account;

        @org.springframework.data.mongodb.core.mapping.DocumentReference
        Account other;
    }
}
