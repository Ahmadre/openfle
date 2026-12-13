/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.FieldContext;
import com.ahmadre.openfle.core.FieldEncryptor;
import com.ahmadre.openfle.core.format.Envelope;
import com.ahmadre.openfle.core.format.MalformedEnvelopeException;
import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.core.key.InMemoryDataKeyStore;
import com.ahmadre.openfle.core.key.LocalKeyEncryptor;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.bson.Document;
import org.bson.types.Binary;
import org.junit.jupiter.api.Test;
import org.springframework.data.mapping.model.PropertyValueProvider;
import org.springframework.data.mongodb.core.convert.MappingMongoConverter;
import org.springframework.data.mongodb.core.convert.MongoConversionContext;
import org.springframework.data.mongodb.core.convert.MongoConversionContext.OperatorContext;
import org.springframework.data.mongodb.core.convert.NoOpDbRefResolver;
import org.springframework.data.mongodb.core.mapping.MongoMappingContext;
import org.springframework.data.mongodb.core.mapping.MongoPersistentProperty;
import org.springframework.data.mongodb.core.query.Update;

class EncryptedFieldConverterTest {

    private static final FieldContext SECRET = FieldContext.of("account.secret");
    private static final MappingMongoConverter MONGO =
            new MappingMongoConverter(NoOpDbRefResolver.INSTANCE, new MongoMappingContext());

    private final FieldEncryptor encryptor = new FieldEncryptor(new DataKeys(new InMemoryDataKeyStore(),
            new LocalKeyEncryptor(Map.of("m", new byte[32]), "m"), Duration.ofMinutes(5), Clock.systemUTC()));

    @Test
    void write_inSaveContext_encryptsToSubtype0x80() {
        Object written = converter(String.class).write("value", context(null));

        assertThat(written).isInstanceOfSatisfying(Binary.class, b -> assertThat(b.getType()).isEqualTo((byte) 0x80));
    }

    @Test
    void write_inUpdateContext_passesOnlyTheOperandsOfUnsetThrough() {
        var converter = converter(String.class);
        var update = context(operator("write", true));

        assertThat(converter.write(1, update)).isEqualTo(1);
        assertThat(converter.write(true, update)).isEqualTo(true);
        assertThat(converter.write("text", update)).isInstanceOf(Binary.class);
    }

    @Test
    void write_inUpdateContext_ofAnyOtherNumberOrBoolean_throws_insteadOfStoringItInTheClear() {
        var converter = converter(String.class);
        var update = context(operator("write", true));

        for (Object value : new Object[] {1234, 1L, 0, -1, 1.0, false}) {
            assertThatThrownBy(() -> converter.write(value, update))
                    .isInstanceOf(IllegalArgumentException.class)
                    .hasMessageContaining("account.secret")
                    .hasMessageNotContaining("1234");
        }
    }

    @Test
    void write_inSaveContext_ofNumber_throws() {
        assertThatThrownBy(() -> converter(String.class).write(42, context(null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("account.secret");
    }

    @Test
    void write_ofCharArray_throws_namingFieldAndType() {
        assertThatThrownBy(() -> converter(String.class).write("s3cret".toCharArray(), context(null)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("account.secret")
                .hasMessageContaining("char[]")
                .hasMessageNotContaining("s3cret");
    }

    @Test
    void write_ofStringIntoByteArrayField_throws() {
        assertThatThrownBy(() -> converter(byte[].class).write("text", context(operator("$set", true))))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void write_inQueryContext_passesExistsAndTypeThrough_andRejectsEverythingElse() {
        var converter = converter(String.class);

        assertThat(converter.write(true, context(operator("$exists", false)))).isEqualTo(true);
        assertThat(converter.write("binData", context(operator("$type", false)))).isEqualTo("binData");
        for (String op : List.of("$eq", "$ne", "$in", "$gt", "$regex")) {
            assertThatThrownBy(() -> converter.write("x", context(operator(op, false))))
                    .isInstanceOf(EncryptedFieldNotQueryableException.class)
                    .hasMessageContaining("account.secret")
                    .hasMessageContaining(op);
        }
    }

    @Test
    void read_ofStringValueIntoByteArrayField_throws() {
        var stored = new Binary(Envelope.BSON_SUBTYPE, encryptor.encrypt("text", SECRET));

        assertThatThrownBy(() -> converter(byte[].class).read(stored, context(null)))
                .isInstanceOf(MalformedEnvelopeException.class);
    }

    @Test
    void read_ofOtherBsonType_throwsMalformed() {
        assertThatThrownBy(() -> converter(String.class).read(42, context(null)))
                .isInstanceOf(MalformedEnvelopeException.class)
                .hasMessageContaining("account.secret");
    }

    @Test
    void read_ofLegacyReaderReturningWrongType_throws() {
        var reader = new com.ahmadre.openfle.core.LegacyValueReader() {
            @Override
            public boolean supports(Object stored, FieldContext context) {
                return true;
            }

            @Override
            public Object read(Object stored, FieldContext context) {
                return 7;
            }
        };
        var converter = new EncryptedFieldConverter(encryptor, SECRET, String.class, PlaintextRead.ACCEPT, List.of(reader));

        assertThatThrownBy(() -> converter.read("old", context(null))).isInstanceOf(MalformedEnvelopeException.class);
    }

    @Test
    void constructor_withUnsupportedType_throws() {
        assertThatThrownBy(() -> converter(Integer.class))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("account.secret");
    }

    @Test
    void updateUnset_passesANumberAsOperand() {
        Object operand = new Update().unset("secret").getUpdateObject().get("$unset", Document.class).get("secret");

        assertThat(operand).isInstanceOf(Number.class);
    }

    private EncryptedFieldConverter converter(Class<?> type) {
        return new EncryptedFieldConverter(encryptor, SECRET, type, PlaintextRead.REJECT, List.of());
    }

    private static MongoConversionContext context(OperatorContext operator) {
        return new MongoConversionContext(new PropertyValueProvider<MongoPersistentProperty>() {
            @Override
            public <T> T getPropertyValue(MongoPersistentProperty property) {
                return null;
            }
        }, null, MONGO, operator);
    }

    private static OperatorContext operator(String name, boolean write) {
        return new OperatorContext() {
            @Override
            public String operator() {
                return name;
            }

            @Override
            public String path() {
                return "secret";
            }

            @Override
            public boolean isWriteOperation() {
                return write;
            }
        };
    }
}
