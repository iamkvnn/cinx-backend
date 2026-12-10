package com.cinx.learning.lab.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ErrorCodedException;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.entitlement.application.SubscriptionFeatureAccess;
import com.cinx.learning.lab.application.event.LabRunRequested;
import com.cinx.learning.lab.application.query.LabBundle;
import com.cinx.learning.lab.application.query.LabEnvironmentAttemptSummaryView;
import com.cinx.learning.lab.application.query.LabEnvironmentAttemptView;
import com.cinx.learning.lab.application.query.LabEnvironmentLearnerView;
import com.cinx.learning.lab.domain.LabAttempt;
import com.cinx.learning.lab.domain.LabPreviewPort;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.cinx.learning.lab.domain.LabRunOutcome;
import com.cinx.learning.lab.domain.LabRunResult;
import com.cinx.learning.lab.domain.LabSession;
import com.cinx.learning.progress.application.ILearningProgressService;
import com.cinx.learning.progress.application.ProgressLookup;
import com.cinx.learning.progress.application.command.UpdateLearningItemCommand;
import com.cinx.learning.progress.application.query.LearningItemProgressInfo;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static com.cinx.learning.lab.application.LabEnvironmentFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LabEnvironmentAttemptServiceTest {
    private static final String LEARNER = "learner-1";
    private static final String COURSE = "course-1";
    private static final String LESSON = "lesson-stable-7";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 15, 8, 0);

    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();
    private final LabFakes.Labs labs = new LabFakes.Labs();
    private final LabFakes.Releases releases = new LabFakes.Releases();
    private final LabFakes.Attempts attempts = new LabFakes.Attempts();
    private final LabFakes.Ledger runLedger = new LabFakes.Ledger();
    private final LabEnvironmentFakes.Sessions sessions = new LabEnvironmentFakes.Sessions();
    private final LabEnvironmentFakes.MinuteLedger minuteLedger = new LabEnvironmentFakes.MinuteLedger();
    private final LabEnvironmentFakes.MutableClock clock = new LabEnvironmentFakes.MutableClock(Instant.parse("2026-11-15T08:00:00Z"));
    private final ILearningProgressService progress = mock(ILearningProgressService.class);
    private final ProgressLookup progressLookup = mock(ProgressLookup.class);
    private final List<LabRunRequested> queued = new ArrayList<>();
    private LabAttemptService base;
    private LabEnvironmentAttemptService service;
    private LabRelease published;
    private LabSession session;

    @BeforeEach
    void setUp() throws Exception {
        SubscriptionFeatureAccess features = mock(SubscriptionFeatureAccess.class);
        when(features.allowance(eq(LEARNER), eq(LabRunQuota.RUNS), any())).thenReturn(Optional.of(300L));
        when(features.allowance(eq(LEARNER), eq(LabMinuteQuota.MINUTES), any())).thenReturn(Optional.of(120L));
        when(progressLookup.itemProgress(LESSON, LEARNER)).thenReturn(Optional.of(mock(LearningItemProgressInfo.class)));
        LabRunQuota runs = new LabRunQuota(runLedger, features, clock);
        base = new LabAttemptService(mock(ILessonService.class), labs, releases, attempts, new LabFakes.Workspaces(), new LabRuntimeCatalog(), runs,
                queued::add, mock(LabReleaseService.class), progress, progressLookup, json, clock);
        service = new LabEnvironmentAttemptService(base, attempts, sessions, new LabEnvironmentCatalog(),
                new LabMinuteQuota(minuteLedger, features, new LabEnvironmentCatalog(), clock), queued::add, clock);
        LabLesson lab = labs.save(environmentLab(LESSON, COURSE));
        lab.setMaxSubmissions(null);
        published = releases.save(LabRelease.builder().lessonId(LESSON).number(1).contentHash("hash-1").bundle(json.writeValueAsString(LabBundle.of(lab)))
                .status(LabReleaseStatus.PUBLISHED).createdBy("instructor-1").createdAt(NOW).build());
        session = sessions.save(LabSession.builder().lessonId(LESSON).releaseId(published.getId()).userId(LEARNER).purpose(LabSession.Purpose.LEARN)
                .status(LabSession.Status.READY).minutesHeld(60).idleMinutes(15).createdAt(NOW).queuedAt(NOW).lastSeenAt(NOW).startedAt(NOW)
                .expiresAt(NOW.plusMinutes(60)).build());
    }

    private LabEnvironmentAttemptView submit(String key) {
        return service.submit(LEARNER, LESSON, session.getId(), key);
    }

    private LabAttempt only() {
        return attempts.rows.values().iterator().next();
    }

    private static ErrorCode codeOf(Throwable t) {
        return ((ErrorCodedException) t).getErrorCode();
    }

    @Test
    void theViewHasTheTasksTextAndHintsButNeverAScript() throws Exception {
        LabEnvironmentLearnerView view = service.view(LEARNER, LESSON);

        assertThat(view.kind().name()).isEqualTo("ENVIRONMENT");
        assertThat(view.releaseId()).isEqualTo(published.getId());
        assertThat(view.statement()).isEqualTo("Put nginx in front of the app");
        assertThat(view.image().id()).isEqualTo("ubuntu-base");
        assertThat(view.image().label()).isEqualTo("Ubuntu 24.04");
        assertThat(view.image().egress()).contains("registry.npmjs.org");
        assertThat(view.steps()).extracting(LabEnvironmentLearnerView.Step::id).containsExactly("install", "config", "serve");
        assertThat(view.steps().get(0).title()).isEqualTo("Install nginx");
        assertThat(view.steps().get(0).hints()).containsExactly("hint for install");
        assertThat(view.sessionMinutes()).isEqualTo(60);
        assertThat(view.idleMinutes()).isEqualTo(15);
        assertThat(view.previewPorts()).containsExactly(new LabPreviewPort(80, "Trang web"));
        assertThat(view.workDir()).isEqualTo("/home/learner/lab");
        assertThat(view.passScore()).isEqualByComparingTo("5.00");
        assertThat(view.minutesLeftThisMonth()).isEqualTo(120);
        assertThat(view.session().id()).isEqualTo(session.getId());
        assertThat(view.bestScore()).isNull();
        assertNoScript(view);
    }

    @Test
    void theViewNamesTheServicesAndSaysWhetherTheLearnerHasSudoButNeverShowsTheRecipe() throws Exception {
        LabLesson lab = labs.rows.get(LESSON);
        lab.setMachineProfile(com.cinx.learning.lab.domain.LabMachineProfile.STANDARD);
        lab.setSetupScript("");
        lab.setRecipe(new com.cinx.learning.lab.domain.LabRecipe(List.of("curl"),
                List.of(new com.cinx.learning.lab.domain.LabRecipe.Service("nginx", true), new com.cinx.learning.lab.domain.LabRecipe.Service("redis", false)),
                List.of(new com.cinx.learning.lab.domain.LabRecipe.File("secret.conf", "FILE-BODY-SECRET", false)), "LEARNER-SCRIPT-SECRET"));
        published.setBundle(json.writeValueAsString(LabBundle.of(lab)));

        LabEnvironmentLearnerView view = service.view(LEARNER, LESSON);

        assertThat(view.sudo()).isFalse();
        assertThat(view.services()).containsExactly(new LabEnvironmentLearnerView.Service("nginx", "nginx"),
                new LabEnvironmentLearnerView.Service("redis", "Redis"));
        assertThat(json.writeValueAsString(view)).doesNotContain("LEARNER-SCRIPT-SECRET").doesNotContain("FILE-BODY-SECRET").doesNotContain("secret.conf")
                .doesNotContain("learnerScript").doesNotContain("recipe");
    }

    @Test
    void aRootLabsLearnerHasSudoAndAnEmptyRecipeHasNoServices() throws Exception {
        LabEnvironmentLearnerView view = service.view(LEARNER, LESSON);

        assertThat(view.sudo()).isTrue();
        assertThat(view.services()).isEmpty();
    }

    @Test
    void theViewKeepsTheLatestSessionInAnyStatusSoAnEndedCardSurvivesAReload() {
        session.setStatus(LabSession.Status.ENDED);
        session.setEndReason(LabSession.EndReason.IDLE);
        session.setMinutesUsed(12);

        var shown = service.view(LEARNER, LESSON).session();

        assertThat(shown.id()).isEqualTo(session.getId());
        assertThat(shown.status()).isEqualTo(LabSession.Status.ENDED);
        assertThat(shown.endReason()).isEqualTo(LabSession.EndReason.IDLE);
        assertThat(shown.minutesUsed()).isEqualTo(12);
        assertThat(shown.queuePosition()).isNull();
        LabSession newer = sessions.save(LabSession.builder().lessonId(LESSON).releaseId(published.getId()).userId(LEARNER).purpose(LabSession.Purpose.LEARN)
                .status(LabSession.Status.FAILED).idleMinutes(15).createdAt(NOW.plusMinutes(5)).queuedAt(NOW).lastSeenAt(NOW).build());
        assertThat(service.view(LEARNER, LESSON).session().id()).isEqualTo(newer.getId());
        sessions.rows.clear();
        assertThat(service.view(LEARNER, LESSON).session()).isNull();
    }

    @Test
    void aQueuedSessionShowsItsPlaceInTheView() {
        sessions.rows.remove(session.getId());
        sessions.save(LabSession.builder().lessonId(LESSON).releaseId(published.getId()).userId("u2").purpose(LabSession.Purpose.LEARN)
                .status(LabSession.Status.QUEUED).idleMinutes(15).createdAt(NOW).queuedAt(NOW).lastSeenAt(NOW).build());
        sessions.save(LabSession.builder().lessonId(LESSON).releaseId(published.getId()).userId(LEARNER).purpose(LabSession.Purpose.LEARN)
                .status(LabSession.Status.QUEUED).idleMinutes(15).createdAt(NOW.plusSeconds(5)).queuedAt(NOW.plusSeconds(5)).lastSeenAt(NOW).build());

        assertThat(service.view(LEARNER, LESSON).session().queuePosition()).isEqualTo(2);
        assertThat(service.view(LEARNER, LESSON).session().status()).isEqualTo(LabSession.Status.QUEUED);
    }

    private void assertNoScript(Object payload) throws Exception {
        assertThat(json.writeValueAsString(payload)).doesNotContain("SECRET").doesNotContain("checkScript").doesNotContain("solveScript")
                .doesNotContain("setupScript").doesNotContain(SECRET_SETUP);
    }

    @Test
    void aSubmitGradesTheLiveMachineWithoutChargingARunAndPublishesTheEnvironmentRun() {
        LabEnvironmentAttemptView view = submit("key-1");

        assertThat(view.status()).isEqualTo(LabAttemptStatus.QUEUED);
        assertThat(view.sessionId()).isEqualTo(session.getId());
        assertThat(view.steps()).isEmpty();
        assertThat(runLedger.holds).isEmpty();
        assertThat(runLedger.spent).isZero();
        assertThat(minuteLedger.holds).isEmpty();
        assertThat(only().getSessionId()).isEqualTo(session.getId());
        assertThat(only().getIdempotencyKey()).isEqualTo("key-1");
        assertThat(queued).singleElement().satisfies(run -> {
            assertThat(run.isEnvironment()).isTrue();
            assertThat(run.purpose()).isEqualTo("SUBMIT");
            assertThat(run.sessionId()).isEqualTo(session.getId());
            assertThat(run.releaseId()).isEqualTo(published.getId());
            assertThat(run.runtimeId()).isEqualTo("ubuntu-base");
            assertThat(run.limits().timeLimitMs()).isEqualTo(3 * 30 * 1000);
        });
    }

    @Test
    void theSameIdempotencyKeyReturnsTheSameSubmissionAndAnotherSessionIsAConflict() {
        LabEnvironmentAttemptView first = submit("key-1");

        assertThat(submit("key-1").id()).isEqualTo(first.id());
        assertThat(queued).hasSize(1);
        assertThatThrownBy(() -> service.submit(LEARNER, LESSON, "another-session", "key-1")).isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.IDEMPOTENCY_KEY_REUSED));
        assertThatThrownBy(() -> service.submit(LEARNER, LESSON, session.getId(), " ")).isInstanceOf(BadRequestException.class);
    }

    @Test
    void aSubmitNeedsAReadyMachineOfTheLearnersOwnElseItIsLabSessionGone409() {
        assertThatThrownBy(() -> service.submit(LEARNER, LESSON, null, "k1")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.submit(LEARNER, LESSON, "nope", "k2")).isInstanceOf(ConflictException.class).satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.LAB_SESSION_GONE));
        assertThatThrownBy(() -> service.submit("u2", LESSON, session.getId(), "k3")).isInstanceOf(ConflictException.class).satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.LAB_SESSION_GONE));
        session.setStatus(LabSession.Status.STARTING);
        assertThatThrownBy(() -> service.submit(LEARNER, LESSON, session.getId(), "k4")).isInstanceOf(ConflictException.class).satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.LAB_SESSION_GONE));
        session.setStatus(LabSession.Status.ENDED);
        assertThatThrownBy(() -> service.submit(LEARNER, LESSON, session.getId(), "k5")).isInstanceOf(ConflictException.class).satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.LAB_SESSION_GONE));
        session.setStatus(LabSession.Status.READY);
        session.setPurpose(LabSession.Purpose.AUTHOR);
        assertThatThrownBy(() -> service.submit(LEARNER, LESSON, session.getId(), "k6")).isInstanceOf(ConflictException.class).satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.LAB_SESSION_GONE));
        assertThat(attempts.rows).isEmpty();
        assertThat(queued).isEmpty();
    }

    @Test
    void maxSubmissionsAreHonouredAndARunnerErrorDoesNotCountAsOne() {
        LabLesson lab = labs.findById(LESSON).orElseThrow();
        lab.setMaxSubmissions(1);
        published.setBundle(bundleJson(lab));

        LabEnvironmentAttemptView first = submit("k1");
        clock.advance(java.time.Duration.ofMinutes(2));
        base.complete(first.id(), submitResult(LabRunOutcome.INTERNAL_ERROR));
        clock.advance(java.time.Duration.ofMinutes(2));
        LabEnvironmentAttemptView second = submit("k2");
        base.complete(second.id(), submitResult(LabRunOutcome.OK, passed("install"), failed("config"), failed("serve")));

        assertThat(service.view(LEARNER, LESSON).submissionsUsed()).isEqualTo(1);
        assertThatThrownBy(() -> submit("k3")).isInstanceOf(BadRequestException.class).satisfies(e -> assertThat(codeOf(e)).isEqualTo(ErrorCode.LAB_SUBMISSIONS_USED_UP));
    }

    private String bundleJson(LabLesson lab) {
        try {
            return json.writeValueAsString(LabBundle.of(lab));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static LabRunResult submitResult(LabRunOutcome outcome, LabRunResult.Step... steps) {
        return LabEnvironmentFixtures.submit(outcome, steps);
    }

    @Test
    void twoOfThreeTasksScoreSixPointSevenAndTheFailedTaskShowsItsMessage() throws Exception {
        LabEnvironmentAttemptView queuedView = submit("k1");

        base.complete(queuedView.id(), submitResult(LabRunOutcome.OK, passed("install"), passed("config"), failed("serve")));

        LabEnvironmentAttemptView done = service.attempt(LEARNER, queuedView.id());
        assertThat(done.status()).isEqualTo(LabAttemptStatus.DONE);
        assertThat(done.score()).isEqualByComparingTo("6.67");
        assertThat(done.passed()).isTrue();
        assertThat(done.steps()).extracting(LabEnvironmentAttemptView.StepResult::stepId).containsExactly("install", "config", "serve");
        assertThat(done.steps()).extracting(LabEnvironmentAttemptView.StepResult::passed).containsExactly(true, true, false);
        assertThat(done.steps().get(2).message()).isEqualTo("nginx is not running");
        assertThat(done.durationMs()).isEqualTo(5000);
        assertNoScript(done);
        verify(progress).updateLearningItemProgress(eq(LEARNER), eq(LESSON), any(UpdateLearningItemCommand.class));
        assertThat(service.view(LEARNER, LESSON).bestScore()).isEqualByComparingTo("6.67");
        assertThat(service.view(LEARNER, LESSON).passed()).isTrue();
    }

    @Test
    void aTaskTheResultDoesNotReportFailsAndOneNotInTheReleaseIsLeftOut() {
        LabEnvironmentAttemptView queuedView = submit("k1");

        base.complete(queuedView.id(), submitResult(LabRunOutcome.OK, passed("install"), passed("not-in-release")));

        LabEnvironmentAttemptView done = service.attempt(LEARNER, queuedView.id());
        assertThat(done.score()).isEqualByComparingTo("3.33");
        assertThat(done.passed()).isFalse();
        assertThat(done.steps()).extracting(LabEnvironmentAttemptView.StepResult::stepId).containsExactly("install", "config", "serve");
        assertThat(done.steps().get(1).passed()).isFalse();
        assertThat(done.steps().get(1).message()).isNull();
    }

    @Test
    void aMessageIsCutToFiveHundredCharacters() {
        LabEnvironmentAttemptView queuedView = submit("k1");

        base.complete(queuedView.id(), submitResult(LabRunOutcome.OK, new LabRunResult.Step("install", false, "x".repeat(900), 5)));

        assertThat(service.attempt(LEARNER, queuedView.id()).steps().get(0).message()).hasSize(500);
    }

    @Test
    void aGoneMachineEndsTheAttemptInErrorWithNoScoreAndItIsNotCounted() {
        LabEnvironmentAttemptView queuedView = submit("k1");

        base.complete(queuedView.id(), submitResult(LabRunOutcome.SESSION_GONE));

        LabEnvironmentAttemptView done = service.attempt(LEARNER, queuedView.id());
        assertThat(done.status()).isEqualTo(LabAttemptStatus.ERROR);
        assertThat(done.outcome()).isEqualTo(LabRunOutcome.SESSION_GONE);
        assertThat(done.score()).isNull();
        assertThat(done.steps()).isEmpty();
        assertThat(service.view(LEARNER, LESSON).submissionsUsed()).isZero();
        verify(progress, never()).updateLearningItemProgress(any(), any(), any());
    }

    @Test
    void theBestSubmissionStaysAfterAWorseOne() {
        LabEnvironmentAttemptView first = submit("k1");
        base.complete(first.id(), submitResult(LabRunOutcome.OK, passed("install"), passed("config"), passed("serve")));
        clock.advance(java.time.Duration.ofMinutes(2));
        LabEnvironmentAttemptView second = submit("k2");
        base.complete(second.id(), submitResult(LabRunOutcome.OK, failed("install"), failed("config"), failed("serve")));

        assertThat(service.view(LEARNER, LESSON).bestScore()).isEqualByComparingTo("10.00");
        assertThat(service.attempts(LEARNER, LESSON)).extracting(LabEnvironmentAttemptSummaryView::passedSteps).containsExactly(0, 3);
        assertThat(service.attempts(LEARNER, LESSON)).extracting(LabEnvironmentAttemptSummaryView::totalSteps).containsExactly(3, 3);
    }

    @Test
    void theHistoryCountsNoPassedTasksUntilASubmissionIsGraded() {
        submit("k1");

        assertThat(service.attempts(LEARNER, LESSON)).singleElement().satisfies(s -> {
            assertThat(s.status()).isEqualTo(LabAttemptStatus.QUEUED);
            assertThat(s.passedSteps()).isZero();
            assertThat(s.totalSteps()).isEqualTo(3);
        });
    }

    @Test
    void onlyTheOwnerReadsAnAttempt() {
        LabEnvironmentAttemptView queuedView = submit("k1");

        assertThatThrownBy(() -> service.attempt("u2", queuedView.id())).isInstanceOf(NotFoundException.class);
    }

    @Test
    void aLabThatIsNotAnEnvironmentIsRefused() throws Exception {
        LabLesson code = labs.save(LabLesson.builder().lessonId("code-lesson").courseId(COURSE).build());
        code.setCurrentReleaseId("x");
        releases.save(LabRelease.builder().lessonId("code-lesson").number(1).contentHash("h").bundle(json.writeValueAsString(LabBundle.of(code)))
                .status(LabReleaseStatus.PUBLISHED).createdBy("i").createdAt(NOW).build());

        assertThatThrownBy(() -> service.view(LEARNER, "code-lesson")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.submit(LEARNER, "code-lesson", session.getId(), "k")).isInstanceOf(BadRequestException.class);
    }

    @Test
    void anEnvironmentRunStillWaitingAfterFiveMinutesIsNotSweptButAnOldOneIs() {
        LabEnvironmentAttemptView queuedView = submit("k1");
        attempts.stuck = true;

        clock.advance(java.time.Duration.ofMinutes(6));
        assertThat(base.sweep()).isZero();
        clock.advance(java.time.Duration.ofMinutes(30));
        assertThat(base.sweep()).isEqualTo(1);

        assertThat(attempts.rows.get(queuedView.id()).getStatus()).isEqualTo(LabAttemptStatus.ERROR);
    }

    private static LabRunResult.Step passed(String id) {
        return LabEnvironmentFixtures.passed(id);
    }

    private static LabRunResult.Step failed(String id) {
        return LabEnvironmentFixtures.failed(id);
    }
}
