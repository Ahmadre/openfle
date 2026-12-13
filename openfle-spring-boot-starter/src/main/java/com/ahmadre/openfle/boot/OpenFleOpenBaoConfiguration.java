/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import com.ahmadre.openfle.core.FieldEncryptionException;
import com.ahmadre.openfle.core.key.KeyEncryptor;
import com.ahmadre.openfle.mongodb.FieldEncryptionConfigurationException;
import com.ahmadre.openfle.openbao.OpenBaoAuth;
import com.ahmadre.openfle.openbao.OpenBaoClient;
import com.ahmadre.openfle.openbao.OpenBaoKeyEncryptor;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.health.autoconfigure.contributor.ConditionalOnEnabledHealthIndicator;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * OpenBao Transit as key service, when {@code openfle.openbao.address} is set and openfle-openbao is on the
 * classpath. With {@code openfle.master-keys} set as well, both are combined so that data keys can move from one to
 * the other. Before the application starts, a data key is wrapped and unwrapped once and the key version is read, so
 * a wrong address, token or policy stops the start instead of the first write.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnClass(name = "com.ahmadre.openfle.openbao.OpenBaoKeyEncryptor")
@ConditionalOnProperty(prefix = "openfle.openbao", name = "address")
class OpenFleOpenBaoConfiguration {

    private static final byte[] CHECK_AAD = "openfle startup check".getBytes(StandardCharsets.UTF_8);

    @Bean
    @ConditionalOnMissingBean
    OpenBaoClient openFleOpenBaoClient(OpenFleProperties properties) {
        OpenFleProperties.OpenBao settings = properties.getOpenbao();
        require(settings.getKey(), "openfle.openbao.key");
        OpenBaoClient.Builder builder;
        try {
            builder = OpenBaoClient.builder(URI.create(settings.getAddress().strip()));
        } catch (IllegalArgumentException e) {
            throw new FieldEncryptionConfigurationException("openfle.openbao.address: " + e.getMessage());
        }
        builder.auth(auth(settings.getAuth())).timeout(settings.getTimeout());
        if (settings.getCaCert() != null) {
            builder.caCertificate(settings.getCaCert());
        }
        return builder.build();
    }

    @Bean
    @ConditionalOnMissingBean(KeyEncryptor.class)
    KeyEncryptor openFleOpenBaoKeyEncryptor(OpenFleProperties properties, OpenBaoClient client) {
        OpenFleProperties.OpenBao settings = properties.getOpenbao();
        OpenBaoKeyEncryptor openBao;
        try {
            openBao = new OpenBaoKeyEncryptor(client, settings.getMount(), settings.getKey());
        } catch (IllegalArgumentException e) {
            throw new FieldEncryptionConfigurationException("openfle.openbao: " + e.getMessage());
        }
        check(openBao, client);
        return properties.keyEncryptorWith(openBao);
    }

    private static void check(OpenBaoKeyEncryptor openBao, OpenBaoClient client) {
        byte[] probe = new byte[32];
        new SecureRandom().nextBytes(probe);
        byte[] back = null;
        try {
            byte[] wrapped = openBao.wrap(probe, CHECK_AAD);
            back = openBao.unwrap(openBao.activeId(), wrapped, CHECK_AAD);
            if (!Arrays.equals(probe, back)) {
                throw new FieldEncryptionException("the key came back different");
            }
            openBao.isCurrent(openBao.activeId(), wrapped);
        } catch (FieldEncryptionException e) {
            throw new FieldEncryptionConfigurationException("OpenBao key " + openBao.activeId() + " at "
                    + client.address() + " cannot be used: " + (e.getMessage() == null ? e.getClass().getSimpleName()
                    : e.getMessage()));
        } finally {
            Arrays.fill(probe, (byte) 0);
            if (back != null) {
                Arrays.fill(back, (byte) 0);
            }
        }
    }

    private static OpenBaoAuth auth(OpenFleProperties.Auth auth) {
        if (auth.getMethod() == null) {
            throw new FieldEncryptionConfigurationException(
                    "openfle.openbao.auth.method is not set (token, approle or kubernetes)");
        }
        try {
            return switch (auth.getMethod()) {
                case TOKEN -> OpenBaoAuth.token(require(auth.getTokenFile(), "openfle.openbao.auth.token-file"));
                case APPROLE -> OpenBaoAuth.appRole(orDefault(auth.getMount(), "approle"),
                        require(auth.getRoleId(), "openfle.openbao.auth.role-id"),
                        require(auth.getSecretIdFile(), "openfle.openbao.auth.secret-id-file"));
                case KUBERNETES -> OpenBaoAuth.kubernetes(orDefault(auth.getMount(), "kubernetes"),
                        require(auth.getRole(), "openfle.openbao.auth.role"),
                        require(auth.getJwtFile(), "openfle.openbao.auth.jwt-file"));
            };
        } catch (IllegalArgumentException e) {
            throw new FieldEncryptionConfigurationException("openfle.openbao.auth: " + e.getMessage());
        }
    }

    private static <T> T require(T value, String property) {
        if (value == null || (value instanceof String text && text.isBlank())) {
            throw new FieldEncryptionConfigurationException(property + " is not set");
        }
        return value;
    }

    private static String orDefault(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    /** The health indicator {@code openfleKms}, only with Spring Boot's health support on the classpath. */
    @Configuration(proxyBeanMethods = false)
    @ConditionalOnClass(name = "org.springframework.boot.health.contributor.AbstractHealthIndicator")
    @ConditionalOnEnabledHealthIndicator("openfleKms")
    static class Health {

        @Bean
        @ConditionalOnMissingBean(name = "openfleKmsHealthIndicator")
        OpenBaoHealthIndicator openfleKmsHealthIndicator(OpenBaoClient client, OpenFleProperties properties) {
            OpenFleProperties.OpenBao settings = properties.getOpenbao();
            return new OpenBaoHealthIndicator(client,
                    OpenBaoKeyEncryptor.ID_PREFIX + settings.getMount() + "/" + settings.getKey());
        }
    }
}
