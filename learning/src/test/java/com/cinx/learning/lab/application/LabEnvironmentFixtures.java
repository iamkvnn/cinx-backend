package com.cinx.learning.lab.application;

import com.cinx.learning.lab.domain.LabGradingMode;
import com.cinx.learning.lab.domain.LabPreviewPort;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabMachineProfile;
import com.cinx.learning.lab.domain.LabRunOutcome;
import com.cinx.learning.lab.domain.LabRunResult;
import com.cinx.learning.lab.domain.LabStep;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/** An nginx ENVIRONMENT lab with three tasks, and what a submit or a check of it reports. */
final class LabEnvironmentFixtures {
    static final String SECRET_CHECK = "SECRET-CHECK-systemctl is-active nginx";
    static final String SECRET_SOLVE = "SECRET-SOLVE-apt-get install -y nginx";
    static final String SECRET_SETUP = "SECRET-SETUP-useradd demo";

    private LabEnvironmentFixtures() {
    }

    static LabLesson environmentLab(String lessonId, String courseId) {
        LabLesson lab = LabLesson.builder()
                .lessonId(lessonId)
                .courseId(courseId)
                .kind(LabKind.ENVIRONMENT)
                .gradingMode(LabGradingMode.CHECKS)
                .statement("Put nginx in front of the app")
                .environmentId("ubuntu-base")
                .setupScript(SECRET_SETUP)
                .machineProfile(LabMachineProfile.ROOT)
                .sessionMinutes(60)
                .previewPorts(new java.util.ArrayList<>(List.of(new LabPreviewPort(80, "Trang web"))))
                .workDir("/home/learner/lab")
                .timeLimitMs(30_000)
                .memoryLimitMb(1024)
                .steps(new ArrayList<>(List.of(step(0, "install", "Install nginx"), step(1, "config", "Write the config"), step(2, "serve", "Serve the page"))))
                .build();
        lab.setDraftHash(LabContentHash.of(lab));
        return lab;
    }

    static LabStep step(int position, String id, String title) {
        return LabStep.builder().id(id).position(position).title(title).body("Do: " + title).checkScript(SECRET_CHECK + " " + id)
                .solveScript(SECRET_SOLVE + " " + id).hints(new ArrayList<>(List.of("hint for " + id))).build();
    }

    static LabRunResult.Step passed(String id) {
        return new LabRunResult.Step(id, true, "ok", 120);
    }

    static LabRunResult.Step failed(String id) {
        return new LabRunResult.Step(id, false, "nginx is not running", 90);
    }

    static LabRunResult submit(LabRunOutcome outcome, LabRunResult.Step... steps) {
        return new LabRunResult(outcome, null, null, List.of(), Instant.parse("2026-11-15T08:00:00Z"), Instant.parse("2026-11-15T08:00:05Z"),
                List.of(), null, List.of(steps), null);
    }
}
