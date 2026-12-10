package com.cinx.learning.lab.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.lab.application.command.StartLabAttemptCommand;
import com.cinx.learning.lab.application.event.LabRunRequested;
import com.cinx.learning.lab.application.kind.LabKinds;
import com.cinx.learning.lab.application.query.LabAttemptSummaryView;
import com.cinx.learning.lab.application.query.LabAttemptView;
import com.cinx.learning.lab.application.query.LabBundle;
import com.cinx.learning.lab.application.query.LabLearnerView;
import com.cinx.learning.lab.domain.LabAttempt;
import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptRepository;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabCaseStatus;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabLessonRepository;
import com.cinx.learning.lab.domain.LabMode;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabReleaseRepository;
import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.cinx.learning.lab.domain.LabRunOutcome;
import com.cinx.learning.lab.domain.LabRunResult;
import com.cinx.learning.lab.domain.LabScore;
import com.cinx.learning.lab.domain.LabRuntime;
import com.cinx.learning.lab.domain.LabWorkspace;
import com.cinx.learning.lab.domain.LabWorkspaceRepository;
import com.cinx.learning.progress.application.ILearningProgressService;
import com.cinx.learning.progress.application.ProgressLookup;
import com.cinx.learning.progress.application.command.UpdateLearningItemCommand;
import com.cinx.learning.shared.domain.LessonType;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.cinx.learning.lab.domain.LabLimits.MAX_CASE_BYTES;
import static com.cinx.learning.lab.domain.LabLimits.MAX_SOURCE_BYTES;

@Slf4j
@Service
@RequiredArgsConstructor
public class LabAttemptService implements ILabAttemptService {
    /** BR-LAB-11 */
    static final int MAX_ATTEMPTS_PER_MINUTE = 10;
    static final int HISTORY_SIZE = 50;
    /** An attempt the runner has not answered in this long is ended as a runner failure */
    static final long STUCK_AFTER_MINUTES = 5;
    static final int SWEEP_BATCH = 100;
    /** An ENVIRONMENT submit or check legitimately runs for many minutes (setup and solve scripts) */
    static final long ENVIRONMENT_STUCK_AFTER_MINUTES = 35;
    private static final List<LabAttemptPurpose> LEARNER_RUNS = List.of(LabAttemptPurpose.RUN, LabAttemptPurpose.SUBMIT);

    private final ILessonService lessonService;
    private final LabLessonRepository labs;
    private final LabReleaseRepository releases;
    private final LabAttemptRepository attempts;
    private final LabWorkspaceRepository workspaces;
    private final LabRuntimeCatalog catalog;
    private final LabRunQuota quota;
    private final LabRuns runs;
    private final LabReleaseService checks;
    private final ILearningProgressService progress;
    private final ProgressLookup progressLookup;
    private final ObjectMapper json;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public LabLearnerView view(String userId, String lessonId) {
        LabLesson lab = access(userId, lessonId);
        LabRelease release = releaseFor(userId, lab);
        LabBundle bundle = bundleOf(release);
        List<LabWorkspace> saved = workspaces.findByUserIdAndLessonId(userId, lessonId);
        Map<String, String> workspace = new LinkedHashMap<>();
        saved.forEach(w -> workspace.put(w.getRuntimeId(), w.getSource()));
        String lastRuntimeId = saved.stream().max(Comparator.comparing(LabWorkspace::getUpdatedAt)).map(LabWorkspace::getRuntimeId).orElse(null);
        LabAttempt best = attempts.findBestSubmission(userId, lessonId).orElse(null);
        boolean passed = best != null && Boolean.TRUE.equals(best.getPassed());
        int hidden = (int) bundle.cases().stream().filter(c -> !c.visible()).count();
        return new LabLearnerView(lessonId, release.getId(), bundle.statement(), bundle.mode(), bundle.signature(),
                bundle.estimatedMinutes(), bundle.passScore(), bundle.timeLimitMs(), bundle.memoryLimitMb(), bundle.comparator(),
                bundle.languages().stream().map(l -> language(l, bundle.mode())).toList(),
                bundle.cases().stream().filter(LabBundle.TestCase::visible)
                        .map(c -> new LabLearnerView.VisibleCase(c.id(), c.name(), c.input(), c.expected())).toList(),
                hidden, bundle.hints(), bundle.maxSubmissions(), attempts.countSubmissions(userId, lessonId),
                best == null ? null : best.getScore(), passed,
                workspace, lastRuntimeId, quota.left(userId), lab.isTutorEnabled());
    }

    @Override
    @Transactional(readOnly = true)
    public LabKind kindOfLesson(String userId, String lessonId) {
        // Reads the lab only: the service that answers next checks the learner's access once.
        return labs.findById(lessonId).orElseThrow(() -> new NotFoundException("Lesson not found with id: " + lessonId)).getKind();
    }

    @Override
    @Transactional(readOnly = true)
    public LabKind kindOfAttempt(String userId, String attemptId) {
        LabAttempt attempt = attempts.findById(attemptId)
                .filter(a -> a.getUserId().equals(userId) && LEARNER_RUNS.contains(a.getPurpose()))
                .orElseThrow(() -> new NotFoundException("Lab attempt not found"));
        return labs.findById(attempt.getLessonId()).map(LabLesson::getKind).orElse(LabKind.CODE);
    }

    @Override
    @Transactional
    public void saveWorkspace(String userId, String lessonId, String runtimeId, String source) {
        LabLesson lab = access(userId, lessonId);
        LabBundle bundle = bundleOf(releaseFor(userId, lab));
        offered(bundle, runtimeId);
        maxBytes("source", source, MAX_SOURCE_BYTES);
        keep(userId, lessonId, runtimeId, source);
    }

    @Override
    @Transactional
    public LabAttemptView run(String userId, String lessonId, StartLabAttemptCommand command) {
        return start(userId, lessonId, LabAttemptPurpose.RUN, command, null);
    }

    @Override
    @Transactional
    public LabAttemptView submit(String userId, String lessonId, StartLabAttemptCommand command, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new BadRequestException("A submission needs an Idempotency-Key header");
        }
        LabAttempt earlier = attempts.findByUserIdAndIdempotencyKey(userId, idempotencyKey).orElse(null);
        if (earlier != null) {
            // a replay still needs access: a learner whose access was revoked must not get the old attempt back
            access(userId, lessonId);
            boolean same = earlier.getLessonId().equals(lessonId) && earlier.getPurpose() == LabAttemptPurpose.SUBMIT
                    && Objects.equals(earlier.getRuntimeId(), command.runtimeId()) && Objects.equals(earlier.getSource(), command.source());
            if (!same) {
                throw new ConflictException(ErrorCode.IDEMPOTENCY_KEY_REUSED, "Idempotency-Key was already used with another submission");
            }
            return view(earlier, bundleOf(release(earlier.getReleaseId())));
        }
        return start(userId, lessonId, LabAttemptPurpose.SUBMIT, new StartLabAttemptCommand(command.runtimeId(), command.source(), null),
                idempotencyKey);
    }

    @Override
    @Transactional(readOnly = true)
    public LabAttemptView attempt(String userId, String attemptId) {
        LabAttempt attempt = attempts.findById(attemptId)
                .filter(a -> a.getUserId().equals(userId) && LEARNER_RUNS.contains(a.getPurpose()))
                .orElseThrow(() -> new NotFoundException("Lab attempt not found"));
        return view(attempt, bundleOf(release(attempt.getReleaseId())));
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabAttemptSummaryView> attempts(String userId, String lessonId) {
        access(userId, lessonId);
        return attempts.findRecent(userId, lessonId, LEARNER_RUNS, HISTORY_SIZE).stream().map(a -> {
            List<LabRunResult.Case> cases = a.getResult() == null ? List.of() : a.getResult().cases();
            int passedCases = (int) cases.stream().filter(c -> c.status() == LabCaseStatus.PASSED).count();
            return new LabAttemptSummaryView(a.getId(), a.getPurpose(), a.getRuntimeId(), a.getStatus(),
                    a.getPurpose() == LabAttemptPurpose.SUBMIT ? a.getScore() : null,
                    a.getPurpose() == LabAttemptPurpose.SUBMIT ? a.getPassed() : null,
                    passedCases, cases.size(), a.getCreatedAt());
        }).toList();
    }

    @Override
    @Transactional
    public void complete(String attemptId, LabRunResult result) {
        LabAttempt attempt = attempts.findById(attemptId).orElse(null);
        if (attempt == null) {
            log.warn("Lab run result for unknown attempt {}", attemptId);
            return;
        }
        if (attempt.getStatus() == LabAttemptStatus.DONE || attempt.getStatus() == LabAttemptStatus.ERROR) {
            return;
        }
        boolean runnerFailed = result.outcome() == LabRunOutcome.INTERNAL_ERROR || result.outcome() == LabRunOutcome.SESSION_GONE;
        attempt.setResult(result);
        attempt.setStatus(runnerFailed ? LabAttemptStatus.ERROR : LabAttemptStatus.DONE);
        attempt.setFinishedAt(LocalDateTime.now(clock));
        boolean learner = LEARNER_RUNS.contains(attempt.getPurpose());
        if (attempt.getPurpose() == LabAttemptPurpose.SUBMIT && !runnerFailed) {
            LabBundle bundle = bundleOf(release(attempt.getReleaseId()));
            attempt.setScore(LabKinds.of(bundle.kind()).score(bundle, result));
            attempt.setPassed(LabScore.passes(attempt.getScore(), bundle.passScore()));
        }
        attempts.save(attempt);

        if (learner && runnerFailed) {
            quota.release(attempt.getId());
        } else if (learner) {
            quota.settle(attempt.getId());
        }
        if (attempt.getPurpose() == LabAttemptPurpose.SUBMIT && !runnerFailed) {
            recordProgress(attempt);
        }
        if (!learner) {
            checks.onAttemptFinished(attempt.getId(), result);
        }
    }

    @Override
    @Transactional
    public int sweep() {
        LocalDateTime before = LocalDateTime.now(clock).minusMinutes(STUCK_AFTER_MINUTES);
        List<LabAttempt> stuck = attempts.findStuck(List.of(LabAttemptStatus.QUEUED, LabAttemptStatus.RUNNING), before, SWEEP_BATCH);
        Instant now = Instant.now(clock);
        int ended = 0;
        for (LabAttempt attempt : stuck) {
            if (isEnvironmentRun(attempt) && attempt.getCreatedAt().isAfter(LocalDateTime.now(clock).minusMinutes(ENVIRONMENT_STUCK_AFTER_MINUTES))) {
                continue;
            }
            log.warn("Lab attempt {} got no result from the runner in {} minutes", attempt.getId(), STUCK_AFTER_MINUTES);
            complete(attempt.getId(), new LabRunResult(LabRunOutcome.INTERNAL_ERROR, null, null, List.of(), now, now));
            ended++;
        }
        return ended;
    }

    private static boolean isEnvironmentRun(LabAttempt attempt) {
        return attempt.getPurpose() == LabAttemptPurpose.VALIDATE_ENVIRONMENT || attempt.getSessionId() != null;
    }

    /**
     * The lesson's progress follows the best submission: completed and passed once it reaches the pass score. A user
     * without a progress row (a course team member trying the lab) has nothing to record.
     */
    private void recordProgress(LabAttempt attempt) {
        if (progressLookup.itemProgress(attempt.getLessonId(), attempt.getUserId()).isEmpty()) {
            log.info("No progress to record for lab attempt {} of user {}", attempt.getId(), attempt.getUserId());
            return;
        }
        LabAttempt best = attempts.findBestSubmission(attempt.getUserId(), attempt.getLessonId()).orElse(attempt);
        boolean passed = Boolean.TRUE.equals(best.getPassed());
        progress.updateLearningItemProgress(attempt.getUserId(), attempt.getLessonId(),
                new UpdateLearningItemCommand(passed, passed, best.getScore().doubleValue()));
    }

    private LabAttemptView start(String userId, String lessonId, LabAttemptPurpose purpose, StartLabAttemptCommand command,
                                 String idempotencyKey) {
        LabLesson lab = access(userId, lessonId);
        LabRelease release = releaseFor(userId, lab);
        LabBundle bundle = bundleOf(release);
        offered(bundle, command.runtimeId());
        if (command.source() == null) {
            throw new BadRequestException("source is required");
        }
        maxBytes("source", command.source(), MAX_SOURCE_BYTES);
        maxBytes("customInput", command.customInput(), MAX_CASE_BYTES);
        LocalDateTime now = LocalDateTime.now(clock);
        if (attempts.existsInFlight(userId, lessonId)) {
            throw new BadRequestException(ErrorCode.LAB_ATTEMPT_IN_FLIGHT, "Wait for the run in progress to finish");
        }
        if (attempts.countCreatedSince(userId, now.minusMinutes(1)) >= MAX_ATTEMPTS_PER_MINUTE) {
            throw new BadRequestException(ErrorCode.LAB_RATE_LIMITED, "At most " + MAX_ATTEMPTS_PER_MINUTE + " runs a minute");
        }
        if (purpose == LabAttemptPurpose.SUBMIT && bundle.maxSubmissions() != null
                && attempts.countSubmissions(userId, lessonId) >= bundle.maxSubmissions()) {
            throw new BadRequestException(ErrorCode.LAB_SUBMISSIONS_USED_UP, "All " + bundle.maxSubmissions() + " submissions are used");
        }

        LabAttempt attempt = attempts.save(LabAttempt.builder()
                .lessonId(lessonId)
                .releaseId(release.getId())
                .userId(userId)
                .runtimeId(command.runtimeId())
                .purpose(purpose)
                .source(command.source())
                .customInput(command.customInput())
                .status(LabAttemptStatus.QUEUED)
                .idempotencyKey(idempotencyKey)
                .createdAt(now)
                .build());
        quota.hold(userId, attempt.getId());
        keep(userId, lessonId, command.runtimeId(), command.source());

        List<String> caseIds = command.customInput() != null ? List.of()
                : bundle.cases().stream().filter(c -> purpose == LabAttemptPurpose.SUBMIT || c.visible()).map(LabBundle.TestCase::id).toList();
        double factor = catalog.find(command.runtimeId()).map(LabRuntime::timeFactor).orElse(1.0);
        runs.request(new LabRunRequested(attempt.getId(), lessonId, release.getId(), release.getContentHash(), purpose.name(),
                command.runtimeId(), command.source(), command.customInput(), caseIds,
                new LabRunRequested.Limits((int) Math.ceil(bundle.timeLimitMs() * factor), bundle.memoryLimitMb(),
                        LabReleaseService.OUTPUT_LIMIT_BYTES)));
        return view(attempt, bundle);
    }

    /** The lab, once the learner may study its lesson (enrolled, subscribed, or on the course team) */
    LabLesson access(String userId, String lessonId) {
        LabLesson lab = labs.findById(lessonId).orElseThrow(() -> new NotFoundException("Lesson not found with id: " + lessonId));
        lessonService.ensureCanReadLessonContent(userId, lab.getCourseId(), lessonId, LessonType.LAB);
        return lab;
    }

    /** The release the learner started on stays theirs (BR-LAB-03); a newcomer gets the published one */
    LabRelease releaseFor(String userId, LabLesson lab) {
        return attempts.findRecent(userId, lab.getLessonId(), LEARNER_RUNS, 1).stream().findFirst()
                .flatMap(a -> releases.findById(a.getReleaseId()))
                .filter(r -> r.getStatus() == LabReleaseStatus.PUBLISHED || r.getStatus() == LabReleaseStatus.RETIRED)
                .or(() -> releases.findPublished(lab.getLessonId()))
                .orElseThrow(() -> new NotFoundException("This lab is not released yet"));
    }

    /** The published version: a new ENVIRONMENT session always starts on it, since every session is a fresh machine */
    LabRelease publishedFor(LabLesson lab) {
        return releases.findPublished(lab.getLessonId()).orElseThrow(() -> new NotFoundException("This lab is not released yet"));
    }

    LabRelease release(String releaseId) {
        return releases.findById(releaseId).orElseThrow(() -> new NotFoundException("Lab release not found"));
    }

    /** Keeps the code the learner last ran or typed, one copy per runtime */
    private void keep(String userId, String lessonId, String runtimeId, String source) {
        workspaces.save(LabWorkspace.builder().userId(userId).lessonId(lessonId).runtimeId(runtimeId)
                .source(source == null ? "" : source).updatedAt(LocalDateTime.now(clock)).build());
    }

    /**
     * Hidden tests are left out whole: no name, status, input or output (BR-LAB-07). The score, when there is one, is
     * over every test.
     */
    private static LabAttemptView view(LabAttempt attempt, LabBundle bundle) {
        Map<String, LabBundle.TestCase> visible = bundle.cases().stream().filter(LabBundle.TestCase::visible)
                .collect(Collectors.toMap(LabBundle.TestCase::id, Function.identity()));
        LabRunResult result = attempt.getResult();
        List<LabAttemptView.CaseResult> cases = result == null ? List.of() : result.cases().stream()
                .filter(c -> visible.containsKey(c.caseId()))
                .map(c -> {
                    LabBundle.TestCase test = visible.get(c.caseId());
                    return new LabAttemptView.CaseResult(c.caseId(), test.name(), true, c.status(), c.timeMs(), c.memoryKb(),
                            test.weight(), test.input(), test.expected(), c.stdout(), c.stderr());
                }).toList();
        boolean submit = attempt.getPurpose() == LabAttemptPurpose.SUBMIT;
        return new LabAttemptView(attempt.getId(), attempt.getLessonId(), attempt.getPurpose(), attempt.getRuntimeId(), attempt.getStatus(),
                result == null ? null : result.outcome(), result == null ? null : result.compileOutput(), attempt.getCustomInput(),
                result == null ? null : result.customOutput(), cases, submit ? attempt.getScore() : null,
                submit ? attempt.getPassed() : null, attempt.getCreatedAt(), attempt.getFinishedAt());
    }

    private LabLearnerView.Language language(LabBundle.Language l, LabMode mode) {
        LabRuntime runtime = catalog.find(l.runtimeId()).orElseThrow();
        String fileName = mode == LabMode.PROGRAM && runtime.programFileName() != null ? runtime.programFileName() : runtime.fileName();
        return new LabLearnerView.Language(l.runtimeId(), runtime.label(), fileName, l.starterCode());
    }

    private static void offered(LabBundle bundle, String runtimeId) {
        if (runtimeId == null || bundle.languages().stream().noneMatch(l -> l.runtimeId().equals(runtimeId))) {
            throw new BadRequestException("This lab is not offered in " + runtimeId);
        }
    }

    private static void maxBytes(String field, String value, int max) {
        if (value != null && value.getBytes(StandardCharsets.UTF_8).length > max) {
            throw new BadRequestException(field + " is larger than " + (max / 1024) + " KB");
        }
    }

    LabBundle bundleOf(LabRelease release) {
        try {
            return json.readValue(release.getBundle(), LabBundle.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot read the bundle of release " + release.getId(), e);
        }
    }
}
