package com.cinx.learning.lab.api.kind;

import com.cinx.learning.lab.domain.LabKind;

import java.util.EnumMap;
import java.util.Map;

/** The {@link LabKindPackage} of each kind; a kind without one fails at class load. */
public final class LabKindPackages {
    private static final Map<LabKind, LabKindPackage> BY_KIND = index(new CodeLabPackage(), new ProjectLabPackage(), new EnvironmentLabPackage());

    private LabKindPackages() {
    }

    /** A package or payload with no kind is a CODE one. */
    public static LabKindPackage of(LabKind kind) {
        return BY_KIND.get(kind == null ? LabKind.CODE : kind);
    }

    private static Map<LabKind, LabKindPackage> index(LabKindPackage... packages) {
        Map<LabKind, LabKindPackage> byKind = new EnumMap<>(LabKind.class);
        for (LabKindPackage p : packages) {
            byKind.put(p.kind(), p);
        }
        for (LabKind kind : LabKind.values()) {
            if (!byKind.containsKey(kind)) {
                throw new IllegalStateException("No LabKindPackage for lab kind " + kind);
            }
        }
        return byKind;
    }
}
