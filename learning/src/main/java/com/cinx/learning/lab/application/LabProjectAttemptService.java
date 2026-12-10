package com.cinx.learning.lab.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.lab.application.event.LabRunRequested;
import com.cinx.learning.lab.application.query.LabBundle;
import com.cinx.learning.lab.application.query.LabProjectAttemptSummaryView;
import com.cinx.learning.lab.application.query.LabProjectAttemptView;
import com.cinx.learning.lab.application.query.LabProjectLearnerView;
import com.cinx.learning.lab.domain.LabAttempt;
import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptRepository;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabPaths;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabRunResult;
import com.cinx.learning.lab.domain.LabScore;
import com.cinx.learning.lab.domain.LabStack;
import com.cinx.learning.lab.domain.LabWorkspace;
import com.cinx.learning.lab.domain.LabWorkspaceRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;

@Service
@RequiredArgsConstructor
public class LabProjectAttemptService implements ILabProjectAttemptService {
    private static final List<LabAttemptPurpose> LEARNER_RUNS = List.of(LabAttemptPurpose.RUN, LabAttemptPurpose.SUBMIT);

    private final LabAttemptService base;
    private final LabAttemptRepository attempts;
    private final LabWorkspaceRepository workspaces;
    private final LabStackCatalog catalog;
    private final LabRunQuota quota;
    private final LabRuns runs;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public LabProjectLearnerView view(String userId, String lessonId) {
        LabLesson lab = base.access(userId, lessonId);
        LabRelease release = base.releaseFor(userId, lab);
        LabBundle bundle = projectBundle(release);
        LabStack stack = stack(bundle);
        Map<String, String> workspace = workspaces.find(userId, lessonId, bundle.stackId()).map(LabWorkspace::getFiles).orElse(null);
        LabAttempt best = attempts.findBestSubmission(userId, lessonId).orElse(null);
        boolean passed = best != null && Boolean.TRUE.equals(best.getPassed());
        List<LabBundle.ProjectTest> tests = bundle.tests() == null ? List.of() : bundle.tests();
        return new LabProjectLearnerView(lessonId, release.getId(), LabKind.PROJECT, bundle.statement(),
                new LabProjectLearnerView.Stack(stack.id(), stack.label(), stack.testFramework(), stack.preview(), stack.libraries()),
                bundle.estimatedMinutes(), bundle.passScore(), bundle.timeLimitMs() / 1000, bundle.memoryLimitMb(),
                bundle.files().stream().filter(f -> f.role() != LabFileRole.HIDDEN_TEST)
                        .map(f -> new LabProjectLearnerView.File(f.path(), f.role(), f.role() == LabFileRole.EDITABLE ? f.starter() : f.content())).toList(),
                tests.stream().filter(t -> !t.hidden()).map(t -> new LabProjectLearnerView.TestRef(t.id(), t.file(), t.name())).toList(),
                (int) tests.stream().filter(LabBundle.ProjectTest::hidden).count(), bundle.hints(), bundle.maxSubmissions(),
                attempts.countSubmissions(userId, lessonId), best == null ? null : best.getScore(), passed,
                workspace == null ? Map.of() : workspace, quota.left(userId),
                new LabProjectLearnerView.OwnFiles(catalog.limits().learnerMaxCount(), catalog.limits().learnerMaxBytes() / 1024),
                lab.isTutorEnabled());
    }

    @Override
    @Transactional
    public void saveWorkspace(String userId, String lessonId, Map<String, String> files) {
        LabLesson lab = base.access(userId, lessonId);
        LabBundle bundle = projectBundle(base.releaseFor(userId, lab));
        checked(bundle, files);
        keep(userId, lessonId, bundle, files);
    }

    @Override
    @Transactional
    public LabProjectAttemptView run(String userId, String lessonId, Map<String, String> files) {
        return start(userId, lessonId, LabAttemptPurpose.RUN, files, null);
    }

    @Override
    @Transactional
    public LabProjectAttemptView submit(String userId, String lessonId, Map<String, String> files, String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new BadRequestException("A submission needs an Idempotency-Key header");
        }
        LabAttempt earlier = attempts.findByUserIdAndIdempotencyKey(userId, idempotencyKey).orElse(null);
        if (earlier != null) {
            LabBundle bundle = projectBundle(base.release(earlier.getReleaseId()));
            boolean same = earlier.getLessonId().equals(lessonId) && earlier.getPurpose() == LabAttemptPurpose.SUBMIT
                    && Objects.equals(earlier.getFiles(), checked(bundle, files));
            if (!same) {
                throw new ConflictException(ErrorCode.IDEMPOTENCY_KEY_REUSED, "Idempotency-Key was already used with another submission");
            }
            return view(earlier, bundle);
        }
        return start(userId, lessonId, LabAttemptPurpose.SUBMIT, files, idempotencyKey);
    }

    @Override
    @Transactional(readOnly = true)
    public LabProjectAttemptView attempt(String userId, String attemptId) {
        LabAttempt attempt = attempts.findById(attemptId)
                .filter(a -> a.getUserId().equals(userId) && LEARNER_RUNS.contains(a.getPurpose()))
                .orElseThrow(() -> new NotFoundException("Lab attempt not found"));
        return view(attempt, projectBundle(base.release(attempt.getReleaseId())));
    }

    @Override
    @Transactional(readOnly = true)
    public List<LabProjectAttemptSummaryView> attempts(String userId, String lessonId) {
        base.access(userId, lessonId);
        Map<String, LabBundle> bundles = new HashMap<>();
        return attempts.findRecent(userId, lessonId, LEARNER_RUNS, LabAttemptService.HISTORY_SIZE).stream().map(a -> {
            LabProjectAttemptView v = view(a, bundles.computeIfAbsent(a.getReleaseId(), id -> projectBundle(base.release(id))));
            return new LabProjectAttemptSummaryView(v.id(), v.purpose(), v.status(), v.score(), v.passed(), v.passedTests(), v.totalTests(), v.createdAt());
        }).toList();
    }

    private LabProjectAttemptView start(String userId, String lessonId, LabAttemptPurpose purpose, Map<String, String> files, String idempotencyKey) {
        LabLesson lab = base.access(userId, lessonId);
        LabRelease release = base.releaseFor(userId, lab);
        LabBundle bundle = projectBundle(release);
        Map<String, String> merged = checked(bundle, files);
        LocalDateTime now = LocalDateTime.now(clock);
        if (attempts.existsInFlight(userId, lessonId)) {
            throw new BadRequestException(ErrorCode.LAB_ATTEMPT_IN_FLIGHT, "Wait for the run in progress to finish");
        }
        if (attempts.countCreatedSince(userId, now.minusMinutes(1)) >= LabAttemptService.MAX_ATTEMPTS_PER_MINUTE) {
            throw new BadRequestException(ErrorCode.LAB_RATE_LIMITED, "At most " + LabAttemptService.MAX_ATTEMPTS_PER_MINUTE + " runs a minute");
        }
        if (purpose == LabAttemptPurpose.SUBMIT && bundle.maxSubmissions() != null
                && attempts.countSubmissions(userId, lessonId) >= bundle.maxSubmissions()) {
            throw new BadRequestException(ErrorCode.LAB_SUBMISSIONS_USED_UP, "All " + bundle.maxSubmissions() + " submissions are used");
        }
        LabAttempt attempt = attempts.save(LabAttempt.builder()
                .lessonId(lessonId)
                .releaseId(release.getId())
                .userId(userId)
                .runtimeId(bundle.stackId())
                .purpose(purpose)
                .source("")
                .files(merged)
                .status(LabAttemptStatus.QUEUED)
                .idempotencyKey(idempotencyKey)
                .createdAt(now)
                .build());
        quota.hold(userId, attempt.getId());
        keep(userId, lessonId, bundle, files);
        runs.request(new LabRunRequested(attempt.getId(), lessonId, release.getId(), release.getContentHash(), purpose.name(),
                bundle.stackId(), "", null, List.of(),
                new LabRunRequested.Limits(bundle.timeLimitMs(), bundle.memoryLimitMb(), LabReleaseService.OUTPUT_LIMIT_BYTES),
                LabKind.PROJECT.name(), merged));
        return view(attempt, bundle);
    }

    /**
     * The files an attempt carries: each editable path with the learner's content (its starter when none was sent), then
     * the learner's own files. A fixed path is refused, and so is any path that is a folder of another file.
     */
    private Map<String, String> checked(LabBundle bundle, Map<String, String> files) {
        if (files == null) {
            throw new BadRequestException("files is required");
        }
        LabStack stack = stack(bundle);
        LabStackCatalog.Limits limits = catalog.limits();
        Map<String, LabBundle.ProjectFile> editable = new LinkedHashMap<>();
        List<String> fixed = new ArrayList<>();
        for (LabBundle.ProjectFile f : bundle.files()) {
            if (f.role() == LabFileRole.EDITABLE) {
                editable.put(f.path(), f);
            } else {
                fixed.add(f.path());
            }
        }
        Set<String> extensions = catalog.learnerExtensions(stack);
        Map<String, String> own = new LinkedHashMap<>();
        Map<String, String> edited = new HashMap<>();
        long ownBytes = 0;
        for (Map.Entry<String, String> e : files.entrySet()) {
            String path = e.getKey();
            String problem = LabPaths.problem(path);
            if (problem != null) {
                throw new BadRequestException("File path " + path + " " + problem);
            }
            String content = e.getValue() == null ? "" : e.getValue();
            long bytes = content.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > limits.maxFileBytes()) {
                throw new BadRequestException("File " + path + " is larger than " + (limits.maxFileBytes() / 1024) + " KB");
            }
            if (fixed.stream().anyMatch(p -> p.equalsIgnoreCase(path))) {
                throw new BadRequestException("File " + path + " belongs to the lab and cannot be changed");
            }
            if (editable.containsKey(path)) {
                edited.put(path, content);
                continue;
            }
            if (!extensions.contains(LabPaths.extension(path))) {
                throw new BadRequestException("File " + path + " has an extension this stack does not accept");
            }
            if (Stream.concat(fixed.stream(), editable.keySet().stream()).anyMatch(p -> LabPaths.conflicts(p, path))) {
                throw new BadRequestException("File " + path + " collides with a folder or file of the lab");
            }
            own.put(path, content);
            ownBytes += bytes;
        }
        if (own.size() > limits.learnerMaxCount()) {
            throw new BadRequestException("At most " + limits.learnerMaxCount() + " files of your own");
        }
        if (ownBytes > limits.learnerMaxBytes()) {
            throw new BadRequestException("Your own files are larger than " + (limits.learnerMaxBytes() / 1024) + " KB in all");
        }
        for (String a : own.keySet()) {
            for (String b : own.keySet()) {
                if (a.compareTo(b) < 0 && LabPaths.conflicts(a, b)) {
                    throw new BadRequestException("File " + a + " collides with a folder or file of your own");
                }
            }
        }
        Map<String, String> merged = new LinkedHashMap<>();
        editable.forEach((path, f) -> merged.put(path, edited.getOrDefault(path, f.starter() == null ? "" : f.starter())));
        merged.putAll(own);
        return merged;
    }

    private void keep(String userId, String lessonId, LabBundle bundle, Map<String, String> files) {
        workspaces.save(LabWorkspace.builder().userId(userId).lessonId(lessonId).runtimeId(bundle.stackId()).source("")
                .files(new LinkedHashMap<>(files)).updatedAt(LocalDateTime.now(clock)).build());
    }

    /**
     * Hidden tests are left out whole: no id, name, file, status or message. A RUN shows the visible tests with their
     * messages and the build log; a SUBMIT shows their status only, since hidden tests were in its sandbox, plus counts over every test.
     */
    private static LabProjectAttemptView view(LabAttempt attempt, LabBundle bundle) {
        List<LabBundle.ProjectTest> listed = bundle.tests() == null ? List.of() : bundle.tests();
        Map<String, LabBundle.ProjectTest> visible = listed.stream().filter(t -> !t.hidden())
                .collect(Collectors.toMap(LabBundle.ProjectTest::id, Function.identity(), (a, b) -> a));
        boolean submit = attempt.getPurpose() == LabAttemptPurpose.SUBMIT;
        LabRunResult result = attempt.getResult();
        Set<String> shown = new HashSet<>();
        List<LabProjectAttemptView.Test> tests = result == null ? List.of() : result.tests().stream()
                .filter(t -> visible.containsKey(t.testId()) && shown.add(t.testId()))
                .map(t -> new LabProjectAttemptView.Test(t.testId(), visible.get(t.testId()).file(), visible.get(t.testId()).name(), t.status(),
                        t.timeMs(), submit ? null : t.message()))
                .toList();
        List<String> ids = listed.stream().map(LabBundle.ProjectTest::id).toList();
        boolean counted = submit && result != null && attempt.getStatus() == LabAttemptStatus.DONE;
        Long duration = result != null && result.startedAt() != null && result.finishedAt() != null
                ? Duration.between(result.startedAt(), result.finishedAt()).toMillis() : null;
        return new LabProjectAttemptView(attempt.getId(), attempt.getLessonId(), attempt.getPurpose(), attempt.getStatus(),
                result == null ? null : result.outcome(), result == null || submit ? null : result.buildLog(), tests,
                counted ? (int) LabScore.passedTests(ids, result) : null, counted ? (int) ids.stream().distinct().count() : null,
                submit ? attempt.getScore() : null, submit ? attempt.getPassed() : null, duration, attempt.getCreatedAt(), attempt.getFinishedAt());
    }

    private LabStack stack(LabBundle bundle) {
        return catalog.find(bundle.stackId()).orElseThrow(() -> new IllegalStateException("Stack " + bundle.stackId() + " left the catalog"));
    }

    private LabBundle projectBundle(LabRelease release) {
        LabBundle bundle = base.bundleOf(release);
        if (bundle.kind() != LabKind.PROJECT) {
            throw new BadRequestException("This lab is not a project lab");
        }
        return bundle;
    }
}
