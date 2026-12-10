package com.cinx.learning.lab.application;

import com.cinx.learning.lab.application.kind.LabKindRules;
import com.cinx.learning.lab.application.kind.LabKinds;
import com.cinx.learning.lab.application.query.LabBundle;
import com.cinx.learning.lab.application.query.LabRunnerBundle;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabRunOutcome;
import com.cinx.learning.lab.domain.LabRunResult;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;

class LabKindRulesTest {
    @Test
    void everyKindHasItsOwnRules() {
        for (LabKind kind : LabKind.values()) {
            assertThat(LabKinds.of(kind).kind()).isEqualTo(kind);
        }
    }

    @Test
    void aLabWithNoKindGetsTheRulesOfCode() {
        LabLesson old = LabLesson.builder().lessonId("l1").build();
        old.setKind(null);

        assertThat(LabKinds.of(null).kind()).isEqualTo(LabKind.CODE);
        assertThat(LabBundle.of(old).kind()).isEqualTo(LabKind.CODE);
    }

    @Test
    void theBundleAndTheRunnerBundleCarryTheKindOfTheirRules() {
        for (LabKind kind : LabKind.values()) {
            LabLesson lab = kind == LabKind.ENVIRONMENT ? LabEnvironmentFixtures.environmentLab("l1", "c1")
                    : LabLesson.builder().lessonId("l1").courseId("c1").kind(kind).build();
            LabKindRules rules = LabKinds.of(kind);

            LabBundle bundle = rules.bundle(lab);
            LabRunnerBundle runner = rules.runnerBundle(LabRelease.builder().id("r1").lessonId("l1").contentHash("h").build(), bundle);

            assertThat(bundle.kind()).isEqualTo(kind);
            assertThat(runner.kind()).isEqualTo(kind);
        }
    }

    @Test
    void anEnvironmentSubmissionIsScoredByItsSteps() {
        LabBundle bundle = LabBundle.of(LabEnvironmentFixtures.environmentLab("l1", "c1"));
        LabRunResult result = LabEnvironmentFixtures.submit(LabRunOutcome.OK,
                LabEnvironmentFixtures.passed("install"), LabEnvironmentFixtures.failed("config"), LabEnvironmentFixtures.passed("serve"));

        assertThat(LabKinds.of(LabKind.ENVIRONMENT).score(bundle, result)).isEqualByComparingTo(new BigDecimal("6.67"));
    }

    @Test
    void aCodeSubmissionWithoutCasesScoresZero() {
        LabBundle bundle = LabBundle.of(LabLesson.builder().lessonId("l1").build());
        LabRunResult result = new LabRunResult(LabRunOutcome.OK, null, null, java.util.List.of(), null, null, java.util.List.of(), null,
                java.util.List.of(), null);

        assertThat(LabKinds.of(null).score(bundle, result)).isEqualByComparingTo(BigDecimal.ZERO);
    }
}
