/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class BuildSmokeTest {

    @Test
    void build_runsOnTheJvm_withRelease17() {
        assertThat(Runtime.version().feature()).isGreaterThanOrEqualTo(17);
    }
}
