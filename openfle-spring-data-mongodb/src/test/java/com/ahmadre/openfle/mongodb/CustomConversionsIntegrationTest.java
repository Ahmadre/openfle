/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static com.mongodb.client.model.Filters.eq;
import static org.assertj.core.api.Assertions.assertThat;

import com.ahmadre.openfle.mongodb.support.MongoIntegrationTest;
import com.ahmadre.openfle.mongodb.support.OpenFleTestApplication;
import java.util.List;
import org.bson.Document;
import org.bson.types.Binary;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.core.convert.converter.Converter;
import org.springframework.data.annotation.Id;
import org.springframework.data.convert.ReadingConverter;
import org.springframework.data.convert.WritingConverter;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.convert.MongoCustomConversions;

/** The application brings its own MongoCustomConversions; both its converter and the field encryption work. */
@SpringBootTest(classes = {OpenFleTestApplication.class, CustomConversionsIntegrationTest.OwnConversions.class})
class CustomConversionsIntegrationTest extends MongoIntegrationTest {

    @Autowired
    MongoTemplate template;

    @Test
    void ownConverterAndFieldEncryption_bothWork() {
        template.save(new Tagged("t1", new Tag("blue"), "hidden"));

        Document raw = template.getDb().getCollection("tagged").find(eq("_id", "t1")).first();
        assertThat(raw.get("tag")).isEqualTo("tag:blue");
        assertThat(raw.get("secret", Binary.class).getType()).isEqualTo((byte) 0x80);
        Tagged read = template.findById("t1", Tagged.class);
        assertThat(read.tag()).isEqualTo(new Tag("blue"));
        assertThat(read.secret()).isEqualTo("hidden");
    }

    record Tag(String value) {
    }

    @org.springframework.data.mongodb.core.mapping.Document("tagged")
    record Tagged(@Id String id, Tag tag, @EncryptedField("tagged.secret") String secret) {
    }

    @WritingConverter
    static final class TagWriter implements Converter<Tag, String> {
        @Override
        public String convert(Tag source) {
            return "tag:" + source.value();
        }
    }

    @ReadingConverter
    static final class TagReader implements Converter<String, Tag> {
        @Override
        public Tag convert(String source) {
            return new Tag(source.substring("tag:".length()));
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class OwnConversions {

        @Bean
        MongoCustomConversions mongoCustomConversions() {
            return new MongoCustomConversions(List.of(new TagWriter(), new TagReader()));
        }
    }
}
