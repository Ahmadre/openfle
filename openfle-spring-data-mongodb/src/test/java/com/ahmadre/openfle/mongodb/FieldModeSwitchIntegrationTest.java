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
import java.time.Instant;
import org.junit.jupiter.api.Test;

class FieldModeSwitchIntegrationTest {

    private static final String FIELD = "person.email";

    private final QueryableFixture fixture = new QueryableFixture();

    private Phase phase() {
        return fixture.register.find(FIELD, "default").orElseThrow().phase();
    }

    /** N knows the field as queryable and has stored a to d; O has the annotation without queryable. */
    private QueryableFixture.Instance[] searchableField() {
        var n = fixture.new Instance(PersonQueryable.class);
        n.start();
        n.store("people", "a", "ann@example.org");
        n.store("people", "b", "ben@example.org");
        n.store("people", "c", "ann@example.org");
        n.store("people", "d", "dan@example.org");
        n.migrate();
        var o = fixture.new Instance(PersonRandom.class);
        o.start();
        return new QueryableFixture.Instance[] {n, o};
    }

    @Test
    void switchBack_keepsSearchesCompleteAndConvertsAfterTheWait() {
        var instances = searchableField();
        var n = instances[0];
        var o = instances[1];
        assertThat(n.search("people", "ann@example.org")).containsExactly("a", "c");
        Instant begun = fixture.time.clock.instant();

        Instant settled = o.modeSwitch().beginSwitchToRandom(FIELD, "default");

        assertThat(settled).isEqualTo(begun.plus(Duration.ofMinutes(10)));
        assertThat(o.modeSwitch().beginSwitchToRandom(FIELD, "default")).isEqualTo(settled);
        assertThatThrownBy(() -> o.modeSwitch().finishSwitchToRandom(FIELD, "default"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining(settled.toString());

        fixture.time.advance(Duration.ofMinutes(3));
        o.store("people", "e", "eve@example.org");
        assertThat(fixture.algorithms("people")).containsExactly("a=02", "b=02", "c=02", "d=02", "e=02");
        assertThat(n.search("people", "eve@example.org")).containsExactly("e");

        fixture.time.advance(Duration.ofMinutes(2).plusSeconds(1));
        assertThatThrownBy(() -> n.search("people", "eve@example.org"))
                .isInstanceOf(QueryableFieldNotReadyException.class);

        fixture.time.setTo(settled.plusSeconds(1));
        MigrationReport report = o.modeSwitch().finishSwitchToRandom(FIELD, "default");

        assertThat(report.byField().get(FIELD).reencrypted()).isEqualTo(5);
        assertThat(report.byField().get(FIELD).failed()).isZero();
        assertThat(phase()).isEqualTo(Phase.RANDOM);
        assertThat(fixture.algorithms("people")).containsExactly("a=01", "b=01", "c=01", "d=01", "e=01");
        assertThat(o.read("people", "a", FIELD)).isEqualTo("ann@example.org");
    }

    @Test
    void switchBack_onRandomField_isRefused() {
        var o = fixture.new Instance(PersonRandom.class);
        o.start();

        assertThatThrownBy(() -> o.modeSwitch().beginSwitchToRandom(FIELD, "default"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(phase()).isEqualTo(Phase.RANDOM);
    }

    @Test
    void switchBack_onAnUnknownField_registersNothingQueryable() {
        var o = fixture.new Instance(PersonRandom.class);

        assertThatThrownBy(() -> o.modeSwitch().beginSwitchToRandom(FIELD, "default"))
                .isInstanceOf(IllegalStateException.class);
        assertThat(phase()).isEqualTo(Phase.RANDOM);
    }

    @Test
    void switchBack_fromAnInstanceStillConfiguredQueryable_isRefused() {
        var n = searchableField()[0];

        assertThatThrownBy(() -> n.modeSwitch().beginSwitchToRandom(FIELD, "default"))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("queryable");
        assertThat(phase()).isEqualTo(Phase.QUERYABLE);
    }

    @Test
    void instanceStartingWithQueryableAfterSwitchBack_announcesAgain() {
        var o = searchableField()[1];
        Instant settled = o.modeSwitch().beginSwitchToRandom(FIELD, "default");
        fixture.time.setTo(settled.plusSeconds(1));
        o.modeSwitch().finishSwitchToRandom(FIELD, "default");

        var later = fixture.new Instance(PersonQueryable.class);
        later.start();

        assertThat(phase()).isEqualTo(Phase.TO_QUERYABLE);
        assertThatThrownBy(() -> later.search("people", "ann@example.org"))
                .isInstanceOf(QueryableFieldNotReadyException.class);
    }
}
