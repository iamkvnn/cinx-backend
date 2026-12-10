package com.cinx.learning.lab.application;

import com.cinx.common.exception.AlreadyExistException;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.FieldValidationError;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.entitlement.application.SubscriptionFeatureAccess;
import com.cinx.learning.lab.application.command.SaveLabEnvironmentCommand;
import com.cinx.learning.lab.application.event.LabRunRequested;
import com.cinx.learning.lab.application.query.LabEnvironmentAuthoringView;
import com.cinx.learning.lab.application.query.LabEnvironmentDraftView;
import com.cinx.learning.lab.application.query.LabEnvironmentValidationView;
import com.cinx.learning.lab.domain.LabAttempt;
import com.cinx.learning.lab.domain.LabPreviewPort;
import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabCheck;
import com.cinx.learning.lab.domain.LabCheckStatus;
import com.cinx.learning.lab.domain.LabGradingMode;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabMachineProfile;
import com.cinx.learning.lab.domain.LabRecipe;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.cinx.learning.lab.domain.LabRunOutcome;
import com.cinx.learning.lab.domain.LabRunResult;
import com.cinx.learning.shared.domain.LessonType;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static com.cinx.learning.lab.application.LabEnvironmentFixtures.SECRET_CHECK;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.verify;

class LabEnvironmentAuthoringServiceTest {
    private static final String USER = "instructor-1";
    private static final String COURSE = "course-1";
    private static final String LESSON = "lesson-stable-7";

    private final ILessonService lessons = mock(ILessonService.class);
    private final LabFakes.Labs labs = new LabFakes.Labs();
    private final LabFakes.Releases releases = new LabFakes.Releases();
    private final LabFakes.Attempts attempts = new LabFakes.Attempts();
    private final LabEnvironmentFakes.Sessions sessions = new LabEnvironmentFakes.Sessions();
    private final List<LabRunRequested> queued = new ArrayList<>();
    private final ObjectMapper json = new ObjectMapper();
    private final LabEnvironmentFakes.MutableClock clock = new LabEnvironmentFakes.MutableClock(Instant.parse("2026-11-15T08:00:00Z"));
    private final LabEnvironmentCatalog catalog = new LabEnvironmentCatalog();
    private final SubscriptionFeatureAccess features = mock(SubscriptionFeatureAccess.class);
    private final LabRootAccess rootAccess = new LabRootAccess(features, catalog, clock);
    private LabReleaseService releaseService;
    private LabEnvironmentAuthoringService service;

    @BeforeEach
    void setUp() {
        when(features.hasFeature(any(), eq("studio.lab.environment.root"), any())).thenReturn(true);
        when(features.allowance(any(), eq(LabMinuteQuota.TEST_MINUTES), any())).thenReturn(Optional.of(120L));
        releaseService = new LabReleaseService(lessons, labs, releases, attempts, new LabRuntimeCatalog(), queued::add, rootAccess, json, clock);
        service = new LabEnvironmentAuthoringService(lessons, labs, releases, attempts, sessions, catalog, new LabEnvironmentValidator(catalog),
                new LabEnvironmentSnapshots(releases, json, clock), rootAccess,
                new LabMinuteQuota(new LabEnvironmentFakes.MinuteLedger(), features, catalog, clock), releaseService, queued::add, json, clock);
    }

    private static SaveLabEnvironmentCommand.Step step(String id, String title) {
        return new SaveLabEnvironmentCommand.Step(id, title, "body of " + title, "check " + title, "solve " + title, List.of("hint", " "));
    }

    private static SaveLabEnvironmentCommand save(SaveLabEnvironmentCommand.Step... steps) {
        return new SaveLabEnvironmentCommand("ubuntu-node", "Đề bài", "apt-get update", 30, 45, List.of(new LabPreviewPort(3000, "API")), "/home/learner/app",
                new BigDecimal("7.5"), 3, List.of(steps), LabMachineProfile.ROOT, null);
    }

    private LabEnvironmentAuthoringView created() {
        return service.create(USER, COURSE, LESSON, "ubuntu-base");
    }

    @SuppressWarnings("unchecked")
    private List<FieldValidationError> errorsOf(SaveLabEnvironmentCommand command) {
        if (labs.rows.isEmpty()) {
            created();
        }
        try {
            service.save(USER, COURSE, LESSON, command, null);
        } catch (BadRequestException e) {
            assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VALIDATION_FAILED);
            return (List<FieldValidationError>) e.getProperties().get("errors");
        }
        return List.of();
    }

    private static String repeat(int bytes) {
        return "x".repeat(bytes);
    }

    @Test
    void theCatalogListsTheFiveImagesWithTheirSizeAndTheEgressHostsWithoutTheLeadingDot() {
        var images = service.images();

        assertThat(images).extracting(i -> i.id()).containsExactly("ubuntu-base", "ubuntu-node", "ubuntu-python", "ubuntu-java", "ubuntu-postgres");
        assertThat(images.get(1).label()).isEqualTo("Ubuntu 24.04 · Node 22");
        assertThat(images.get(1).tools()).contains("Node 22", "pnpm");
        assertThat(images.get(0).cpus()).isEqualTo(1);
        assertThat(images.get(0).memoryMb()).isEqualTo(1024);
        assertThat(images.get(0).diskMb()).isEqualTo(2048);
        assertThat(images.get(0).egress()).contains("archive.ubuntu.com", "registry.npmjs.org", "github.com").noneMatch(h -> h.startsWith("."));
    }

    @Test
    void createStartsAnEmptyDraftOnTheImageWithTheCatalogDefaultsOnce() {
        LabEnvironmentAuthoringView view = created();

        verify(lessons).ensureLessonInstructor(USER, COURSE, LESSON, LessonType.LAB);
        LabEnvironmentDraftView draft = view.draft();
        assertThat(draft.kind()).isEqualTo(LabKind.ENVIRONMENT);
        assertThat(draft.imageId()).isEqualTo("ubuntu-base");
        assertThat(draft.sessionMinutes()).isEqualTo(60);
        assertThat(draft.workDir()).isEqualTo("/home/learner/lab");
        assertThat(draft.previewPorts()).isEmpty();
        assertThat(draft.steps()).isEmpty();
        assertThat(draft.draftHash()).hasSize(64);
        assertThat(labs.rows.get(LESSON).getGradingMode()).isEqualTo(LabGradingMode.CHECKS);
        assertThat(view.validation()).isNull();
        assertThat(view.testSession()).isNull();
        assertThatThrownBy(() -> created()).isInstanceOf(AlreadyExistException.class);
    }

    @Test
    void anUnknownImageIsRefused() {
        assertThatThrownBy(() -> service.create(USER, COURSE, LESSON, "windows-95")).isInstanceOf(BadRequestException.class);
        assertThat(labs.rows).isEmpty();
    }

    @Test
    void aSaveReplacesTheDraftKeepsStepIdsGivesNewOnesAndNeverStartsACheck() {
        created();

        LabEnvironmentAuthoringView view = service.save(USER, COURSE, LESSON, save(step("install", "Install"), step(null, "Configure")), null);

        LabEnvironmentDraftView draft = view.draft();
        assertThat(draft.imageId()).isEqualTo("ubuntu-node");
        assertThat(draft.setupScript()).isEqualTo("apt-get update");
        assertThat(draft.sessionMinutes()).isEqualTo(45);
        assertThat(draft.previewPorts()).containsExactly(new LabPreviewPort(3000, "API"));
        assertThat(draft.workDir()).isEqualTo("/home/learner/app");
        assertThat(draft.passScore()).isEqualByComparingTo("7.50");
        assertThat(draft.steps()).extracting(LabEnvironmentDraftView.Step::id).first().isEqualTo("install");
        assertThat(draft.steps().get(1).id()).hasSize(36);
        assertThat(draft.steps().get(0).hints()).containsExactly("hint");
        assertThat(draft.steps().get(0).checkScript()).isEqualTo("check Install");
        assertThat(queued).isEmpty();
        assertThat(releases.rows).isEmpty();
        assertThat(attempts.rows).isEmpty();
        assertThat(view.validation()).isNull();
    }

    @Test
    void aSaveAgainKeepsTheIdsItIsSentWithAndAFieldLeftNullKeepsItsValue() {
        created();
        service.save(USER, COURSE, LESSON, save(step("install", "Install"), step("config", "Configure")), null);

        LabEnvironmentAuthoringView view = service.save(USER, COURSE, LESSON, new SaveLabEnvironmentCommand(null, null, null, null, null, null, null,
                null, null, List.of(step("config", "Configure"), step("install", "Install"))), null);

        assertThat(view.draft().steps()).extracting(LabEnvironmentDraftView.Step::id).containsExactly("config", "install");
        assertThat(view.draft().sessionMinutes()).isEqualTo(45);
        assertThat(view.draft().workDir()).isEqualTo("/home/learner/app");
        assertThat(view.draft().imageId()).isEqualTo("ubuntu-node");
    }

    @Test
    void aStaleIfMatchHashIsAnEditConflictAndWritesNothing() {
        LabEnvironmentAuthoringView first = created();
        service.save(USER, COURSE, LESSON, save(step("a", "A")), first.draft().draftHash());

        assertThatThrownBy(() -> service.save(USER, COURSE, LESSON, save(step("b", "B")), first.draft().draftHash()))
                .isInstanceOf(ConflictException.class).satisfies(e -> assertThat(((ConflictException) e).getErrorCode()).isEqualTo(ErrorCode.EDIT_CONFLICT));
        assertThat(labs.rows.get(LESSON).getSteps()).extracting(s -> s.getId()).containsExactly("a");
    }

    @Test
    void theContentHashCoversTheMachineAndEveryScript() {
        created();
        String base = service.save(USER, COURSE, LESSON, save(step("a", "A")), null).draft().draftHash();

        assertThat(service.save(USER, COURSE, LESSON, save(step("a", "A")), null).draft().draftHash()).isEqualTo(base);
        LabLesson lab = labs.rows.get(LESSON);
        String[] variants = new String[8];
        lab.getSteps().get(0).setCheckScript("changed");
        variants[0] = LabContentHash.of(lab);
        lab.getSteps().get(0).setCheckScript("check A");
        lab.getSteps().get(0).setSolveScript("changed");
        variants[1] = LabContentHash.of(lab);
        lab.getSteps().get(0).setSolveScript("solve A");
        lab.setSetupScript("changed");
        variants[2] = LabContentHash.of(lab);
        lab.setSetupScript("apt-get update");
        lab.setEnvironmentId("ubuntu-python");
        variants[3] = LabContentHash.of(lab);
        lab.setEnvironmentId("ubuntu-node");
        lab.setPreviewPorts(new java.util.ArrayList<>(List.of(new LabPreviewPort(8080, "Web"))));
        variants[4] = LabContentHash.of(lab);
        lab.setPreviewPorts(new java.util.ArrayList<>(List.of(new LabPreviewPort(3000, "API"))));
        lab.setSessionMinutes(50);
        variants[5] = LabContentHash.of(lab);
        lab.setSessionMinutes(45);
        lab.setWorkDir("/home/learner");
        variants[6] = LabContentHash.of(lab);
        lab.setWorkDir("/home/learner/app");
        lab.getSteps().get(0).setHints(List.of("other"));
        variants[7] = LabContentHash.of(lab);
        lab.getSteps().get(0).setHints(List.of("hint"));

        assertThat(variants).doesNotContain(base).doesNotHaveDuplicates();
        assertThat(LabContentHash.of(lab)).isEqualTo(base);
    }

    @Test
    void theDraftIsHeldToTheCatalogLimits() {
        SaveLabEnvironmentCommand tooMuch = new SaveLabEnvironmentCommand("windows-95", repeat(70_000), repeat(33_000), 1, 14, List.of(new LabPreviewPort(22, "ssh")), "/etc",
                new BigDecimal("0.5"), 0, List.of(
                new SaveLabEnvironmentCommand.Step("dup", "t", "b", repeat(33_000), "s", List.of()),
                new SaveLabEnvironmentCommand.Step("dup", repeat(201), "b", "c", repeat(33_000), List.of()),
                new SaveLabEnvironmentCommand.Step("bad id!", "t", "b", "c", "s", List.of())), LabMachineProfile.ROOT, null);

        List<String> fields = errorsOf(tooMuch).stream().map(FieldValidationError::field).toList();

        assertThat(fields).contains("imageId", "statement", "setupScript", "estimatedMinutes", "sessionMinutes", "previewPorts[0].port", "workDir", "passScore",
                "maxSubmissions", "steps[0].checkScript", "steps[1].id", "steps[1].title", "steps[1].solveScript", "steps[2].id");
        assertThat(labs.rows.get(LESSON).getSteps()).isEmpty();
    }

    @Test
    void atMostThreePreviewPortsEachOnceWithAShortLabel() {
        List<LabPreviewPort> four = List.of(new LabPreviewPort(80, "a"), new LabPreviewPort(81, "b"), new LabPreviewPort(82, "c"), new LabPreviewPort(83, "d"));
        assertThat(errorsOf(ports(four))).extracting(FieldValidationError::field).containsExactly("previewPorts");
        assertThat(errorsOf(ports(List.of(new LabPreviewPort(80, "Web"), new LabPreviewPort(80, "Again")))))
                .extracting(FieldValidationError::field).containsExactly("previewPorts[1].port");
        assertThat(errorsOf(ports(List.of(new LabPreviewPort(80, " "), new LabPreviewPort(3000, "x".repeat(25))))))
                .extracting(FieldValidationError::field).containsExactly("previewPorts[0].label", "previewPorts[1].label");
        assertThat(errorsOf(ports(List.of(new LabPreviewPort(80, "Trang web"), new LabPreviewPort(3000, "API sách"), new LabPreviewPort(5173, "Vite"))))).isEmpty();
    }

    @Test
    void savedLabelsAreTrimmedAndKeepTheirOrder() {
        created();
        service.save(USER, COURSE, LESSON, ports(List.of(new LabPreviewPort(3000, "  API  "), new LabPreviewPort(80, "Web"))), null);
        assertThat(labs.rows.get(LESSON).getPreviewPorts()).containsExactly(new LabPreviewPort(3000, "API"), new LabPreviewPort(80, "Web"));
    }

    @Test
    void aSaveWithoutThePortListKeepsTheStoredPorts() {
        created();
        service.save(USER, COURSE, LESSON, ports(List.of(new LabPreviewPort(80, "Web"))), null);
        service.save(USER, COURSE, LESSON, ports(null), null);
        assertThat(labs.rows.get(LESSON).getPreviewPorts()).containsExactly(new LabPreviewPort(80, "Web"));
        service.save(USER, COURSE, LESSON, ports(List.of()), null);
        assertThat(labs.rows.get(LESSON).getPreviewPorts()).isEmpty();
    }

    private static SaveLabEnvironmentCommand ports(List<LabPreviewPort> ports) {
        return new SaveLabEnvironmentCommand(null, null, null, null, null, ports, null, null, null, List.of());
    }

    @Test
    void sessionMinutesRunFrom15To120AndAPreviewPortFrom80Not22() {
        assertThat(errorsOf(new SaveLabEnvironmentCommand(null, null, null, null, 15, List.of(new LabPreviewPort(80, "Web")), null, null, null, List.of()))).isEmpty();
        assertThat(errorsOf(new SaveLabEnvironmentCommand(null, null, null, null, 120, List.of(new LabPreviewPort(65535, "Web")), null, null, null, List.of()))).isEmpty();
        assertThat(errorsOf(new SaveLabEnvironmentCommand(null, null, null, null, 14, null, null, null, null, List.of()))).extracting(FieldValidationError::field).containsExactly("sessionMinutes");
        assertThat(errorsOf(new SaveLabEnvironmentCommand(null, null, null, null, 121, null, null, null, null, List.of()))).extracting(FieldValidationError::field).containsExactly("sessionMinutes");
        assertThat(errorsOf(new SaveLabEnvironmentCommand(null, null, null, null, null, List.of(new LabPreviewPort(79, "Web")), null, null, null, List.of()))).extracting(FieldValidationError::field).containsExactly("previewPorts[0].port");
        assertThat(errorsOf(new SaveLabEnvironmentCommand(null, null, null, null, null, List.of(new LabPreviewPort(65536, "Web")), null, null, null, List.of()))).extracting(FieldValidationError::field).containsExactly("previewPorts[0].port");
    }

    @Test
    void theWorkDirMustBeNormalisedAndUnderTheLearnersHome() {
        for (String ok : List.of("/home/learner", "/home/learner/lab", "/home/learner/a-b_c.d/e")) {
            assertThat(LabEnvironmentValidator.workDirOk(ok)).as(ok).isTrue();
        }
        for (String bad : List.of("/home/learner/", "/home/learnerx", "/home/learner/../root", "/home/learner/./a", "home/learner", "/home//learner",
                "/home/learner/a b", "/tmp", "/", "/home/learner/a;rm")) {
            assertThat(LabEnvironmentValidator.workDirOk(bad)).as(bad).isFalse();
        }
    }

    @Test
    void atMostTwentyStepsAndTwentyOneIsRefused() {
        List<SaveLabEnvironmentCommand.Step> many = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            many.add(step("s" + i, "Step " + i));
        }
        assertThat(errorsOf(new SaveLabEnvironmentCommand(null, null, null, null, null, null, null, null, null, many))).isEmpty();
        many.add(step("s20", "Step 20"));

        assertThat(errorsOf(new SaveLabEnvironmentCommand(null, null, null, null, null, null, null, null, null, many)))
                .extracting(FieldValidationError::field).containsExactly("steps");
    }

    private LabEnvironmentValidationView startCheck() {
        created();
        String hash = service.save(USER, COURSE, LESSON, save(step("install", "Install"), step("config", "Configure")), null).draft().draftHash();
        return service.startCheck(USER, COURSE, LESSON, hash);
    }

    /** The same lab on the STANDARD profile: no setup script, a recipe instead */
    private static SaveLabEnvironmentCommand saveStandard(LabRecipe recipe, SaveLabEnvironmentCommand.Step... steps) {
        return new SaveLabEnvironmentCommand("ubuntu-node", "Đề bài", "", 30, 45, List.of(new LabPreviewPort(3000, "API")), "/home/learner/app", new BigDecimal("7.5"), 3,
                List.of(steps), LabMachineProfile.STANDARD, recipe);
    }

    private LabEnvironmentValidationView startStandardCheck() {
        created();
        String hash = service.save(USER, COURSE, LESSON, saveStandard(null, step("install", "Install"), step("config", "Configure")), null)
                .draft().draftHash();
        return service.startCheck(USER, COURSE, LESSON, hash);
    }

    private LabAttempt checkAttempt() {
        return attempts.rows.values().stream().filter(a -> a.getPurpose() == LabAttemptPurpose.VALIDATE_ENVIRONMENT).findFirst().orElseThrow();
    }

    private static LabCheck.Environment passingRun() {
        return new LabCheck.Environment(true, "setup ok", 1200, List.of(
                new LabCheck.EnvironmentStep("install", false, "not installed", true, null, true, "installed"),
                new LabCheck.EnvironmentStep("config", false, "no config", true, null, true, "configured")));
    }

    private static LabRunResult resultOf(LabCheck.Environment check) {
        return new LabRunResult(LabRunOutcome.OK, null, null, List.of(), Instant.parse("2026-11-15T08:00:00Z"), Instant.parse("2026-11-15T08:01:00Z"),
                List.of(), null, List.of(), check);
    }

    @Test
    void theCheckSnapshotsTheDraftAndPublishesAnEnvironmentRunOnTheSessionQueueUnmetered() {
        LabEnvironmentValidationView view = startCheck();

        assertThat(view.status()).isEqualTo(LabCheckStatus.RUNNING);
        assertThat(view.phase()).isNull();
        assertThat(view.steps()).extracting(LabEnvironmentValidationView.Step::stepId).containsExactly("install", "config");
        assertThat(view.steps()).allSatisfy(s -> assertThat(s.before()).isNull());
        LabRelease release = releases.rows.get(view.id());
        assertThat(release.getStatus()).isEqualTo(LabReleaseStatus.CANDIDATE);
        assertThat(release.getContentHash()).isEqualTo(labs.rows.get(LESSON).getDraftHash());
        LabAttempt attempt = checkAttempt();
        assertThat(attempt.getStatus()).isEqualTo(LabAttemptStatus.QUEUED);
        assertThat(attempt.getSessionId()).isNull();
        assertThat(attempt.getUserId()).isEqualTo(USER);
        assertThat(queued).singleElement().satisfies(run -> {
            assertThat(run.isEnvironment()).isTrue();
            assertThat(run.purpose()).isEqualTo("VALIDATE_ENVIRONMENT");
            assertThat(run.attemptId()).isEqualTo(attempt.getId());
            assertThat(run.releaseId()).isEqualTo(release.getId());
            assertThat(run.runtimeId()).isEqualTo("ubuntu-node");
            assertThat(run.sessionId()).isNull();
            assertThat(run.limits().timeLimitMs()).isEqualTo((300 + 2 * (2 * 30 + 300)) * 1000);
            assertThat(run.limits().memoryLimitMb()).isEqualTo(1024);
        });
    }

    @Test
    void aVeryLongCheckIsCappedAtThirtyMinutes() {
        assertThat(service.checkTimeoutMs(20)).isEqualTo(1_800_000);
        assertThat(service.checkTimeoutMs(1)).isEqualTo((300 + 2 * 30 + 300) * 1000);
    }

    @Test
    void aStaleContentHashCannotStartACheck() {
        created();
        service.save(USER, COURSE, LESSON, save(step("a", "A")), null);

        assertThatThrownBy(() -> service.startCheck(USER, COURSE, LESSON, "old-hash")).isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).getErrorCode()).isEqualTo(ErrorCode.EDIT_CONFLICT));
        assertThat(queued).isEmpty();
    }

    @Test
    void aDraftWithoutStepsFailsTheCheckAtOnceWithNoSteps() {
        created();
        String hash = labs.rows.get(LESSON).getDraftHash();

        LabEnvironmentValidationView view = service.startCheck(USER, COURSE, LESSON, hash);

        assertThat(view.status()).isEqualTo(LabCheckStatus.FAILED);
        assertThat(view.issues()).extracting(LabEnvironmentValidationView.Issue::code).containsExactly(LabCheck.IssueCode.NO_STEPS);
        assertThat(queued).isEmpty();
    }

    @Test
    void askingAgainWhileTheCheckRunsReturnsTheSameCheck() {
        LabEnvironmentValidationView first = startCheck();

        LabEnvironmentValidationView again = service.startCheck(USER, COURSE, LESSON, first.contentHash());

        assertThat(again.id()).isEqualTo(first.id());
        assertThat(queued).hasSize(1);
    }

    @Test
    void aPassingResultValidatesTheReleaseAndTheCheckReadsPhaseBySteps() {
        LabEnvironmentValidationView started = startCheck();

        releaseService.onAttemptFinished(checkAttempt().getId(), resultOf(passingRun()));

        LabEnvironmentValidationView view = service.validation(USER, COURSE, LESSON);
        assertThat(view.id()).isEqualTo(started.id());
        assertThat(view.status()).isEqualTo(LabCheckStatus.PASSED);
        assertThat(view.phase()).isEqualTo("AFTER");
        assertThat(view.issues()).isEmpty();
        assertThat(view.setup().ok()).isTrue();
        assertThat(view.setup().timeMs()).isEqualTo(1200);
        assertThat(view.steps()).extracting(LabEnvironmentValidationView.Step::after).containsExactly(true, true);
        assertThat(view.durationMs()).isNotNull();
        assertThat(releases.rows.get(started.id()).getStatus()).isEqualTo(LabReleaseStatus.VALIDATED);
    }

    @Test
    void aPassedCheckOfTheCurrentContentIsWhatReleaseNeedsAndAFailedOneIsNot() {
        LabEnvironmentValidationView started = startStandardCheck();
        String hash = started.contentHash();
        assertThatThrownBy(() -> releaseService.publish(USER, COURSE, LESSON, hash)).isInstanceOf(ConflictException.class)
                .satisfies(e -> assertThat(((ConflictException) e).getErrorCode()).isEqualTo(ErrorCode.LAB_CHECK_NOT_PASSED));

        releaseService.onAttemptFinished(checkAttempt().getId(), resultOf(passingRun()));
        var published = releaseService.publish(USER, COURSE, LESSON, hash);

        assertThat(published.status()).isEqualTo(LabReleaseStatus.PUBLISHED);
        assertThat(labs.rows.get(LESSON).getCurrentReleaseId()).isEqualTo(started.id());
        assertThat(service.get(USER, COURSE, LESSON).releases()).hasSize(1);
    }

    @Test
    void aFailedCheckCanBeRunAgainOnTheSameContentAndTheNewCheckIsTheLatest() {
        LabEnvironmentValidationView first = startCheck();
        LabCheck.Environment broken = new LabCheck.Environment(true, null, 5, List.of(
                new LabCheck.EnvironmentStep("install", true, "already there", true, null, true, null),
                new LabCheck.EnvironmentStep("config", false, null, true, null, true, null)));
        releaseService.onAttemptFinished(checkAttempt().getId(), resultOf(broken));
        assertThat(service.validation(USER, COURSE, LESSON).status()).isEqualTo(LabCheckStatus.FAILED);

        LabEnvironmentValidationView second = service.startCheck(USER, COURSE, LESSON, first.contentHash());

        assertThat(second.id()).isNotEqualTo(first.id());
        assertThat(second.status()).isEqualTo(LabCheckStatus.RUNNING);
        assertThat(queued).hasSize(2);
        assertThat(service.validation(USER, COURSE, LESSON).id()).isEqualTo(second.id());
    }

    @Test
    void aNewContentSupersedesACheckStillRunningAndItsLateResultIsIgnored() {
        LabEnvironmentValidationView first = startCheck();
        LabAttempt firstAttempt = checkAttempt();
        String newHash = service.save(USER, COURSE, LESSON, save(step("install", "Install")), null).draft().draftHash();

        LabEnvironmentValidationView second = service.startCheck(USER, COURSE, LESSON, newHash);
        releaseService.onAttemptFinished(firstAttempt.getId(), resultOf(passingRun()));

        assertThat(releases.rows.get(first.id()).getStatus()).isEqualTo(LabReleaseStatus.REJECTED);
        assertThat(releases.rows.get(first.id()).getValidation().issues()).extracting(LabCheck.Issue::code).containsExactly(LabCheck.IssueCode.SUPERSEDED);
        assertThat(releases.rows.get(second.id()).getStatus()).isEqualTo(LabReleaseStatus.CANDIDATE);
    }

    @Test
    void aRunnerFailureRejectsTheCheckWithRunnerError() {
        startCheck();

        releaseService.onAttemptFinished(checkAttempt().getId(),
                new LabRunResult(LabRunOutcome.INTERNAL_ERROR, null, null, List.of(), Instant.now(), Instant.now()));

        LabEnvironmentValidationView view = service.validation(USER, COURSE, LESSON);
        assertThat(view.status()).isEqualTo(LabCheckStatus.FAILED);
        assertThat(view.issues()).extracting(LabEnvironmentValidationView.Issue::code).containsExactly(LabCheck.IssueCode.RUNNER_ERROR);
    }

    @Test
    void aResultWithoutTheCheckBlockIsARunnerError() {
        startCheck();

        releaseService.onAttemptFinished(checkAttempt().getId(), resultOf(null));

        assertThat(service.validation(USER, COURSE, LESSON).issues()).extracting(LabEnvironmentValidationView.Issue::code)
                .containsExactly(LabCheck.IssueCode.RUNNER_ERROR);
    }

    @Test
    void aTestMachinesSnapshotDoesNotHideTheLatestCheckOrBlockRelease() {
        LabEnvironmentValidationView started = startStandardCheck();
        releaseService.onAttemptFinished(checkAttempt().getId(), resultOf(passingRun()));
        LabRelease snapshot = new LabEnvironmentSnapshots(releases, json, clock).of(labs.rows.get(LESSON), USER);

        assertThat(snapshot.getId()).isEqualTo(started.id());
        assertThat(service.validation(USER, COURSE, LESSON).id()).isEqualTo(started.id());
        assertThat(releaseService.publish(USER, COURSE, LESSON, started.contentHash()).status()).isEqualTo(LabReleaseStatus.PUBLISHED);
    }

    @Test
    void aSnapshotWithoutACheckIsReusedByTheNextCheckAndNeverShownAsOne() {
        created();
        String hash = service.save(USER, COURSE, LESSON, save(step("a", "A")), null).draft().draftHash();
        LabRelease snapshot = new LabEnvironmentSnapshots(releases, json, clock).of(labs.rows.get(LESSON), USER);
        assertThat(service.validation(USER, COURSE, LESSON)).isNull();

        LabEnvironmentValidationView view = service.startCheck(USER, COURSE, LESSON, hash);

        assertThat(view.id()).isEqualTo(snapshot.getId());
        assertThat(releases.rows).hasSize(1);
    }

    @Test
    void theBundleTheRunnerReadsHasTheMachineAndBothScriptsOfEveryStep() {
        LabEnvironmentValidationView started = startCheck();

        var bundle = releaseService.runnerBundle(started.id());

        assertThat(bundle.kind()).isEqualTo(LabKind.ENVIRONMENT);
        assertThat(bundle.environment().imageId()).isEqualTo("ubuntu-node");
        assertThat(bundle.environment().setupScript()).isEqualTo("apt-get update");
        assertThat(bundle.environment().workDir()).isEqualTo("/home/learner/app");
        assertThat(bundle.environment().previewPort()).isEqualTo(3000);
        assertThat(bundle.steps()).extracting(s -> s.id()).containsExactly("install", "config");
        assertThat(bundle.steps().get(0).checkScript()).isEqualTo("check Install");
        assertThat(bundle.steps().get(0).solveScript()).isEqualTo("solve Install");
        assertThat(bundle.timeLimitMs()).isEqualTo(30_000);
        assertThat(bundle.memoryLimitMb()).isEqualTo(1024);
        assertThat(bundle.cases()).isEmpty();
        assertThat(SECRET_CHECK).isNotBlank();
    }

    private static SaveLabEnvironmentCommand withRecipe(String imageId, LabMachineProfile profile, String setupScript, LabRecipe recipe) {
        return new SaveLabEnvironmentCommand(imageId, null, setupScript, null, null, null, null, null, null, List.of(), profile, recipe);
    }

    private static LabRecipe recipeOf(List<String> packages, List<LabRecipe.Service> services, List<LabRecipe.File> files, String script) {
        return new LabRecipe(packages, services, files, script);
    }

    private static LabRecipe filesOnly(String... paths) {
        return recipeOf(List.of(), List.of(), java.util.Arrays.stream(paths).map(p -> new LabRecipe.File(p, "x", false)).toList(), "");
    }

    private ErrorCode saveCode(SaveLabEnvironmentCommand command) {
        if (labs.rows.isEmpty()) {
            created();
        }
        try {
            service.save(USER, COURSE, LESSON, command, null);
        } catch (RuntimeException e) {
            return ((com.cinx.common.exception.ErrorCodedException) e).getErrorCode();
        }
        return null;
    }

    @Test
    void aNewDraftIsStandardWithAnEmptyRecipeAndTheViewSaysWhatThePlanAllows() {
        when(features.hasFeature(any(), eq("studio.lab.environment.root"), any())).thenReturn(false);

        LabEnvironmentAuthoringView view = created();

        assertThat(view.draft().profile()).isEqualTo(LabMachineProfile.STANDARD);
        assertThat(view.draft().recipe()).isEqualTo(LabRecipe.EMPTY);
        assertThat(view.rootAllowed()).isFalse();
        assertThat(view.testMachineMinutesLeft()).isEqualTo(120L);
        when(features.hasFeature(any(), eq("studio.lab.environment.root"), any())).thenReturn(true);
        when(features.allowance(any(), eq(LabMinuteQuota.TEST_MINUTES), any())).thenReturn(Optional.of(Long.MAX_VALUE));
        LabEnvironmentAuthoringView again = service.get(USER, COURSE, LESSON);
        assertThat(again.rootAllowed()).isTrue();
        assertThat(again.testMachineMinutesLeft()).isNull();
    }

    @Test
    void aStandardDraftCannotCarryASetupScriptAndNothingIsStored() {
        created();

        assertThatThrownBy(() -> service.save(USER, COURSE, LESSON, withRecipe(null, LabMachineProfile.STANDARD, "apt-get install -y nginx", null), null))
                .isInstanceOf(BadRequestException.class).satisfies(e -> {
                    assertThat(((BadRequestException) e).getErrorCode()).isEqualTo(ErrorCode.LAB_SETUP_NEEDS_ROOT);
                    assertThat(((BadRequestException) e).getProperties().get("errors").toString()).contains("setupScript");
                });
        assertThat(labs.rows.get(LESSON).getSetupScript()).isEmpty();
        assertThat(saveCode(withRecipe(null, null, " \n ", null))).isNull();
    }

    @Test
    void rootNeedsTheFeatureOnSaveCheckAndTheStoredRootDraftToo() {
        created();
        when(features.hasFeature(any(), eq("studio.lab.environment.root"), any())).thenReturn(false);

        assertThat(saveCode(withRecipe(null, LabMachineProfile.ROOT, "id", null))).isEqualTo(ErrorCode.FEATURE_NOT_ENTITLED);
        assertThat(labs.rows.get(LESSON).getMachineProfile()).isEqualTo(LabMachineProfile.STANDARD);
        when(features.hasFeature(any(), eq("studio.lab.environment.root"), any())).thenReturn(true);
        String hash = service.save(USER, COURSE, LESSON, save(step("a", "A")), null).draft().draftHash();
        when(features.hasFeature(any(), eq("studio.lab.environment.root"), any())).thenReturn(false);

        assertThat(saveCode(withRecipe(null, null, "id", null))).isEqualTo(ErrorCode.FEATURE_NOT_ENTITLED);
        assertThatThrownBy(() -> service.startCheck(USER, COURSE, LESSON, hash)).isInstanceOf(com.cinx.common.exception.ForbiddenException.class);
        assertThat(queued).isEmpty();
    }

    @Test
    void aRootDraftCanBeDowngradedToStandardWithoutThePlan() {
        created();
        service.save(USER, COURSE, LESSON, save(step("a", "A")), null);
        when(features.hasFeature(any(), eq("studio.lab.environment.root"), any())).thenReturn(false);

        LabEnvironmentAuthoringView view = service.save(USER, COURSE, LESSON, withRecipe(null, LabMachineProfile.STANDARD, "", null), null);

        assertThat(view.draft().profile()).isEqualTo(LabMachineProfile.STANDARD);
        assertThat(view.draft().setupScript()).isEmpty();
    }

    @Test
    void aValidRecipeIsStoredReturnedAndKeptWhenALaterSaveLeavesItOut() {
        created();
        LabRecipe recipe = recipeOf(List.of("curl", "jq", "curl"), List.of(new LabRecipe.Service("nginx", true), new LabRecipe.Service("redis", false)),
                List.of(new LabRecipe.File("app/server.js", "console.log(1)", true), new LabRecipe.File("README.md", "# hi", false)), "git clone x && npm i");

        LabEnvironmentDraftView draft = service.save(USER, COURSE, LESSON, withRecipe("ubuntu-node", LabMachineProfile.STANDARD, "", recipe), null).draft();

        assertThat(draft.recipe().packages()).containsExactly("curl", "jq");
        assertThat(draft.recipe().services()).containsExactly(new LabRecipe.Service("nginx", true), new LabRecipe.Service("redis", false));
        assertThat(draft.recipe().files()).extracting(LabRecipe.File::path).containsExactly("app/server.js", "README.md");
        assertThat(draft.recipe().learnerScript()).isEqualTo("git clone x && npm i");
        LabEnvironmentDraftView later = service.save(USER, COURSE, LESSON, withRecipe(null, null, "", null), null).draft();
        assertThat(later.recipe()).isEqualTo(draft.recipe());
        assertThat(later.profile()).isEqualTo(LabMachineProfile.STANDARD);
        LabEnvironmentDraftView cleared = service.save(USER, COURSE, LESSON, withRecipe(null, null, "", LabRecipe.EMPTY), null).draft();
        assertThat(cleared.recipe().isEmpty()).isTrue();
    }

    @Test
    void theRecipeIsHeldToTheCatalogNamingTheOffendingField() {
        LabRecipe bad = recipeOf(List.of("curl", "emacs", "wget"), List.of(new LabRecipe.Service("mysql", true), new LabRecipe.Service("postgresql", true),
                new LabRecipe.Service("redis", true), new LabRecipe.Service("redis", true)), List.of(), "");

        List<String> fields = errorsOf(withRecipe(null, LabMachineProfile.STANDARD, "", bad)).stream().map(FieldValidationError::field).toList();

        assertThat(fields).containsExactlyInAnyOrder("recipe.packages[1]", "recipe.services[0].id", "recipe.services[1].id", "recipe.services[3].id");
    }

    @Test
    void aServiceMustBeOfferedOnTheImageOfTheDraftAfterTheSave() {
        LabRecipe postgres = recipeOf(List.of(), List.of(new LabRecipe.Service("postgresql", true)), List.of(), "");
        assertThat(errorsOf(withRecipe(null, LabMachineProfile.STANDARD, "", postgres))).extracting(FieldValidationError::field)
                .containsExactly("recipe.services[0].id");

        assertThat(errorsOf(withRecipe("ubuntu-postgres", LabMachineProfile.STANDARD, "", postgres))).isEmpty();
        assertThat(labs.rows.get(LESSON).getRecipe().services()).extracting(LabRecipe.Service::id).containsExactly("postgresql");
        assertThat(errorsOf(withRecipe("ubuntu-base", LabMachineProfile.STANDARD, "", postgres))).extracting(FieldValidationError::field)
                .containsExactly("recipe.services[0].id");
    }

    @Test
    void aFilePathIsRelativeInsideTheWorkDirWithoutDotDotOrRepeats() {
        List<String> bad = List.of("/etc/passwd", "../x", "a/../../x", "a//b", "./a", "a/./b", "a\\b", "", "trailing/", "sp ace", "x".repeat(201));
        for (String path : bad) {
            assertThat(errorsOf(withRecipe(null, LabMachineProfile.STANDARD, "", filesOnly(path)))).as(path).extracting(FieldValidationError::field)
                    .containsExactly("recipe.files[0].path");
        }
        assertThat(errorsOf(withRecipe(null, LabMachineProfile.STANDARD, "", filesOnly("a/b.txt", ".env.example", "src/app-1.js")))).isEmpty();
        assertThat(errorsOf(withRecipe(null, LabMachineProfile.STANDARD, "", filesOnly("a.txt", "b.txt", "a.txt")))).extracting(FieldValidationError::field)
                .containsExactly("recipe.files[2].path");
    }

    @Test
    void theAppIsOneLineInAPlainFolderOnAPort() {
        LabRecipe.App bad = new LabRecipe.App("node a.js\nrm -rf ~", "../etc", 70000);
        LabRecipe recipe = new LabRecipe(List.of(), List.of(), List.of(), "", bad);
        assertThat(errorsOf(withRecipe(null, LabMachineProfile.STANDARD, "", recipe))).extracting(FieldValidationError::field)
                .containsExactlyInAnyOrder("recipe.app.command", "recipe.app.dir", "recipe.app.port");
        LabRecipe good = new LabRecipe(List.of(), List.of(), List.of(), "", new LabRecipe.App("node server.js", "app", 3000));
        assertThat(errorsOf(withRecipe(null, LabMachineProfile.STANDARD, "", good))).isEmpty();
    }

    @Test
    void theRecipeSizesAreHeldToTheCatalogLimits() {
        var limits = catalog.recipe();
        LabRecipe big = recipeOf(List.of("curl"), List.of(),
                List.of(new LabRecipe.File("a", repeat(limits.maxFileBytes() + 1), false)), repeat(limits.maxLearnerScriptBytes() + 1));
        assertThat(errorsOf(withRecipe(null, LabMachineProfile.STANDARD, "", big))).extracting(FieldValidationError::field)
                .containsExactlyInAnyOrder("recipe.files[0].content", "recipe.learnerScript");

        assertThat(errorsOf(withRecipe(null, LabMachineProfile.STANDARD, "", recipeOf(limits.packages().subList(0, limits.maxPackages()), List.of(), List.of(), "")))).isEmpty();
        assertThat(limits.maxPackages()).isEqualTo(30);
        LabRecipe manyFiles = recipeOf(List.of(), List.of(), java.util.stream.IntStream.range(0, 51).mapToObj(i -> new LabRecipe.File("f" + i, "", false)).toList(), "");
        assertThat(errorsOf(withRecipe(null, LabMachineProfile.STANDARD, "", manyFiles))).extracting(FieldValidationError::field).containsExactly("recipe.files");
        assertThat(saveCode(withRecipe(null, LabMachineProfile.STANDARD, "", recipeOf(List.of(), List.of(), List.of(), repeat(limits.maxLearnerScriptBytes()))))).isNull();
    }

    @Test
    void aRootDraftMayCarryARecipeToo() {
        created();

        LabEnvironmentDraftView draft = service.save(USER, COURSE, LESSON, new SaveLabEnvironmentCommand(null, null, "echo root", null, null, null, null, null,
                null, List.of(), LabMachineProfile.ROOT, recipeOf(List.of("jq"), List.of(), List.of(), "")), null).draft();

        assertThat(draft.profile()).isEqualTo(LabMachineProfile.ROOT);
        assertThat(draft.recipe().packages()).containsExactly("jq");
        assertThat(errorsOf(withRecipe(null, LabMachineProfile.ROOT, "echo", recipeOf(List.of("emacs"), List.of(), List.of(), "")))).hasSize(1);
    }

    @Test
    void theContentHashCoversTheProfileAndEveryPartOfTheRecipe() {
        LabLesson lab = LabEnvironmentFixtures.environmentLab(LESSON, COURSE);
        String base = LabContentHash.of(lab);
        List<String> variants = new ArrayList<>();
        lab.setMachineProfile(LabMachineProfile.STANDARD);
        variants.add(LabContentHash.of(lab));
        lab.setMachineProfile(LabMachineProfile.ROOT);
        lab.setRecipe(recipeOf(List.of("curl"), List.of(), List.of(), ""));
        variants.add(LabContentHash.of(lab));
        lab.setRecipe(recipeOf(List.of(), List.of(new LabRecipe.Service("nginx", true)), List.of(), ""));
        variants.add(LabContentHash.of(lab));
        lab.setRecipe(recipeOf(List.of(), List.of(new LabRecipe.Service("nginx", false)), List.of(), ""));
        variants.add(LabContentHash.of(lab));
        lab.setRecipe(recipeOf(List.of(), List.of(), List.of(new LabRecipe.File("a", "1", false)), ""));
        variants.add(LabContentHash.of(lab));
        lab.setRecipe(recipeOf(List.of(), List.of(), List.of(new LabRecipe.File("a", "1", true)), ""));
        variants.add(LabContentHash.of(lab));
        lab.setRecipe(recipeOf(List.of(), List.of(), List.of(), "npm i"));
        variants.add(LabContentHash.of(lab));

        assertThat(variants).doesNotContain(base).doesNotHaveDuplicates();
        lab.setRecipe(LabRecipe.EMPTY);
        assertThat(LabContentHash.of(lab)).isEqualTo(base);
    }

    @Test
    void theRecipeHashIsTheSha256OfTheImageIdAndTheCanonicalRecipeAndNullWhenEmpty() throws Exception {
        LabRecipe a = recipeOf(List.of("jq", "curl"), List.of(new LabRecipe.Service("redis", true), new LabRecipe.Service("nginx", true)),
                List.of(new LabRecipe.File("b", "2", false), new LabRecipe.File("a", "1", true)), "echo hi");
        LabRecipe reordered = recipeOf(List.of("curl", "jq", "jq"), List.of(new LabRecipe.Service("nginx", true), new LabRecipe.Service("redis", true)),
                List.of(new LabRecipe.File("a", "1", true), new LabRecipe.File("b", "2", false)), "echo hi");

        String hash = LabRecipeHash.of("ubuntu-base", a);

        assertThat(hash).hasSize(64).isEqualTo(LabRecipeHash.of("ubuntu-base", reordered));
        assertThat(LabRecipeHash.canonical(a)).isEqualTo("{\"files\":[{\"content\":\"1\",\"executable\":true,\"path\":\"a\"},"
                + "{\"content\":\"2\",\"executable\":false,\"path\":\"b\"}],\"learnerScript\":\"echo hi\",\"packages\":[\"curl\",\"jq\"],"
                + "\"services\":[{\"id\":\"nginx\",\"learnerEditable\":true},{\"id\":\"redis\",\"learnerEditable\":true}]}");
        byte[] expected = java.security.MessageDigest.getInstance("SHA-256")
                .digest(("ubuntu-base" + LabRecipeHash.canonical(a)).getBytes(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(hash).isEqualTo(java.util.HexFormat.of().formatHex(expected));
        assertThat(LabRecipeHash.of("ubuntu-node", a)).isNotEqualTo(hash);
        assertThat(LabRecipeHash.of("ubuntu-base", recipeOf(List.of("jq"), List.of(), List.of(), ""))).isNotEqualTo(hash);
        assertThat(LabRecipeHash.of("ubuntu-base", LabRecipe.EMPTY)).isNull();
        assertThat(LabRecipeHash.of("ubuntu-base", null)).isNull();
    }

    @Test
    void theRunnerBundleCarriesTheProfileTheRecipeAndItsHash() {
        created();
        LabRecipe recipe = recipeOf(List.of("curl"), List.of(new LabRecipe.Service("nginx", true)), List.of(new LabRecipe.File("a.txt", "hi", false)), "echo");
        service.save(USER, COURSE, LESSON, new SaveLabEnvironmentCommand("ubuntu-node", null, "", null, null, null, null, null, null,
                List.of(step("a", "A")), LabMachineProfile.STANDARD, recipe), null);
        String hash = labs.rows.get(LESSON).getDraftHash();

        var bundle = releaseService.runnerBundle(service.startCheck(USER, COURSE, LESSON, hash).id());

        assertThat(bundle.environment().profile()).isEqualTo(LabMachineProfile.STANDARD);
        assertThat(bundle.environment().recipe()).isEqualTo(recipe);
        assertThat(bundle.environment().recipeHash()).isEqualTo(LabRecipeHash.of("ubuntu-node", recipe));
        assertThat(bundle.environment().setupScript()).isEmpty();
    }

    @Test
    void aBundleStoredBeforeTheProfilesReadsAsRootWithASetupScriptAndStandardWithout() throws Exception {
        var legacyRoot = json.readValue("{\"imageId\":\"ubuntu-base\",\"setupScript\":\"useradd x\",\"sessionMinutes\":60,\"workDir\":\"/home/learner/lab\"}",
                com.cinx.learning.lab.application.query.LabBundle.Environment.class);
        var legacyPlain = json.readValue("{\"imageId\":\"ubuntu-base\",\"setupScript\":\"\",\"sessionMinutes\":60,\"workDir\":\"/home/learner/lab\"}",
                com.cinx.learning.lab.application.query.LabBundle.Environment.class);

        assertThat(legacyRoot.profile()).isEqualTo(LabMachineProfile.ROOT);
        assertThat(legacyRoot.recipe()).isEqualTo(LabRecipe.EMPTY);
        assertThat(legacyRoot.recipeHash()).isNull();
        assertThat(legacyPlain.profile()).isEqualTo(LabMachineProfile.STANDARD);
    }

    @Test
    void theCatalogOffersThePackagesTheServicesAndTheLimitsOfTheRecipe() {
        var catalogView = service.catalog();

        assertThat(catalogView.images()).hasSize(5);
        assertThat(catalogView.recipe().packages()).contains("curl", "jq", "ripgrep").doesNotContain("emacs");
        assertThat(catalogView.recipe().services()).extracting(x -> x.id())
                .containsExactly("nginx", "apache2", "redis", "postgresql", "mariadb", "memcached", "rabbitmq", "mosquitto");
        var nginx = catalogView.recipe().services().get(0);
        assertThat(nginx.label()).isEqualTo("nginx");
        assertThat(nginx.images()).isNull();
        assertThat(nginx.editable()).contains("/etc/nginx/sites-available", "/var/www/html");
        assertThat(nginx.ports()).containsExactly(80, 443);
        assertThat(catalogView.recipe().services().get(3).images()).containsExactly("ubuntu-postgres");
        assertThat(catalogView.recipe().services()).allSatisfy(x -> assertThat(x.description()).isNotBlank());
        assertThat(catalogView.recipe().packageInfo()).filteredOn(p -> p.name().equals("curl")).singleElement()
                .satisfies(p -> assertThat(p.category()).isEqualTo("network")).satisfies(p -> assertThat(p.preinstalled()).contains("ubuntu-base"));
        assertThat(catalogView.recipe().limits().maxAppCommandChars()).isEqualTo(500);
        assertThat(catalogView.recipe().limits().maxPackages()).isEqualTo(30);
        assertThat(catalogView.recipe().limits().maxFiles()).isEqualTo(50);
        assertThat(catalogView.recipe().limits().maxFileBytes()).isEqualTo(262144);
        assertThat(catalogView.recipe().limits().maxLearnerScriptBytes()).isEqualTo(32768);
    }
}
