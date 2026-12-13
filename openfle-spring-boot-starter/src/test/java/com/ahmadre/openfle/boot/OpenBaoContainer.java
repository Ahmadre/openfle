/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.boot;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;

/**
 * OpenBao 2.7.3 in dev mode with Transit at {@code transit}. {@link #shared()} serves every test of the run; a test
 * that seals OpenBao starts one of its own with {@link #own()}. The root token is a test value.
 */
final class OpenBaoContainer {

    private static final String ROOT = "root-token-for-tests-only";
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static OpenBaoContainer shared;

    private final GenericContainer<?> container;

    private OpenBaoContainer() {
        container = new GenericContainer<>("quay.io/openbao/openbao:2.7.3")
                .withEnv("BAO_DEV_ROOT_TOKEN_ID", ROOT)
                .withCommand("server", "-dev", "-dev-listen-address=0.0.0.0:8200")
                .withExposedPorts(8200)
                .waitingFor(Wait.forHttp("/v1/sys/health").forStatusCode(200));
        container.start();
        root("POST", "sys/mounts/transit", "{\"type\":\"transit\"}");
    }

    /** @return the container shared by the run */
    static synchronized OpenBaoContainer shared() {
        if (shared == null) {
            shared = new OpenBaoContainer();
        }
        return shared;
    }

    /** @return a container for one test; stop it with {@link #stop()} */
    static OpenBaoContainer own() {
        return new OpenBaoContainer();
    }

    void stop() {
        container.stop();
    }

    String address() {
        return "http://127.0.0.1:" + container.getMappedPort(8200);
    }

    /** @return the name of a new aes256-gcm96 Transit key */
    String newKey() {
        String name = "k" + UUID.randomUUID().toString().replace("-", "");
        root("POST", "transit/keys/" + name, "{\"type\":\"aes256-gcm96\"}");
        return name;
    }

    /** @return a token holding only the policy OpenFLE needs for the key */
    String tokenFor(String key) {
        return tokenWithPolicy(policy(key, true));
    }

    /** @return a token that may encrypt and decrypt with the key, but not read its versions */
    String tokenWithoutKeyRead(String key) {
        return tokenWithPolicy(policy(key, false));
    }

    void seal() {
        root("PUT", "sys/seal", "{}");
    }

    private String tokenWithPolicy(String hcl) {
        String name = "p" + UUID.randomUUID().toString().replace("-", "");
        root("PUT", "sys/policies/acl/" + name, "{\"policy\":\"" + hcl.replace("\"", "\\\"").replace("\n", "\\n")
                + "\"}");
        Matcher matcher = Pattern.compile("\"client_token\"\\s*:\\s*\"([^\"]+)\"")
                .matcher(root("POST", "auth/token/create", "{\"policies\":[\"" + name + "\"],\"ttl\":\"1h\"}"));
        if (!matcher.find()) {
            throw new IllegalStateException("No token in the answer");
        }
        return matcher.group(1);
    }

    private static String policy(String key, boolean readKey) {
        return "path \"transit/encrypt/" + key + "\" { capabilities = [\"update\"] }\n"
                + "path \"transit/decrypt/" + key + "\" { capabilities = [\"update\"] }\n"
                + (readKey ? "path \"transit/keys/" + key + "\" { capabilities = [\"read\"] }\n" : "");
    }

    private String root(String method, String path, String json) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(address() + "/v1/" + path))
                    .header("X-Vault-Token", ROOT)
                    .method(method, HttpRequest.BodyPublishers.ofString(json))
                    .build();
            HttpResponse<String> response = HTTP.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() >= 300) {
                throw new IllegalStateException(path + " answered " + response.statusCode() + ": " + response.body());
            }
            return response.body();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }

    /**
     * Writes a value to a new file.
     *
     * @param dir the directory
     * @param value the content
     * @return the file
     */
    static Path file(Path dir, String value) {
        try {
            Path file = Files.createTempFile(dir, "token", ".txt");
            Files.writeString(file, value + "\n");
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
