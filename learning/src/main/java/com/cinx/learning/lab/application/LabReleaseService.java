package com.cinx.learning.lab.application;

import java.time.ZoneOffset;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.lab.application.event.LabRunRequested;
import com.cinx.learning.lab.application.kind.LabKinds;
import com.cinx.learning.lab.application.query.LabBundle;
import com.cinx.learning.lab.application.query.LabCheckView;
import com.cinx.learning.lab.application.query.LabProjectValidationView;
import com.cinx.learning.lab.application.query.LabReleaseView;
import com.cinx.learning.lab.application.query.LabRunnerBundle;
import com.cinx.learning.lab.domain.LabAttempt;
import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptRepository;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabCaseStatus;
import com.cinx.learning.lab.domain.LabCheck;
import com.cinx.learning.lab.domain.LabCheckStatus;
import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabPaths;
import com.cinx.learning.lab.domain.LabProjectFile;
import com.cinx.learning.lab.domain.LabLanguage;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabLessonRepository;
import com.cinx.learning.lab.domain.LabMachineProfile;
import com.cinx.learning.lab.domain.LabMode;
import com.cinx.learning.lab.domain.LabPreviewPort;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabReleaseRepository;
import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.cinx.learning.lab.domain.LabReviewStatus;
import com.cinx.learning.lab.domain.LabRunOutcome;
import com.cinx.learning.lab.domain.LabRunResult;
import com.cinx.learning.lab.domain.LabTestCase;
import com.cinx.learning.shared.domain.LessonType;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.LinkedHashMap;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class LabReleaseService implements ILabReleaseService {
    static final int OUTPUT_LIMIT_BYTES = 64 * 1024;
    private static final Set<LabAttemptPurpose> CHECK_RUNS =
            EnumSet.of(LabAttemptPurpose.EXPECTED, LabAttemptPurpose.VALIDATE_STARTER, LabAttemptPurpose.VALIDATE_SOLUTION,
                    LabAttemptPurpose.VALIDATE_ENVIRONMENT);
    private static final List<LabReleaseStatus> SHIPPED = List.of(LabReleaseStatus.PUBLISHED, LabReleaseStatus.RETIRED);

    private final ILessonService lessonService;
    private final LabLessonRepository labs;
    private final LabReleaseRepository releases;
    private final LabAttemptRepository attempts;
    private final LabRuntimeCatalog catalog;
    private final LabRuns runs;
    private final LabRootAccess rootAccess;
    private final ObjectMapper json;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public LabCheckView validation(String userId, String courseId, String lessonId) {
        lessonService.ensureLessonInstructor(userId, courseId, lessonId, LessonType.LAB);
        return latestCheck(lessonId);
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabReleaseView> releases(String userId, String courseId, String lessonId) {
        lessonService.ensureLessonInstructor(userId, courseId, lessonId, LessonType.LAB);
        return history(lessonId);
    }

    @Override
    @Transactional
    public LabReleaseView publish(String userId, String courseId, String lessonId, String contentHash) {
        lessonService.ensureLessonInstructor(userId, courseId, lessonId, LessonType.LAB);
        LabLesson lab = labs.findById(lessonId).orElseThrow(() -> new NotFoundException("No lab for lesson " + lessonId));
        if (contentHash == null || !contentHash.equals(lab.getDraftHash())) {
            throw new ConflictException(ErrorCode.EDIT_CONFLICT, "The lab draft changed since this content was checked");
        }
        LabRelease release = releases.findLatestByContentHash(lessonId, contentHash)
                .filter(r -> r.getStatus() == LabReleaseStatus.VALIDATED || r.getStatus() == LabReleaseStatus.PUBLISHED)
                .orElseThrow(() -> new ConflictException(ErrorCode.LAB_CHECK_NOT_PASSED, "The check has not passed on this content"));
        if (release.getStatus() == LabReleaseStatus.VALIDATED) {
            if (release.getReviewStatus() == LabReviewStatus.PENDING_REVIEW) {
                return historyEntry(lessonId, release.getId());
            }
            LocalDateTime now = LocalDateTime.now(clock);
            if (isRoot(release)) {
                rootAccess.require(userId);
                submitForReview(release, userId, now);
                return historyEntry(lessonId, release.getId());
            }
            release = promote(lab, release, now);
        }
        return historyEntry(lessonId, release.getId());
    }

    private LabReleaseView historyEntry(String lessonId, String releaseId) {
        return history(lessonId).stream().filter(r -> r.id().equals(releaseId)).findFirst().orElseThrow();
    }

    /** Publishes a validated release in the caller's transaction, retiring the one learners had; the lab's current release follows. */
    LabRelease promote(LabLesson lab, LabRelease release, LocalDateTime now) {
        for (LabRelease previous : releases.findByLessonIdAndStatusIn(release.getLessonId(), List.of(LabReleaseStatus.PUBLISHED))) {
            previous.setStatus(LabReleaseStatus.RETIRED);
            releases.save(previous);
        }
        release.setStatus(LabReleaseStatus.PUBLISHED);
        release.setPublishedAt(now);
        LabRelease saved = releases.save(release);
        lab.setCurrentReleaseId(saved.getId());
        labs.save(lab);
        return saved;
    }

    /** A ROOT release waits for an admin: learners keep the published one, and an older submission still waiting is replaced. */
    private void submitForReview(LabRelease release, String userId, LocalDateTime now) {
        for (LabRelease older : releases.findByLessonIdAndReviewStatusIn(release.getLessonId(), List.of(LabReviewStatus.PENDING_REVIEW))) {
            if (!older.getId().equals(release.getId())) {
                older.setStatus(LabReleaseStatus.REJECTED);
                older.setReviewStatus(LabReviewStatus.REJECTED);
                older.setReviewReason("Replaced by a newer submission");
                older.setReviewedAt(now);
                releases.save(older);
            }
        }
        release.setReviewStatus(LabReviewStatus.PENDING_REVIEW);
        release.setReviewSubmittedBy(userId);
        release.setReviewSubmittedAt(now);
        releases.save(release);
    }

    private boolean isRoot(LabRelease release) {
        LabBundle.Environment env = readBundle(release).environment();
        return env != null && env.profile() == LabMachineProfile.ROOT;
    }

    @Override
    @Transactional(readOnly = true)
    public LabRunnerBundle runnerBundle(String releaseId) {
        LabRelease release = releases.findById(releaseId).orElseThrow(() -> new NotFoundException("Lab release not found"));
        LabBundle bundle = readBundle(release);
        return LabKinds.of(bundle.kind()).runnerBundle(release, bundle);
    }

    /**
     * Starts the check of the lab's current content, in the caller's transaction, unless one already ran on it. A newer
     * content supersedes a check still running; its late results are ignored.
     */
    public LabCheckView startCheck(LabLesson lab, String userId) {
        LocalDateTime now = LocalDateTime.now(clock);
        var reusable = releases.findLatestByContentHash(lab.getLessonId(), lab.getDraftHash())
                .filter(r -> r.getStatus() != LabReleaseStatus.RETIRED && !hasIssue(r, LabCheck.IssueCode.SUPERSEDED)
                        && !hasIssue(r, LabCheck.IssueCode.RUNNER_ERROR));
        if (reusable.isPresent()) {
            return view(reusable.get());
        }
        for (LabRelease running : releases.findByLessonIdAndStatusIn(lab.getLessonId(), List.of(LabReleaseStatus.CANDIDATE))) {
            reject(running, List.of(LabCheck.Issue.of(LabCheck.IssueCode.SUPERSEDED)), now);
        }

        if (lab.getKind() == LabKind.PROJECT) {
            return startProjectCheck(lab, userId, now);
        }
        List<LabTestCase> unlocked = lab.getTestCases().stream().filter(c -> !c.isExpectedLocked()).toList();
        List<LabCheck.Issue> issues = new ArrayList<>();
        if (lab.getTestCases().isEmpty()) {
            issues.add(LabCheck.Issue.of(LabCheck.IssueCode.NO_TESTS));
        }
        if (lab.getLanguages().isEmpty()) {
            issues.add(LabCheck.Issue.of(LabCheck.IssueCode.NO_LANGUAGES));
        }
        if (!unlocked.isEmpty() && lab.getReferenceRuntimeId() == null) {
            issues.add(LabCheck.Issue.of(LabCheck.IssueCode.NO_REFERENCE_SOLUTION));
        }

        LabRelease release = LabRelease.builder()
                .lessonId(lab.getLessonId())
                .number(releases.findLatest(lab.getLessonId()).map(r -> r.getNumber() + 1).orElse(1))
                .contentHash(lab.getDraftHash())
                .bundle(bundleOf(lab))
                .status(issues.isEmpty() ? LabReleaseStatus.CANDIDATE : LabReleaseStatus.REJECTED)
                .validation(issues.isEmpty() ? LabCheck.queued(languagesOf(lab), now) : LabCheck.failed(issues, now))
                .createdBy(userId)
                .createdAt(now)
                .build();
        release = releases.save(release);
        if (!issues.isEmpty()) {
            return view(release);
        }
        if (unlocked.isEmpty()) {
            return view(queueValidation(release, lab, userId));
        }
        LabLanguage reference = lab.getLanguages().stream()
                .filter(l -> l.getRuntimeId().equals(lab.getReferenceRuntimeId())).findFirst().orElseThrow();
        queue(release, lab, userId, LabAttemptPurpose.EXPECTED, reference.getRuntimeId(), reference.getSolutionCode(),
                unlocked.stream().map(LabTestCase::getId).toList());
        return view(release);
    }

    @Override
    @Transactional
    public void onAttemptFinished(String attemptId, LabRunResult result) {
        LabAttempt attempt = attempts.findById(attemptId).orElse(null);
        if (attempt == null || !CHECK_RUNS.contains(attempt.getPurpose())) {
            return;
        }
        LabRelease release = releases.findByIdForUpdate(attempt.getReleaseId()).orElse(null);
        if (release == null || release.getStatus() != LabReleaseStatus.CANDIDATE) {
            return;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        if (result.outcome() == LabRunOutcome.INTERNAL_ERROR || result.outcome() == LabRunOutcome.SESSION_GONE) {
            reject(release, List.of(new LabCheck.Issue(LabCheck.IssueCode.RUNNER_ERROR, attempt.getRuntimeId(), null, null, null)), now);
            return;
        }
        if (attempt.getPurpose() == LabAttemptPurpose.VALIDATE_ENVIRONMENT) {
            environmentRunDone(release, result, now);
            return;
        }
        if (attempt.getPurpose() == LabAttemptPurpose.EXPECTED) {
            expectedDone(release, attempt, result, now);
            return;
        }
        if (attempt.getFiles() != null) {
            projectRunDone(release, attempt, result, now);
            return;
        }
        int total = Math.max(result.cases().size(), caseCount(release));
        LabCheck.Result graded = attempt.getPurpose() == LabAttemptPurpose.VALIDATE_STARTER
                ? LabCheck.starterResult(result, total)
                : LabCheck.solutionResult(result, total);
        LabCheck check = release.getValidation().record(attempt.getRuntimeId(), attempt.getPurpose(), graded, now);
        release.setValidation(check);
        if (check.finished()) {
            release.setStatus(check.status() == LabCheckStatus.PASSED
                    ? LabReleaseStatus.VALIDATED : LabReleaseStatus.REJECTED);
        }
        releases.save(release);
    }

    /** The reference solution's outputs become the unlocked tests' expected values (BR-LAB-04); then the languages run. */
    private void expectedDone(LabRelease release, LabAttempt attempt, LabRunResult result, LocalDateTime now) {
        if (result.outcome() == LabRunOutcome.COMPILE_ERROR) {
            reject(release, List.of(new LabCheck.Issue(LabCheck.IssueCode.REFERENCE_COMPILE_ERROR, attempt.getRuntimeId(), null, null,
                    result.compileOutput())), now);
            return;
        }
        List<LabCheck.Issue> failures = result.cases().stream()
                .filter(c -> c.status() != LabCaseStatus.PASSED && c.status() != LabCaseStatus.WRONG_ANSWER)
                .map(c -> new LabCheck.Issue(LabCheck.IssueCode.REFERENCE_FAILED, attempt.getRuntimeId(), c.caseId(), c.status(), c.stderr()))
                .toList();
        if (!failures.isEmpty()) {
            reject(release, failures, now);
            return;
        }
        LabLesson lab = labs.findById(release.getLessonId()).orElse(null);
        if (lab == null || !Objects.equals(lab.getDraftHash(), release.getContentHash())) {
            reject(release, List.of(LabCheck.Issue.of(LabCheck.IssueCode.SUPERSEDED)), now);
            return;
        }
        Map<String, LabRunResult.Case> outputs = result.cases().stream()
                .collect(Collectors.toMap(LabRunResult.Case::caseId, Function.identity(), (a, b) -> a));
        for (LabTestCase c : lab.getTestCases()) {
            if (c.isExpectedLocked()) {
                continue;
            }
            LabRunResult.Case output = outputs.get(c.getId());
            if (output == null || output.stdout() == null) {
                reject(release, List.of(new LabCheck.Issue(LabCheck.IssueCode.RUNNER_ERROR, attempt.getRuntimeId(), c.getId(), null,
                        "no output for this test")), now);
                return;
            }
            c.setExpected(lab.getMode() == LabMode.FUNCTION ? output.stdout().strip() : output.stdout());
        }
        lab.setDraftHash(LabContentHash.of(lab));
        labs.save(lab);
        release.setContentHash(lab.getDraftHash());
        release.setBundle(bundleOf(lab));
        releases.save(queueValidation(release, lab, attempt.getUserId()));
    }

    /** One starter run per language, and one solution run where the language has a solution */
    private LabRelease queueValidation(LabRelease release, LabLesson lab, String userId) {
        List<String> caseIds = lab.getTestCases().stream().map(LabTestCase::getId).toList();
        for (LabLanguage l : lab.getLanguages()) {
            queue(release, lab, userId, LabAttemptPurpose.VALIDATE_STARTER, l.getRuntimeId(), l.getStarterCode(), caseIds);
            if (l.getSolutionCode() != null) {
                queue(release, lab, userId, LabAttemptPurpose.VALIDATE_SOLUTION, l.getRuntimeId(), l.getSolutionCode(), caseIds);
            }
        }
        release.setValidation(release.getValidation().running());
        return releases.save(release);
    }

    private void queue(LabRelease release, LabLesson lab, String userId, LabAttemptPurpose purpose, String runtimeId, String source,
                       List<String> caseIds) {
        LabAttempt attempt = attempts.save(LabAttempt.builder()
                .lessonId(lab.getLessonId())
                .releaseId(release.getId())
                .userId(userId)
                .runtimeId(runtimeId)
                .purpose(purpose)
                .source(source == null ? "" : source)
                .status(LabAttemptStatus.QUEUED)
                .createdAt(LocalDateTime.now(clock))
                .build());
        double factor = catalog.find(runtimeId).map(r -> r.timeFactor()).orElse(1.0);
        runs.request(new LabRunRequested(attempt.getId(), lab.getLessonId(), release.getId(), release.getContentHash(), purpose.name(),
                runtimeId, attempt.getSource(), null, caseIds,
                new LabRunRequested.Limits((int) Math.ceil(lab.getTimeLimitMs() * factor), lab.getMemoryLimitMb(), OUTPUT_LIMIT_BYTES)));
    }

    private void reject(LabRelease release, List<LabCheck.Issue> issues, LocalDateTime now) {
        release.setStatus(LabReleaseStatus.REJECTED);
        release.setValidation(release.getValidation() == null ? LabCheck.failed(issues, now) : release.getValidation().fail(issues, now));
        releases.save(release);
    }

    /**
     * A PROJECT has no EXPECTED pass: the solution run and the starter run queue together. The files an attempt supplies
     * are the EDITABLE files' solutions, or their starters; the bundle's fixed files are laid over them by the runner.
     */
    private LabCheckView startProjectCheck(LabLesson lab, String userId, LocalDateTime now) {
        List<LabCheck.Issue> issues = new ArrayList<>();
        if (lab.getFiles().stream().noneMatch(f -> f.getRole().isTest())) {
            issues.add(LabCheck.Issue.of(LabCheck.IssueCode.NO_TESTS));
        }
        if (lab.getFiles().stream().noneMatch(f -> f.getRole() == LabFileRole.EDITABLE)) {
            issues.add(LabCheck.Issue.of(LabCheck.IssueCode.NO_EDITABLE_FILE));
        }
        LabRelease release = LabRelease.builder()
                .lessonId(lab.getLessonId())
                .number(releases.findLatest(lab.getLessonId()).map(r -> r.getNumber() + 1).orElse(1))
                .contentHash(lab.getDraftHash())
                .bundle(bundleOf(lab))
                .status(issues.isEmpty() ? LabReleaseStatus.CANDIDATE : LabReleaseStatus.REJECTED)
                .validation(issues.isEmpty() ? LabCheck.queuedProject(now) : LabCheck.failed(issues, now))
                .createdBy(userId)
                .createdAt(now)
                .build();
        release = releases.save(release);
        if (!issues.isEmpty()) {
            return view(release);
        }
        Map<String, String> solution = new LinkedHashMap<>();
        Map<String, String> starter = new LinkedHashMap<>();
        for (LabProjectFile f : lab.getFiles()) {
            if (f.getRole() == LabFileRole.EDITABLE) {
                solution.put(f.getPath(), f.getSolutionContent());
                starter.put(f.getPath(), f.getStarterContent() == null ? "" : f.getStarterContent());
            }
        }
        queueProject(release, lab, userId, LabAttemptPurpose.VALIDATE_SOLUTION, solution);
        queueProject(release, lab, userId, LabAttemptPurpose.VALIDATE_STARTER, starter);
        release.setValidation(release.getValidation().running());
        return view(releases.save(release));
    }

    private void queueProject(LabRelease release, LabLesson lab, String userId, LabAttemptPurpose purpose, Map<String, String> files) {
        LabAttempt attempt = attempts.save(LabAttempt.builder()
                .lessonId(lab.getLessonId())
                .releaseId(release.getId())
                .userId(userId)
                .runtimeId(lab.getStackId())
                .purpose(purpose)
                .source("")
                .files(files)
                .status(LabAttemptStatus.QUEUED)
                .createdAt(LocalDateTime.now(clock))
                .build());
        runs.request(new LabRunRequested(attempt.getId(), lab.getLessonId(), release.getId(), release.getContentHash(), purpose.name(),
                lab.getStackId(), "", null, List.of(),
                new LabRunRequested.Limits(lab.getTimeLimitMs(), lab.getMemoryLimitMb(), OUTPUT_LIMIT_BYTES), LabKind.PROJECT.name(), files));
    }

    /** One of a PROJECT's two runs ended; when both have, the check passes (the release is VALIDATED and keeps the solution's test list) or fails. */
    private void projectRunDone(LabRelease release, LabAttempt attempt, LabRunResult result, LocalDateTime now) {
        LabBundle bundle = readBundle(release);
        List<String> visibleFiles = bundle.files().stream().filter(f -> f.role() == LabFileRole.VISIBLE_TEST).map(LabBundle.ProjectFile::path).toList();
        List<String> hiddenFiles = bundle.files().stream().filter(f -> f.role() == LabFileRole.HIDDEN_TEST).map(LabBundle.ProjectFile::path).toList();
        List<LabCheck.ProjectRunTest> tests = result.tests().stream()
                .map(t -> new LabCheck.ProjectRunTest(t.testId(), t.file(), t.name(), isHidden(t.file(), visibleFiles, hiddenFiles), t.status(), t.message()))
                .toList();
        long durationMs = result.startedAt() != null && result.finishedAt() != null
                ? Duration.between(result.startedAt(), result.finishedAt()).toMillis() : 0;
        LabCheck check = release.getValidation().recordProject(attempt.getPurpose(),
                new LabCheck.ProjectRun(result.outcome(), result.buildLog(), durationMs, tests), now);
        release.setValidation(check);
        if (check.finished()) {
            if (check.status() == LabCheckStatus.PASSED) {
                release.setStatus(LabReleaseStatus.VALIDATED);
                release.setBundle(write(bundle.withTests(check.project().solution().tests().stream()
                        .map(t -> new LabBundle.ProjectTest(t.id(), t.file(), t.name(), t.hidden())).toList())));
            } else {
                release.setStatus(LabReleaseStatus.REJECTED);
            }
        }
        releases.save(release);
    }

    /** A test is visible only when its file is a VISIBLE_TEST file of the lab and no HIDDEN_TEST file answers to the same name */
    private static boolean isHidden(String file, List<String> visibleFiles, List<String> hiddenFiles) {
        return hiddenFiles.stream().anyMatch(p -> LabPaths.sameFile(file, p)) || visibleFiles.stream().noneMatch(p -> LabPaths.sameFile(file, p));
    }

    /** The runner's whole ENVIRONMENT check arrives in one result; it is judged against the release's steps. */
    private void environmentRunDone(LabRelease release, LabRunResult result, LocalDateTime now) {
        if (result.environmentCheck() == null || release.getValidation() == null) {
            reject(release, List.of(new LabCheck.Issue(LabCheck.IssueCode.RUNNER_ERROR, null, null, null, "The runner sent no check result")), now);
            return;
        }
        List<String> stepIds = readBundle(release).steps().stream().map(LabBundle.Step::id).toList();
        LabCheck check = release.getValidation().recordEnvironment(result.environmentCheck(), stepIds, now);
        release.setValidation(check);
        release.setStatus(check.status() == LabCheckStatus.PASSED ? LabReleaseStatus.VALIDATED : LabReleaseStatus.REJECTED);
        releases.save(release);
    }

    /** The latest check of a PROJECT lesson, whichever content it ran on */
    public LabProjectValidationView latestProjectCheck(String lessonId) {
        return releases.findLatest(lessonId).filter(r -> r.getValidation() != null).map(LabReleaseService::projectView).orElse(null);
    }

    private static LabProjectValidationView projectView(LabRelease release) {
        LabCheck check = release.getValidation();
        LabCheck.Project project = check.project() == null ? new LabCheck.Project(null, null) : check.project();
        List<LabProjectValidationView.Issue> issues = check.issues().stream()
                .map(i -> new LabProjectValidationView.Issue(i.code(), project.tests().stream().filter(t -> t.id().equals(i.caseId()))
                        .map(LabCheck.ProjectTest::file).findFirst().orElse(null), i.caseId(), i.detail())).toList();
        Long duration = check.startedAt() != null && check.finishedAt() != null
                ? Duration.between(check.startedAt().atOffset(ZoneOffset.UTC), check.finishedAt().atOffset(ZoneOffset.UTC)).toMillis() : null;
        return new LabProjectValidationView(release.getId(), release.getContentHash(), check.status(),
                project.tests().stream().map(t -> new LabProjectValidationView.Test(t.id(), t.file(), t.name(), t.hidden(), t.solution(),
                        t.starter(), t.message())).toList(),
                project.solution() == null ? null : project.solution().outcome(), project.starter() == null ? null : project.starter().outcome(),
                project.solution() == null ? null : project.solution().buildLog(), issues, duration, check.startedAt(), check.finishedAt());
    }

    /** The latest check of the lesson, whichever content it ran on */
    public LabCheckView latestCheck(String lessonId) {
        return releases.findLatest(lessonId).filter(r -> r.getValidation() != null).map(LabReleaseService::view).orElse(null);
    }

    /** Published and retired releases and the ROOT ones under or past review, newest first, numbered from 1 in publishing order */
    public List<LabReleaseView> history(String lessonId) {
        List<LabRelease> shipped = historyReleases(lessonId);
        Map<String, Long> learners = attempts.countLearnersByRelease(shipped.stream().map(LabRelease::getId).toList());
        List<LabReleaseView> result = new ArrayList<>();
        for (int i = 0; i < shipped.size(); i++) {
            LabRelease r = shipped.get(i);
            result.add(new LabReleaseView(r.getId(), i + 1, r.getContentHash(), r.getStatus(), r.getCreatedAt(), r.getPublishedAt(),
                    learners.getOrDefault(r.getId(), 0L), r.getReviewStatus(), r.getReviewReason()));
        }
        return result.reversed();
    }

    /** What {@link #history} lists, oldest first: a release's place in it is its version */
    List<LabRelease> historyReleases(String lessonId) {
        List<LabRelease> shipped = new ArrayList<>(releases.findByLessonIdAndStatusIn(lessonId, SHIPPED));
        for (LabRelease reviewed : releases.findByLessonIdAndReviewStatusIn(lessonId, List.of(LabReviewStatus.PENDING_REVIEW, LabReviewStatus.REJECTED))) {
            if (shipped.stream().noneMatch(r -> r.getId().equals(reviewed.getId()))) {
                shipped.add(reviewed);
            }
        }
        shipped.sort(Comparator.comparing(LabRelease::getNumber));
        return shipped;
    }

    private static LabCheckView view(LabRelease release) {
        LabCheck check = release.getValidation();
        return new LabCheckView(release.getId(), release.getContentHash(), check.status(), check.issues(), check.languages(),
                check.startedAt(), check.finishedAt());
    }

    private static boolean hasIssue(LabRelease release, LabCheck.IssueCode code) {
        return release.getValidation() != null && release.getValidation().issues().stream().anyMatch(i -> i.code() == code);
    }

    private static List<LabCheck.Language> languagesOf(LabLesson lab) {
        return lab.getLanguages().stream().map(l -> new LabCheck.Language(l.getRuntimeId(), l.getSolutionCode() != null, null, null)).toList();
    }

    private int caseCount(LabRelease release) {
        return readBundle(release).cases().size();
    }

    private LabBundle readBundle(LabRelease release) {
        try {
            return json.readValue(release.getBundle(), LabBundle.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot read the bundle of release " + release.getId(), e);
        }
    }

    private String bundleOf(LabLesson lab) {
        return write(LabBundle.of(lab));
    }

    private String write(LabBundle bundle) {
        try {
            return json.writeValueAsString(bundle);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot write a lab bundle", e);
        }
    }
}
