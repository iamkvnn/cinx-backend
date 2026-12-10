package com.cinx.learning.lab.api.dto.response;

import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabKind;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * The released PROJECT lab for a learner (the web's {@code LabProjectView}): no HIDDEN_TEST file and no solution, and hidden
 * tests appear only as {@code hiddenTestCount}. An EDITABLE file's {@code content} is its starter.
 */
public record LabProjectViewResponse(
        String lessonId,
        String releaseId,
        LabKind kind,
        String statement,
        Stack stack,
        int estimatedMinutes,
        BigDecimal passScore,
        int timeLimitSec,
        int memoryLimitMb,
        List<File> files,
        List<TestRef> visibleTests,
        int hiddenTestCount,
        List<String> hints,
        Integer maxSubmissions,
        long submissionsUsed,
        BigDecimal bestScore,
        boolean passed,
        Map<String, String> workspace,
        Long runsLeftThisMonth,
        OwnFiles ownFiles,
        boolean tutorEnabled) implements LabLearnerPayload {

    @Schema(name = "LabProjectStack")
    public record Stack(String id, String label, String testFramework, String preview, List<String> libraries) {
    }

    @Schema(name = "LabProjectFile")
    public record File(String path, LabFileRole role, String content) {
    }

    @Schema(name = "LabProjectTestRef")
    public record TestRef(String id, String file, String name) {
    }

    @Schema(name = "LabProjectOwnFiles")
    public record OwnFiles(int maxCount, int maxTotalKb) {
    }
}
