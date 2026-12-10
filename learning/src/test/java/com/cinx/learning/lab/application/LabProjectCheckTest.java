package com.cinx.learning.lab.application;

import com.cinx.common.exception.ConflictException;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.lab.application.event.LabRunRequested;
import com.cinx.learning.lab.application.query.LabBundle;
import com.cinx.learning.lab.application.query.LabProjectValidationView;
import com.cinx.learning.lab.application.query.LabRunnerBundle;
import com.cinx.learning.lab.domain.LabAttempt;
import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabCheck;
import com.cinx.learning.lab.domain.LabCheckStatus;
import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.cinx.learning.lab.domain.LabRunOutcome;
import com.cinx.learning.lab.domain.LabRunResult;
import com.cinx.learning.lab.domain.LabTestStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;

import static com.cinx.learning.lab.application.LabProjectFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class LabProjectCheckTest {
    private static final String USER = "instructor-1";
    private static final String LESSON = "lesson-stable-7";

    private final LabFakes.Labs labs = new LabFakes.Labs();
    private final LabFakes.Releases releases = new LabFakes.Releases();
    private final LabFakes.Attempts attempts = new LabFakes.Attempts();
    private final List<LabRunRequested> queued = new ArrayList<>();
    private final ObjectMapper json = new ObjectMapper();
    private LabReleaseService service;
    private LabLesson lab;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(Instant.parse("2026-11-15T08:00:00Z"), ZoneOffset.UTC);
        service = new LabReleaseService(mock(ILessonService.class), labs, releases, attempts, new LabRuntimeCatalog(), queued::add, mock(LabRootAccess.class), json, clock);
        lab = labs.save(projectLab(LESSON, "course-1"));
    }

    private LabAttempt queuedAttempt(LabAttemptPurpose purpose) {
        return attempts.rows.values().stream().filter(a -> a.getPurpose() == purpose).findFirst().orElseThrow();
    }

    private LabProjectValidationView finish(LabRunResult solution, LabRunResult starter) {
        service.startCheck(lab, USER);
        service.onAttemptFinished(queuedAttempt(LabAttemptPurpose.VALIDATE_SOLUTION).getId(), solution);
        service.onAttemptFinished(queuedAttempt(LabAttemptPurpose.VALIDATE_STARTER).getId(), starter);
        return service.latestProjectCheck(LESSON);
    }

    private static LabRunResult starterFailing() {
        return run(LabRunOutcome.OK, "1 failed", test(VISIBLE_A, LabTestStatus.FAILED, "boom"), test(VISIBLE_B, LabTestStatus.PASSED, null),
                test(HIDDEN, LabTestStatus.FAILED, HIDDEN_MESSAGE));
    }

    @Test
    void savingQueuesASolutionRunAndAStarterRunWithoutAnExpectedPass() {
        service.startCheck(lab, USER);

        assertThat(queued).extracting(LabRunRequested::purpose).containsExactlyInAnyOrder("VALIDATE_SOLUTION", "VALIDATE_STARTER");
        LabRunRequested solution = queued.stream().filter(r -> r.purpose().equals("VALIDATE_SOLUTION")).findFirst().orElseThrow();
        LabRunRequested starter = queued.stream().filter(r -> r.purpose().equals("VALIDATE_STARTER")).findFirst().orElseThrow();
        assertThat(solution.isProject()).isTrue();
        assertThat(solution.runtimeId()).isEqualTo("node-api");
        assertThat(solution.files()).containsOnlyKeys("src/books.js").containsEntry("src/books.js", SOLUTION);
        assertThat(starter.files().get("src/books.js")).contains("TODO").doesNotContain("return [1]");
        assertThat(solution.limits().timeLimitMs()).isEqualTo(120_000);
        assertThat(queued).noneMatch(r -> r.purpose().equals("EXPECTED"));
        assertThat(releases.all()).singleElement().satisfies(r -> assertThat(r.getStatus()).isEqualTo(LabReleaseStatus.CANDIDATE));
    }

    @Test
    void theCheckPassesWhenTheSolutionPassesAllAndTheStarterFailsOne() {
        LabProjectValidationView check = finish(allPass(), starterFailing());

        assertThat(check.status()).isEqualTo(LabCheckStatus.PASSED);
        assertThat(check.issues()).isEmpty();
        assertThat(check.solutionOutcome()).isEqualTo(LabRunOutcome.OK);
        assertThat(check.buildLog()).isEqualTo("ok");
        assertThat(check.durationMs()).isZero();
        assertThat(check.tests()).extracting(LabProjectValidationView.Test::id).containsExactly(VISIBLE_A, VISIBLE_B, HIDDEN);
        assertThat(check.tests()).extracting(LabProjectValidationView.Test::hidden).containsExactly(false, false, true);
        assertThat(check.tests().get(0).solution()).isEqualTo(LabTestStatus.PASSED);
        assertThat(check.tests().get(0).starter()).isEqualTo(LabTestStatus.FAILED);
        assertThat(releases.all().getFirst().getStatus()).isEqualTo(LabReleaseStatus.VALIDATED);
    }

    @Test
    void aStarterThatDoesNotBuildIsRight() {
        LabProjectValidationView check = finish(allPass(), run(LabRunOutcome.BUILD_ERROR, "SyntaxError"));

        assertThat(check.status()).isEqualTo(LabCheckStatus.PASSED);
        assertThat(check.starterOutcome()).isEqualTo(LabRunOutcome.BUILD_ERROR);
    }

    @Test
    void aStarterThatPassesEverythingRejectsTheCheck() {
        LabProjectValidationView check = finish(allPass(), allPass());

        assertThat(check.status()).isEqualTo(LabCheckStatus.FAILED);
        assertThat(check.issues()).extracting(LabProjectValidationView.Issue::code).containsExactly(LabCheck.IssueCode.STARTER_PASSES);
        assertThat(releases.all().getFirst().getStatus()).isEqualTo(LabReleaseStatus.REJECTED);
    }

    @Test
    void aStarterThatSkipsATestHasNotPassedItEither() {
        LabRunResult partial = run(LabRunOutcome.OK, "", test(VISIBLE_A, LabTestStatus.PASSED, null), test(VISIBLE_B, LabTestStatus.PASSED, null));

        assertThat(finish(allPass(), partial).status()).isEqualTo(LabCheckStatus.PASSED);
    }

    @Test
    void aSolutionThatFailsABuildsNothingOrTimesOutRejectsTheCheck() {
        LabProjectValidationView failing = finish(run(LabRunOutcome.OK, "", test(VISIBLE_A, LabTestStatus.PASSED, null),
                test(HIDDEN, LabTestStatus.FAILED, HIDDEN_MESSAGE)), starterFailing());
        assertThat(failing.status()).isEqualTo(LabCheckStatus.FAILED);
        assertThat(failing.issues()).singleElement().satisfies(i -> {
            assertThat(i.code()).isEqualTo(LabCheck.IssueCode.SOLUTION_FAILED);
            assertThat(i.testId()).isEqualTo(HIDDEN);
            assertThat(i.file()).isEqualTo(HIDDEN_FILE);
        });
    }

    @Test
    void aSolutionBuildErrorAnEmptyReportAndATimeLimitAreEachNamed() {
        assertThat(finish(run(LabRunOutcome.BUILD_ERROR, "tsc: error"), starterFailing()).issues())
                .extracting(LabProjectValidationView.Issue::code).containsExactly(LabCheck.IssueCode.SOLUTION_BUILD_ERROR);
    }

    @Test
    void aSolutionThatReportsNoTestIsNotAPass() {
        assertThat(finish(run(LabRunOutcome.OK, ""), starterFailing()).issues())
                .extracting(LabProjectValidationView.Issue::code).containsExactly(LabCheck.IssueCode.NO_TESTS);
    }

    @Test
    void aTimedOutSolutionIsNotAPass() {
        assertThat(finish(run(LabRunOutcome.TIME_LIMIT, "", test(VISIBLE_A, LabTestStatus.PASSED, null)), starterFailing()).issues())
                .extracting(LabProjectValidationView.Issue::code).containsExactly(LabCheck.IssueCode.SOLUTION_FAILED);
    }

    @Test
    void aRunnerFailureRejectsTheCheck() {
        service.startCheck(lab, USER);
        service.onAttemptFinished(queuedAttempt(LabAttemptPurpose.VALIDATE_SOLUTION).getId(),
                new LabRunResult(LabRunOutcome.INTERNAL_ERROR, null, null, List.of(), Instant.now(), Instant.now()));

        assertThat(service.latestProjectCheck(LESSON).issues()).extracting(LabProjectValidationView.Issue::code)
                .containsExactly(LabCheck.IssueCode.RUNNER_ERROR);
        assertThat(releases.all().getFirst().getStatus()).isEqualTo(LabReleaseStatus.REJECTED);
    }

    @Test
    void aTreeWithoutAnEditableFileOrATestIsRejectedBeforeAnyRun() {
        lab.getFiles().removeIf(f -> f.getRole().isTest());

        service.startCheck(lab, USER);

        assertThat(queued).isEmpty();
        assertThat(service.latestProjectCheck(LESSON).issues()).extracting(LabProjectValidationView.Issue::code)
                .containsExactly(LabCheck.IssueCode.NO_TESTS);
    }

    @Test
    void theReleaseKeepsTheSolutionsTestListAndPublishesOnTheCheckedHash() {
        finish(allPass(), starterFailing());

        LabRelease release = releases.all().getFirst();
        LabBundle bundle = bundleOf(release);
        assertThat(bundle.kind()).isEqualTo(LabKind.PROJECT);
        assertThat(bundle.tests()).extracting(LabBundle.ProjectTest::id).containsExactly(VISIBLE_A, VISIBLE_B, HIDDEN);
        assertThat(bundle.tests()).extracting(LabBundle.ProjectTest::hidden).containsExactly(false, false, true);

        var published = service.publish(USER, "course-1", LESSON, lab.getDraftHash());
        assertThat(published.status()).isEqualTo(LabReleaseStatus.PUBLISHED);
        assertThatThrownBy(() -> service.publish(USER, "course-1", LESSON, "stale-hash")).isInstanceOf(ConflictException.class);
    }

    @Test
    void aRejectedCheckCannotBePublished() {
        finish(allPass(), allPass());

        assertThatThrownBy(() -> service.publish(USER, "course-1", LESSON, lab.getDraftHash())).isInstanceOf(ConflictException.class);
    }

    @Test
    void theRunnersBundleHasTheFixedFilesAndTestIdsButNeverASolutionOrAnEditableFile() throws Exception {
        service.startCheck(lab, USER);
        LabRelease candidate = releases.all().getFirst();

        LabRunnerBundle during = service.runnerBundle(candidate.getId());
        assertThat(during.kind()).isEqualTo(LabKind.PROJECT);
        assertThat(during.stackId()).isEqualTo("node-api");
        assertThat(during.testIds()).isNull();
        assertThat(during.editablePaths()).containsExactly("src/books.js");

        service.onAttemptFinished(queuedAttempt(LabAttemptPurpose.VALIDATE_SOLUTION).getId(), allPass());
        service.onAttemptFinished(queuedAttempt(LabAttemptPurpose.VALIDATE_STARTER).getId(), starterFailing());
        LabRunnerBundle after = service.runnerBundle(candidate.getId());

        assertThat(after.testIds()).containsExactly(VISIBLE_A, VISIBLE_B, HIDDEN);
        assertThat(after.files()).extracting(LabRunnerBundle.ProjectFile::path)
                .containsExactly("package.json", "vitest.config.js", "src/seed.js", "tests/books.test.js", HIDDEN_FILE);
        assertThat(after.files()).extracting(LabRunnerBundle.ProjectFile::role)
                .doesNotContain(LabFileRole.EDITABLE);
        String wire = json.writeValueAsString(after);
        assertThat(wire).doesNotContain("return [1]").doesNotContain("TODO: viết").doesNotContain("src/books.js\",\"role");
        assertThat(wire).contains("TOP-SECRET hidden test source");
    }

    private LabBundle bundleOf(LabRelease release) {
        try {
            return json.readValue(release.getBundle(), LabBundle.class);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
