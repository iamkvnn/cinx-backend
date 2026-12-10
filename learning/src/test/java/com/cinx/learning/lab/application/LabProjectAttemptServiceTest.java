package com.cinx.learning.lab.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.entitlement.application.SubscriptionFeatureAccess;
import com.cinx.learning.lab.application.event.LabRunRequested;
import com.cinx.learning.lab.application.query.LabBundle;
import com.cinx.learning.lab.application.query.LabProjectAttemptView;
import com.cinx.learning.lab.application.query.LabProjectLearnerView;
import com.cinx.learning.lab.domain.LabAttempt;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.cinx.learning.lab.domain.LabRunOutcome;
import com.cinx.learning.lab.domain.LabRunResult;
import com.cinx.learning.lab.domain.LabTestStatus;
import com.cinx.learning.progress.application.ILearningProgressService;
import com.cinx.learning.progress.application.ProgressLookup;
import com.cinx.learning.progress.application.command.UpdateLearningItemCommand;
import com.cinx.learning.progress.application.query.LearningItemProgressInfo;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static com.cinx.learning.lab.application.LabProjectFixtures.*;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class LabProjectAttemptServiceTest {
    private static final String LEARNER = "learner-1";
    private static final String COURSE = "course-1";
    private static final String LESSON = "lesson-stable-7";
    private static final LocalDateTime NOW = LocalDateTime.of(2026, 11, 15, 8, 0);

    private final ObjectMapper json = new ObjectMapper();
    private final LabFakes.Labs labs = new LabFakes.Labs();
    private final LabFakes.Releases releases = new LabFakes.Releases();
    private final LabFakes.Attempts attempts = new LabFakes.Attempts();
    private final LabFakes.Workspaces workspaces = new LabFakes.Workspaces();
    private final LabFakes.Ledger ledger = new LabFakes.Ledger();
    private final ILearningProgressService progress = mock(ILearningProgressService.class);
    private final ProgressLookup progressLookup = mock(ProgressLookup.class);
    private final List<LabRunRequested> queued = new ArrayList<>();
    private LabAttemptService base;
    private LabProjectAttemptService service;
    private LabRelease published;

    @BeforeEach
    void setUp() throws Exception {
        Clock clock = Clock.fixed(NOW.toInstant(ZoneOffset.UTC), ZoneOffset.UTC);
        SubscriptionFeatureAccess features = mock(SubscriptionFeatureAccess.class);
        when(features.allowance(eq(LEARNER), eq(LabRunQuota.RUNS), any())).thenReturn(Optional.of(300L));
        when(progressLookup.itemProgress(LESSON, LEARNER)).thenReturn(Optional.of(mock(LearningItemProgressInfo.class)));
        LabRunQuota quota = new LabRunQuota(ledger, features, clock);
        base = new LabAttemptService(mock(ILessonService.class), labs, releases, attempts, workspaces, new LabRuntimeCatalog(), quota, queued::add,
                mock(LabReleaseService.class), progress, progressLookup, json, clock);
        service = new LabProjectAttemptService(base, attempts, workspaces, new LabStackCatalog(), quota, queued::add, clock);
        LabLesson lab = labs.save(projectLab(LESSON, COURSE));
        lab.setMaxSubmissions(null);
        List<LabBundle.ProjectTest> tests = List.of(new LabBundle.ProjectTest(VISIBLE_A, "tests/books.test.js", "lists books", false),
                new LabBundle.ProjectTest(VISIBLE_B, "tests/books.test.js", "finds one", false),
                new LabBundle.ProjectTest(HIDDEN, HIDDEN_FILE, "TOP-SECRET hidden name", true));
        published = releases.save(LabRelease.builder().lessonId(LESSON).number(1).contentHash("hash-1")
                .bundle(json.writeValueAsString(LabBundle.of(lab).withTests(tests))).status(LabReleaseStatus.PUBLISHED)
                .createdBy("instructor-1").createdAt(NOW).build());
    }

    private static Map<String, String> files(String... pairs) {
        Map<String, String> files = new LinkedHashMap<>();
        for (int i = 0; i < pairs.length; i += 2) {
            files.put(pairs[i], pairs[i + 1]);
        }
        return files;
    }

    private LabAttempt only() {
        return attempts.rows.values().iterator().next();
    }

    private void finishAttempt(String attemptId, LabRunResult result) {
        base.complete(attemptId, result);
    }

    private void assertNothingHiddenIn(Object payload) throws Exception {
        assertThat(json.findAndRegisterModules().writeValueAsString(payload))
                .doesNotContain("TOP-SECRET").doesNotContain("secret.test.js").doesNotContain(HIDDEN_MESSAGE).doesNotContain("hidden test source");
    }

    @Test
    void theViewHasNoHiddenFileNorSolutionAndOnlyCountsHiddenTests() throws Exception {
        LabProjectLearnerView view = service.view(LEARNER, LESSON);

        assertThat(view.kind().name()).isEqualTo("PROJECT");
        assertThat(view.releaseId()).isEqualTo(published.getId());
        assertThat(view.files()).extracting(LabProjectLearnerView.File::path)
                .containsExactly("package.json", "vitest.config.js", "src/books.js", "src/seed.js", "tests/books.test.js");
        assertThat(view.files()).filteredOn(f -> f.role() == LabFileRole.EDITABLE).singleElement()
                .satisfies(f -> assertThat(f.content()).contains("TODO").doesNotContain("return [1]"));
        assertThat(view.visibleTests()).extracting(LabProjectLearnerView.TestRef::id).containsExactly(VISIBLE_A, VISIBLE_B);
        assertThat(view.hiddenTestCount()).isEqualTo(1);
        assertThat(view.timeLimitSec()).isEqualTo(120);
        assertThat(view.stack().id()).isEqualTo("node-api");
        assertThat(view.stack().libraries()).isNotEmpty();
        assertThat(view.ownFiles().maxCount()).isEqualTo(20);
        assertThat(view.ownFiles().maxTotalKb()).isEqualTo(1024);
        assertThat(view.runsLeftThisMonth()).isEqualTo(300);
        assertNothingHiddenIn(view);
        assertThat(json.writeValueAsString(view)).doesNotContain("return [1]");
    }

    @Test
    void aRunCarriesTheEditablePathsFallingBackToTheirStartersAndTheLearnersOwnFiles() {
        var attempt = service.run(LEARNER, LESSON, files("src/helper.js", "export const h = 1;"));

        assertThat(attempt.status()).isEqualTo(LabAttemptStatus.QUEUED);
        LabRunRequested request = queued.getFirst();
        assertThat(request.isProject()).isTrue();
        assertThat(request.kind()).isEqualTo("PROJECT");
        assertThat(request.purpose()).isEqualTo("RUN");
        assertThat(request.runtimeId()).isEqualTo("node-api");
        assertThat(request.source()).isEmpty();
        assertThat(request.caseIds()).isEmpty();
        assertThat(request.files()).containsOnlyKeys("src/books.js", "src/helper.js");
        assertThat(request.files().get("src/books.js")).contains("TODO");
        assertThat(request.limits().timeLimitMs()).isEqualTo(120_000);
        assertThat(only().getFiles()).isEqualTo(request.files());
        assertThat(only().getRuntimeId()).isEqualTo("node-api");
        assertThat(ledger.holds).hasSize(1);
        assertThat(workspaces.find(LEARNER, LESSON, "node-api").orElseThrow().getFiles()).containsEntry("src/helper.js", "export const h = 1;");
    }

    @Test
    void anEditedFileReplacesItsStarter() {
        service.run(LEARNER, LESSON, files("src/books.js", "export const mine = 2;"));

        assertThat(queued.getFirst().files()).containsEntry("src/books.js", "export const mine = 2;");
    }

    @Test
    void aFixedPathIsRefusedByTheWorkspaceAndByRuns() {
        for (String fixed : List.of("package.json", "vitest.config.js", "src/seed.js", "tests/books.test.js", HIDDEN_FILE, "Tests/Books.test.js", "PACKAGE.JSON")) {
            assertThatThrownBy(() -> service.saveWorkspace(LEARNER, LESSON, files(fixed, "x"))).as(fixed).isInstanceOf(BadRequestException.class);
            assertThatThrownBy(() -> service.run(LEARNER, LESSON, files(fixed, "x"))).as(fixed).isInstanceOf(BadRequestException.class);
            assertThatThrownBy(() -> service.submit(LEARNER, LESSON, files(fixed, "x"), "key-" + fixed)).as(fixed).isInstanceOf(BadRequestException.class);
        }
        assertThat(queued).isEmpty();
        assertThat(workspaces.rows).isEmpty();
        assertThat(ledger.holds).isEmpty();
    }

    @Test
    void ownFilesFollowThePathExtensionAndCountRules() {
        for (String bad : List.of("../x.js", "/etc/x.js", "src/a b/../x.js", "src/run.sh", "noextension", "src/books.js/inner.js", "src")) {
            assertThatThrownBy(() -> service.saveWorkspace(LEARNER, LESSON, files(bad, "x"))).as(bad).isInstanceOf(BadRequestException.class);
        }
        service.saveWorkspace(LEARNER, LESSON, files("src/ok.js", "x", "notes.md", "# n"));

        Map<String, String> many = new LinkedHashMap<>();
        for (int i = 0; i < 21; i++) {
            many.put("src/f" + i + ".js", "x");
        }
        assertThatThrownBy(() -> service.saveWorkspace(LEARNER, LESSON, many)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.saveWorkspace(LEARNER, LESSON, files("src/big.js", "x".repeat(262_145)))).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.saveWorkspace(LEARNER, LESSON, null)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void theWorkspaceComesBackInTheView() {
        service.saveWorkspace(LEARNER, LESSON, files("src/books.js", "mine", "src/own.js", "own"));

        assertThat(service.view(LEARNER, LESSON).workspace()).containsEntry("src/books.js", "mine").containsEntry("src/own.js", "own");
    }

    @Test
    void aRunShowsTheVisibleTestsWithMessagesAndTheBuildLogButNeverAHiddenOne() throws Exception {
        String id = service.run(LEARNER, LESSON, files()).id();
        finishAttempt(id, run(LabRunOutcome.OK, "vitest output", test(VISIBLE_A, LabTestStatus.FAILED, "expected 1 got 2"),
                test(VISIBLE_B, LabTestStatus.PASSED, null), test(HIDDEN, LabTestStatus.FAILED, HIDDEN_MESSAGE)));

        LabProjectAttemptView view = service.attempt(LEARNER, id);

        assertThat(view.status()).isEqualTo(LabAttemptStatus.DONE);
        assertThat(view.outcome()).isEqualTo(LabRunOutcome.OK);
        assertThat(view.buildLog()).isEqualTo("vitest output");
        assertThat(view.tests()).extracting(LabProjectAttemptView.Test::testId).containsExactly(VISIBLE_A, VISIBLE_B);
        assertThat(view.tests().getFirst().message()).isEqualTo("expected 1 got 2");
        assertThat(view.tests().getFirst().name()).isEqualTo("lists books");
        assertThat(view.score()).isNull();
        assertThat(view.passed()).isNull();
        assertThat(view.passedTests()).isNull();
        assertThat(view.totalTests()).isNull();
        assertThat(view.durationMs()).isEqualTo(9000L);
        assertNothingHiddenIn(view);
        assertThat(only().getScore()).isNull();
    }

    @Test
    void aSubmitScoresOverTheReleasesListAndShowsNoTextAtAll() throws Exception {
        String id = service.submit(LEARNER, LESSON, files(), "key-1").id();
        finishAttempt(id, run(LabRunOutcome.OK, "SECRET build output with TOP-SECRET", test(VISIBLE_A, LabTestStatus.PASSED, "msg"),
                test(VISIBLE_B, LabTestStatus.FAILED, "learner-visible msg must not travel"), test(HIDDEN, LabTestStatus.PASSED, null)));

        LabProjectAttemptView view = service.attempt(LEARNER, id);

        assertThat(view.score()).isEqualByComparingTo("6.67");
        assertThat(view.passed()).isTrue();
        assertThat(view.passedTests()).isEqualTo(2);
        assertThat(view.totalTests()).isEqualTo(3);
        assertThat(view.buildLog()).isNull();
        assertThat(view.tests()).extracting(LabProjectAttemptView.Test::testId).containsExactly(VISIBLE_A, VISIBLE_B);
        assertThat(view.tests()).allSatisfy(t -> assertThat(t.message()).isNull());
        assertThat(view.tests()).extracting(LabProjectAttemptView.Test::status).containsExactly(LabTestStatus.PASSED, LabTestStatus.FAILED);
        assertNothingHiddenIn(view);
        assertThat(json.writeValueAsString(view)).doesNotContain("SECRET build output").doesNotContain("must not travel");
        verify(progress).updateLearningItemProgress(eq(LEARNER), eq(LESSON), any(UpdateLearningItemCommand.class));
        assertThat(ledger.holds.values()).containsOnly("SETTLED");
    }

    @Test
    void aTestMissingFromTheReportCountsAsFailedAndAnUnknownOneIsIgnored() {
        String id = service.submit(LEARNER, LESSON, files(), "key-1").id();
        finishAttempt(id, run(LabRunOutcome.OK, "", test(VISIBLE_A, LabTestStatus.PASSED, null),
                test("tests/books.test.js::forged extra", LabTestStatus.PASSED, null), test("tests/own.test.js::mine", LabTestStatus.PASSED, null)));

        LabProjectAttemptView view = service.attempt(LEARNER, id);

        assertThat(view.score()).isEqualByComparingTo("3.33");
        assertThat(view.passed()).isFalse();
        assertThat(view.passedTests()).isEqualTo(1);
        assertThat(view.totalTests()).isEqualTo(3);
        assertThat(view.tests()).extracting(LabProjectAttemptView.Test::testId).containsExactly(VISIBLE_A);
    }

    @Test
    void aSubmitThatDoesNotBuildScoresZeroAndSaysSoWithoutText() throws Exception {
        String id = service.submit(LEARNER, LESSON, files(), "key-1").id();
        finishAttempt(id, run(LabRunOutcome.BUILD_ERROR, "SyntaxError near TOP-SECRET"));

        LabProjectAttemptView view = service.attempt(LEARNER, id);

        assertThat(view.outcome()).isEqualTo(LabRunOutcome.BUILD_ERROR);
        assertThat(view.score()).isEqualByComparingTo("0");
        assertThat(view.passed()).isFalse();
        assertThat(view.buildLog()).isNull();
        assertThat(view.tests()).isEmpty();
        assertNothingHiddenIn(view);
    }

    @Test
    void aRunnerFailureGivesTheRunBackAndScoresNothing() {
        String id = service.submit(LEARNER, LESSON, files(), "key-1").id();
        finishAttempt(id, new LabRunResult(LabRunOutcome.INTERNAL_ERROR, null, null, List.of(), null, null));

        assertThat(only().getStatus()).isEqualTo(LabAttemptStatus.ERROR);
        assertThat(only().getScore()).isNull();
        assertThat(ledger.holds.values()).containsOnly("RELEASED");
    }

    @Test
    void aSubmitNeedsItsIdempotencyKeyAndAReplayReturnsTheSameAttempt() {
        assertThatThrownBy(() -> service.submit(LEARNER, LESSON, files(), null)).isInstanceOf(BadRequestException.class);

        String first = service.submit(LEARNER, LESSON, files("src/a.js", "1"), "key-1").id();
        String again = service.submit(LEARNER, LESSON, files("src/a.js", "1"), "key-1").id();

        assertThat(again).isEqualTo(first);
        assertThat(queued).hasSize(1);
        assertThatThrownBy(() -> service.submit(LEARNER, LESSON, files("src/a.js", "2"), "key-1"))
                .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.IDEMPOTENCY_KEY_REUSED));
    }

    @Test
    void theHistoryCountsOverEveryTestOfASubmissionAndNothingForARun() {
        String run = service.run(LEARNER, LESSON, files()).id();
        finishAttempt(run, allPass());
        attempts.rows.get(run).setCreatedAt(NOW.minusMinutes(5));
        String submit = service.submit(LEARNER, LESSON, files(), "key-1").id();
        finishAttempt(submit, allPass());

        var history = service.attempts(LEARNER, LESSON);

        assertThat(history).hasSize(2);
        assertThat(history).filteredOn(h -> h.id().equals(submit)).singleElement().satisfies(h -> {
            assertThat(h.passedTests()).isEqualTo(3);
            assertThat(h.totalTests()).isEqualTo(3);
            assertThat(h.score()).isEqualByComparingTo("10");
        });
        assertThat(history).filteredOn(h -> h.id().equals(run)).singleElement().satisfies(h -> assertThat(h.totalTests()).isNull());
    }

    @Test
    void theKindTellsTheControllerWhichServiceAnswers() {
        assertThat(base.kindOfLesson(LEARNER, LESSON).name()).isEqualTo("PROJECT");
        String id = service.run(LEARNER, LESSON, files()).id();
        assertThat(base.kindOfAttempt(LEARNER, id).name()).isEqualTo("PROJECT");
    }
}
