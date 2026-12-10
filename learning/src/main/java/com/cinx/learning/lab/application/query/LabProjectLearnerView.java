package com.cinx.learning.lab.application.query;

import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabKind;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/**
 * The released PROJECT as a learner sees it: no HIDDEN_TEST file, no solution, and hidden tests only counted. An EDITABLE
 * file's {@code content} is its starter.
 */
public record LabProjectLearnerView(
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
        boolean tutorEnabled) {

    public record Stack(String id, String label, String testFramework, String preview, List<String> libraries) {
    }

    public record File(String path, LabFileRole role, String content) {
    }

    public record TestRef(String id, String file, String name) {
    }

    public record OwnFiles(int maxCount, int maxTotalKb) {
    }
}
