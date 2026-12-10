package com.cinx.learning.lab.application;

import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabProjectFile;
import com.cinx.learning.lab.domain.LabRunOutcome;
import com.cinx.learning.lab.domain.LabRunResult;
import com.cinx.learning.lab.domain.LabTestStatus;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabGradingMode;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** A node-api PROJECT lab with one editable file, a visible and a hidden test file, and what its runs report. */
final class LabProjectFixtures {
    static final String VISIBLE_A = "tests/books.test.js::lists books";
    static final String VISIBLE_B = "tests/books.test.js::finds one";
    static final String HIDDEN = "tests/hidden/secret.test.js::TOP-SECRET hidden name";
    static final String HIDDEN_FILE = "tests/hidden/secret.test.js";
    static final String HIDDEN_MESSAGE = "expected TOP-SECRET-ANSWER";
    static final String SOLUTION = "export function list() {\n  // BEGIN SOLUTION\n  return [1];\n  // END SOLUTION\n}\n";

    private LabProjectFixtures() {
    }

    static LabLesson projectLab(String lessonId, String courseId) {
        LabLesson lab = LabLesson.builder()
                .lessonId(lessonId)
                .courseId(courseId)
                .kind(LabKind.PROJECT)
                .gradingMode(LabGradingMode.TESTS)
                .stackId("node-api")
                .timeLimitMs(120_000)
                .memoryLimitMb(1024)
                .files(new ArrayList<>(List.of(
                        file(0, "package.json", LabFileRole.STACK, "{}", null),
                        file(1, "vitest.config.js", LabFileRole.STACK, "export default {};", null),
                        file(2, "src/books.js", LabFileRole.EDITABLE, SOLUTION, LabStarterOf.of("src/books.js", SOLUTION)),
                        file(3, "src/seed.js", LabFileRole.READ_ONLY, "export const seed = [];", null),
                        file(4, "tests/books.test.js", LabFileRole.VISIBLE_TEST, "visible tests", null),
                        file(5, HIDDEN_FILE, LabFileRole.HIDDEN_TEST, "TOP-SECRET hidden test source", null))))
                .build();
        lab.setDraftHash(LabContentHash.of(lab));
        return lab;
    }

    private static LabProjectFile file(int position, String path, LabFileRole role, String content, String starter) {
        return LabProjectFile.builder().id("f" + position).path(path).role(role).solutionContent(content).starterContent(starter).position(position).build();
    }

    static LabRunResult.Test test(String id, LabTestStatus status, String message) {
        String file = id.substring(0, id.indexOf("::"));
        return new LabRunResult.Test(id, file, id.substring(id.indexOf("::") + 2), status, 7, message);
    }

    static LabRunResult run(LabRunOutcome outcome, String buildLog, LabRunResult.Test... tests) {
        return new LabRunResult(outcome, null, null, List.of(), Instant.parse("2026-11-15T08:00:00Z"), Instant.parse("2026-11-15T08:00:09Z"),
                List.of(tests), buildLog);
    }

    static LabRunResult allPass() {
        return run(LabRunOutcome.OK, "ok", test(VISIBLE_A, LabTestStatus.PASSED, null), test(VISIBLE_B, LabTestStatus.PASSED, null),
                test(HIDDEN, LabTestStatus.PASSED, null));
    }

    /** Test-only access to the starter derivation the authoring service applies */
    private static final class LabStarterOf {
        static String of(String path, String solution) {
            return com.cinx.learning.lab.domain.LabStarters.file(path, solution);
        }
    }
}
