/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.openbao;

import java.nio.file.Path;
import java.util.Objects;

/**
 * How OpenFLE signs in to OpenBao. Every way reads its secret from a file, and reads it again at every sign-in, so
 * that a rotated secret (for example a Kubernetes service account token) is picked up without a restart.
 */
public sealed interface OpenBaoAuth {

    /**
     * Uses a token from a file as it is. When OpenBao refuses it, the file is read once more.
     *
     * @param file the file holding the token
     * @return the way to sign in
     */
    static OpenBaoAuth token(Path file) {
        return new Token(file);
    }

    /**
     * Signs in with an AppRole.
     *
     * @param mount where the AppRole method is mounted, usually {@code approle}
     * @param roleId the role id
     * @param secretIdFile the file holding the secret id
     * @return the way to sign in
     */
    static OpenBaoAuth appRole(String mount, String roleId, Path secretIdFile) {
        return new AppRole(mount, roleId, secretIdFile);
    }

    /**
     * Signs in with the Kubernetes service account token of the pod.
     *
     * @param mount where the Kubernetes method is mounted, usually {@code kubernetes}
     * @param role the OpenBao role bound to the service account
     * @param jwtFile the service account token, usually
     *     {@code /var/run/secrets/kubernetes.io/serviceaccount/token}
     * @return the way to sign in
     */
    static OpenBaoAuth kubernetes(String mount, String role, Path jwtFile) {
        return new Kubernetes(mount, role, jwtFile);
    }

    /**
     * A token read from a file.
     *
     * @param file the file holding the token
     */
    record Token(Path file) implements OpenBaoAuth {

        /** Checks the arguments. */
        public Token {
            Objects.requireNonNull(file, "file");
        }
    }

    /**
     * An AppRole.
     *
     * @param mount where the method is mounted
     * @param roleId the role id
     * @param secretIdFile the file holding the secret id
     */
    record AppRole(String mount, String roleId, Path secretIdFile) implements OpenBaoAuth {

        /** Checks the arguments. */
        public AppRole {
            OpenBaoClient.requireName(mount, "mount", true);
            Objects.requireNonNull(roleId, "roleId");
            Objects.requireNonNull(secretIdFile, "secretIdFile");
        }
    }

    /**
     * The Kubernetes method.
     *
     * @param mount where the method is mounted
     * @param role the OpenBao role
     * @param jwtFile the service account token
     */
    record Kubernetes(String mount, String role, Path jwtFile) implements OpenBaoAuth {

        /** Checks the arguments. */
        public Kubernetes {
            OpenBaoClient.requireName(mount, "mount", true);
            Objects.requireNonNull(role, "role");
            Objects.requireNonNull(jwtFile, "jwtFile");
        }
    }
}
