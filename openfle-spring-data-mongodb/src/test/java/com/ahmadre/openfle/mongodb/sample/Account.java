/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb.sample;

import com.ahmadre.openfle.mongodb.EncryptedField;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** Test entity with encrypted fields on every level. */
@Document("accounts")
public class Account {

    @Id
    private String id;

    @EncryptedField("account.secret")
    private String secret;

    @EncryptedField("account.blob")
    private byte[] blob;

    private Profile profile;

    private List<Device> devices;

    private BigDecimal balance;

    public Account() {
    }

    public Account(String id, String secret) {
        this.id = id;
        this.secret = secret;
    }

    public Account withBalance(BigDecimal value) {
        this.balance = value;
        return this;
    }

    public Account withBlob(byte[] value) {
        this.blob = value;
        return this;
    }

    public Account withProfile(Profile value) {
        this.profile = value;
        return this;
    }

    public Account withDevices(List<Device> value) {
        this.devices = value;
        return this;
    }

    public String getId() {
        return id;
    }

    public void setId(String id) {
        this.id = id;
    }

    public String getSecret() {
        return secret;
    }

    public void setSecret(String secret) {
        this.secret = secret;
    }

    public byte[] getBlob() {
        return blob;
    }

    public void setBlob(byte[] blob) {
        this.blob = blob;
    }

    public Profile getProfile() {
        return profile;
    }

    public void setProfile(Profile profile) {
        this.profile = profile;
    }

    public List<Device> getDevices() {
        return devices;
    }

    public void setDevices(List<Device> devices) {
        this.devices = devices;
    }

    public BigDecimal getBalance() {
        return balance;
    }

    public void setBalance(BigDecimal balance) {
        this.balance = balance;
    }
}
