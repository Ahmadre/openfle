/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb.sample;

import com.ahmadre.openfle.mongodb.EncryptedField;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;
import org.springframework.data.mongodb.core.mapping.Unwrapped;

/** A document whose encrypted field comes from an unwrapped type, stored as {@code ins_number}. */
@Document("patients")
public class Patient {

    @Id
    private String id;

    @Unwrapped(onEmpty = Unwrapped.OnEmpty.USE_NULL, prefix = "ins_")
    private Insurance insurance;

    public Patient() {
    }

    public Patient(String id, String insuranceNumber) {
        this.id = id;
        this.insurance = new Insurance(insuranceNumber);
    }

    public String getId() {
        return id;
    }

    public Insurance getInsurance() {
        return insurance;
    }

    /** Unwrapped into {@link Patient}. */
    public static class Insurance {

        @EncryptedField("insurance.number")
        private String number;

        public Insurance() {
        }

        public Insurance(String number) {
            this.number = number;
        }

        public String getNumber() {
            return number;
        }
    }
}
