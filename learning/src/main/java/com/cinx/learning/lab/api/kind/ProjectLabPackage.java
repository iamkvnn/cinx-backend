package com.cinx.learning.lab.api.kind;

import com.cinx.learning.lab.api.dto.request.SaveLabDraftRequest;
import com.cinx.learning.lab.domain.LabKind;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Set;

final class ProjectLabPackage implements LabKindPackage {
    private static final Set<String> FIELDS = Set.of("stackId", "timeLimitSec", "files");

    @Override
    public LabKind kind() {
        return LabKind.PROJECT;
    }

    @Override
    public Set<String> fields() {
        return FIELDS;
    }

    /** The stack's own files come back from the stack's template on every save. */
    @Override
    public void tidyExport(ObjectNode lab) {
        if (lab.get("files") instanceof ArrayNode files) {
            for (int i = files.size() - 1; i >= 0; i--) {
                if ("STACK".equals(files.get(i).path("role").asText())) {
                    files.remove(i);
                }
            }
        }
    }

    @Override
    public int templateCount(SaveLabDraftRequest draft, JsonNode templateMeta) {
        return templateMeta.path("tests").asInt(0);
    }
}
