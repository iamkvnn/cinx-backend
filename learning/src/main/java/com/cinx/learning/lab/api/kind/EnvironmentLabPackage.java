package com.cinx.learning.lab.api.kind;

import com.cinx.learning.lab.api.dto.request.SaveLabDraftRequest;
import com.cinx.learning.lab.domain.LabKind;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Set;

final class EnvironmentLabPackage implements LabKindPackage {
    private static final Set<String> FIELDS = Set.of("imageId", "profile", "setupScript", "sessionMinutes", "workDir", "previewPorts",
            "steps", "recipe");

    @Override
    public LabKind kind() {
        return LabKind.ENVIRONMENT;
    }

    @Override
    public Set<String> fields() {
        return FIELDS;
    }

    @Override
    public void tidyExport(ObjectNode lab) {
        if (lab.has("recipe") && lab.get("recipe").path("app").isNull()) {
            ((ObjectNode) lab.get("recipe")).remove("app");
        }
    }

    @Override
    public int templateCount(SaveLabDraftRequest draft, JsonNode templateMeta) {
        return draft.steps() == null ? 0 : draft.steps().size();
    }
}
