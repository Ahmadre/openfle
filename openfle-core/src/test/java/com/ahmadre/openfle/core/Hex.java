/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.core;

import java.util.HexFormat;

/** Hex helpers for tests. */
public final class Hex {

    private Hex() {
    }

    public static byte[] decode(String hex) {
        return HexFormat.of().parseHex(hex);
    }

    public static String encode(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }
}
