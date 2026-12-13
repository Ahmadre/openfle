/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb.sample;

import com.ahmadre.openfle.mongodb.EncryptedField;

/** List element with an encrypted field in a key scope of its own. */
public class Device {

    private String name;

    @EncryptedField(value = "device.token", key = "devices")
    private String token;

    public Device() {
    }

    public Device(String name, String token) {
        this.name = name;
        this.token = token;
    }

    public String getName() {
        return name;
    }

    public void setName(String name) {
        this.name = name;
    }

    public String getToken() {
        return token;
    }

    public void setToken(String token) {
        this.token = token;
    }
}
