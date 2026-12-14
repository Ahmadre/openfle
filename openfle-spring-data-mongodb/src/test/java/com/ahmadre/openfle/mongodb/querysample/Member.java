/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb.querysample;

import com.ahmadre.openfle.mongodb.EncryptedField;
import java.util.List;
import java.util.Map;
import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.mapping.Document;

/** A document with queryable fields at the top level, in a nested object, in a list and in a map. */
@Document("members")
public class Member {

    @Id
    public String id;

    public String tenant;

    public long seq;

    @EncryptedField(value = "member.email", queryable = true)
    public String email;

    @EncryptedField(value = "member.status", queryable = true)
    public String status;

    @EncryptedField("member.note")
    public String note;

    @EncryptedField(value = "member.badge", queryable = true)
    public byte[] badge;

    public Address address;

    public List<Contact> contacts;

    public Map<String, Contact> byKind;

    public Member() {
    }

    public Member(String id, String tenant, long seq, String email, String status) {
        this.id = id;
        this.tenant = tenant;
        this.seq = seq;
        this.email = email;
        this.status = status;
        this.note = "note of " + id;
    }

    /** A nested object with a queryable field. */
    public static class Address {

        @EncryptedField(value = "address.zip", queryable = true)
        public String zip;

        public Address() {
        }

        public Address(String zip) {
            this.zip = zip;
        }
    }

    /** A list element with a plain and a queryable field. */
    public static class Contact {

        public String kind;

        @EncryptedField(value = "contact.phone", queryable = true)
        public String phone;

        public Contact() {
        }

        public Contact(String kind, String phone) {
            this.kind = kind;
            this.phone = phone;
        }
    }
}
