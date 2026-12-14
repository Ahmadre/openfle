/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core;

import static org.assertj.core.api.Assertions.assertThat;

import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.core.key.InMemoryDataKeyStore;
import com.ahmadre.openfle.core.key.InMemoryFieldModeStore;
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
import java.util.Set;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

/** Checks the published vectors of format 1 in {@code vectors/format-1.json}. */
class FormatVectorsTest {

    private static final Pattern OBJECT = Pattern.compile("\\{[^{}]*}");
    private static final Pattern FIELD = Pattern.compile("\"(\\w+)\"\\s*:\\s*\"([^\"]*)\"");
    private static final byte[] MASTER = new byte[32];

    @Test
    void file_holdsSixVectors() throws IOException {
        assertThat(vectors()).hasSize(6);
    }

    @ParameterizedTest(name = "{0}")
    @MethodSource("vectors")
    void encryptAndDecrypt_ofVector_matchFile(String comment, Map<String, String> vector) {
        UUID id = UUID.fromString(vector.get("dataKeyId"));
        String scope = vector.get("keyScope");
        byte[] nonce = Hex.decode(vector.get("nonce"));
        byte[] plaintext = Hex.decode(vector.get("plaintext"));
        byte[] value = Hex.decode(vector.get("value"));
        var master = new LocalKeyEncryptor(Map.of("m", MASTER), "m");
        var store = new InMemoryDataKeyStore();
        store.insertActive(new StoredDataKey(id, scope, StoredDataKey.State.ACTIVE, "m",
                master.wrap(Hex.decode(vector.get("dataKey")), DataKeys.wrapAad(id, scope)), Instant.EPOCH, null));
        var encryptor = new FieldEncryptor(new DataKeys(store, master, Duration.ofMinutes(5), Clock.systemUTC()),
                nonce::clone);
        var ctx = new FieldContext(vector.get("fieldName"), scope);

        if (vector.get("type").equals("string")) {
            String text = new String(plaintext, StandardCharsets.UTF_8);
            assertThat(Hex.encode(encryptor.encrypt(text, ctx))).isEqualTo(vector.get("value"));
            assertThat(encryptor.decryptString(value, ctx)).isEqualTo(text);
        } else {
            assertThat(Hex.encode(encryptor.encrypt(plaintext, ctx))).isEqualTo(vector.get("value"));
            assertThat(encryptor.decryptBytes(value, ctx)).isEqualTo(plaintext);
        }
    }

    /**
     * Values written by 1.0 and 1.1 (the vectors of format 1) are read by an encryptor that follows the register of
     * field modes, in a field with random values and in a field that has become queryable.
     */
    @ParameterizedTest(name = "{0}")
    @MethodSource("vectors")
    void valuesWrittenBy110_areReadBy120(String comment, Map<String, String> vector) {
        UUID id = UUID.fromString(vector.get("dataKeyId"));
        String scope = vector.get("keyScope");
        byte[] plaintext = Hex.decode(vector.get("plaintext"));
        byte[] value = Hex.decode(vector.get("value"));
        var master = new LocalKeyEncryptor(Map.of("m", MASTER), "m");
        var store = new InMemoryDataKeyStore();
        store.insertActive(new StoredDataKey(id, scope, StoredDataKey.State.ACTIVE, "m",
                master.wrap(Hex.decode(vector.get("dataKey")), DataKeys.wrapAad(id, scope)), Instant.EPOCH, null));
        var keys = new DataKeys(store, master, Duration.ofMinutes(5), Clock.systemUTC());
        var modes = new FieldModes(new InMemoryFieldModeStore(), Duration.ofMinutes(5), Clock.systemUTC(),
                System::nanoTime);
        var encryptor = new FieldEncryptor(keys, modes);
        var random = new FieldContext(vector.get("fieldName"), scope);
        var queryable = new FieldContext(vector.get("fieldName"), scope, true);
        modes.declare(queryable, Set.of("customers:field"));

        for (FieldContext ctx : List.of(random, queryable)) {
            if (vector.get("type").equals("string")) {
                assertThat(encryptor.decryptString(value, ctx)).isEqualTo(new String(plaintext, StandardCharsets.UTF_8));
            } else {
                assertThat(encryptor.decryptBytes(value, ctx)).isEqualTo(plaintext);
            }
        }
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
        return configured != null ? Path.of(configured) : Path.of("..", "vectors", "format-1.json");
    }
}
