/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.openbao;

import java.io.IOException;
import java.io.InputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.regex.Pattern;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManagerFactory;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Talks to OpenBao over its HTTP API, signs in when needed and signs in again when a token runs out or is refused.
 * Thread-safe.
 *
 * <p>OpenBao is reached over HTTPS; plain HTTP is accepted only for {@code localhost}, {@code 127.0.0.1} and
 * {@code ::1}. With {@link Builder#caCertificate(Path)} only that CA is trusted, otherwise the JDK's trusted CAs.
 */
public final class OpenBaoClient {

    /**
     * The state OpenBao reports about itself.
     *
     * @param initialized whether OpenBao is initialized
     * @param sealed whether it is sealed
     * @param version its version
     */
    public record Health(boolean initialized, boolean sealed, String version) {
    }

    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]", "::1");
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9][A-Za-z0-9_.-]*");
    private static final Pattern NAME_WITH_SLASHES = Pattern.compile(
            "[A-Za-z0-9][A-Za-z0-9_.-]*(/[A-Za-z0-9][A-Za-z0-9_.-]*)*");
    private static final Pattern LONG_WORD = Pattern.compile("[A-Za-z0-9+/=_.:-]{24,}");
    private static final int MAX_DETAIL = 300;

    private final String base;
    private final OpenBaoAuth auth;
    private final Duration timeout;
    private final Clock clock;
    private final HttpClient http;
    private final JsonMapper json = JsonMapper.builder().build();

    private String token;
    private Instant tokenExpiresAt;

    private OpenBaoClient(Builder builder) {
        this.base = builder.address.toString().replaceAll("/+$", "");
        this.auth = builder.auth;
        this.timeout = builder.timeout;
        this.clock = builder.clock;
        HttpClient.Builder http = HttpClient.newBuilder()
                .connectTimeout(timeout)
                .followRedirects(HttpClient.Redirect.NEVER);
        if (builder.caCertificate != null) {
            http.sslContext(trusting(builder.caCertificate));
        }
        this.http = http.build();
    }

    /**
     * Starts a client.
     *
     * @param address where OpenBao listens, for example {@code https://openbao.internal:8200}
     * @return the builder
     */
    public static Builder builder(URI address) {
        return new Builder(address);
    }

    /** @return the address of OpenBao */
    public String address() {
        return base;
    }

    /**
     * Asks OpenBao how it is, without signing in.
     *
     * @return the state
     * @throws OpenBaoException if OpenBao cannot be reached
     */
    public Health health() {
        String path = "sys/health?standbyok=true&perfstandbyok=true&sealedcode=200&uninitcode=200";
        Answer answer = send("GET", path, null, null);
        if (answer.status() != 200) {
            throw failure("sys/health", answer);
        }
        JsonNode body = parse("sys/health", answer);
        return new Health(body.path("initialized").asBoolean(false), body.path("sealed").asBoolean(true),
                text(body.path("version")));
    }

    /**
     * Sends a POST request after signing in.
     *
     * @param path the path below {@code /v1/}
     * @param body the JSON body
     * @return the answer
     */
    JsonNode post(String path, Map<String, ?> body) {
        return authenticated("POST", path, json.writeValueAsString(body));
    }

    /**
     * Sends a GET request after signing in.
     *
     * @param path the path below {@code /v1/}
     * @return the answer
     */
    JsonNode get(String path) {
        return authenticated("GET", path, null);
    }

    private JsonNode authenticated(String method, String path, String body) {
        String used = token();
        Answer answer = send(method, path, body, used);
        if (answer.status() == 403) {
            forget(used);
            answer = send(method, path, body, token());
        }
        if (answer.status() / 100 != 2) {
            throw failure(path, answer);
        }
        return parse(path, answer);
    }

    private synchronized String token() {
        if (token != null && (tokenExpiresAt == null || clock.instant().isBefore(tokenExpiresAt))) {
            return token;
        }
        if (auth instanceof OpenBaoAuth.Token t) {
            token = read(t.file());
            tokenExpiresAt = null;
        } else if (auth instanceof OpenBaoAuth.AppRole a) {
            login(a.mount(), Map.of("role_id", a.roleId(), "secret_id", read(a.secretIdFile())));
        } else if (auth instanceof OpenBaoAuth.Kubernetes k) {
            login(k.mount(), Map.of("role", k.role(), "jwt", read(k.jwtFile())));
        }
        return token;
    }

    private synchronized void forget(String used) {
        if (used.equals(token)) {
            token = null;
        }
    }

    private void login(String mount, Map<String, String> credentials) {
        String path = "auth/" + mount + "/login";
        Answer answer = send("POST", path, json.writeValueAsString(credentials), null);
        if (answer.status() / 100 != 2) {
            throw failure(path, answer);
        }
        JsonNode auth = parse(path, answer).path("auth");
        String issued = text(auth.path("client_token"));
        if (issued == null || issued.isEmpty()) {
            throw new OpenBaoException("OpenBao at " + base + " gave no token for " + path, answer.status());
        }
        long lease = auth.path("lease_duration").asLong(0);
        token = issued;
        // Sign in again after three quarters of the lease, before the token runs out.
        tokenExpiresAt = lease > 0 ? clock.instant().plusMillis(lease * 750) : null;
    }

    private Answer send(String method, String path, String body, String withToken) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(base + "/v1/" + path))
                .timeout(timeout)
                .header("Accept", "application/json");
        if (withToken != null) {
            request.header("X-Vault-Token", withToken);
        }
        if (body == null) {
            request.GET();
        } else {
            request.header("Content-Type", "application/json")
                    .method(method, HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
        }
        String shownPath = path.replaceAll("\\?.*$", "");
        try {
            HttpResponse<String> response = http.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Answer(response.statusCode(), response.body());
        } catch (IOException e) {
            throw new OpenBaoException("OpenBao at " + base + " cannot be reached for " + shownPath + ": "
                    + e.getClass().getSimpleName() + describe(e), e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new OpenBaoException("Interrupted while calling OpenBao at " + base + " for " + shownPath, e);
        }
    }

    private JsonNode parse(String path, Answer answer) {
        try {
            return json.readTree(answer.body() == null || answer.body().isEmpty() ? "{}" : answer.body());
        } catch (JacksonException e) {
            throw new OpenBaoException("OpenBao at " + base + " answered " + path + " with something that is not JSON",
                    answer.status());
        }
    }

    private OpenBaoException failure(String path, Answer answer) {
        StringBuilder detail = new StringBuilder();
        try {
            for (JsonNode error : json.readTree(answer.body() == null ? "" : answer.body()).path("errors")) {
                String text = text(error);
                if (text != null) {
                    detail.append(detail.length() == 0 ? "" : "; ").append(text);
                }
            }
        } catch (JacksonException e) {
            detail.setLength(0);
        }
        String shown = LONG_WORD.matcher(detail).replaceAll("[...]");
        if (shown.length() > MAX_DETAIL) {
            shown = shown.substring(0, MAX_DETAIL) + "...";
        }
        return new OpenBaoException("OpenBao at " + base + " answered " + answer.status() + " for " + path
                + (shown.isEmpty() ? "" : ": " + shown), answer.status());
    }

    private static String describe(IOException e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? "" : " (" + LONG_WORD.matcher(message).replaceAll("[...]") + ")";
    }

    private static String text(JsonNode node) {
        return node.isString() ? node.asString() : null;
    }

    private static String read(Path file) {
        String value;
        try {
            value = Files.readString(file, StandardCharsets.UTF_8).strip();
        } catch (IOException e) {
            throw new OpenBaoException("The file " + file + " for signing in to OpenBao cannot be read", e);
        }
        if (value.isEmpty()) {
            throw new OpenBaoException("The file " + file + " for signing in to OpenBao is empty", 0);
        }
        return value;
    }

    private static SSLContext trusting(Path caCertificate) {
        try (InputStream in = Files.newInputStream(caCertificate)) {
            KeyStore trusted = KeyStore.getInstance(KeyStore.getDefaultType());
            trusted.load(null, null);
            int i = 0;
            for (Certificate certificate : CertificateFactory.getInstance("X.509").generateCertificates(in)) {
                trusted.setCertificateEntry("ca-" + i++, certificate);
            }
            if (i == 0) {
                throw new IllegalArgumentException("No certificate in " + caCertificate);
            }
            TrustManagerFactory factory = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            factory.init(trusted);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, factory.getTrustManagers(), null);
            return context;
        } catch (IOException | GeneralSecurityException e) {
            throw new IllegalArgumentException("The CA certificate " + caCertificate + " cannot be read", e);
        }
    }

    /**
     * Checks a mount or key name: letters, digits, {@code _ . -}, and with {@code slashes} also {@code /} between
     * parts; no part may start with a dot.
     *
     * @param value the name
     * @param what what the name is, for the message
     * @param slashes whether {@code /} is allowed
     * @return the name
     */
    static String requireName(String value, String what, boolean slashes) {
        Objects.requireNonNull(value, what);
        if (!(slashes ? NAME_WITH_SLASHES : NAME).matcher(value).matches()) {
            throw new IllegalArgumentException("Not a valid OpenBao " + what + ": " + value);
        }
        return value;
    }

    private record Answer(int status, String body) {
    }

    /** Builds an {@link OpenBaoClient}. */
    public static final class Builder {

        private final URI address;
        private OpenBaoAuth auth;
        private Path caCertificate;
        private Duration timeout = Duration.ofSeconds(5);
        private Clock clock = Clock.systemUTC();

        private Builder(URI address) {
            Objects.requireNonNull(address, "address");
            String scheme = address.getScheme();
            String host = address.getHost();
            if (host == null || scheme == null) {
                throw new IllegalArgumentException("Not a valid OpenBao address: " + address);
            }
            boolean https = scheme.equalsIgnoreCase("https");
            boolean localHttp = scheme.equalsIgnoreCase("http") && LOOPBACK.contains(host.toLowerCase());
            if (!https && !localHttp) {
                throw new IllegalArgumentException("OpenBao must be reached over https (plain http only on localhost): "
                        + address);
            }
            this.address = address;
        }

        /**
         * Sets how to sign in. Required.
         *
         * @param auth the way to sign in
         * @return this builder
         */
        public Builder auth(OpenBaoAuth auth) {
            this.auth = Objects.requireNonNull(auth, "auth");
            return this;
        }

        /**
         * Trusts only the CA certificates in a PEM file.
         *
         * @param caCertificate the PEM file
         * @return this builder
         */
        public Builder caCertificate(Path caCertificate) {
            this.caCertificate = Objects.requireNonNull(caCertificate, "caCertificate");
            return this;
        }

        /**
         * Sets how long to wait for a connection and for each answer; 5 seconds by default.
         *
         * @param timeout the time limit
         * @return this builder
         */
        public Builder timeout(Duration timeout) {
            Objects.requireNonNull(timeout, "timeout");
            if (timeout.isNegative() || timeout.isZero()) {
                throw new IllegalArgumentException("timeout must be positive");
            }
            this.timeout = timeout;
            return this;
        }

        /**
         * Sets the time source used for token lifetimes.
         *
         * @param clock the clock
         * @return this builder
         */
        public Builder clock(Clock clock) {
            this.clock = Objects.requireNonNull(clock, "clock");
            return this;
        }

        /**
         * Builds the client. Does not contact OpenBao.
         *
         * @return the client
         * @throws IllegalStateException if no way to sign in is set
         */
        public OpenBaoClient build() {
            if (auth == null) {
                throw new IllegalStateException("Set how to sign in to OpenBao with auth(...)");
            }
            return new OpenBaoClient(this);
        }
    }
}
