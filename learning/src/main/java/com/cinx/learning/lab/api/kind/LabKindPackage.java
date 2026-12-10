package com.cinx.learning.lab.api.kind;

import com.cinx.learning.lab.api.dto.request.SaveLabDraftRequest;
import com.cinx.learning.lab.domain.LabKind;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Set;

/**
 * What the lab package (YAML export and import) and the template gallery do differently for one {@link LabKind}. Stateless:
 * {@link LabKindPackages} looks it up, so the codec needs no service.
 */
public interface LabKindPackage {
    LabKind kind();

    /** The draft fields of this kind that a package carries, besides the ones every kind has. */
    Set<String> fields();

    /** Drops from an export's {@code lab} block what the import rebuilds on its own. */
    default void tidyExport(ObjectNode lab) {
    }

    /** What the gallery counts of a template: tasks, tests or cases. */
    int templateCount(SaveLabDraftRequest draft, JsonNode templateMeta);
}
