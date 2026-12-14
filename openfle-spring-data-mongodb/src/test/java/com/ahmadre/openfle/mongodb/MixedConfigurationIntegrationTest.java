/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.ahmadre.openfle.core.QueryableFieldNotReadyException;
import com.ahmadre.openfle.core.key.FieldModeStore.Phase;
import com.ahmadre.openfle.mongodb.QueryableFixture.PersonQueryable;
import com.ahmadre.openfle.mongodb.QueryableFixture.PersonRandom;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

/**
 * Two applications on one collection during the change to a queryable field: O still has the annotation without
 * {@code queryable}, N has it with. Whatever either writes, a search never misses a value.
 */
class MixedConfigurationIntegrationTest {

    private final QueryableFixture fixture = new QueryableFixture();

    @Test
    void mixedConfiguration_neverLeavesAValueTheSearchMisses() {
        var o = fixture.new Instance(PersonRandom.class);
        var n = fixture.new Instance(PersonQueryable.class);
        o.start();
        o.store("people", "a", "ann@example.org");
        o.store("people", "b", "bob@example.org");
        assertThat(phase()).isEqualTo(Phase.RANDOM);
        assertThat(fixture.algorithms("people")).containsExactly("a=01", "b=01");

        n.start();
        n.migrate();
        assertThat(phase()).isEqualTo(Phase.TO_QUERYABLE);
        assertThat(fixture.algorithms("people")).containsExactly("a=02", "b=02");
        assertThatThrownBy(() -> n.search("people", "ann@example.org"))
                .isInstanceOf(QueryableFieldNotReadyException.class);

        fixture.time.advance(Duration.ofMinutes(3));
        o.store("people", "c", "ann@example.org");
        assertThat(fixture.algorithms("people")).containsExactly("a=02", "b=02", "c=01");

        fixture.time.advance(Duration.ofMinutes(2).plusSeconds(1));
        o.store("people", "d", "dan@example.org");
        assertThat(fixture.algorithms("people")).containsExactly("a=02", "b=02", "c=01", "d=02");

        MigrationReport.Counts early = n.migrate();
        assertThat(early.reencrypted()).isEqualTo(1);
        assertThat(phase()).isEqualTo(Phase.TO_QUERYABLE);
        assertThatThrownBy(() -> n.search("people", "ann@example.org"))
                .isInstanceOf(QueryableFieldNotReadyException.class);

        fixture.time.setTo(n.encryptor.modes().settledAt(QueryableFixture.QUERYABLE).plusSeconds(1));
        MigrationReport.Counts settled = n.migrate();
        assertThat(settled.reencrypted() + settled.skipped() + settled.failed()).isZero();
        assertThat(phase()).isEqualTo(Phase.QUERYABLE);
        assertThat(n.search("people", "ann@example.org")).isEqualTo(List.of("a", "c"));
        assertThat(n.search("people", "dan@example.org")).isEqualTo(List.of("d"));

        MigrationReport.Counts follower = o.migrate();
        assertThat(follower.reencrypted()).isZero();
        assertThat(fixture.algorithms("people")).containsExactly("a=02", "b=02", "c=02", "d=02");
        assertThat(n.search("people", "ann@example.org")).isEqualTo(List.of("a", "c"));
    }

    private Phase phase() {
        return fixture.register.find("person.email", "default").orElseThrow().phase();
    }
}
