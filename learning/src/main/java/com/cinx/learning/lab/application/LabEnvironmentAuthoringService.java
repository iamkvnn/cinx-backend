package com.cinx.learning.lab.application;

import java.time.ZoneOffset;
import com.cinx.common.exception.AlreadyExistException;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.ILessonService;
import com.cinx.learning.lab.application.command.SaveLabEnvironmentCommand;
import com.cinx.learning.lab.application.event.LabRunRequested;
import com.cinx.learning.lab.application.query.LabBundle;
import com.cinx.learning.lab.application.query.LabEnvironmentAuthoringView;
import com.cinx.learning.lab.application.query.LabEnvironmentCatalogView;
import com.cinx.learning.lab.application.query.LabEnvironmentDraftView;
import com.cinx.learning.lab.application.query.LabEnvironmentImageView;
import com.cinx.learning.lab.application.query.LabEnvironmentValidationView;
import com.cinx.learning.lab.domain.LabAttempt;
import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptRepository;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabCheck;
import com.cinx.learning.lab.domain.LabEnvironment;
import com.cinx.learning.lab.domain.LabGradingMode;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabLessonRepository;
import com.cinx.learning.lab.domain.LabMachineProfile;
import com.cinx.learning.lab.domain.LabPreviewPort;
import com.cinx.learning.lab.domain.LabRecipe;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabReleaseRepository;
import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.cinx.learning.lab.domain.LabSession;
import com.cinx.learning.lab.domain.LabSessionRepository;
import com.cinx.learning.lab.domain.LabStep;
import com.cinx.learning.shared.domain.LessonType;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.RoundingMode;
import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class LabEnvironmentAuthoringService implements ILabEnvironmentAuthoringService {
    /** The longest a runner is asked to work on one submit or check, in milliseconds (the AsyncAPI limit) */
    static final int MAX_RUN_MS = 1_800_000;

    private final ILessonService lessonService;
    private final LabLessonRepository labs;
    private final LabReleaseRepository releases;
    private final LabAttemptRepository attempts;
    private final LabSessionRepository sessions;
    private final LabEnvironmentCatalog catalog;
    private final LabEnvironmentValidator validator;
    private final LabEnvironmentSnapshots snapshots;
    private final LabRootAccess rootAccess;
    private final LabMinuteQuota minutes;
    private final LabReleaseService releaseService;
    private final LabRuns runs;
    private final ObjectMapper json;
    private final Clock clock;

    @Override
    public List<LabEnvironmentImageView> images() {
        return catalog.all().stream().map(this::imageView).toList();
    }

    @Override
    public LabEnvironmentCatalogView catalog() {
        LabEnvironmentCatalog.Recipe r = catalog.recipe();
        return new LabEnvironmentCatalogView(images(), new LabEnvironmentCatalogView.Recipe(r.packages(),
                r.services().stream().map(x -> new LabEnvironmentCatalogView.Service(x.id(), x.label(), x.description(), x.images(), x.editable(), x.ports(), x.test()))
                        .toList(),
                new LabEnvironmentCatalogView.Limits(r.maxPackages(), r.maxFiles(), r.maxFileBytes(), r.maxLearnerScriptBytes(), r.maxAppCommandChars()),
                r.packageInfo().stream().map(p -> new LabEnvironmentCatalogView.Package(p.name(), p.category(), p.description(), p.preinstalled())).toList()));
    }

    @Override
    @Transactional(readOnly = true)
    public LabEnvironmentAuthoringView get(String userId, String courseId, String lessonId) {
        lessonService.ensureLessonInstructor(userId, courseId, lessonId, LessonType.LAB);
        return authoring(userId, environment(lessonId));
    }

    @Override
    @Transactional
    public LabEnvironmentAuthoringView create(String userId, String courseId, String lessonId, String imageId) {
        lessonService.ensureLessonInstructor(userId, courseId, lessonId, LessonType.LAB);
        if (labs.findById(lessonId).isPresent()) {
            throw new AlreadyExistException("A lab already exists for lesson " + lessonId);
        }
        LabEnvironment image = catalog.find(imageId).orElseThrow(() -> new BadRequestException("Unknown image " + imageId));
        LabLesson lab = LabLesson.builder()
                .lessonId(lessonId)
                .courseId(courseId)
                .kind(LabKind.ENVIRONMENT)
                .gradingMode(LabGradingMode.CHECKS)
                .environmentId(image.id())
                .setupScript("")
                .sessionMinutes(catalog.session().defaultMinutes())
                .workDir(catalog.machine().workDir())
                .timeLimitMs(catalog.scripts().checkTimeoutSec() * 1000)
                .memoryLimitMb(catalog.machine().memoryMb())
                .build();
        lab.setDraftHash(LabContentHash.of(lab));
        return new LabEnvironmentAuthoringView(draftOf(labs.save(lab)), null, List.of(), null, rootAccess.allowed(userId),
                minutes.left(userId, LabSession.Purpose.AUTHOR));
    }

    @Override
    @Transactional
    public LabEnvironmentAuthoringView save(String userId, String courseId, String lessonId, SaveLabEnvironmentCommand command,
                                            String expectedHash) {
        lessonService.ensureLessonInstructor(userId, courseId, lessonId, LessonType.LAB);
        LabLesson lab = environment(lessonId);
        if (expectedHash != null && !expectedHash.equals(lab.getDraftHash())) {
            throw new ConflictException(ErrorCode.EDIT_CONFLICT, "The lab draft changed since you opened it");
        }
        LabMachineProfile profile = command.profile() != null ? command.profile() : lab.getMachineProfile();
        if (profile == LabMachineProfile.ROOT) {
            rootAccess.require(userId);
        }
        LabRecipe recipe = command.recipe() != null ? command.recipe() : lab.getRecipe();
        String imageId = command.imageId() != null ? command.imageId() : lab.getEnvironmentId();
        validator.validate(command, profile, imageId, recipe);
        if (command.imageId() != null) {
            lab.setEnvironmentId(command.imageId());
        }
        lab.setStatement(command.statement() == null ? "" : command.statement());
        lab.setSetupScript(command.setupScript() == null ? "" : command.setupScript());
        lab.setMachineProfile(profile);
        lab.setRecipe(new LabRecipe(recipe.packages().stream().distinct().toList(), recipe.services(), recipe.files(), recipe.learnerScript(), recipe.app()));
        lab.setEstimatedMinutes(Objects.requireNonNullElse(command.estimatedMinutes(), lab.getEstimatedMinutes()));
        lab.setSessionMinutes(Objects.requireNonNullElse(command.sessionMinutes(), lab.getSessionMinutes()));
        if (command.previewPorts() != null) {
            lab.setPreviewPorts(new ArrayList<>(command.previewPorts().stream().map(p -> new LabPreviewPort(p.port(), p.label().strip())).toList()));
        }
        lab.setWorkDir(Objects.requireNonNullElse(command.workDir(), lab.getWorkDir()));
        lab.setPassScore(command.passScore() == null ? lab.getPassScore() : command.passScore().setScale(2, RoundingMode.HALF_UP));
        lab.setMaxSubmissions(command.maxSubmissions());
        lab.setSteps(steps(command.steps()));
        lab.setDraftHash(LabContentHash.of(lab));
        return authoring(userId, labs.save(lab));
    }

    @Override
    @Transactional
    public LabEnvironmentValidationView startCheck(String userId, String courseId, String lessonId, String contentHash) {
        lessonService.ensureLessonInstructor(userId, courseId, lessonId, LessonType.LAB);
        LabLesson lab = environment(lessonId);
        if (lab.getMachineProfile() == LabMachineProfile.ROOT) {
            rootAccess.require(userId);
        }
        if (contentHash == null || !contentHash.equals(lab.getDraftHash())) {
            throw new ConflictException(ErrorCode.EDIT_CONFLICT, "The lab draft changed since this content was saved");
        }
        LabRelease existing = releases.findLatestByContentHash(lessonId, contentHash).orElse(null);
        if (existing != null && reusable(existing)) {
            return validationView(existing);
        }
        LocalDateTime now = LocalDateTime.now(clock);
        for (LabRelease running : releases.findByLessonIdAndStatusIn(lessonId, List.of(LabReleaseStatus.CANDIDATE))) {
            if (running.getValidation() != null && !running.getValidation().finished() && (existing == null || !running.getId().equals(existing.getId()))) {
                running.setStatus(LabReleaseStatus.REJECTED);
                running.setValidation(running.getValidation().fail(List.of(LabCheck.Issue.of(LabCheck.IssueCode.SUPERSEDED)), now));
                releases.save(running);
            }
        }
        LabRelease release = existing != null && existing.getStatus() == LabReleaseStatus.CANDIDATE && existing.getValidation() == null
                ? existing : snapshots.create(lab, userId, null);
        if (lab.getSteps().isEmpty()) {
            release.setStatus(LabReleaseStatus.REJECTED);
            release.setValidation(LabCheck.failed(List.of(LabCheck.Issue.of(LabCheck.IssueCode.NO_STEPS)), now));
            return validationView(releases.save(release));
        }
        release.setValidation(LabCheck.queuedEnvironment(now).running());
        release = releases.save(release);
        LabAttempt attempt = attempts.save(LabAttempt.builder()
                .lessonId(lessonId)
                .releaseId(release.getId())
                .userId(userId)
                .runtimeId(lab.getEnvironmentId())
                .purpose(LabAttemptPurpose.VALIDATE_ENVIRONMENT)
                .source("")
                .status(LabAttemptStatus.QUEUED)
                .createdAt(now)
                .build());
        runs.request(new LabRunRequested(attempt.getId(), lessonId, release.getId(), release.getContentHash(),
                LabAttemptPurpose.VALIDATE_ENVIRONMENT.name(), lab.getEnvironmentId(), "", null, List.of(),
                new LabRunRequested.Limits(checkTimeoutMs(lab.getSteps().size()), catalog.machine().memoryMb(), LabReleaseService.OUTPUT_LIMIT_BYTES),
                LabKind.ENVIRONMENT.name(), null, null));
        return validationView(release);
    }

    @Override
    @Transactional(readOnly = true)
    public LabEnvironmentValidationView validation(String userId, String courseId, String lessonId) {
        lessonService.ensureLessonInstructor(userId, courseId, lessonId, LessonType.LAB);
        return latestCheck(lessonId);
    }

    /** The whole check on a throwaway machine: setup, then per step a check, a solve script and a check again */
    int checkTimeoutMs(int steps) {
        LabEnvironmentCatalog.Scripts s = catalog.scripts();
        long seconds = s.setupTimeoutSec() + (long) steps * (2 * s.checkTimeoutSec() + s.solveTimeoutSec());
        return (int) Math.min(MAX_RUN_MS, seconds * 1000);
    }

    private LabEnvironmentAuthoringView authoring(String userId, LabLesson lab) {
        LabSession test = sessions.findLiveByUser(userId)
                .filter(s -> s.getPurpose() == LabSession.Purpose.AUTHOR && s.getLessonId().equals(lab.getLessonId())).orElse(null);
        Integer position = test != null && test.getStatus() == LabSession.Status.QUEUED ? (int) sessions.queuePosition(test) : null;
        return new LabEnvironmentAuthoringView(draftOf(lab), latestCheck(lab.getLessonId()), releaseService.history(lab.getLessonId()),
                test == null ? null : LabSessionViews.of(test, position), rootAccess.allowed(userId),
                minutes.left(userId, LabSession.Purpose.AUTHOR));
    }

    private LabEnvironmentValidationView latestCheck(String lessonId) {
        return releases.findLatestChecked(lessonId).map(this::validationView).orElse(null);
    }

    private static boolean reusable(LabRelease release) {
        return release.getStatus() == LabReleaseStatus.VALIDATED || release.getStatus() == LabReleaseStatus.PUBLISHED
                || (release.getStatus() == LabReleaseStatus.CANDIDATE && release.getValidation() != null && !release.getValidation().finished());
    }

    private LabLesson environment(String lessonId) {
        LabLesson lab = labs.findById(lessonId).orElseThrow(() -> new NotFoundException("No lab for lesson " + lessonId));
        if (lab.getKind() != LabKind.ENVIRONMENT) {
            throw new BadRequestException("The lab of lesson " + lessonId + " is not an environment lab");
        }
        return lab;
    }

    private static List<LabStep> steps(List<SaveLabEnvironmentCommand.Step> asked) {
        List<LabStep> result = new ArrayList<>();
        for (SaveLabEnvironmentCommand.Step s : asked) {
            List<String> hints = s.hints().stream().filter(h -> h != null && !h.isBlank()).map(String::strip).toList();
            result.add(LabStep.builder()
                    .id(s.id() == null || s.id().isBlank() ? UUID.randomUUID().toString() : s.id())
                    .position(result.size())
                    .title(s.title() == null ? "" : s.title())
                    .body(s.body() == null ? "" : s.body())
                    .checkScript(s.checkScript() == null ? "" : s.checkScript())
                    .solveScript(s.solveScript() == null ? "" : s.solveScript())
                    .hints(hints)
                    .build());
        }
        return result;
    }

    private LabEnvironmentDraftView draftOf(LabLesson lab) {
        return new LabEnvironmentDraftView(lab.getKind(), lab.getEnvironmentId(), lab.getStatement(), lab.getSetupScript(),
                lab.getMachineProfile(), lab.getRecipe(),
                lab.getSteps().stream().map(s -> new LabEnvironmentDraftView.Step(s.getId(), s.getTitle(), s.getBody(), s.getCheckScript(),
                        s.getSolveScript(), s.getHints())).toList(),
                lab.getEstimatedMinutes(), lab.getSessionMinutes(), lab.getPreviewPorts(), lab.getWorkDir(), lab.getPassScore(),
                lab.getMaxSubmissions(), lab.getDraftHash(), lab.isTutorEnabled());
    }

    private LabEnvironmentImageView imageView(LabEnvironment image) {
        LabEnvironmentCatalog.Machine m = catalog.machine();
        return new LabEnvironmentImageView(image.id(), image.label(), image.tools(), catalog.egressHosts(), m.cpus(), m.memoryMb(), m.diskMb());
    }

    /** A check as the Studio reads it; a check still running lists the draft's steps with nothing reported yet */
    LabEnvironmentValidationView validationView(LabRelease release) {
        LabCheck check = release.getValidation();
        List<String> stepIds = bundleOf(release).steps().stream().map(LabBundle.Step::id).toList();
        LabCheck.Environment env = check.environment();
        Map<String, LabCheck.EnvironmentStep> reported = new java.util.LinkedHashMap<>();
        if (env != null) {
            env.steps().forEach(s -> reported.putIfAbsent(s.stepId(), s));
        }
        List<LabEnvironmentValidationView.Step> steps = stepIds.stream().map(id -> {
            LabCheck.EnvironmentStep s = reported.get(id);
            return s == null ? new LabEnvironmentValidationView.Step(id, null, null, null, null, null, null)
                    : new LabEnvironmentValidationView.Step(id, s.before(), s.beforeMessage(), s.solveOk(), s.solveLog(), s.after(), s.afterMessage());
        }).toList();
        Long duration = check.startedAt() != null && check.finishedAt() != null
                ? Duration.between(check.startedAt().atOffset(ZoneOffset.UTC), check.finishedAt().atOffset(ZoneOffset.UTC)).toMillis() : null;
        return new LabEnvironmentValidationView(release.getId(), release.getContentHash(), check.status(), phaseOf(env, steps),
                env == null ? null : new LabEnvironmentValidationView.Setup(env.setupOk(), env.setupLog(), env.setupMs()), steps,
                check.issues().stream().map(i -> new LabEnvironmentValidationView.Issue(i.code(), i.caseId(), i.detail())).toList(),
                duration, check.startedAt(), check.finishedAt());
    }

    /** SETUP when setup failed, then BEFORE, SOLVE or AFTER by the first thing that went wrong; AFTER when nothing did */
    static String phaseOf(LabCheck.Environment env, List<LabEnvironmentValidationView.Step> steps) {
        if (env == null) {
            return null;
        }
        if (!env.setupOk()) {
            return "SETUP";
        }
        if (steps.stream().anyMatch(s -> Boolean.TRUE.equals(s.before()))) {
            return "BEFORE";
        }
        if (steps.stream().anyMatch(s -> !Boolean.TRUE.equals(s.solveOk()))) {
            return "SOLVE";
        }
        return "AFTER";
    }

    private LabBundle bundleOf(LabRelease release) {
        try {
            return json.readValue(release.getBundle(), LabBundle.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot read the bundle of release " + release.getId(), e);
        }
    }
}
