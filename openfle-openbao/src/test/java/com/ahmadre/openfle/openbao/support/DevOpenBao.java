/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.openbao.support;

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
import org.testcontainers.utility.DockerImageName;

/**
 * OpenBao in dev mode for the tests: one container for the whole run, unsealed, with Transit mounted at
 * {@code transit}. The root token is a test value and only ever used by this class to set things up.
 */
public final class DevOpenBao {

    /** The image the tests run against. */
    public static final DockerImageName IMAGE = DockerImageName.parse("quay.io/openbao/openbao:2.7.3");

    private static final String ROOT = "root-token-for-tests-only";
    private static final Pattern STRING_FIELD = Pattern.compile("\"%s\"\\s*:\\s*\"([^\"]*)\"");
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static GenericContainer<?> container;

    private DevOpenBao() {
    }

    /** @return the address, plain HTTP on the loopback interface */
    public static synchronized URI address() {
        if (container == null) {
            container = new GenericContainer<>(IMAGE)
                    .withEnv("BAO_DEV_ROOT_TOKEN_ID", ROOT)
                    .withCommand("server", "-dev", "-dev-listen-address=0.0.0.0:8200")
                    .withExposedPorts(8200)
                    .waitingFor(Wait.forHttp("/v1/sys/health").forStatusCode(200));
            container.start();
            root("POST", "sys/mounts/transit", "{\"type\":\"transit\"}");
            root("POST", "sys/auth/approle", "{\"type\":\"approle\"}");
        }
        return URI.create("http://127.0.0.1:" + container.getMappedPort(8200));
    }

    /**
     * Creates a Transit key of type aes256-gcm96 with a random name.
     *
     * @return the key name
     */
    public static String newKey() {
        return newKey("aes256-gcm96");
    }

    /**
     * Creates a Transit key of the given type with a random name.
     *
     * @param type the Transit key type
     * @return the key name
     */
    public static String newKey(String type) {
        String name = "k" + UUID.randomUUID().toString().replace("-", "");
        root("POST", "transit/keys/" + name, "{\"type\":\"" + type + "\"}");
        return name;
    }

    /**
     * Adds a version to a Transit key.
     *
     * @param key the key name
     */
    public static void rotate(String key) {
        root("POST", "transit/keys/" + key + "/rotate", "{}");
    }

    /**
     * Writes a policy and returns a token holding only that policy.
     *
     * @param hcl the policy
     * @return the token
     */
    public static String tokenWithPolicy(String hcl) {
        String policy = policy(hcl);
        return field(root("POST", "auth/token/create", "{\"policies\":[\"" + policy + "\"],\"ttl\":\"1h\"}"),
                "client_token");
    }

    /**
     * Revokes a token.
     *
     * @param token the token
     */
    public static void revoke(String token) {
        root("POST", "auth/token/revoke", "{\"token\":\"" + token + "\"}");
    }

    /**
     * Creates an AppRole holding a policy.
     *
     * @param hcl the policy
     * @param tokenTtl the token lifetime, for example {@code "1h"}
     * @param secretIdUses how often a secret id may be used, 0 for unlimited
     * @return the role id and a fresh secret id
     */
    public static AppRole appRole(String hcl, String tokenTtl, int secretIdUses) {
        String role = "r" + UUID.randomUUID().toString().replace("-", "");
        root("POST", "auth/approle/role/" + role, "{\"token_policies\":[\"" + policy(hcl) + "\"],\"token_ttl\":\""
                + tokenTtl + "\",\"secret_id_num_uses\":" + secretIdUses + "}");
        String roleId = field(root("GET", "auth/approle/role/" + role + "/role-id", null), "role_id");
        String secretId = field(root("POST", "auth/approle/role/" + role + "/secret-id", "{}"), "secret_id");
        return new AppRole(roleId, secretId);
    }

    /**
     * The policy that OpenFLE needs for one key.
     *
     * @param key the key name
     * @return the policy text
     */
    public static String transitPolicy(String key) {
        return "path \"transit/encrypt/" + key + "\" { capabilities = [\"update\"] }\n"
                + "path \"transit/decrypt/" + key + "\" { capabilities = [\"update\"] }\n"
                + "path \"transit/keys/" + key + "\" { capabilities = [\"read\"] }\n";
    }

    /**
     * Writes a value to a fresh file.
     *
     * @param dir the directory
     * @param value the content
     * @return the file
     */
    public static Path file(Path dir, String value) {
        try {
            Path file = Files.createTempFile(dir, "secret", ".txt");
            Files.writeString(file, value + "\n");
            return file;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** A role id and secret id. */
    public record AppRole(String roleId, String secretId) {
    }

    /**
     * Starts a second dev server that listens with TLS under a certificate of its own test CA.
     *
     * @param dir where the CA certificate is written
     * @return the HTTPS address on localhost and the CA certificate
     */
    public static synchronized Tls tls(Path dir) {
        GenericContainer<?> tls = new GenericContainer<>(IMAGE)
                .withEnv("BAO_DEV_ROOT_TOKEN_ID", ROOT)
                .withCommand("server", "-dev", "-dev-tls", "-dev-tls-cert-dir=/tmp",
                        "-dev-listen-address=0.0.0.0:8200")
                .withExposedPorts(8200)
                .waitingFor(Wait.forLogMessage(".*Development mode should NOT be used in production.*", 1));
        tls.start();
        Path ca = dir.resolve("ca.pem");
        tls.copyFileFromContainer("/tmp/vault-ca.pem", ca.toString());
        return new Tls(tls, URI.create("https://localhost:" + tls.getMappedPort(8200)), ca);
    }

    /**
     * A TLS dev server.
     *
     * @param container the container, to stop it
     * @param address the HTTPS address
     * @param caCertificate the CA certificate in PEM
     */
    public record Tls(GenericContainer<?> container, URI address, Path caCertificate) {
    }

    private static String policy(String hcl) {
        String name = "p" + UUID.randomUUID().toString().replace("-", "");
        String escaped = hcl.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", "\\n");
        root("PUT", "sys/policies/acl/" + name, "{\"policy\":\"" + escaped + "\"}");
        return name;
    }

    private static String root(String method, String path, String json) {
        address();
        try {
            HttpRequest.Builder request = HttpRequest.newBuilder(
                            URI.create("http://127.0.0.1:" + container.getMappedPort(8200) + "/v1/" + path))
                    .header("X-Vault-Token", ROOT);
            request = json == null ? request.GET() : request.method(method, HttpRequest.BodyPublishers.ofString(json));
            HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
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

    private static String field(String json, String name) {
        Matcher matcher = Pattern.compile(String.format(STRING_FIELD.pattern(), name)).matcher(json);
        if (!matcher.find()) {
            throw new IllegalStateException("No " + name + " in the answer");
        }
        return matcher.group(1);
    }
}
