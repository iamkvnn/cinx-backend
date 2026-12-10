package com.cinx.learning.lab.api.dto.request;

import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabMode;

/** Starts an empty draft. CODE (the default): FUNCTION mode when the mode is left out. PROJECT: {@code stackId} names the stack whose template seeds it. ENVIRONMENT: {@code imageId} names the base image. */
public record CreateLabRequest(LabMode mode, LabKind kind, String stackId, String imageId) {
    public CreateLabRequest(LabMode mode, LabKind kind, String stackId) {
        this(mode, kind, stackId, null);
    }

    public CreateLabRequest(LabMode mode) {
        this(mode, null, null, null);
    }
}
