package com.cinx.learning.lab.application;

import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.lab.application.event.LabRunRequested;
import com.cinx.learning.lab.application.query.LabCheckView;
import com.cinx.learning.lab.application.query.LabReleaseView;
import com.cinx.learning.lab.domain.LabAttempt;
import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptRepository;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabCaseStatus;
import com.cinx.learning.lab.domain.LabCheck;
import com.cinx.learning.lab.domain.LabCheckStatus;
import com.cinx.learning.lab.domain.LabLanguage;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabLessonRepository;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabReleaseRepository;
import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.cinx.learning.lab.domain.LabRunOutcome;
import com.cinx.learning.lab.domain.LabRunResult;
import com.cinx.learning.lab.domain.LabSignature;
import com.cinx.learning.lab.domain.LabTestCase;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class LabReleaseServiceTest {
    private static final String USER = "instructor-1";
    private static final String LESSON = "lesson-stable-7";
    private static final LabSignature SIG = new LabSignature("twice", List.of(new LabSignature.Param("n", "int")), "int");

    private final LabFakes.Labs labs = new LabFakes.Labs();
    private final LabFakes.Releases releases = new LabFakes.Releases();
    private final LabFakes.Attempts attempts = new LabFakes.Attempts();
    private final List<LabRunRequested> queued = new ArrayList<>();
    private LabReleaseService service;

    @BeforeEach
    void setUp() {
        Clock clock = Clock.fixed(Instant.parse("2026-11-15T08:00:00Z"), ZoneOffset.UTC);
        service = new LabReleaseService(mock(ILessonService.class), labs, releases, attempts, new LabRuntimeCatalog(), queued::add, mock(LabRootAccess.class),
                new ObjectMapper(), clock);
    }

    /** Two languages with solutions, a third without; one locked test, two to be filled */
    private LabLesson lab() {
        LabLesson lab = LabLesson.builder()
                .lessonId(LESSON)
                .signature(SIG)
                .referenceRuntimeId("python-3.12")
                .languages(new ArrayList<>(List.of(
                        LabLanguage.builder().runtimeId("python-3.12").starterCode("class Solution:").solutionCode("py").position(0).build(),
                        LabLanguage.builder().runtimeId("java-21").starterCode("class Solution {}").solutionCode("java").position(1).build(),
                        LabLanguage.builder().runtimeId("cpp-gcc14").starterCode("class Solution {};").position(2).build())))
                .testCases(new ArrayList<>(List.of(
                        LabTestCase.builder().id("t1").position(0).input("1").visible(true).build(),
                        LabTestCase.builder().id("t2").position(1).input("2").build(),
                        LabTestCase.builder().id("t3").position(2).input("5").expected("10").expectedLocked(true).build())))
                .build();
        lab.setDraftHash(LabContentHash.of(lab));
        labs.save(lab);
        return lab;
    }

    private static LabRunResult ok(String... outputs) {
        List<LabRunResult.Case> cases = new ArrayList<>();
        for (int i = 0; i < outputs.length; i += 2) {
            cases.add(new LabRunResult.Case(outputs[i], LabCaseStatus.PASSED, 40 + i, 1024, outputs[i + 1], null));
        }
        return new LabRunResult(LabRunOutcome.OK, null, null, cases, Instant.now(), Instant.now());
    }

    private static LabRunResult graded(LabCaseStatus... statuses) {
        List<LabRunResult.Case> cases = new ArrayList<>();
        for (int i = 0; i < statuses.length; i++) {
            cases.add(new LabRunResult.Case("t" + (i + 1), statuses[i], 100L * (i + 1), 1024, null, null));
        }
        return new LabRunResult(LabRunOutcome.OK, null, null, cases, Instant.now(), Instant.now());
    }

    private LabAttempt queuedAttempt(LabAttemptPurpose purpose, String runtimeId) {
        return attempts.rows.values().stream().filter(a -> a.getPurpose() == purpose && a.getRuntimeId().equals(runtimeId)).findFirst().orElseThrow();
    }

    /** Runs the whole check: the reference fills the expected outputs, then each language's runs end as given */
    private LabCheckView passEverything(LabLesson lab) {
        LabCheckView started = service.startCheck(lab, USER);
        service.onAttemptFinished(queuedAttempt(LabAttemptPurpose.EXPECTED, "python-3.12").getId(), ok("t1", "2\n", "t2", "4\n"));
        PASS_STARTER_FAILS.forEach((runtime, result) -> service.onAttemptFinished(queuedAttempt(LabAttemptPurpose.VALIDATE_STARTER, runtime).getId(), result));
        service.onAttemptFinished(queuedAttempt(LabAttemptPurpose.VALIDATE_SOLUTION, "python-3.12").getId(), graded(LabCaseStatus.PASSED, LabCaseStatus.PASSED, LabCaseStatus.PASSED));
        service.onAttemptFinished(queuedAttempt(LabAttemptPurpose.VALIDATE_SOLUTION, "java-21").getId(), graded(LabCaseStatus.PASSED, LabCaseStatus.PASSED, LabCaseStatus.PASSED));
        assertThat(started.id()).isNotNull();
        return service.latestCheck(LESSON);
    }

    private static final Map<String, LabRunResult> PASS_STARTER_FAILS = Map.of(
            "python-3.12", new LabRunResult(LabRunOutcome.COMPILE_ERROR, "IndentationError", null, List.of(), Instant.now(), Instant.now()),
            "java-21", graded(LabCaseStatus.WRONG_ANSWER, LabCaseStatus.WRONG_ANSWER, LabCaseStatus.PASSED),
            "cpp-gcc14", graded(LabCaseStatus.RUNTIME_ERROR, LabCaseStatus.RUNTIME_ERROR, LabCaseStatus.RUNTIME_ERROR));

    @Test
    void aCheckFirstRunsTheReferenceSolutionOnTheUnlockedTests() {
        LabLesson lab = lab();

        LabCheckView check = service.startCheck(lab, USER);

        assertThat(check.status()).isEqualTo(LabCheckStatus.QUEUED);
        assertThat(check.contentHash()).isEqualTo(lab.getDraftHash());
        assertThat(queued).singleElement().satisfies(run -> {
            assertThat(run.purpose()).isEqualTo("EXPECTED");
            assertThat(run.runtimeId()).isEqualTo("python-3.12");
            assertThat(run.source()).isEqualTo("py");
            assertThat(run.caseIds()).containsExactly("t1", "t2");
            assertThat(run.limits().timeLimitMs()).isEqualTo(3000);
            assertThat(run.releaseId()).isEqualTo(check.id());
        });
    }

    @Test
    void theReferenceOutputsFillTheExpectedValuesAndEveryLanguageRuns() {
        LabLesson lab = lab();
        String before = lab.getDraftHash();
        service.startCheck(lab, USER);

        service.onAttemptFinished(queuedAttempt(LabAttemptPurpose.EXPECTED, "python-3.12").getId(), ok("t1", "2\n", "t2", "4\n"));

        LabLesson saved = labs.findById(LESSON).orElseThrow();
        assertThat(saved.getTestCases()).extracting(LabTestCase::getExpected).containsExactly("2", "4", "10");
        assertThat(saved.getDraftHash()).isNotEqualTo(before);
        LabRelease release = releases.all().getFirst();
        assertThat(release.getContentHash()).isEqualTo(saved.getDraftHash());
        assertThat(release.getBundle()).contains("\"expected\":\"4\"");
        assertThat(release.getValidation().status()).isEqualTo(LabCheckStatus.RUNNING);
        // a starter run per language, a solution run per language that has one
        assertThat(queued.subList(1, queued.size())).extracting(r -> r.purpose() + " " + r.runtimeId()).containsExactlyInAnyOrder(
                "VALIDATE_STARTER python-3.12", "VALIDATE_SOLUTION python-3.12", "VALIDATE_STARTER java-21",
                "VALIDATE_SOLUTION java-21", "VALIDATE_STARTER cpp-gcc14");
        assertThat(queued.subList(1, queued.size())).allSatisfy(r -> assertThat(r.contentHash()).isEqualTo(saved.getDraftHash()));
    }

    @Test
    void theCheckPassesWhenStartersFailAndSolutionsPass() {
        LabCheckView check = passEverything(lab());

        assertThat(check.status()).isEqualTo(LabCheckStatus.PASSED);
        assertThat(releases.all().getFirst().getStatus()).isEqualTo(LabReleaseStatus.VALIDATED);
        assertThat(check.languages()).filteredOn(l -> l.runtimeId().equals("java-21")).singleElement()
                .satisfies(l -> assertThat(l.solution().slowestMs()).isEqualTo(300));
    }

    @Test
    @Tag("TC-LAB-02-02")
    void aStarterThatPassesEveryTestFailsTheCheck() {
        LabLesson lab = lab();
        service.startCheck(lab, USER);
        service.onAttemptFinished(queuedAttempt(LabAttemptPurpose.EXPECTED, "python-3.12").getId(), ok("t1", "2", "t2", "4"));

        service.onAttemptFinished(queuedAttempt(LabAttemptPurpose.VALIDATE_STARTER, "cpp-gcc14").getId(),
                graded(LabCaseStatus.PASSED, LabCaseStatus.PASSED, LabCaseStatus.PASSED));
        PASS_STARTER_FAILS.entrySet().stream().filter(e -> !e.getKey().equals("cpp-gcc14"))
                .forEach(e -> service.onAttemptFinished(queuedAttempt(LabAttemptPurpose.VALIDATE_STARTER, e.getKey()).getId(), e.getValue()));
        service.onAttemptFinished(queuedAttempt(LabAttemptPurpose.VALIDATE_SOLUTION, "python-3.12").getId(), graded(LabCaseStatus.PASSED, LabCaseStatus.PASSED, LabCaseStatus.PASSED));
        service.onAttemptFinished(queuedAttempt(LabAttemptPurpose.VALIDATE_SOLUTION, "java-21").getId(), graded(LabCaseStatus.PASSED, LabCaseStatus.TIME_LIMIT, LabCaseStatus.PASSED));

        LabCheckView check = service.latestCheck(LESSON);
        assertThat(check.status()).isEqualTo(LabCheckStatus.FAILED);
        assertThat(check.languages()).filteredOn(l -> l.runtimeId().equals("cpp-gcc14")).singleElement()
                .satisfies(l -> {
                    assertThat(l.starter().ok()).isFalse();
                    assertThat(l.starter().passed()).isEqualTo(l.starter().total());
                });
        assertThat(check.languages()).filteredOn(l -> l.runtimeId().equals("java-21")).singleElement()
                .satisfies(l -> assertThat(l.solution().failures()).extracting(LabCheck.Failure::caseId).containsExactly("t2"));
        assertThat(releases.all().getFirst().getStatus()).isEqualTo(LabReleaseStatus.REJECTED);
    }

    @Test
    void aReferenceThatCrashesFailsTheCheckNamingTheTest() {
        service.startCheck(lab(), USER);

        service.onAttemptFinished(queuedAttempt(LabAttemptPurpose.EXPECTED, "python-3.12").getId(), new LabRunResult(LabRunOutcome.OK, null, null,
                List.of(new LabRunResult.Case("t1", LabCaseStatus.PASSED, 5, 10, "2", null),
                        new LabRunResult.Case("t2", LabCaseStatus.RUNTIME_ERROR, 5, 10, null, "ZeroDivisionError")), Instant.now(), Instant.now()));

        LabCheckView check = service.latestCheck(LESSON);
        assertThat(check.status()).isEqualTo(LabCheckStatus.FAILED);
        assertThat(check.issues()).singleElement().satisfies(i -> {
            assertThat(i.code()).isEqualTo(LabCheck.IssueCode.REFERENCE_FAILED);
            assertThat(i.caseId()).isEqualTo("t2");
            assertThat(i.detail()).isEqualTo("ZeroDivisionError");
        });
        assertThat(labs.findById(LESSON).orElseThrow().getTestCases().getFirst().getExpected()).isNull();
    }

    @Test
    void aNewerSaveSupersedesARunningCheckAndItsLateResultsAreIgnored() {
        LabLesson lab = lab();
        service.startCheck(lab, USER);
        String oldExpected = queuedAttempt(LabAttemptPurpose.EXPECTED, "python-3.12").getId();

        lab.setStatement("Đề mới");
        lab.setDraftHash(LabContentHash.of(lab));
        labs.save(lab);
        LabCheckView newer = service.startCheck(lab, USER);
        service.onAttemptFinished(oldExpected, ok("t1", "999", "t2", "999"));

        LabRelease old = releases.all().getFirst();
        assertThat(old.getStatus()).isEqualTo(LabReleaseStatus.REJECTED);
        assertThat(old.getValidation().issues()).extracting(LabCheck.Issue::code).containsExactly(LabCheck.IssueCode.SUPERSEDED);
        assertThat(labs.findById(LESSON).orElseThrow().getTestCases().getFirst().getExpected()).isNull();
        assertThat(service.latestCheck(LESSON).id()).isEqualTo(newer.id());
    }

    @Test
    void savingTheSameContentAgainReusesItsCheck() {
        LabLesson lab = lab();
        LabCheckView first = service.startCheck(lab, USER);

        LabCheckView again = service.startCheck(lab, USER);

        assertThat(again.id()).isEqualTo(first.id());
        assertThat(queued).hasSize(1);
    }

    @Test
    void aDraftWithoutTestsOrAReferenceFailsAtOnce() {
        LabLesson empty = LabLesson.builder().lessonId(LESSON).build();
        empty.setDraftHash(LabContentHash.of(empty));
        labs.save(empty);

        LabCheckView check = service.startCheck(empty, USER);

        assertThat(check.status()).isEqualTo(LabCheckStatus.FAILED);
        assertThat(check.issues()).extracting(LabCheck.Issue::code)
                .containsExactly(LabCheck.IssueCode.NO_TESTS, LabCheck.IssueCode.NO_LANGUAGES);
        assertThat(queued).isEmpty();
    }

    @Test
    void theRunnersOwnFailureFailsTheCheckButSavingAgainRetries() {
        LabLesson lab = lab();
        service.startCheck(lab, USER);

        service.onAttemptFinished(queuedAttempt(LabAttemptPurpose.EXPECTED, "python-3.12").getId(),
                new LabRunResult(LabRunOutcome.INTERNAL_ERROR, null, null, List.of(), Instant.now(), Instant.now()));
        assertThat(service.latestCheck(LESSON).issues()).extracting(LabCheck.Issue::code).containsExactly(LabCheck.IssueCode.RUNNER_ERROR);

        service.startCheck(lab, USER);
        assertThat(releases.all()).hasSize(2);
        assertThat(queued).hasSize(2);
    }

    @Test
    void publishingNeedsAPassedCheckOnTheCurrentDraft() {
        LabLesson lab = lab();
        service.startCheck(lab, USER);

        assertThatThrownBy(() -> service.publish(USER, "c1", LESSON, "stale-hash"))
                .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.EDIT_CONFLICT));
        assertThatThrownBy(() -> service.publish(USER, "c1", LESSON, lab.getDraftHash()))
                .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.LAB_CHECK_NOT_PASSED));
    }

    @Test
    void publishingRetiresTheReleaseLearnersHadAndCountsVersions() {
        LabLesson lab = lab();
        passEverything(lab);
        String hash = labs.findById(LESSON).orElseThrow().getDraftHash();
        LabReleaseView first = service.publish(USER, "c1", LESSON, hash);

        LabLesson edited = labs.findById(LESSON).orElseThrow();
        edited.setStatement("Đề sửa");
        edited.setDraftHash(LabContentHash.of(edited));
        labs.save(edited);
        queued.clear();
        attempts.rows.clear();
        passEverything(edited);
        LabReleaseView second = service.publish(USER, "c1", LESSON, labs.findById(LESSON).orElseThrow().getDraftHash());

        assertThat(first.version()).isEqualTo(1);
        assertThat(second.version()).isEqualTo(2);
        assertThat(service.history(LESSON)).extracting(LabReleaseView::status)
                .containsExactly(LabReleaseStatus.PUBLISHED, LabReleaseStatus.RETIRED);
        assertThat(labs.findById(LESSON).orElseThrow().getCurrentReleaseId()).isEqualTo(second.id());
        // publishing the same content twice is a no-op
        assertThat(service.publish(USER, "c1", LESSON, labs.findById(LESSON).orElseThrow().getDraftHash()).id()).isEqualTo(second.id());
    }

    @Test
    void theRunnerBundleCarriesTheTestsButNoSolutionStatementOrHint() {
        LabLesson lab = lab();
        lab.setStatement("Đề bí mật");
        lab.setDraftHash(LabContentHash.of(lab));
        LabCheckView check = service.startCheck(lab, USER);

        var bundle = service.runnerBundle(check.id());

        assertThat(bundle.contentHash()).isEqualTo(lab.getDraftHash());
        assertThat(bundle.cases()).extracting(c -> c.id() + "=" + c.expected()).containsExactly("t1=null", "t2=null", "t3=10");
        assertThat(bundle.languages()).allSatisfy(l -> assertThat(l.solutionCode()).isNull());
        assertThat(bundle.toString()).doesNotContain("Đề bí mật");
    }
}
