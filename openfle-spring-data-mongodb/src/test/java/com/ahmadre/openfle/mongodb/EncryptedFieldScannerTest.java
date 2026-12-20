/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Field;
import org.springframework.data.mongodb.core.mapping.FieldName;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;
import org.springframework.data.mongodb.core.mapping.Unwrapped;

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
    void scan_followsNestedListsAndMaps_downToTheEmbeddedType() {
        assertThat(scanner.scan(context(Nested.class)))
                .extracting(EncryptedFieldLocation::path, EncryptedFieldLocation::owner)
                .containsExactly(
                        tuple("arrays.token", Device.class),
                        tuple("grid.token", Device.class),
                        tuple("listsByName.*.token", Device.class),
                        tuple("mapsByName.*.*.token", Device.class));
    }

    @Test
    void scan_refusesAStoredNameWithADotThatIsNotAPath_onTheFieldAndOnTheWayToIt() {
        assertThatThrownBy(() -> scanner.scan(context(DottedKey.class)))
                .isInstanceOf(FieldEncryptionConfigurationException.class)
                .hasMessageContaining(DottedKey.class.getName() + ".secret");
        assertThatThrownBy(() -> scanner.scan(context(DottedContainer.class)))
                .isInstanceOf(FieldEncryptionConfigurationException.class)
                .hasMessageContaining(DottedContainer.class.getName() + ".device")
                .hasMessageContaining(Device.class.getName() + ".token");
        assertThatThrownBy(() -> scanner.scan(context(DottedPrefixBeforeKey.class)))
                .isInstanceOf(FieldEncryptionConfigurationException.class)
                .hasMessageContaining(KeyNamed.class.getName() + ".number");
        assertThatThrownBy(() -> scanner.scan(context(Star.class)))
                .isInstanceOf(FieldEncryptionConfigurationException.class)
                .hasMessageContaining(Star.class.getName() + ".secret");
        assertThatThrownBy(() -> scanner.scan(context(Dollar.class)))
                .isInstanceOf(FieldEncryptionConfigurationException.class)
                .hasMessageContaining(Dollar.class.getName() + ".device");
    }

    @Test
    void scan_followsAnUnwrappedPrefixWithADot_asThePathSpringDataStoresItUnder() {
        assertThat(scanner.scan(context(DottedPrefix.class)))
                .extracting(EncryptedFieldLocation::path)
                .containsExactly("ins.number");
    }

    @Test
    void scan_resolvesTheTypeArgumentsOfAGenericHolder() {
        assertThat(scanner.scan(context(Generic.class)))
                .extracting(EncryptedFieldLocation::path, EncryptedFieldLocation::owner)
                .containsExactly(tuple("box.value.token", Device.class), tuple("boxes.value.token", Device.class));
    }

    @Test
    void scan_ofDocumentsWithTypesThatSpringDataStoresAsSimpleValues_doesNotTurnThemIntoEntities() {
        var conversions = new MongoCustomConversions(List.of());
        var context = new MongoMappingContext();
        context.setSimpleTypeHolder(conversions.getSimpleTypeHolder());
        context.setInitialEntitySet(Set.of(WithJdkValues.class));
        context.initialize();
        int before = context.getPersistentEntities().size();

        assertThat(scanner.scan(context)).extracting(EncryptedFieldLocation::path).containsExactly("secret");
        assertThat(context.getPersistentEntities()).hasSize(before);
    }

    @Test
    void scan_acceptsADottedNameThatIsAPath_andADottedKeyAwayFromEncryptedFields() {
        assertThat(scanner.scan(context(DottedPath.class)))
                .extracting(EncryptedFieldLocation::path)
                .containsExactly("a.b");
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

    @Test
    void scan_findsFieldsOfAnUnwrappedType_underTheNameWithItsPrefix() {
        assertThat(scanner.scan(context(Patient.class)))
                .extracting(EncryptedFieldLocation::collection, EncryptedFieldLocation::path,
                        EncryptedFieldLocation::owner, EncryptedFieldLocation::property)
                .containsExactlyInAnyOrder(
                        tuple("patients", "ins_number", Insurance.class, "number"),
                        tuple("patients", "number", Insurance.class, "number"),
                        tuple("patients", "home_ins_number", Insurance.class, "number"),
                        tuple("patients", "visits.ins_number", Insurance.class, "number"));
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

    @Document("nested")
    static class Nested {
        @Id
        String id;

        List<List<Device>> grid;

        Device[][] arrays;

        Map<String, List<Device>> listsByName;

        Map<String, Map<String, Device>> mapsByName;

        List<List<String>> plain;
    }

    @Document("dottedKey")
    static class DottedKey {
        @Id
        String id;

        @Field(name = "a.b", nameType = FieldName.Type.KEY)
        @EncryptedField("dotted.secret")
        String secret;
    }

    @Document("dottedContainer")
    static class DottedContainer {
        @Id
        String id;

        @Field(name = "my.device", nameType = FieldName.Type.KEY)
        Device device;
    }

    @Document("dottedPrefix")
    static class DottedPrefix {
        @Id
        String id;

        @Unwrapped(onEmpty = Unwrapped.OnEmpty.USE_NULL, prefix = "ins.")
        Insurance insurance;
    }

    @Document("dottedPrefixBeforeKey")
    static class DottedPrefixBeforeKey {
        @Id
        String id;

        @Unwrapped(onEmpty = Unwrapped.OnEmpty.USE_NULL, prefix = "ins.")
        KeyNamed insurance;
    }

    static class KeyNamed {
        @Field(name = "number", nameType = FieldName.Type.KEY)
        @EncryptedField("insurance.number")
        String number;
    }

    @Document("star")
    static class Star {
        @Id
        String id;

        @Field("*")
        @EncryptedField("star.secret")
        String secret;
    }

    @Document("dollar")
    static class Dollar {
        @Id
        String id;

        @Field("$device")
        Device device;
    }

    static class Box<T> {
        T value;
    }

    @Document("generic")
    static class Generic {
        @Id
        String id;

        Box<Device> box;

        List<Box<Device>> boxes;
    }

    @Document("jdk")
    static class WithJdkValues {
        @Id
        String id;

        @EncryptedField("jdk.secret")
        String secret;

        java.net.URI website;

        java.net.URL feed;

        java.util.Currency currency;

        java.util.concurrent.atomic.AtomicLong counter;

        List<java.util.Currency> currencies;
    }

    @Document("dottedPath")
    static class DottedPath {
        @Id
        String id;

        @Field("a.b")
        @EncryptedField("dotted.path")
        String secret;

        @Field(name = "c.d", nameType = FieldName.Type.KEY)
        String plain;
    }

    static class Insurance {
        @EncryptedField("insurance.number")
        String number;
    }

    static class Address {
        @Unwrapped(onEmpty = Unwrapped.OnEmpty.USE_NULL, prefix = "ins_")
        Insurance insurance;
    }

    static class Visit {
        @Unwrapped(onEmpty = Unwrapped.OnEmpty.USE_NULL, prefix = "ins_")
        Insurance insurance;
    }

    @Document("patients")
    static class Patient {
        @Id
        String id;

        @Unwrapped(onEmpty = Unwrapped.OnEmpty.USE_NULL, prefix = "ins_")
        Insurance insurance;

        @Unwrapped(onEmpty = Unwrapped.OnEmpty.USE_NULL)
        Insurance withoutPrefix;

        @Unwrapped(onEmpty = Unwrapped.OnEmpty.USE_NULL, prefix = "home_")
        Address home;

        List<Visit> visits;
    }
}
