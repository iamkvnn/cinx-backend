package com.cinx.learning.lab.application.command;

import com.cinx.learning.lab.domain.LabMachineProfile;
import com.cinx.learning.lab.domain.LabPreviewPort;
import com.cinx.learning.lab.domain.LabRecipe;

import java.math.BigDecimal;
import java.util.List;

/**
 * An ENVIRONMENT's whole draft as the Studio holds it; a save replaces the stored draft. A field left null keeps its
 * stored value; a step without an id gets one, and a step keeps the id it is sent with. {@code profile} and {@code recipe}
 * left null keep the stored ones; {@code setupScript} must be blank unless the profile is ROOT.
 */
public record SaveLabEnvironmentCommand(
        String imageId,
        String statement,
        String setupScript,
        Integer estimatedMinutes,
        Integer sessionMinutes,
        List<LabPreviewPort> previewPorts,
        String workDir,
        BigDecimal passScore,
        Integer maxSubmissions,
        List<Step> steps,
        LabMachineProfile profile,
        LabRecipe recipe) {

    public SaveLabEnvironmentCommand {
        steps = steps == null ? List.of() : steps;
    }

    public SaveLabEnvironmentCommand(String imageId, String statement, String setupScript, Integer estimatedMinutes, Integer sessionMinutes,
                                     List<LabPreviewPort> previewPorts, String workDir, BigDecimal passScore, Integer maxSubmissions,
                                     List<Step> steps) {
        this(imageId, statement, setupScript, estimatedMinutes, sessionMinutes, previewPorts, workDir, passScore, maxSubmissions,
                steps, null, null);
    }

    public record Step(String id, String title, String body, String checkScript, String solveScript, List<String> hints) {
        public Step {
            hints = hints == null ? List.of() : hints;
        }
    }
}
