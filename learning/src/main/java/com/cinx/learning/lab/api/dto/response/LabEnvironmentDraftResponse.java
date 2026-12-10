package com.cinx.learning.lab.api.dto.response;

import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabMachineProfile;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.util.List;

/** The instructor's ENVIRONMENT draft (the web's {@code LabEnvironmentDraft}), scripts included. */
public record LabEnvironmentDraftResponse(
        LabKind kind,
        String imageId,
        String statement,
        String setupScript,
        LabMachineProfile profile,
        LabRecipeResponse recipe,
        List<Step> steps,
        int estimatedMinutes,
        int sessionMinutes,
        List<PreviewPort> previewPorts,
        String workDir,
        BigDecimal passScore,
        Integer maxSubmissions,
        String draftHash,
        boolean tutorEnabled) {

    @Schema(name = "LabEnvironmentDraftPreviewPort")
    public record PreviewPort(int port, String label) {
    }

    @Schema(name = "LabEnvironmentDraftStep")
    public record Step(String id, String title, String body, String checkScript, String solveScript, List<String> hints) {
    }
}
