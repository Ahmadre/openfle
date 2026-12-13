/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.openbao;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

/** The client against a small local HTTP server that plays OpenBao. */
class OpenBaoClientTest {

    @TempDir
    Path dir;

    private final List<Map<String, String>> requests = new ArrayList<>();
    private HttpServer server;

    @AfterEach
    void stop() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void plainHttpToAnotherHost_isRefused() {
        Path token = file("t");

        assertThatThrownBy(() -> OpenBaoClient.builder(URI.create("http://bao.example.com:8200"))
                .auth(OpenBaoAuth.token(token)).build())
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("https");
        assertThatThrownBy(() -> OpenBaoClient.builder(URI.create("ftp://127.0.0.1")).auth(OpenBaoAuth.token(token))
                .build())
                .isInstanceOf(IllegalArgumentException.class);
        assertThat(OpenBaoClient.builder(URI.create("https://bao.example.com:8200")).auth(OpenBaoAuth.token(token))
                .build()).isNotNull();
        assertThat(OpenBaoClient.builder(URI.create("http://localhost:8200")).auth(OpenBaoAuth.token(token))
                .build()).isNotNull();
        assertThat(OpenBaoClient.builder(URI.create("http://[::1]:8200")).auth(OpenBaoAuth.token(token))
                .build()).isNotNull();
    }

    @Test
    void builder_withoutAuth_throws() {
        assertThatThrownBy(() -> OpenBaoClient.builder(URI.create("https://bao.example.com")).build())
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void kubernetesLogin_sendsRoleAndTheServiceAccountToken_readFreshForEveryLogin() throws IOException {
        start(0);
        Path jwt = file("first-service-account-token");
        var client = OpenBaoClient.builder(address()).auth(OpenBaoAuth.kubernetes("kubernetes", "hinata", jwt))
                .build();

        assertThat(client.post("transit/encrypt/k", Map.of("plaintext", "AA==")).path("data").path("ciphertext")
                .asString()).isEqualTo("vault:v1:x");
        Files.writeString(jwt, "second-service-account-token\n");
        failNextWith(403);
        client.post("transit/encrypt/k", Map.of("plaintext", "AA=="));

        var logins = requests.stream().filter(r -> r.get("path").equals("/v1/auth/kubernetes/login")).toList();
        assertThat(logins).hasSize(2);
        assertThat(logins.get(0).get("body")).contains("\"role\":\"hinata\"")
                .contains("\"jwt\":\"first-service-account-token\"");
        assertThat(logins.get(1).get("body")).contains("\"jwt\":\"second-service-account-token\"");
        var calls = requests.stream().filter(r -> r.get("path").equals("/v1/transit/encrypt/k")).toList();
        assertThat(calls).hasSize(3);
        assertThat(calls.get(2).get("token")).isEqualTo("token-2");
    }

    @Test
    void errorMessages_dropLongTokenLikeWords() throws IOException {
        start(0);
        errorBody = "{\"errors\":[\"permission denied for s.AbCdEfGhIjKlMnOpQrStUvWxYz0123\"]}";
        failNextWith(400);
        var client = OpenBaoClient.builder(address()).auth(OpenBaoAuth.token(file("token-1"))).build();

        assertThatThrownBy(() -> client.post("transit/encrypt/k", Map.of()))
                .isInstanceOf(OpenBaoException.class)
                .hasMessageContaining("permission denied for")
                .hasMessageNotContaining("AbCdEfGhIjKlMnOpQrStUvWxYz0123");
    }

    private String errorBody = "{\"errors\":[\"permission denied\"]}";
    private int failNext;
    private int loginCount;

    private void failNextWith(int status) {
        failNext = status;
    }

    private void start(int firstFailure) throws IOException {
        failNext = firstFailure;
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        server.createContext("/", exchange -> {
            String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            String path = exchange.getRequestURI().getPath();
            String token = String.valueOf(exchange.getRequestHeaders().getFirst("X-Vault-Token"));
            synchronized (requests) {
                requests.add(Map.of("path", path, "body", body, "token", token));
            }
            String answer;
            int status;
            if (path.endsWith("/login")) {
                loginCount++;
                status = 200;
                answer = "{\"auth\":{\"client_token\":\"token-" + loginCount + "\",\"lease_duration\":3600}}";
            } else if (failNext != 0) {
                status = failNext;
                failNext = 0;
                answer = errorBody;
            } else {
                status = 200;
                answer = "{\"data\":{\"ciphertext\":\"vault:v1:x\"}}";
            }
            byte[] bytes = answer.getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, bytes.length);
            exchange.getResponseBody().write(bytes);
            exchange.close();
        });
        server.start();
    }

    private URI address() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    private Path file(String value) {
        try {
            Path file = Files.createTempFile(dir, "f", ".txt");
            Files.writeString(file, value + "\n");
            return file;
        } catch (IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }
}
