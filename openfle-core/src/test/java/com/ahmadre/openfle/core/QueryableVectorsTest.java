/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.ahmadre.openfle.core.format.Envelope;
import com.ahmadre.openfle.core.format.ValueType;
import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.core.key.InMemoryDataKeyStore;
import com.ahmadre.openfle.core.key.LocalKeyEncryptor;
import com.ahmadre.openfle.core.key.StoredDataKey;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Checks the published vectors of algorithm {@code 0x02} in {@code vectors/queryable-1.json}. */
class QueryableVectorsTest {

    private static final Pattern OBJECT = Pattern.compile("\\{[^{}]*}");
    private static final Pattern FIELD = Pattern.compile("\"(\\w+)\"\\s*:\\s*\"([^\"]*)\"");
    private static final byte[] MASTER = new byte[32];

    @Test
    void file_holdsFiveVectors() throws IOException {
        assertThat(vectors()).hasSize(5);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("vectors")
    void encryptAndDecrypt_ofVector_matchFile(String comment, Map<String, String> vector) {
        UUID id = UUID.fromString(vector.get("dataKeyId"));
        String scope = vector.get("keyScope");
        byte[] dataKey = Hex.decode(vector.get("dataKey"));
        byte[] plaintext = Hex.decode(vector.get("plaintext"));
        byte[] value = Hex.decode(vector.get("value"));
        ValueType type = vector.get("type").equals("string") ? ValueType.STRING : ValueType.BYTES;

        var master = new LocalKeyEncryptor(Map.of("m", MASTER), "m");
        var store = new InMemoryDataKeyStore();
        store.insertActive(new StoredDataKey(id, scope, StoredDataKey.State.ACTIVE, "m",
                master.wrap(dataKey, DataKeys.wrapAad(id, scope)), Instant.EPOCH, null));
        var encryptor = new FieldEncryptor(new DataKeys(store, master, Duration.ofMinutes(5), Clock.systemUTC()));
        var ctx = new FieldContext(vector.get("fieldName"), "default", true);
        assertThat(ctx.dataKeyScope()).isEqualTo(scope);
        if (type == ValueType.STRING) {
            String text = new String(plaintext, StandardCharsets.UTF_8);
            assertThat(Hex.encode(encryptor.encrypt(text, ctx))).isEqualTo(vector.get("value"));
            assertThat(encryptor.decryptString(value, ctx)).isEqualTo(text);
        } else {
            assertThat(Hex.encode(encryptor.encrypt(plaintext, ctx))).isEqualTo(vector.get("value"));
            assertThat(encryptor.decryptBytes(value, ctx)).isEqualTo(plaintext);
        }
        assertThat(Hex.encode(Envelope.parse(value).nonce())).isEqualTo(vector.get("nonce"));
    }

    static List<Arguments> vectors() throws IOException {
        String json = Files.readString(vectorFile(), StandardCharsets.UTF_8);
        List<Arguments> result = new ArrayList<>();
        Matcher objects = OBJECT.matcher(json);
        while (objects.find()) {
            Map<String, String> vector = new HashMap<>();
            Matcher fields = FIELD.matcher(objects.group());
            while (fields.find()) {
                vector.put(fields.group(1), fields.group(2));
            }
            result.add(Arguments.of(vector.get("comment"), vector));
        }
        return result;
    }

    private static Path vectorFile() {
        String configured = System.getProperty("openfle.vectors");
        Path folder = configured != null ? Path.of(configured).getParent() : Path.of("..", "vectors");
        return folder.resolve("queryable-1.json");
    }
}
