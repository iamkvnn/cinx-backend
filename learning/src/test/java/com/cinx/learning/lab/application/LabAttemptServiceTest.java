package com.cinx.learning.lab.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.entitlement.application.SubscriptionFeatureAccess;
import com.cinx.learning.lab.application.command.StartLabAttemptCommand;
import com.cinx.learning.lab.application.event.LabRunRequested;
import com.cinx.learning.lab.application.query.LabAttemptView;
import com.cinx.learning.lab.application.query.LabBundle;
import com.cinx.learning.lab.application.query.LabLearnerView;
import com.cinx.learning.lab.domain.LabAttempt;
import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabCaseStatus;
import com.cinx.learning.lab.domain.LabComparator;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabMode;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.cinx.learning.lab.domain.LabRunOutcome;
import com.cinx.learning.lab.domain.LabRunResult;
import com.cinx.learning.lab.domain.LabSignature;
import com.cinx.learning.progress.application.ILearningProgressService;
import com.cinx.learning.progress.application.ProgressLookup;
import com.cinx.learning.progress.application.command.UpdateLearningItemCommand;
import com.cinx.learning.progress.application.query.LearningItemProgressInfo;
import com.cinx.learning.shared.domain.LessonType;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class LabAttemptServiceTest {
    private static final String LEARNER = "learner-1";
    private static final String COURSE = "course-1";
    private static final String LESSON = "lesson-stable-7";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 15, 8, 0);

    private final ObjectMapper json = new ObjectMapper();
    private final ILessonService lessons = mock(ILessonService.class);
    private final SubscriptionFeatureAccess features = mock(SubscriptionFeatureAccess.class);
    private final LabFakes.Labs labs = new LabFakes.Labs();
    private final LabFakes.Releases releases = new LabFakes.Releases();
    private final LabFakes.Attempts attempts = new LabFakes.Attempts();
    private final LabFakes.Workspaces workspaces = new LabFakes.Workspaces();
    private final LabFakes.Ledger ledger = new LabFakes.Ledger();
    private final LabReleaseService checks = mock(LabReleaseService.class);
    private final ILearningProgressService progress = mock(ILearningProgressService.class);
    private final ProgressLookup progressLookup = mock(ProgressLookup.class);
    private final List<LabRunRequested> queued = new ArrayList<>();
    private LabAttemptService service;
    private LabRelease published;

    @BeforeEach
    void setUp() throws Exception {
        Clock clock = Clock.fixed(NOW.toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
        service = new LabAttemptService(lessons, labs, releases, attempts, workspaces, new LabRuntimeCatalog(),
                new LabRunQuota(ledger, features, clock), queued::add, checks, progress, progressLookup, json, clock);
        when(progressLookup.itemProgress(LESSON, LEARNER)).thenReturn(Optional.of(mock(LearningItemProgressInfo.class)));
        when(features.allowance(eq(LEARNER), eq(LabRunQuota.RUNS), any())).thenReturn(Optional.of(300L));
        labs.save(LabLesson.builder().lessonId(LESSON).courseId(COURSE).build());
        published = release(1, LabReleaseStatus.PUBLISHED, "Đề bài", null);
    }

    private LabRelease release(int number, LabReleaseStatus status, String statement, Integer maxSubmissions)
            throws Exception {
        LabBundle bundle = new LabBundle(LabMode.FUNCTION, new LabSignature("twice", List.of(new LabSignature.Param("n", "int")), "int"),
                statement, 20, new BigDecimal("5.00"), maxSubmissions, 2000, 256, LabComparator.VALUE, 1e-6, null,
                "python-3.12",
                List.of(new LabBundle.Language("python-3.12", "class Solution:", "class Solution: ok"),
                        new LabBundle.Language("java-21", "class Solution {}", null)),
                List.of(new LabBundle.TestCase("t1", null, "1", "2", true, 1),
                        new LabBundle.TestCase("t2", "Số âm", "-3", "-6", true, 1),
                        new LabBundle.TestCase("h1", "secret name", "1000000", "2000000", false, 3)),
                List.of("Nhân đôi"));
        return releases.save(LabRelease.builder().lessonId(LESSON).number(number).contentHash("hash-" + number)
                .bundle(json.writeValueAsString(bundle)).status(status).createdBy("instructor-1").createdAt(NOW).build());
    }

    private static StartLabAttemptCommand code(String source) {
        return new StartLabAttemptCommand("python-3.12", source, null);
    }

    private void finish(LabAttempt attempt, BigDecimal score, boolean passed) {
        attempt.setStatus(LabAttemptStatus.DONE);
        attempt.setScore(score);
        attempt.setPassed(passed);
        attempt.setCreatedAt(NOW.minusHours(1));
    }

    @Test
    @Tag("TC-LAB-06-02")
    void theViewCountsHiddenTestsWithoutShowingThem() {
        LabLearnerView view = service.view(LEARNER, LESSON);

        verify(lessons).ensureCanReadLessonContent(LEARNER, COURSE, LESSON, LessonType.LAB);
        assertThat(view.releaseId()).isEqualTo(published.getId());
        assertThat(view.visibleCases()).extracting(LabLearnerView.VisibleCase::id).containsExactly("t1", "t2");
        assertThat(view.hiddenCaseCount()).isEqualTo(1);
        assertThat(view.toString()).doesNotContain("secret name", "1000000");
        assertThat(view.languages()).extracting(LabLearnerView.Language::fileName).containsExactly("solution.py", "Solution.java");
        assertThat(view.runsLeftThisMonth()).isEqualTo(300);
        assertThat(view.toString()).doesNotContain("class Solution: ok");
    }

    @Test
    void aLearnerWhoMayNotStudyTheLessonGetsNothing() {
        doThrow(new NotFoundException("Lesson not found")).when(lessons).ensureCanReadLessonContent(LEARNER, COURSE, LESSON, LessonType.LAB);

        assertThatThrownBy(() -> service.view(LEARNER, LESSON)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.run(LEARNER, LESSON, code("x"))).isInstanceOf(NotFoundException.class);
        assertThat(queued).isEmpty();
    }

    @Test
    void anUnreleasedLabIsNotFound() {
        published.setStatus(LabReleaseStatus.VALIDATED);

        assertThatThrownBy(() -> service.view(LEARNER, LESSON)).isInstanceOf(NotFoundException.class).hasMessageContaining("not released");
    }

    @Test
    void aRunHoldsOneRunAndRunsTheVisibleTestsOnly() {
        LabAttemptView attempt = service.run(LEARNER, LESSON, code("class Solution: mine"));

        assertThat(attempt.status()).isEqualTo(LabAttemptStatus.QUEUED);
        assertThat(queued).singleElement().satisfies(run -> {
            assertThat(run.purpose()).isEqualTo("RUN");
            assertThat(run.caseIds()).containsExactly("t1", "t2");
            assertThat(run.limits().timeLimitMs()).isEqualTo(3000);
        });
        assertThat(ledger.holds).containsEntry(attempt.id(), "RESERVED");
        assertThat(workspaces.find(LEARNER, LESSON, "python-3.12")).get().extracting(w -> w.getSource()).isEqualTo("class Solution: mine");
    }

    @Test
    void aRunOnCustomInputGradesNothing() {
        service.run(LEARNER, LESSON, new StartLabAttemptCommand("python-3.12", "x", "42"));

        assertThat(queued.getFirst().caseIds()).isEmpty();
        assertThat(queued.getFirst().customInput()).isEqualTo("42");
    }

    @Test
    void aSubmissionRunsEveryTestAndTheSameKeyReturnsTheSameSubmission() {
        LabAttemptView first = service.submit(LEARNER, LESSON, code("x"), "key-1");
        attempts.findById(first.id()).orElseThrow().setStatus(LabAttemptStatus.DONE);

        LabAttemptView again = service.submit(LEARNER, LESSON, code("x"), "key-1");

        assertThat(again.id()).isEqualTo(first.id());
        assertThat(queued).singleElement().satisfies(run -> assertThat(run.caseIds()).containsExactly("t1", "t2", "h1"));
        assertThat(ledger.spent).isEqualTo(1);
        assertThatThrownBy(() -> service.submit(LEARNER, LESSON, code("other"), "key-1"))
                .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.IDEMPOTENCY_KEY_REUSED));
        assertThatThrownBy(() -> service.submit(LEARNER, LESSON, code("x"), " ")).isInstanceOf(BadRequestException.class);
    }

    @Test
    void aReplayedSubmissionStillNeedsAccess() {
        LabAttemptView first = service.submit(LEARNER, LESSON, code("x"), "key-1");
        attempts.findById(first.id()).orElseThrow().setStatus(LabAttemptStatus.DONE);
        doThrow(new NotFoundException("Lesson not found")).when(lessons).ensureCanReadLessonContent(LEARNER, COURSE, LESSON, LessonType.LAB);

        assertThatThrownBy(() -> service.submit(LEARNER, LESSON, code("x"), "key-1")).isInstanceOf(NotFoundException.class);
    }

    @Test
    void oneAttemptInFlightAndTenAMinute() {
        service.run(LEARNER, LESSON, code("x"));
        assertThatThrownBy(() -> service.run(LEARNER, LESSON, code("x")))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.LAB_ATTEMPT_IN_FLIGHT));

        attempts.rows.values().forEach(a -> a.setStatus(LabAttemptStatus.DONE));
        for (int i = 0; i < 9; i++) {
            attempts.save(LabAttempt.builder().lessonId("other-lesson").releaseId("r").userId(LEARNER).purpose(LabAttemptPurpose.RUN)
                    .status(LabAttemptStatus.DONE).createdAt(NOW.minusSeconds(30)).build());
        }
        assertThatThrownBy(() -> service.run(LEARNER, LESSON, code("x")))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.LAB_RATE_LIMITED));
    }

    @Test
    void submissionsStopAtTheLabsLimit() throws Exception {
        published.setStatus(LabReleaseStatus.RETIRED);
        release(2, LabReleaseStatus.PUBLISHED, "Đề", 1);
        LabAttemptView first = service.submit(LEARNER, LESSON, code("x"), "k1");
        attempts.findById(first.id()).orElseThrow().setStatus(LabAttemptStatus.DONE);

        assertThatThrownBy(() -> service.submit(LEARNER, LESSON, code("x"), "k2"))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.LAB_SUBMISSIONS_USED_UP));
    }

    @Test
    void noRunsLeftOrNoneInThePlanRefusesTheRun() {
        when(features.allowance(eq(LEARNER), eq(LabRunQuota.RUNS), any())).thenReturn(Optional.of(1L));
        ledger.spent = 1;
        assertThatThrownBy(() -> service.run(LEARNER, LESSON, code("x")))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.QUOTA_EXCEEDED));
        // the refusal rolls the attempt back with the transaction
        attempts.rows.clear();

        when(features.allowance(eq(LEARNER), eq(LabRunQuota.RUNS), any())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.run(LEARNER, LESSON, code("x")))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.FEATURE_NOT_ENTITLED));
        assertThat(queued).isEmpty();
    }

    @Test
    @Tag("TC-LAB-06-01")
    void anAttemptShowsItsVisibleTestsWholeAndHidesTheRest() {
        LabAttemptView submitted = service.submit(LEARNER, LESSON, code("x"), "k1");
        LabAttempt stored = attempts.findById(submitted.id()).orElseThrow();
        finish(stored, new BigDecimal("4.00"), false);
        stored.setResult(new LabRunResult(LabRunOutcome.OK, null, null, List.of(
                new LabRunResult.Case("t1", LabCaseStatus.PASSED, 12, 900, "2", null),
                new LabRunResult.Case("t2", LabCaseStatus.WRONG_ANSWER, 10, 900, "6", null),
                new LabRunResult.Case("h1", LabCaseStatus.TIME_LIMIT, 2000, 900, "partial secret", "stack")), Instant.now(), Instant.now()));

        LabAttemptView read = service.attempt(LEARNER, submitted.id());

        assertThat(read.cases()).extracting(LabAttemptView.CaseResult::caseId).containsExactly("t1", "t2");
        assertThat(read.cases().get(1).expected()).isEqualTo("-6");
        assertThat(read.cases().get(1).name()).isEqualTo("Số âm");
        assertThat(read.toString()).doesNotContain("h1", "secret", "1000000", "TIME_LIMIT");
        assertThat(read.score()).isEqualByComparingTo("4");
        assertThat(service.attempts(LEARNER, LESSON)).singleElement().satisfies(s -> {
            assertThat(s.passedCases()).isEqualTo(1);
            assertThat(s.totalCases()).isEqualTo(3);
        });
    }

    @Test
    void anotherLearnersAttemptOrACheckRunIsNotFound() {
        LabAttemptView mine = service.run(LEARNER, LESSON, code("x"));
        LabAttempt check = attempts.save(LabAttempt.builder().lessonId(LESSON).releaseId(published.getId()).userId(LEARNER)
                .purpose(LabAttemptPurpose.VALIDATE_SOLUTION).status(LabAttemptStatus.DONE).createdAt(NOW).build());

        assertThatThrownBy(() -> service.attempt("learner-2", mine.id())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> service.attempt(LEARNER, check.getId())).isInstanceOf(NotFoundException.class);
    }

    @Test
    @Tag("TC-LAB-04-01")
    void aSubmissionKeepsItsScoreAndTheReleaseAfterANewerOneIsPublished() throws Exception {
        LabAttemptView submitted = service.submit(LEARNER, LESSON, code("x"), "k1");
        service.complete(submitted.id(), result(LabRunOutcome.OK, LabCaseStatus.PASSED, LabCaseStatus.WRONG_ANSWER, LabCaseStatus.PASSED));
        published.setStatus(LabReleaseStatus.RETIRED);
        release(2, LabReleaseStatus.PUBLISHED, "Đề mới", null);

        assertThat(service.attempts(LEARNER, LESSON)).singleElement().satisfies(s -> {
            assertThat(s.score()).isEqualByComparingTo("8.00");
            assertThat(s.passed()).isTrue();
        });
        assertThat(attempts.findById(submitted.id()).orElseThrow().getReleaseId()).isEqualTo(published.getId());
        service.run(LEARNER, LESSON, code("y"));
        assertThat(queued.getLast().releaseId()).isEqualTo(published.getId());
    }

    @Test
    void aLearnerKeepsTheReleaseTheyStartedOn() throws Exception {
        LabAttemptView started = service.run(LEARNER, LESSON, code("x"));
        attempts.findById(started.id()).orElseThrow().setStatus(LabAttemptStatus.DONE);
        published.setStatus(LabReleaseStatus.RETIRED);
        LabRelease second = release(2, LabReleaseStatus.PUBLISHED, "Đề mới", null);

        assertThat(service.view(LEARNER, LESSON).releaseId()).isEqualTo(published.getId());
        assertThat(service.view("newcomer", LESSON).releaseId()).isEqualTo(second.getId());
    }

    private static LabRunResult result(LabRunOutcome outcome, LabCaseStatus t1, LabCaseStatus t2, LabCaseStatus h1) {
        return new LabRunResult(outcome, null, null, outcome != LabRunOutcome.OK ? List.of() : List.of(
                new LabRunResult.Case("t1", t1, 5, 900, "2", null),
                new LabRunResult.Case("t2", t2, 5, 900, "-6", null),
                new LabRunResult.Case("h1", h1, 5, 900, "2000000", null)), Instant.now(), Instant.now());
    }

    @Test
    @Tag("TC-LAB-06-02")
    void aGradedSubmissionIsScoredOnEveryTestChargedAndRecorded() {
        LabAttemptView submitted = service.submit(LEARNER, LESSON, code("x"), "k1");

        // t1 (weight 1) and the hidden h1 (weight 3) pass out of 5: 8.00
        service.complete(submitted.id(), result(LabRunOutcome.OK, LabCaseStatus.PASSED, LabCaseStatus.WRONG_ANSWER, LabCaseStatus.PASSED));

        LabAttempt done = attempts.findById(submitted.id()).orElseThrow();
        assertThat(done.getStatus()).isEqualTo(LabAttemptStatus.DONE);
        assertThat(done.getScore()).isEqualByComparingTo("8.00");
        assertThat(done.getPassed()).isTrue();
        assertThat(done.getFinishedAt()).isEqualTo(NOW);
        assertThat(ledger.holds).containsEntry(submitted.id(), "SETTLED");
        verify(progress).updateLearningItemProgress(LEARNER, LESSON, new UpdateLearningItemCommand(true, true, 8.0));
        verifyNoInteractions(checks);
    }

    @Test
    void aSecondResultForAFinishedAttemptChangesNothing() {
        LabAttemptView submitted = service.submit(LEARNER, LESSON, code("x"), "k1");
        service.complete(submitted.id(), result(LabRunOutcome.OK, LabCaseStatus.PASSED, LabCaseStatus.PASSED, LabCaseStatus.PASSED));

        service.complete(submitted.id(), result(LabRunOutcome.OK, LabCaseStatus.WRONG_ANSWER, LabCaseStatus.WRONG_ANSWER, LabCaseStatus.WRONG_ANSWER));

        assertThat(attempts.findById(submitted.id()).orElseThrow().getScore()).isEqualByComparingTo("10.00");
        verify(progress).updateLearningItemProgress(any(), any(), any());
    }

    @Test
    void aRunnerFailureGivesTheRunBackAndCountsForNothing() {
        LabAttemptView submitted = service.submit(LEARNER, LESSON, code("x"), "k1");

        service.complete(submitted.id(), result(LabRunOutcome.INTERNAL_ERROR, null, null, null));

        LabAttempt failed = attempts.findById(submitted.id()).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(LabAttemptStatus.ERROR);
        assertThat(failed.getScore()).isNull();
        assertThat(ledger.holds).containsEntry(submitted.id(), "RELEASED");
        assertThat(attempts.countSubmissions(LEARNER, LESSON)).isZero();
        verify(progress, never()).updateLearningItemProgress(any(), any(), any());
    }

    @Test
    void codeThatDoesNotCompileScoresZeroAndIsCharged() {
        LabAttemptView submitted = service.submit(LEARNER, LESSON, code("x"), "k1");

        service.complete(submitted.id(), result(LabRunOutcome.COMPILE_ERROR, null, null, null));

        assertThat(attempts.findById(submitted.id()).orElseThrow().getScore()).isEqualByComparingTo("0");
        assertThat(ledger.holds).containsEntry(submitted.id(), "SETTLED");
        verify(progress).updateLearningItemProgress(LEARNER, LESSON, new UpdateLearningItemCommand(false, false, 0.0));
    }

    @Test
    void progressFollowsTheBestSubmissionNotTheLatest() {
        LabAttemptView good = service.submit(LEARNER, LESSON, code("good"), "k1");
        service.complete(good.id(), result(LabRunOutcome.OK, LabCaseStatus.PASSED, LabCaseStatus.PASSED, LabCaseStatus.PASSED));
        LabAttemptView worse = service.submit(LEARNER, LESSON, code("worse"), "k2");

        service.complete(worse.id(), result(LabRunOutcome.OK, LabCaseStatus.PASSED, LabCaseStatus.WRONG_ANSWER, LabCaseStatus.WRONG_ANSWER));

        verify(progress, org.mockito.Mockito.times(2)).updateLearningItemProgress(LEARNER, LESSON, new UpdateLearningItemCommand(true, true, 10.0));
    }

    @Test
    void aTeamMemberWithoutProgressIsScoredButRecordsNothing() {
        when(progressLookup.itemProgress(LESSON, LEARNER)).thenReturn(Optional.empty());
        LabAttemptView submitted = service.submit(LEARNER, LESSON, code("x"), "k1");

        service.complete(submitted.id(), result(LabRunOutcome.OK, LabCaseStatus.PASSED, LabCaseStatus.PASSED, LabCaseStatus.PASSED));

        assertThat(attempts.findById(submitted.id()).orElseThrow().getPassed()).isTrue();
        verify(progress, never()).updateLearningItemProgress(any(), any(), any());
    }

    @Test
    void aRunIsChargedButNeverScored() {
        LabAttemptView run = service.run(LEARNER, LESSON, code("x"));

        service.complete(run.id(), result(LabRunOutcome.OK, LabCaseStatus.PASSED, LabCaseStatus.PASSED, LabCaseStatus.PASSED));

        assertThat(attempts.findById(run.id()).orElseThrow().getScore()).isNull();
        assertThat(ledger.holds).containsEntry(run.id(), "SETTLED");
        verify(progress, never()).updateLearningItemProgress(any(), any(), any());
    }

    @Test
    void aCheckRunGoesToTheCheckAndHoldsNoQuota() {
        LabAttempt check = attempts.save(LabAttempt.builder().lessonId(LESSON).releaseId(published.getId()).userId("instructor-1")
                .purpose(LabAttemptPurpose.VALIDATE_STARTER).status(LabAttemptStatus.QUEUED).createdAt(NOW).build());
        LabRunResult ran = result(LabRunOutcome.OK, LabCaseStatus.WRONG_ANSWER, LabCaseStatus.PASSED, LabCaseStatus.PASSED);

        service.complete(check.getId(), ran);

        verify(checks).onAttemptFinished(check.getId(), ran);
        assertThat(ledger.holds).doesNotContainKey(check.getId());
    }

    @Test
    void theSweeperEndsAttemptsTheRunnerLost() {
        LabAttemptView run = service.run(LEARNER, LESSON, code("x"));
        attempts.findById(run.id()).orElseThrow().setCreatedAt(NOW.minusMinutes(6));
        attempts.stuck = true;

        assertThat(service.sweep()).isEqualTo(1);

        assertThat(attempts.findById(run.id()).orElseThrow().getStatus()).isEqualTo(LabAttemptStatus.ERROR);
        assertThat(ledger.holds).containsEntry(run.id(), "RELEASED");
    }
}
