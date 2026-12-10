package com.cinx.learning.lab.application;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.common.paging.PageQuery;
import com.cinx.common.paging.PageResult;
import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.catalog.application.InstructorDirectory;
import com.cinx.learning.catalog.application.query.CourseDraftInfo;
import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.catalog.application.query.LessonInfo;
import com.cinx.learning.catalog.application.query.UserView;
import com.cinx.learning.lab.application.query.LabBundle;
import com.cinx.learning.lab.application.query.LabReviewView;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabLessonRepository;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabReleaseRepository;
import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.cinx.learning.lab.domain.LabReviewStatus;
import com.cinx.learning.shared.application.UpstreamCallException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

@Slf4j
@Service
@RequiredArgsConstructor
public class LabReviewService implements ILabReviewService {
    static final int MAX_REASON_CHARS = 1000;
    static final int MAX_PAGE_SIZE = 100;

    private final LabReleaseRepository releases;
    private final LabLessonRepository labs;
    private final LabReleaseService releaseService;
    private final CatalogLookup catalogLookup;
    private final LabNotificationEvents notifications;
    private final InstructorDirectory instructors;
    private final ObjectMapper json;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public PageResult<LabReviewView> list(LabReviewStatus status, int page, int size) {
        if (status == null || status == LabReviewStatus.NOT_REQUIRED) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "status must be PENDING_REVIEW, APPROVED or REJECTED");
        }
        PageResult<LabRelease> found = releases.findByReviewStatus(status, new PageQuery(Math.max(1, page), Math.min(MAX_PAGE_SIZE, Math.max(1, size)), null));
        Context context = context(found.content());
        return found.map(release -> row(release, context, false));
    }

    @Override
    @Transactional(readOnly = true)
    public LabReviewView get(String releaseId) {
        LabRelease release = reviewed(releases.findById(releaseId).orElseThrow(() -> new NotFoundException("Lab release not found")));
        return row(release, context(List.of(release)), true);
    }

    @Override
    @Transactional
    public LabReviewView approve(String adminId, String releaseId) {
        LabRelease release = pending(releaseId);
        String lessonId = release.getLessonId();
        LabLesson lab = labs.findById(lessonId).orElseThrow(() -> new NotFoundException("No lab for lesson " + lessonId));
        LocalDateTime now = LocalDateTime.now(clock);
        release.setReviewStatus(LabReviewStatus.APPROVED);
        release.setReviewedBy(adminId);
        release.setReviewedAt(now);
        release.setReviewReason(null);
        release = releaseService.promote(lab, release, now);
        notifications.reviewDecided(release, true, null);
        return row(release, context(List.of(release)), false);
    }

    @Override
    @Transactional
    public LabReviewView reject(String adminId, String releaseId, String reason) {
        String trimmed = reason == null ? "" : reason.strip();
        if (trimmed.isEmpty()) {
            throw new BadRequestException(ErrorCode.REJECTION_REASON_REQUIRED, "A reason is needed to reject a lab release");
        }
        if (trimmed.length() > MAX_REASON_CHARS) {
            throw new BadRequestException(ErrorCode.VALIDATION_FAILED, "The reason is at most " + MAX_REASON_CHARS + " characters");
        }
        LabRelease release = pending(releaseId);
        release.setStatus(LabReleaseStatus.REJECTED);
        release.setReviewStatus(LabReviewStatus.REJECTED);
        release.setReviewReason(trimmed);
        release.setReviewedBy(adminId);
        release.setReviewedAt(LocalDateTime.now(clock));
        release = releases.save(release);
        notifications.reviewDecided(release, false, trimmed);
        return row(release, context(List.of(release)), false);
    }

    /** The release locked for the decision; only a validated release that waits for review can be decided. */
    private LabRelease pending(String releaseId) {
        LabRelease release = releases.findByIdForUpdate(releaseId).orElseThrow(() -> new NotFoundException("Lab release not found"));
        if (release.getReviewStatus() != LabReviewStatus.PENDING_REVIEW || release.getStatus() != LabReleaseStatus.VALIDATED) {
            throw new ConflictException(ErrorCode.LAB_REVIEW_NOT_PENDING, "The lab release is not waiting for review");
        }
        return release;
    }

    private static LabRelease reviewed(LabRelease release) {
        if (release.getReviewStatus() == LabReviewStatus.NOT_REQUIRED) {
            throw new NotFoundException("Lab release not found");
        }
        return release;
    }

    /** Course, lesson and instructor names for a set of releases, looked up once per course and user */
    private record Context(Map<String, LabLesson> labs, Map<String, String> courseTitles, Map<String, Map<String, String>> lessonTitles,
                           Map<String, String> instructorNames) {
    }

    private Context context(Collection<LabRelease> list) {
        Map<String, LabLesson> byLesson = labs.findAllByIds(list.stream().map(LabRelease::getLessonId).distinct().toList()).stream()
                .collect(Collectors.toMap(LabLesson::getLessonId, Function.identity(), (a, b) -> a));
        Set<String> courseIds = byLesson.values().stream().map(LabLesson::getCourseId).collect(Collectors.toCollection(LinkedHashSet::new));
        Map<String, String> courseTitles = courseIds.isEmpty() ? Map.of() : catalogLookup.courses(courseIds).stream()
                .collect(Collectors.toMap(CourseInfo::getId, CourseInfo::getTitle, (a, b) -> a));
        Map<String, Map<String, String>> lessonTitles = new HashMap<>();
        for (String courseId : courseIds) {
            lessonTitles.put(courseId, lessonTitles(courseId));
        }
        List<String> userIds = list.stream().map(LabReviewService::submitter).distinct().toList();
        return new Context(byLesson, courseTitles, lessonTitles, names(userIds));
    }

    /** Lesson titles by stable id: the published ones, over which the draft's newer titles win */
    private Map<String, String> lessonTitles(String courseId) {
        Map<String, String> titles = new HashMap<>();
        for (LessonInfo lesson : catalogLookup.readableLessons(courseId)) {
            titles.put(lesson.getStableId(), lesson.getTitle());
        }
        CourseDraftInfo draft = catalogLookup.draftOfCourse(courseId).orElse(null);
        if (draft != null) {
            for (LessonInfo lesson : catalogLookup.draftLessons(draft.getId())) {
                titles.put(lesson.getStableId(), lesson.getTitle());
            }
        }
        return titles;
    }

    private Map<String, String> names(List<String> userIds) {
        if (userIds.isEmpty()) {
            return Map.of();
        }
        try {
            ApiResponse<List<UserView>> response = instructors.getInstructorsByIds(userIds);
            return response == null || response.data() == null ? Map.of() : response.data().stream()
                    .collect(Collectors.toMap(UserView::userId, UserView::name, (a, b) -> a));
        } catch (UpstreamCallException e) {
            log.warn("Cannot read instructor names for the lab review queue: {}", e.getMessage());
            return Map.of();
        }
    }

    private static String submitter(LabRelease release) {
        return release.getReviewSubmittedBy() != null ? release.getReviewSubmittedBy() : release.getCreatedBy();
    }

    private LabReviewView row(LabRelease release, Context context, boolean withDetail) {
        LabLesson lab = context.labs().get(release.getLessonId());
        String courseId = lab == null ? null : lab.getCourseId();
        LabBundle bundle = readBundle(release);
        String submitter = submitter(release);
        int version = releaseService.historyReleases(release.getLessonId()).stream().map(LabRelease::getId).toList().indexOf(release.getId()) + 1;
        LabReviewView.Detail detail = null;
        if (withDetail) {
            LabBundle.Environment env = bundle.environment();
            detail = new LabReviewView.Detail(bundle.statement(), env == null ? "" : env.setupScript(), env == null ? null : env.recipe(),
                    bundle.steps().stream().map(s -> new LabReviewView.Step(s.id(), s.title(), s.body(), s.checkScript(), s.solveScript())).toList(),
                    previousOf(release));
        }
        return new LabReviewView(release.getId(), version, courseId, courseId == null ? null : context.courseTitles().get(courseId),
                release.getLessonId(), courseId == null ? null : context.lessonTitles().getOrDefault(courseId, Map.of()).get(release.getLessonId()),
                submitter, context.instructorNames().get(submitter), bundle.environment() == null ? null : bundle.environment().imageId(),
                release.getReviewSubmittedAt(), release.getReviewStatus(), release.getReviewedAt(), release.getReviewedBy(),
                release.getReviewReason(), detail);
    }

    /** The release before this one that learners got, or null when there was none */
    private String previousOf(LabRelease release) {
        return releases.findByLessonIdAndStatusIn(release.getLessonId(), List.of(LabReleaseStatus.PUBLISHED, LabReleaseStatus.RETIRED)).stream()
                .filter(r -> r.getNumber() < release.getNumber()).findFirst().map(LabRelease::getId).orElse(null);
    }

    private LabBundle readBundle(LabRelease release) {
        try {
            return json.readValue(release.getBundle(), LabBundle.class);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Cannot read the bundle of release " + release.getId(), e);
        }
    }
}
