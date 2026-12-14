/*
 * Copyright (c) 2026 - Rebar Ahmad
 * SPDX-License-Identifier: MIT
 */
package com.ahmadre.openfle.mongodb;

import com.ahmadre.openfle.core.FieldModes;
import com.ahmadre.openfle.core.key.FieldModeStore.FieldState;
import com.ahmadre.openfle.core.key.FieldModeStore.Phase;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

/**
 * Brings the application's encrypted fields into the register of field modes at startup: registers each field and
 * the place it is stored in, and announces the change to searchable values for a field the application configures
 * queryable. Every instance then writes a field in the mode the register names, whatever its own annotation says.
 * Fields whose annotation differs from the register are reported, so that the configuration can follow.
 */
public final class FieldModeReconciler {

    private static final Log LOG = LogFactory.getLog(FieldModeReconciler.class);

    /**
     * A field whose annotation differs from the register.
     *
     * @param location the field as annotated
     * @param phase where the field stands in the register
     */
    public record Mismatch(EncryptedFieldLocation location, Phase phase) {
    }

    private final FieldModes modes;

    /**
     * @param modes this instance's view of the register of field modes
     */
    public FieldModeReconciler(FieldModes modes) {
        this.modes = Objects.requireNonNull(modes, "modes");
    }

    /**
     * Declares every field with its place ({@code <collection>:<path>}).
     *
     * @param locations the encrypted fields, from {@link EncryptedFieldScanner}
     * @return the fields whose annotation differs from the register
     */
    public List<Mismatch> reconcile(List<EncryptedFieldLocation> locations) {
        List<Mismatch> mismatches = new ArrayList<>();
        for (EncryptedFieldLocation location : locations) {
            FieldState state = modes.declare(location.context(), Set.of(place(location)));
            boolean queryable = location.context().queryable();
            if (queryable != state.deterministic() || queryable && state.phase() == Phase.TO_RANDOM) {
                mismatches.add(new Mismatch(location, state.phase()));
                LOG.warn("OpenFLE: " + location.owner().getName() + "." + location.property() + " is annotated "
                        + (queryable ? "queryable" : "not queryable") + ", but the register has field "
                        + location.context().name() + " in phase " + state.phase() + "; this instance writes it in"
                        + " the mode of the register. Change the annotation to match.");
            }
        }
        return List.copyOf(mismatches);
    }

    static String place(EncryptedFieldLocation location) {
        return location.collection() + ":" + location.path();
    }
}
