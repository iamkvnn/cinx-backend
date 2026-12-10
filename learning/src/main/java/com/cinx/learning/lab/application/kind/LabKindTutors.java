package com.cinx.learning.lab.application.kind;

import com.cinx.learning.lab.domain.LabKind;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** The {@link LabKindTutor} of each kind; the application fails to start when a kind has none. */
@Component
public class LabKindTutors {
    private final Map<LabKind, LabKindTutor> byKind = new EnumMap<>(LabKind.class);

    public LabKindTutors(List<LabKindTutor> tutors) {
        tutors.forEach(t -> byKind.put(t.kind(), t));
        for (LabKind kind : LabKind.values()) {
            if (!byKind.containsKey(kind)) {
                throw new IllegalStateException("No LabKindTutor for lab kind " + kind);
            }
        }
    }

    /** A lab with no kind is a CODE lab. */
    public LabKindTutor of(LabKind kind) {
        return byKind.get(kind == null ? LabKind.CODE : kind);
    }
}
