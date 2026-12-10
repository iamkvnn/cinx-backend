package com.cinx.learning.lab.api.dto.response;

import com.cinx.learning.lab.domain.LabKind;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.util.List;

/**
 * The released ENVIRONMENT lab for a learner (the web's {@code LabEnvironmentView}): the tasks' titles, text and hints, never a
 * check or solve script. {@code session} is the learner's live or queued machine for this lab.
 */
public record LabEnvironmentViewResponse(
        String lessonId,
        String releaseId,
        LabKind kind,
        String statement,
        LabEnvironmentImageResponse image,
        List<Step> steps,
        int estimatedMinutes,
        int sessionMinutes,
        int idleMinutes,
        List<PreviewPort> previewPorts,
        String workDir,
        BigDecimal passScore,
        Integer maxSubmissions,
        long submissionsUsed,
        BigDecimal bestScore,
        boolean passed,
        Long minutesLeftThisMonth,
        LabSessionResponse session,
        List<Service> services,
        boolean sudo,
        boolean tutorEnabled) implements LabLearnerPayload {

    @Schema(name = "LabEnvironmentViewPreviewPort")
    public record PreviewPort(int port, String label) {
    }

    @Schema(name = "LabEnvironmentViewStep")
    public record Step(String id, String title, String body, List<String> hints) {
    }

    /** A service the machine runs, for the {@code labctl} hint; {@code sudo}: the learner has root through sudo (a ROOT lab). */
    @Schema(name = "LabEnvironmentViewService")
    public record Service(String id, String label) {
    }
}
