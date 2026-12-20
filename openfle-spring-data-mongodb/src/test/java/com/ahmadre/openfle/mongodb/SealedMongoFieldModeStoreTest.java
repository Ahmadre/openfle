/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static com.mongodb.client.model.Filters.eq;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.FieldContext;
import com.ahmadre.openfle.core.FieldEncryptor;
import com.ahmadre.openfle.core.FieldModes;
import com.ahmadre.openfle.core.key.AlteredFieldModeException;
import com.ahmadre.openfle.core.key.DataKeys;
import com.ahmadre.openfle.core.key.FieldModeStore.FieldState;
import com.ahmadre.openfle.core.key.FieldModeStore.Phase;
import com.ahmadre.openfle.core.key.FieldStateSeal;
import com.ahmadre.openfle.core.key.InMemoryDataKeyStore;
import com.ahmadre.openfle.core.key.LocalKeyEncryptor;
import com.ahmadre.openfle.core.key.UnsealedFieldModeException;
import com.mongodb.client.MongoCollection;
import com.mongodb.client.model.Updates;
import java.time.Clock;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.MongoDatabaseFactory;

/** Runs every test of the store with seals, and checks what the seal refuses. */
class SealedMongoFieldModeStoreTest extends MongoFieldModeStoreTest {

    private static final FieldContext AS_RANDOM = new FieldContext("member.email", "default");
    private static final FieldContext AS_QUERYABLE = new FieldContext("member.email", "default", true);

    private DataKeys keys;

    @Override
    MongoFieldModeStore newStore(MongoDatabaseFactory databaseFactory) {
        keys = new DataKeys(new InMemoryDataKeyStore(), new LocalKeyEncryptor(Map.of("m", new byte[32]), "m"),
                Duration.ofMinutes(5), Clock.systemUTC());
        return new MongoFieldModeStore(databaseFactory, COLLECTION, new FieldStateSeal(keys));
    }

    private MongoCollection<Document> raw() {
        return factory.getMongoDatabase().getCollection(COLLECTION);
    }

    private FieldModes modes() {
        return new FieldModes(store, Duration.ZERO, Clock.systemUTC(), System::nanoTime);
    }

    @Test
    void everyEntry_carriesASealOfTheRegisterScope() {
        store.register("member.email", "default", false, T0);
        store.move("member.email", "default", Phase.RANDOM, Phase.TO_QUERYABLE, T1);
        store.confirm("member.email", "default", UUID.randomUUID(), Set.of("members:email"));

        Document seal = raw().find().first().get("seal", Document.class);
        assertThat(UUID.fromString(seal.getString("key"))).isEqualTo(keys.active(FieldStateSeal.SCOPE).id());
        assertThat(store.find("member.email", "default").orElseThrow().phase()).isEqualTo(Phase.QUERYABLE);
    }

    @Test
    void aChangeThatLeavesTheStateAsItIs_writesNothing() {
        UUID key = UUID.randomUUID();
        store.register("member.email", "default", true, T0);
        assertThat(store.confirm("member.email", "default", key, Set.of("members:email"))).isTrue();
        Document before = raw().find().first();

        assertThat(store.confirm("member.email", "default", key, Set.of("members:email"))).isTrue();
        assertThat(store.move("member.email", "default", Phase.RANDOM, Phase.TO_QUERYABLE, T1)).isFalse();

        assertThat(raw().find().first()).isEqualTo(before);
    }

    @Test
    void anEntryChangedInTheDatabase_isRefused_andAFieldConfiguredRandom_staysRandom() {
        store.register("member.email", "default", false, T0);
        raw().updateOne(eq("_id", "default/member.email"), Updates.set("phase", "TO_QUERYABLE"));

        assertThatThrownBy(() -> store.find("member.email", "default"))
                .isInstanceOf(AlteredFieldModeException.class).hasMessageContaining("member.email");
        assertThatThrownBy(() -> store.move("member.email", "default", Phase.TO_QUERYABLE, Phase.QUERYABLE, T1))
                .isInstanceOf(AlteredFieldModeException.class);
        assertThatThrownBy(() -> store.confirm("member.email", "default", UUID.randomUUID(), Set.of()))
                .isInstanceOf(AlteredFieldModeException.class);
        FieldModes modes = modes();
        assertThat(modes.effective(AS_RANDOM).queryable()).isFalse();
        var encryptor = new FieldEncryptor(keys, modes);
        assertThat(encryptor.encrypt("same@example.org", AS_RANDOM))
                .isNotEqualTo(encryptor.encrypt("same@example.org", AS_RANDOM));
        assertThat(modes.state(AS_QUERYABLE).confirmedKey()).isNull();
        assertThat(modes.confirmSearchable(AS_QUERYABLE, UUID.randomUUID(), T1)).isFalse();
        assertThat(raw().find().first().getString("phase")).isEqualTo("TO_QUERYABLE");
    }

    @Test
    void aSealCopiedFromAnotherField_orBroken_isRefused() {
        store.register("member.email", "default", false, T0);
        store.register("member.phone", "default", false, T0);
        Object phoneSeal = raw().find(eq("_id", "default/member.phone")).first().get("seal");
        raw().updateOne(eq("_id", "default/member.email"), Updates.set("seal", phoneSeal));
        assertThatThrownBy(() -> store.find("member.email", "default")).isInstanceOf(AlteredFieldModeException.class);

        for (Object broken : new Object[] {null, "text", new Document("key", "not-a-uuid"),
                new Document("key", UUID.randomUUID().toString()).append("tag", new byte[40])}) {
            raw().updateOne(eq("_id", "default/member.phone"), Updates.set("seal", broken));
            assertThatThrownBy(() -> store.find("member.phone", "default")).as(String.valueOf(broken))
                    .isInstanceOf(AlteredFieldModeException.class);
        }
        raw().updateOne(eq("_id", "default/member.phone"), Updates.set("phase", "NO_SUCH_PHASE"));
        assertThatThrownBy(() -> store.find("member.phone", "default")).isInstanceOf(AlteredFieldModeException.class);
    }

    @Test
    void anEntryOfAVersionWithoutSeals_isSealedAsItIs_whenItAgreesWithTheConfiguration() {
        var unsealed = new MongoFieldModeStore(factory, COLLECTION);
        unsealed.register("member.email", "default", true, T0);
        unsealed.confirm("member.email", "default", UUID.randomUUID(), Set.of("members:email"));
        FieldState before = unsealed.find("member.email", "default").orElseThrow();
        assertThatThrownBy(() -> store.find("member.email", "default"))
                .isInstanceOf(UnsealedFieldModeException.class);
        assertThat(store.adopt("member.email", "default",
                new FieldState(Phase.RANDOM, T0, false, null, Set.of()))).isFalse();

        assertThat(modes().state(AS_QUERYABLE)).isEqualTo(before);

        assertThat(store.find("member.email", "default")).contains(before);
        assertThat(store.adopt("member.email", "default", before)).isFalse();
    }

    @Test
    void anEntryWithoutSeal_namingSearchableValues_isNotTakenOver_byAnInstanceConfiguredRandom() {
        store.register("member.email", "default", false, T0);
        raw().updateOne(eq("_id", "default/member.email"),
                Updates.combine(Updates.set("phase", "TO_QUERYABLE"), Updates.unset("seal")));

        FieldModes modes = modes();
        assertThat(modes.effective(AS_RANDOM).queryable()).isFalse();
        assertThat(modes.state(AS_RANDOM).phase()).isEqualTo(Phase.RANDOM);
        assertThat(raw().find().first().containsKey("seal")).isFalse();
        assertThatThrownBy(() -> store.find("member.email", "default"))
                .isInstanceOf(UnsealedFieldModeException.class);
    }
}
