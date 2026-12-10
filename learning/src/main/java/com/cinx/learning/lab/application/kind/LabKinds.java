package com.cinx.learning.lab.application.kind;

import com.cinx.learning.lab.domain.LabKind;

import java.util.EnumMap;
import java.util.Map;

/**
 * The {@link LabKindRules} of each kind. The rules are stateless, so this is a static lookup that the static
 * {@code LabBundle.of} and {@code LabContentHash.of} can use; a kind without rules fails at class load.
 */
public final class LabKinds {
    private static final Map<LabKind, LabKindRules> BY_KIND = index(new CodeLabRules(), new ProjectLabRules(), new EnvironmentLabRules());

    private LabKinds() {
    }

    /** An old row has no kind: it gets the rules of CODE, which every kind-less branch used to fall into. */
    public static LabKindRules of(LabKind kind) {
        return BY_KIND.get(kind == null ? LabKind.CODE : kind);
    }

    private static Map<LabKind, LabKindRules> index(LabKindRules... rules) {
        Map<LabKind, LabKindRules> byKind = new EnumMap<>(LabKind.class);
        for (LabKindRules r : rules) {
            byKind.put(r.kind(), r);
        }
        for (LabKind kind : LabKind.values()) {
            if (!byKind.containsKey(kind)) {
                throw new IllegalStateException("No LabKindRules for lab kind " + kind);
            }
        }
        return byKind;
    }
}
