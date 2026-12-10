package com.cinx.learning.lab.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.lab.application.event.LabRunRequested;
import com.cinx.learning.lab.application.query.LabBundle;
import com.cinx.learning.lab.application.query.LabEnvironmentAttemptSummaryView;
import com.cinx.learning.lab.application.query.LabEnvironmentAttemptView;
import com.cinx.learning.lab.application.query.LabEnvironmentImageView;
import com.cinx.learning.lab.application.query.LabEnvironmentLearnerView;
import com.cinx.learning.lab.application.query.LabSessionView;
import com.cinx.learning.lab.domain.LabAttempt;
import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptRepository;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabMachineProfile;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabRunResult;
import com.cinx.learning.lab.domain.LabScore;
import com.cinx.learning.lab.domain.LabSession;
import com.cinx.learning.lab.domain.LabSessionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
public class LabEnvironmentAttemptService implements ILabEnvironmentAttemptService {
    private static final List<LabAttemptPurpose> SUBMISSIONS = List.of(LabAttemptPurpose.SUBMIT);

    private final LabAttemptService base;
    private final LabAttemptRepository attempts;
    private final LabSessionRepository sessions;
    private final LabEnvironmentCatalog catalog;
    private final LabMinuteQuota minutes;
    private final LabRuns runs;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public LabEnvironmentLearnerView view(String userId, String lessonId) {
        LabLesson lab = base.access(userId, lessonId);
        LabRelease release = releaseShown(userId, lab);
        LabBundle bundle = environmentBundle(release);
        LabBundle.Environment env = bundle.environment();
        LabAttempt best = attempts.findBestSubmission(userId, lessonId).orElse(null);
        boolean passed = best != null && Boolean.TRUE.equals(best.getPassed());
        LabSession latest = sessions.findLatestLearnSession(userId, lessonId).orElse(null);
        LabSessionView session = latest == null ? null
                : LabSessionViews.of(latest, latest.getStatus() == LabSession.Status.QUEUED ? (int) sessions.queuePosition(latest) : null);
        return new LabEnvironmentLearnerView(lessonId, release.getId(), LabKind.ENVIRONMENT, bundle.statement(), image(env.imageId()),
                bundle.steps().stream().map(s -> new LabEnvironmentLearnerView.Step(s.id(), s.title(), s.body(), s.hints())).toList(),
                bundle.estimatedMinutes(), env.sessionMinutes(), catalog.session().idleMinutes(), env.previewPorts(), env.workDir(),
                bundle.passScore(), bundle.maxSubmissions(), attempts.countSubmissions(userId, lessonId),
                best == null ? null : best.getScore(), passed, minutes.left(userId), session,
                env.recipe().services().stream().map(x -> new LabEnvironmentLearnerView.Service(x.id(),
                        catalog.recipe().service(x.id()).map(LabEnvironmentCatalog.RecipeService::label).orElse(x.id()))).toList(),
                env.profile() == LabMachineProfile.ROOT, lab.isTutorEnabled());
    }

    @Override
    @Transactional
    public LabEnvironmentAttemptView submit(String userId, String lessonId, String sessionId, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new BadRequestException("A submission needs an Idempotency-Key header");
        }
        LabAttempt earlier = attempts.findByUserIdAndIdempotencyKey(userId, idempotencyKey).orElse(null);
        if (earlier != null) {
            boolean same = earlier.getLessonId().equals(lessonId) && earlier.getPurpose() == LabAttemptPurpose.SUBMIT
                    && Objects.equals(earlier.getSessionId(), sessionId);
            if (!same) {
                throw new ConflictException(ErrorCode.IDEMPOTENCY_KEY_REUSED, "Idempotency-Key was already used with another submission");
            }
            return view(earlier, environmentBundle(base.release(earlier.getReleaseId())));
        }
        LabLesson lab = base.access(userId, lessonId);
        if (lab.getKind() != LabKind.ENVIRONMENT) {
            throw new BadRequestException("This lab is not an environment lab");
        }
        if (sessionId == null || sessionId.isBlank()) {
            throw new BadRequestException("sessionId is required");
        }
        LabSession session = sessions.findById(sessionId)
                .filter(s -> s.getUserId().equals(userId) && s.getLessonId().equals(lessonId) && s.getPurpose() == LabSession.Purpose.LEARN
                        && s.getStatus() == LabSession.Status.READY)
                .orElseThrow(() -> new ConflictException(ErrorCode.LAB_SESSION_GONE, "The lab machine is not running"));
        LabRelease release = base.release(session.getReleaseId());
        LabBundle bundle = environmentBundle(release);
        LocalDateTime now = LocalDateTime.now(clock);
        if (attempts.existsInFlight(userId, lessonId)) {
            throw new BadRequestException(ErrorCode.LAB_ATTEMPT_IN_FLIGHT, "Wait for the run in progress to finish");
        }
        if (attempts.countCreatedSince(userId, now.minusMinutes(1)) >= LabAttemptService.MAX_ATTEMPTS_PER_MINUTE) {
            throw new BadRequestException(ErrorCode.LAB_RATE_LIMITED, "At most " + LabAttemptService.MAX_ATTEMPTS_PER_MINUTE + " runs a minute");
        }
        if (bundle.maxSubmissions() != null && attempts.countSubmissions(userId, lessonId) >= bundle.maxSubmissions()) {
            throw new BadRequestException(ErrorCode.LAB_SUBMISSIONS_USED_UP, "All " + bundle.maxSubmissions() + " submissions are used");
        }
        LabAttempt attempt = attempts.save(LabAttempt.builder()
                .lessonId(lessonId)
                .releaseId(release.getId())
                .userId(userId)
                .runtimeId(bundle.environment().imageId())
                .purpose(LabAttemptPurpose.SUBMIT)
                .source("")
                .sessionId(sessionId)
                .status(LabAttemptStatus.QUEUED)
                .idempotencyKey(idempotencyKey)
                .createdAt(now)
                .build());
        int timeLimitMs = Math.max(1000, bundle.steps().size() * catalog.scripts().checkTimeoutSec() * 1000);
        runs.request(new LabRunRequested(attempt.getId(), lessonId, release.getId(), release.getContentHash(), LabAttemptPurpose.SUBMIT.name(),
                bundle.environment().imageId(), "", null, List.of(),
                new LabRunRequested.Limits(timeLimitMs, catalog.machine().memoryMb(), LabReleaseService.OUTPUT_LIMIT_BYTES),
                LabKind.ENVIRONMENT.name(), null, sessionId));
        return view(attempt, bundle);
    }

    @Override
    @Transactional(readOnly = true)
    public LabEnvironmentAttemptView attempt(String userId, String attemptId) {
        LabAttempt attempt = attempts.findById(attemptId)
                .filter(a -> a.getUserId().equals(userId) && a.getPurpose() == LabAttemptPurpose.SUBMIT)
                .orElseThrow(() -> new NotFoundException("Lab attempt not found"));
        return view(attempt, environmentBundle(base.release(attempt.getReleaseId())));
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabEnvironmentAttemptSummaryView> attempts(String userId, String lessonId) {
        base.access(userId, lessonId);
        Map<String, LabBundle> bundles = new HashMap<>();
        return attempts.findRecent(userId, lessonId, SUBMISSIONS, LabAttemptService.HISTORY_SIZE).stream().map(a -> {
            LabEnvironmentAttemptView v = view(a, bundles.computeIfAbsent(a.getReleaseId(), id -> environmentBundle(base.release(id))));
            int passedSteps = (int) v.steps().stream().filter(LabEnvironmentAttemptView.StepResult::passed).count();
            return new LabEnvironmentAttemptSummaryView(v.id(), v.status(), v.score(), v.passed(), passedSteps,
                    bundles.get(a.getReleaseId()).steps().size(), v.createdAt());
        }).toList();
    }

    /** The version a live session runs on, else the published one; never the version of an older attempt (a session is a fresh machine) */
    private LabRelease releaseShown(String userId, LabLesson lab) {
        return sessions.findLatestLearnSession(userId, lab.getLessonId())
                .filter(s -> s.getStatus() == LabSession.Status.QUEUED || s.getStatus() == LabSession.Status.STARTING || s.getStatus() == LabSession.Status.READY)
                .map(s -> base.release(s.getReleaseId()))
                .orElseGet(() -> base.publishedFor(lab));
    }

    /**
     * Every task of the release is listed once the submission is graded: one the result does not report is failed, one the
     * release does not list is left out, and a message is cut to the catalog's length. No script is ever part of it.
     */
    private LabEnvironmentAttemptView view(LabAttempt attempt, LabBundle bundle) {
        LabRunResult result = attempt.getResult();
        boolean graded = result != null && attempt.getStatus() == LabAttemptStatus.DONE;
        Map<String, LabRunResult.Step> reported = result == null ? Map.of() : result.steps().stream()
                .collect(Collectors.toMap(LabRunResult.Step::stepId, Function.identity(), (a, b) -> a));
        int cut = catalog.scripts().messageChars();
        List<LabEnvironmentAttemptView.StepResult> steps = !graded ? List.of() : bundle.steps().stream().map(s -> {
            LabRunResult.Step r = reported.get(s.id());
            if (r == null) {
                return new LabEnvironmentAttemptView.StepResult(s.id(), false, null, 0);
            }
            String message = r.message() == null || r.message().length() <= cut ? r.message() : r.message().substring(0, cut);
            return new LabEnvironmentAttemptView.StepResult(s.id(), r.passed(), message, r.timeMs());
        }).toList();
        Long duration = result != null && result.startedAt() != null && result.finishedAt() != null
                ? Duration.between(result.startedAt(), result.finishedAt()).toMillis() : null;
        return new LabEnvironmentAttemptView(attempt.getId(), attempt.getLessonId(), attempt.getSessionId(), attempt.getPurpose(),
                attempt.getStatus(), result == null ? null : result.outcome(), steps, attempt.getScore(), attempt.getPassed(), duration,
                attempt.getCreatedAt(), attempt.getFinishedAt());
    }

    private LabEnvironmentImageView image(String imageId) {
        var env = catalog.find(imageId).orElseThrow(() -> new IllegalStateException("Image " + imageId + " left the catalog"));
        LabEnvironmentCatalog.Machine m = catalog.machine();
        return new LabEnvironmentImageView(env.id(), env.label(), env.tools(), catalog.egressHosts(), m.cpus(), m.memoryMb(), m.diskMb());
    }

    private LabBundle environmentBundle(LabRelease release) {
        LabBundle bundle = base.bundleOf(release);
        if (bundle.kind() != LabKind.ENVIRONMENT) {
            throw new BadRequestException("This lab is not an environment lab");
        }
        return bundle;
    }
}
