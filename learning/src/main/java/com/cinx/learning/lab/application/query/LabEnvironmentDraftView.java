package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabPreviewPort;
import com.cinx.learning.lab.domain.LabMachineProfile;
import com.cinx.learning.lab.domain.LabRecipe;

import java.math.BigDecimal;
import java.util.List;

/** The instructor's ENVIRONMENT draft, scripts included; never given to a learner. */
public record LabEnvironmentDraftView(
        LabKind kind,
        String imageId,
        String statement,
        String setupScript,
        LabMachineProfile profile,
        LabRecipe recipe,
        List<Step> steps,
        int estimatedMinutes,
        int sessionMinutes,
        List<LabPreviewPort> previewPorts,
        String workDir,
        BigDecimal passScore,
        Integer maxSubmissions,
        String draftHash,
        boolean tutorEnabled) {

    public record Step(String id, String title, String body, String checkScript, String solveScript, List<String> hints) {
    }
}
