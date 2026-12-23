package com.cinx.learning.catalog.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.catalog.application.command.AiBuildCompletedCommand;
import com.cinx.learning.catalog.application.command.AttachAiLessonBuildCommand;
import com.cinx.learning.catalog.application.command.StartAiLessonBuildCommand;
import com.cinx.learning.catalog.application.event.LessonBuildCancelRequestedEvent;
import com.cinx.learning.catalog.application.event.LessonBuildFinishedEvent;
import com.cinx.learning.catalog.application.event.LessonBuildRequestedEvent;
import com.cinx.learning.catalog.application.query.AiLessonBuildView;
import com.cinx.learning.catalog.application.query.AiLessonBuildsView;
import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.catalog.application.query.LessonStyleSnapshot;
import com.cinx.learning.catalog.domain.AiBuildKind;
import com.cinx.learning.catalog.domain.AiBuildStatus;
import com.cinx.learning.catalog.domain.AiLessonBuild;
import com.cinx.learning.catalog.domain.AiLessonBuildRepository;
import com.cinx.learning.catalog.domain.Lesson;
import com.cinx.learning.catalog.domain.LessonPlacement;
import com.cinx.learning.catalog.domain.LessonRepository;
import com.cinx.learning.shared.domain.CourseMembershipRole;
import com.cinx.learning.shared.domain.LessonType;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * One export of an AI lesson draft (flow ai-lesson-authoring). Learning owns the build, its minutes and the lesson media;
 * the assistant owns the draft and the render worker draws the files. Everything that changes a build and the events and
 * minutes that follow from it commits in one transaction.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AiLessonBuildService implements IAiLessonBuildService {
    static final int PURGE_AFTER_DAYS = 30;
    static final int PURGE_BATCH = 200;
    // longer than any render the per-video cap allows; progress events keep a live build fresh
    static final int STUCK_AFTER_HOURS = 3;
    private static final int MAX_SCENES = 40;
    private static final int MAX_TITLE = 200;
    private static final int MAX_ERROR = 500;
    private static final Set<String> LANGUAGES = Set.of("vi", "en");
    private static final String CODE_CANCELLED = "CANCELLED";
    private static final String VOICE_OWN = "own";
    private static final String PDF_TYPE = "application/pdf";
    private static final String MP4_TYPE = "video/mp4";

    private final AiLessonBuildRepository builds;
    private final ILessonService lessonService;
    private final ICourseAccessService courseAccess;
    private final LessonRepository lessons;
    private final LessonDraftSource drafts;
    private final AiVideoMinuteService minutes;
    private final CourseEvents events;
    private final IArticleService articles;
    private final IVideoService videos;
    private final ISubtitleTrackService subtitleTracks;
    private final ObjectStorage storage;
    private final CatalogLookup catalogLookup;
    private final IInstructorVoiceService instructorVoices;
    private final ICourseLessonStyleService lessonStyles;
    private final LessonStyleChecker styleChecker;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public AiLessonBuildsView list(String currentUserId, String courseId, String lessonId) {
        ensureEditor(currentUserId, courseId, lessonId);
        AiVideoMinuteService.Allowance allowance = minutes.allowance(courseId);
        return new AiLessonBuildsView(
                new AiLessonBuildsView.Allowance(allowance.slidesAllowed(), allowance.videoAllowed(), allowance.videoMinutesLeft(),
                        allowance.videoMinutesTotal(), allowance.maxVideoMinutes(), allowance.resetsAt()),
                builds.findByLessonIdOrderByCreatedAtDesc(lessonId).stream()
                        .filter(build -> courseId.equals(build.getCourseId())).map(this::toView).toList());
    }

    @Override
    @Transactional
    public AiLessonBuildView start(String currentUserId, String courseId, String lessonId, StartAiLessonBuildCommand command) {
        AiBuildKind kind = command.kind();
        if (kind == null || command.draftId() == null || command.draftId().isBlank()) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, "kind and draftId are required");
        }
        // authoring rules of every lesson write: an editor, and a course that is not waiting for review
        lessonService.ensureLessonInstructor(currentUserId, courseId, lessonId, null);
        Lesson lesson = lessons.findByCourseAndStableId(courseId, lessonId).stream().findFirst()
                .orElseThrow(() -> new NotFoundException("Lesson not found with id: " + lessonId));
        // a wrong lesson type is a 400, not a "not found"
        LessonType required = switch (kind) {
            case READING_PDF -> LessonType.ARTICLE;
            case VIDEO -> LessonType.VIDEO;
            case SLIDES -> null;
        };
        if (required != null && lesson.getLessonType() != required) {
            throw new BadRequestException(ErrorCode.LESSON_TYPE_INVALID, kind + " needs a " + required.name().toLowerCase() + " lesson");
        }
        if (kind == AiBuildKind.SLIDES) {
            if (lesson.getLessonType() != LessonType.ARTICLE && lesson.getLessonType() != LessonType.VIDEO) {
                throw new BadRequestException(ErrorCode.LESSON_TYPE_INVALID, "Slides need an article or video lesson");
            }
            if (!minutes.slidesAllowed(courseId)) {
                throw new BadRequestException(ErrorCode.FEATURE_NOT_ENTITLED, "Slides are not part of this plan",
                        Map.of("reason", "NOT_IN_PLAN"));
            }
        }
        if (command.chatTurnId() != null) {
            if (kind != AiBuildKind.VIDEO) {
                throw new BadRequestException(ErrorCode.BAD_REQUEST, "Only video exports accept a chat turn");
            }
            // This is a correlation key only. Editor access was checked above.
            Optional<AiLessonBuild> existing = builds.findByLessonIdOrderByCreatedAtDesc(lessonId).stream()
                    .filter(b -> courseId.equals(b.getCourseId()) && command.draftId().trim().equals(b.getDraftId()))
                    .filter(b -> command.chatTurnId().equals(b.getChatTurnId())).findFirst();
            if (existing.isPresent()) return toView(existing.get());
        }
        if (builds.existsByLessonIdAndStatusIn(lessonId, List.of(AiBuildStatus.QUEUED, AiBuildStatus.RUNNING))) {
            throw new ConflictException(ErrorCode.RESOURCE_ALREADY_EXISTS, "BUILD_ALREADY_RUNNING");
        }

        LessonDraftSource.Snapshot draft = drafts.find(command.draftId().trim())
                .filter(found -> courseId.equals(found.courseId()) && lessonId.equals(found.lessonId()))
                .orElseThrow(() -> new NotFoundException("Lesson draft not found with id: " + command.draftId()));
        validateScenes(draft, kind);
        int estimatedSeconds = draft.scenes().stream().mapToInt(scene -> Math.max(0, scene.path("seconds").asInt(0))).sum();
        long heldMinutes = 0;
        if (kind == AiBuildKind.VIDEO) {
            if (estimatedSeconds <= 0) {
                throw new BadRequestException(ErrorCode.BAD_REQUEST, "The draft has no estimated length to hold minutes for");
            }
            heldMinutes = AiVideoMinuteService.minutes(estimatedSeconds);
        }
        String voice = kind == AiBuildKind.VIDEO ? firstNonBlank(command.voice(), draft.voice()) : null;
        if (voice != null && voice.length() > 100) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, "voice is too long");
        }
        // the key comes from the caller's own voice, so nobody can name another author's recording (BR-AIC-23)
        String voiceSampleKey = null;
        if (VOICE_OWN.equals(voice)) {
            voiceSampleKey = instructorVoices.readySampleKey(currentUserId)
                    .orElseThrow(() -> new ConflictException(ErrorCode.EDIT_CONFLICT, "VOICE_NOT_READY"));
        }

        // BR-AIS-09: the build keeps the style of this moment, so a later change of the course style leaves it as it was
        LessonStyleSnapshot style = withLessonSet(lessonStyles.snapshot(courseId), draft);
        AiLessonBuild saved = insert(AiLessonBuild.builder()
                .courseId(courseId).lessonId(lessonId).kind(kind).status(AiBuildStatus.QUEUED).percent(0)
                .chatTurnId(command.chatTurnId()).attachWhenReady(kind == AiBuildKind.VIDEO && command.attachWhenReady()).draftId(draft.id()).draftVersion(draft.version()).voice(voice).language(draft.language())
                .estimatedSeconds(estimatedSeconds).heldMinutes(heldMinutes)
                .styleSnapshot(style.spec().toString()).styleVersion(style.version()).build());
        String prefix = "courses/" + courseId + "/lessons/" + lessonId + "/ai-builds/" + saved.getId() + "/";
        switch (kind) {
            case READING_PDF -> saved.setPdfKey(prefix + "lesson.pdf");
            case SLIDES -> {
                saved.setPdfKey(prefix + "slides.pdf");
                saved.setPptxKey(prefix + "slides.pptx");
            }
            case VIDEO -> {
                saved.setVideoKey(prefix + "lesson.mp4");
                saved.setSubtitlesKey(prefix + "subtitles.vtt");
            }
        }
        saved = builds.save(saved);

        if (kind == AiBuildKind.VIDEO) {
            AiVideoMinuteService.Refusal refusal = minutes.hold(courseId, saved.getId(), heldMinutes);
            if (refusal != null) {
                throw refused(refusal, heldMinutes, courseId);
            }
        }
        events.publishLessonBuildRequested(new LessonBuildRequestedEvent(saved.getId(), courseId, lessonId, kind.name(),
                draft.language(), voice, voiceSampleKey, truncate(lesson.getTitle() == null ? "" : lesson.getTitle(), MAX_TITLE), draft.version(),
                draft.scenes(), new LessonBuildRequestedEvent.OutputKeys(saved.getPdfKey(), saved.getVideoKey(),
                        saved.getSubtitlesKey(), saved.getPptxKey(), null), style.spec()));
        return toView(saved);
    }

    @Override
    @Transactional
    public AiLessonBuildView cancel(String currentUserId, String courseId, String lessonId, String buildId) {
        ensureEditor(currentUserId, courseId, lessonId);
        AiLessonBuild build = ownBuild(courseId, lessonId, buildId);
        if (build.getStatus() == AiBuildStatus.CANCELLED) {
            return toView(build);
        }
        if (!build.isActive()) {
            throw new ConflictException(ErrorCode.EDIT_CONFLICT, "BUILD_NOT_CANCELLABLE");
        }
        boolean queued = build.getStatus() == AiBuildStatus.QUEUED;
        build.setStatus(AiBuildStatus.CANCELLED);
        build.setFinishedAt(now());
        if (queued) {
            // nothing was rendered: the whole hold goes back now
            if (build.getKind() == AiBuildKind.VIDEO) {
                minutes.release(build.getId());
            }
            build.setChargedMinutes(0L);
        }
        // a running build keeps its hold until the worker reports what it rendered (failed CANCELLED) or finished
        AiLessonBuildView view = toView(builds.save(build));
        events.publishLessonBuildCancelRequested(new LessonBuildCancelRequestedEvent(build.getId()));
        return view;
    }

    @Override
    @Transactional
    public AiLessonBuildView attach(String currentUserId, String courseId, String lessonId, String buildId, AttachAiLessonBuildCommand command) {
        lessonService.ensureLessonInstructor(currentUserId, courseId, lessonId, null);
        AiLessonBuild build = ownBuild(courseId, lessonId, buildId);
        if (build.getStatus() != AiBuildStatus.READY) {
            throw new ConflictException(ErrorCode.EDIT_CONFLICT, build.getStatus() == AiBuildStatus.ATTACHED
                    ? "BUILD_ALREADY_ATTACHED" : "BUILD_NOT_READY");
        }
        // editing a scene after the render makes the build stale; a draft that is gone cannot vouch for it either
        boolean current = drafts.find(build.getDraftId()).map(draft -> draft.version() <= build.getDraftVersion()).orElse(false);
        if (!current) {
            throw new ConflictException(ErrorCode.EDIT_CONFLICT, "BUILD_STALE");
        }
        String target = command == null || command.targetLessonId() == null || command.targetLessonId().isBlank()
                ? lessonId : command.targetLessonId().trim();
        boolean replace = command != null && command.replace();
        boolean video = build.getKind() == AiBuildKind.VIDEO;
        lessonService.ensureLessonInstructor(currentUserId, courseId, target, video ? LessonType.VIDEO : LessonType.ARTICLE);
        String title = lessons.findByCourseAndStableId(courseId, target).stream().map(Lesson::getTitle)
                .filter(t -> t != null && !t.isBlank()).findFirst().orElse("lesson");

        if (video) {
            if (build.getVideoKey() == null) {
                throw new ConflictException(ErrorCode.EDIT_CONFLICT, "BUILD_NOT_READY");
            }
            // no automatic subtitle job and no subtitle minutes: the VTT comes from the approved script (BR-AIC-17)
            videos.attachAiVideo(target, build.getVideoKey(), title + ".mp4", MP4_TYPE, build.getVideoBytes(),
                    build.getDurationSeconds(), replace);
            if (build.getSubtitlesKey() != null) {
                subtitleTracks.attachAiTrack(target, build.getLanguage(), build.getSubtitlesKey(), build.getSubtitlesBytes());
            }
        } else {
            if (build.getPdfKey() == null) {
                throw new ConflictException(ErrorCode.EDIT_CONFLICT, "BUILD_NOT_READY");
            }
            articles.attachAiFile(target, build.getPdfKey(), title + ".pdf", PDF_TYPE, build.getPdfBytes(), replace);
        }
        build.setStatus(AiBuildStatus.ATTACHED);
        build.setAttachedAt(now());
        build.setAttachedLessonId(target);
        return toView(builds.save(build));
    }

    @Override
    @Transactional
    public void markProgress(String buildId, Integer percent) {
        builds.findById(buildId).filter(AiLessonBuild::isActive).ifPresent(build -> {
            build.setStatus(AiBuildStatus.RUNNING);
            int reported = percent == null ? 0 : Math.max(0, Math.min(99, percent));
            build.setPercent(Math.max(build.getPercent(), reported));
            builds.save(build);
        });
    }

    @Override
    @Transactional
    public void markCompleted(AiBuildCompletedCommand command) {
        Optional<AiLessonBuild> found = builds.findById(command.buildId());
        if (found.isEmpty()) {
            log.warn("A render result names no build buildId={}", command.buildId());
            return;
        }
        AiLessonBuild build = found.get();
        if (build.getStatus() == AiBuildStatus.READY || build.getStatus() == AiBuildStatus.ATTACHED
                || build.getStatus() == AiBuildStatus.FAILED) {
            return;
        }
        String problem = acceptFiles(build, command);
        if (problem != null) {
            markFailed(build.getId(), "INVALID_RESULT", problem, null);
            return;
        }
        build.setRendererVersion(truncate(command.rendererVersion(), 100));
        Integer duration = command.durationSeconds() == null ? null : (int) Math.ceil(command.durationSeconds());
        build.setDurationSeconds(duration);
        boolean video = build.getKind() == AiBuildKind.VIDEO;
        if (build.getStatus() == AiBuildStatus.CANCELLED) {
            // the author cancelled while it ran and the worker had already finished: only the rendered part is charged
            if (video && build.getChargedMinutes() == null) {
                build.setChargedMinutes(chargeRendered(build, duration));
            }
            builds.save(build);
            return;
        }
        build.setStatus(AiBuildStatus.READY);
        build.setPercent(100);
        build.setFinishedAt(now());
        if (video) {
            long charged = duration == null || duration <= 0 ? build.getHeldMinutes()
                    : Math.min(AiVideoMinuteService.minutes(duration), build.getHeldMinutes());
            minutes.settle(build.getId(), build.getHeldMinutes(), duration);
            build.setChargedMinutes(charged);
        }
        builds.save(build);
        notifyAuthor(build, LessonBuildFinishedEvent.READY);
    }

    @Override
    @Transactional
    public void markFailed(String buildId, String code, String message, Integer renderedSeconds) {
        Optional<AiLessonBuild> found = builds.findById(buildId);
        if (found.isEmpty()) {
            log.warn("A render failure names no build buildId={}", buildId);
            return;
        }
        AiLessonBuild build = found.get();
        if (build.getStatus() == AiBuildStatus.READY || build.getStatus() == AiBuildStatus.ATTACHED
                || build.getStatus() == AiBuildStatus.FAILED) {
            return;
        }
        boolean cancellation = CODE_CANCELLED.equals(code);
        if (build.getStatus() == AiBuildStatus.CANCELLED) {
            // a cancelled-while-queued build has nothing held any more
            if (build.getKind() == AiBuildKind.VIDEO && build.getChargedMinutes() == null) {
                if (cancellation) {
                    build.setChargedMinutes(chargeRendered(build, renderedSeconds));
                } else {
                    minutes.release(build.getId());
                    build.setChargedMinutes(0L);
                }
                builds.save(build);
            }
            return;
        }
        if (cancellation) {
            build.setStatus(AiBuildStatus.CANCELLED);
            build.setFinishedAt(now());
            if (build.getKind() == AiBuildKind.VIDEO) {
                build.setChargedMinutes(chargeRendered(build, renderedSeconds));
            }
            builds.save(build);
            return;
        }
        fail(build, code, message);
    }

    @Override
    public int sweepStuck() {
        LocalDateTime cutoff = now().minusHours(STUCK_AFTER_HOURS);
        List<AiLessonBuild> running = builds.findIdleSince(
                List.of(AiBuildStatus.QUEUED, AiBuildStatus.RUNNING), cutoff, PURGE_BATCH);
        running.forEach(build -> fail(build, "RENDER_TIMEOUT", "The render worker stopped reporting"));
        // cancelled while running and the worker never said how much it rendered: nothing is charged
        List<AiLessonBuild> cancelled = builds.findIdleSince(List.of(AiBuildStatus.CANCELLED), cutoff, PURGE_BATCH).stream()
                .filter(build -> build.getKind() == AiBuildKind.VIDEO && build.getChargedMinutes() == null).toList();
        cancelled.forEach(build -> {
            minutes.release(build.getId());
            build.setChargedMinutes(0L);
            builds.save(build);
        });
        return running.size() + cancelled.size();
    }

    @Override
    public int purgeExpired() {
        LocalDateTime cutoff = now().minusDays(PURGE_AFTER_DAYS);
        List<AiLessonBuild> expired = builds.findFinishedBefore(
                List.of(AiBuildStatus.READY, AiBuildStatus.FAILED, AiBuildStatus.CANCELLED), cutoff, PURGE_BATCH);
        if (expired.isEmpty()) {
            return 0;
        }
        // a hold that never closed (a worker that never reported) goes back with the build
        expired.stream().filter(build -> build.getKind() == AiBuildKind.VIDEO).forEach(build -> minutes.release(build.getId()));
        List<String> keys = expired.stream().flatMap(build -> build.objectKeys().stream()).distinct().toList();
        if (!keys.isEmpty()) {
            int notDeleted = storage.deleteObjects(keys);
            if (notDeleted > 0) {
                log.warn("AI build purge kept its rows: {} of {} objects were not deleted", notDeleted, keys.size());
                return 0;
            }
        }
        builds.deleteAll(expired);
        return expired.size();
    }

    private void fail(AiLessonBuild build, String code, String message) {
        build.setStatus(AiBuildStatus.FAILED);
        build.setFinishedAt(now());
        build.setError(truncate(message == null || message.isBlank() ? code : code + ": " + message, MAX_ERROR));
        if (build.getKind() == AiBuildKind.VIDEO) {
            // a system failure costs the author nothing
            minutes.release(build.getId());
            build.setChargedMinutes(0L);
        }
        builds.save(build);
        notifyAuthor(build, LessonBuildFinishedEvent.FAILED);
    }

    private long chargeRendered(AiLessonBuild build, Integer renderedSeconds) {
        minutes.chargeRendered(build.getId(), build.getHeldMinutes(), renderedSeconds);
        return renderedSeconds == null || renderedSeconds <= 0 ? 0
                : Math.min(AiVideoMinuteService.minutes(renderedSeconds), build.getHeldMinutes());
    }

    /** Takes the keys and sizes the worker reports; returns what is wrong with them, or null. */
    private String acceptFiles(AiLessonBuild build, AiBuildCompletedCommand command) {
        if (command.files() == null || command.files().isEmpty()) {
            return "no files reported";
        }
        for (AiBuildCompletedCommand.File file : command.files()) {
            if (file.role() == null || file.key() == null) {
                return "a file without role or key";
            }
            boolean expected = switch (file.role()) {
                case "pdf" -> file.key().equals(build.getPdfKey());
                case "video" -> file.key().equals(build.getVideoKey());
                case "subtitles" -> file.key().equals(build.getSubtitlesKey());
                case "pptx" -> file.key().equals(build.getPptxKey());
                default -> false;
            };
            if (!expected) {
                return "a " + file.role() + " file at a key the request did not name";
            }
            switch (file.role()) {
                case "pdf" -> build.setPdfBytes(file.bytes());
                case "video" -> build.setVideoBytes(file.bytes());
                case "subtitles" -> build.setSubtitlesBytes(file.bytes());
                default -> build.setPptxBytes(file.bytes());
            }
        }
        boolean hasPdf = command.files().stream().anyMatch(file -> "pdf".equals(file.role()));
        boolean hasVideo = command.files().stream().anyMatch(file -> "video".equals(file.role()));
        if (build.getKind() == AiBuildKind.VIDEO ? !hasVideo : !hasPdf) {
            return "the " + (build.getKind() == AiBuildKind.VIDEO ? "video" : "pdf") + " file is missing";
        }
        return null;
    }

    private void notifyAuthor(AiLessonBuild build, String outcome) {
        String author = build.getCreatedBy();
        if (author == null || author.isBlank()) {
            return;
        }
        String lessonTitle = lessons.findPlacementsByStableId(build.getLessonId()).stream()
                .filter(placement -> build.getCourseId().equals(placement.courseId())).map(LessonPlacement::lessonTitle)
                .findFirst().orElse(null);
        String courseTitle = catalogLookup.course(build.getCourseId()).map(CourseInfo::getTitle).orElse(null);
        events.publishLessonBuildFinished(new LessonBuildFinishedEvent(build.getId(), build.getCourseId(), build.getLessonId(),
                lessonTitle, courseTitle, build.getKind().name(), outcome, author));
    }

    private AiLessonBuild insert(AiLessonBuild build) {
        try {
            return builds.save(build);
        } catch (DataIntegrityViolationException duplicate) {
            // the unique key on the active lesson: another export started between the check and the insert
            throw new ConflictException(ErrorCode.RESOURCE_ALREADY_EXISTS, "BUILD_ALREADY_RUNNING");
        }
    }

    /** BR-AIS-29: the lesson's own layout set, when the draft has one, replaces the course style's for this build. */
    private LessonStyleSnapshot withLessonSet(LessonStyleSnapshot course, LessonDraftSource.Snapshot draft) {
        JsonNode lessonSet = draft.layoutSet();
        if (lessonSet == null || lessonSet.isNull() || lessonSet.isMissingNode()) {
            return course;
        }
        ObjectNode merged = course.spec().deepCopy();
        merged.set("layoutSet", lessonSet);
        return new LessonStyleSnapshot(styleChecker.check(merged).spec(), course.version());
    }

    private void validateScenes(LessonDraftSource.Snapshot draft, AiBuildKind kind) {
        if (draft.language() == null || !LANGUAGES.contains(draft.language())) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, "The draft's language is not supported");
        }
        if (draft.scenes().isEmpty() || draft.scenes().size() > MAX_SCENES) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, "A draft needs between 1 and " + MAX_SCENES + " scenes to export");
        }
        if (kind == AiBuildKind.VIDEO) {
            for (JsonNode scene : draft.scenes()) {
                if (scene.path("narration").asText("").isBlank()) {
                    throw new BadRequestException(ErrorCode.BAD_REQUEST, "Every scene needs narration for a video");
                }
            }
        }
    }

    private BadRequestException refused(AiVideoMinuteService.Refusal refusal, long minutesNeeded, String courseId) {
        return switch (refusal) {
            case NOT_IN_PLAN -> new BadRequestException(ErrorCode.FEATURE_NOT_ENTITLED, "AI video is not part of this plan",
                    Map.of("reason", refusal.name()));
            case OVER_CAP -> new BadRequestException(ErrorCode.QUOTA_EXCEEDED, "The video is longer than this plan allows",
                    Map.of("reason", refusal.name(), "neededMinutes", minutesNeeded));
            case NO_MINUTES -> new BadRequestException(ErrorCode.QUOTA_EXCEEDED, "Not enough AI video minutes left this month",
                    Map.of("reason", refusal.name(), "neededMinutes", minutesNeeded));
        };
    }

    /** Anyone who may edit the course's content, including while it waits for review: this endpoint only reads and cancels. */
    private void ensureEditor(String currentUserId, String courseId, String lessonId) {
        if (currentUserId == null || !courseAccess.hasCourseCapability(currentUserId, courseId, CourseMembershipRole.EDITOR)) {
            throw new ForbiddenException(ErrorCode.NOT_RESOURCE_OWNER, "You are not allowed to access this course");
        }
        lessonService.ensureLessonBelongsToCourse(courseId, lessonId, null);
    }

    private AiLessonBuild ownBuild(String courseId, String lessonId, String buildId) {
        return builds.findByIdAndLessonId(buildId, lessonId).filter(build -> courseId.equals(build.getCourseId()))
                .orElseThrow(() -> new NotFoundException("Build not found with id: " + buildId));
    }

    private AiLessonBuildView toView(AiLessonBuild build) {
        boolean filesExist = build.getStatus() == AiBuildStatus.READY || build.getStatus() == AiBuildStatus.ATTACHED;
        return new AiLessonBuildView(build.getId(), build.getKind().name(), build.getStatus().name(), build.getPercent(),
                build.getDraftId(), build.getChatTurnId(), build.isAttachWhenReady(), build.getVoice(), build.getDraftVersion(), build.getEstimatedSeconds(), build.getDurationSeconds(),
                build.getHeldMinutes(), build.getChargedMinutes(),
                new AiLessonBuildView.Files(url(filesExist, build.getPdfKey()), url(filesExist, build.getVideoKey()),
                        url(filesExist, build.getSubtitlesKey()), url(filesExist, build.getPptxKey())),
                build.getError(), build.getCreatedAt(), build.getFinishedAt());
    }

    private String url(boolean filesExist, String key) {
        return filesExist && key != null ? storage.publicUrl(key) : null;
    }

    private LocalDateTime now() {
        return LocalDateTime.now(clock);
    }

    private static String firstNonBlank(String first, String second) {
        if (first != null && !first.isBlank()) {
            return first.trim();
        }
        return second == null || second.isBlank() ? null : second.trim();
    }

    private static String truncate(String value, int max) {
        return value == null || value.length() <= max ? value : value.substring(0, max);
    }
}
