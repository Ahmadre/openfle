/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb.sample;

import com.ahmadre.openfle.mongodb.EncryptedField;

/** Embedded type with an encrypted field. */
public class Profile {

    @EncryptedField("profile.note")
    private String note;

    public Profile() {
    }

    public Profile(String note) {
        this.note = note;
    }

    public String getNote() {
        return note;
    }

    public void setNote(String note) {
        this.note = note;
    }
}
