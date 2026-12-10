package com.cinx.learning.lab.api.kind;

import com.cinx.learning.lab.api.dto.request.SaveLabDraftRequest;
import com.cinx.learning.lab.domain.LabKind;
import com.fasterxml.jackson.databind.JsonNode;

import java.util.Set;

final class CodeLabPackage implements LabKindPackage {
    private static final Set<String> FIELDS = Set.of("mode", "signature", "timeLimitMs", "memoryLimitMb", "comparator",
            "referenceRuntimeId", "languages", "cases");

    @Override
    public LabKind kind() {
        return LabKind.CODE;
    }

    @Override
    public Set<String> fields() {
        return FIELDS;
    }

    @Override
    public int templateCount(SaveLabDraftRequest draft, JsonNode templateMeta) {
        return draft.cases() == null ? 0 : draft.cases().size();
    }
}
