/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.sample;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/** Stores customers whose e-mail address is encrypted. */
@SpringBootApplication
public class SampleApplication {

    /** @param args command line arguments */
    public static void main(String[] args) {
        SpringApplication.run(SampleApplication.class, args);
    }
}
