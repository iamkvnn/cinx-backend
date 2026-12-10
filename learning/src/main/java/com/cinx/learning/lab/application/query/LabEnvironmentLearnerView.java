package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabPreviewPort;

import java.math.BigDecimal;
import java.util.List;

/**
 * The released ENVIRONMENT lab as a learner sees it (the web's {@code LabEnvironmentView}): the tasks' titles, text and hints,
 * never a check or solve script.
 */
public record LabEnvironmentLearnerView(
        String lessonId,
        String releaseId,
        LabKind kind,
        String statement,
        LabEnvironmentImageView image,
        List<Step> steps,
        int estimatedMinutes,
        int sessionMinutes,
        int idleMinutes,
        List<LabPreviewPort> previewPorts,
        String workDir,
        BigDecimal passScore,
        Integer maxSubmissions,
        long submissionsUsed,
        BigDecimal bestScore,
        boolean passed,
        Long minutesLeftThisMonth,
        LabSessionView session,
        List<Service> services,
        boolean sudo,
        boolean tutorEnabled) {
    // session: the learner's newest session for this lab in any status, so an ended card survives a reload; null before the first

    public record Step(String id, String title, String body, List<String> hints) {
    }

    /** A service the machine runs, for the {@code labctl} hint; {@code sudo}: the learner has root through sudo (a ROOT lab) */
    public record Service(String id, String label) {
    }
}
