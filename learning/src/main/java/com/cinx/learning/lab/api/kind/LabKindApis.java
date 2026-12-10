package com.cinx.learning.lab.api.kind;

import com.cinx.learning.lab.domain.LabKind;
import org.springframework.stereotype.Component;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;

/** The {@link LabKindApi} of each kind; the application fails to start when a kind has none. */
@Component
public class LabKindApis {
    private final Map<LabKind, LabKindApi> byKind = new EnumMap<>(LabKind.class);

    public LabKindApis(List<LabKindApi> apis) {
        apis.forEach(api -> byKind.put(api.kind(), api));
        for (LabKind kind : LabKind.values()) {
            if (!byKind.containsKey(kind)) {
                throw new IllegalStateException("No LabKindApi for lab kind " + kind);
            }
        }
    }

    /** A lesson with no lab yet has no kind: it is treated as CODE, whose service answers with its own not-found. */
    public LabKindApi of(LabKind kind) {
        return byKind.get(kind == null ? LabKind.CODE : kind);
    }
}
