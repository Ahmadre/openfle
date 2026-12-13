/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import com.ahmadre.openfle.openbao.OpenBaoClient;
import java.util.Objects;
import org.springframework.boot.health.contributor.AbstractHealthIndicator;
import org.springframework.boot.health.contributor.Health;

/**
 * Reports whether OpenBao is reachable, initialized and unsealed, with its address, version and the master key id.
 * Down when it is sealed or cannot be reached: then no data key can be unwrapped that is not in memory already.
 */
public class OpenBaoHealthIndicator extends AbstractHealthIndicator {

    private final OpenBaoClient client;
    private final String masterKeyId;

    /**
     * @param client the OpenBao client
     * @param masterKeyId the id of the OpenBao master key, for the details
     */
    public OpenBaoHealthIndicator(OpenBaoClient client, String masterKeyId) {
        super("OpenBao health check failed");
        this.client = Objects.requireNonNull(client, "client");
        this.masterKeyId = Objects.requireNonNull(masterKeyId, "masterKeyId");
    }

    @Override
    protected void doHealthCheck(Health.Builder builder) {
        builder.withDetail("address", client.address()).withDetail("masterKey", masterKeyId);
        OpenBaoClient.Health health = client.health();
        (health.initialized() && !health.sealed() ? builder.up() : builder.down())
                .withDetail("initialized", health.initialized())
                .withDetail("sealed", health.sealed())
                .withDetail("version", String.valueOf(health.version()));
    }
}
