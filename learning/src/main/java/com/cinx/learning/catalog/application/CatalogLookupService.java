package com.cinx.learning.catalog.application;

import java.util.HashMap;
import com.cinx.learning.catalog.domain.Lesson;
import com.cinx.learning.catalog.application.query.AssignmentLessonInfo;
import com.cinx.learning.catalog.application.query.CourseDraftInfo;
import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.catalog.application.query.CourseInstructorMembershipInfo;
import com.cinx.learning.catalog.application.query.LessonInfo;
import com.cinx.learning.catalog.application.query.VideoLessonInfo;
import com.cinx.learning.catalog.domain.AssignmentLessonRepository;
import com.cinx.learning.catalog.domain.Category;
import com.cinx.learning.catalog.domain.CategoryRepository;
import com.cinx.learning.catalog.domain.CourseDraftRepository;
import com.cinx.learning.catalog.domain.CourseInstructorMembershipRepository;
import com.cinx.learning.catalog.domain.CourseRepository;
import com.cinx.learning.catalog.domain.CourseReviewNoteRepository;
import com.cinx.learning.catalog.domain.LessonRepository;
import com.cinx.learning.catalog.domain.QuizQuestionRepository;
import com.cinx.learning.catalog.domain.RejectCourseReasonRepository;
import com.cinx.learning.catalog.domain.VideoLessonRepository;
import com.cinx.learning.shared.domain.CourseMembershipStatus;
import com.cinx.learning.shared.domain.CourseStatus;
import com.cinx.learning.shared.domain.ReviewNoteStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;

@Service
@RequiredArgsConstructor
@Transactional(readOnly = true)
public class CatalogLookupService implements CatalogLookup {
    private final CourseRepository courseRepository;
    private final CourseDraftRepository courseDraftRepository;
    private final CourseInstructorMembershipRepository membershipRepository;
    private final CategoryRepository categoryRepository;
    private final LessonRepository lessonRepository;
    private final VideoLessonRepository videoLessonRepository;
    private final AssignmentLessonRepository assignmentLessonRepository;
    private final QuizQuestionRepository quizQuestionRepository;
    private final CourseReviewNoteRepository reviewNoteRepository;
    private final RejectCourseReasonRepository rejectCourseReasonRepository;

    @Override
    public Optional<CourseInfo> course(String courseId) {
        return courseRepository.findById(courseId).map(CourseInfo::of);
    }

    @Override
    public List<CourseInfo> courses(Collection<String> courseIds) {
        return courseRepository.findAllById(courseIds).stream().map(CourseInfo::of).toList();
    }

    @Override
    public List<CourseInfo> publishedCourses(List<String> courseIds) {
        return courseRepository.findPublishedByIds(courseIds).stream().map(CourseInfo::of).toList();
    }

    @Override
    public List<String> courseIdsOfInstructor(String instructorId) {
        return courseRepository.findIdsByInstructorId(instructorId);
    }

    @Override
    public long countCoursesByStatus(CourseStatus status) {
        return courseRepository.countByStatus(status);
    }

    @Override
    public long countInstructorsOfPublishedCourses() {
        return courseRepository.countDistinctInstructorsOfPublishedCourses();
    }

    @Override
    public Optional<CourseDraftInfo> draftOfCourse(String courseId) {
        return courseDraftRepository.findByCourse(courseId).map(CourseDraftInfo::of);
    }

    @Override
    public Map<String, CourseDraftInfo> draftsOfCourses(Collection<String> courseIds) {
        Map<String, CourseDraftInfo> result = new HashMap<>();
        courseDraftRepository.findByCourseIn(courseIds).forEach((courseId, draft) -> result.put(courseId, CourseDraftInfo.of(draft)));
        return result;
    }

    @Override
    public Map<String, List<LessonInfo>> publishedLessonsOfCourses(Collection<String> courseIds) {
        return lessonInfos(lessonRepository.findPublishedByCourseIn(courseIds));
    }

    @Override
    public Map<String, List<LessonInfo>> draftLessonsOfDrafts(Collection<String> draftIds) {
        return lessonInfos(lessonRepository.findDraftByDraftIn(draftIds));
    }

    private static Map<String, List<LessonInfo>> lessonInfos(Map<String, List<Lesson>> lessons) {
        Map<String, List<LessonInfo>> result = new HashMap<>();
        lessons.forEach((owner, list) -> result.put(owner, list.stream().map(LessonInfo::of).toList()));
        return result;
    }

    @Override
    public Map<String, Integer> sentReviewNoteCounts(Collection<String> courseIds) {
        return reviewNoteRepository.countByCourseIdInAndStatus(courseIds, ReviewNoteStatus.SENT);
    }

    @Override
    public List<CourseInstructorMembershipInfo> activeMembershipsOf(String instructorId) {
        return membershipRepository.findByInstructorIdAndStatus(instructorId, CourseMembershipStatus.ACTIVE).stream()
                .map(CourseInstructorMembershipInfo::of)
                .toList();
    }

    @Override
    public List<String> teamOf(String courseId) {
        Set<String> team = new LinkedHashSet<>();
        courseRepository.findById(courseId).map(course -> course.getInstructorId()).ifPresent(team::add);
        membershipRepository.findByCourseIdAndStatusOrderByCreatedAtAsc(courseId, CourseMembershipStatus.ACTIVE)
                .forEach(membership -> team.add(membership.getInstructorId()));
        team.remove(null);
        return List.copyOf(team);
    }

    @Override
    public Map<String, String> categoryNames(Collection<String> categoryIds) {
        return categoryRepository.findAllById(categoryIds).stream()
                .collect(Collectors.toMap(Category::getId, Category::getName));
    }

    @Override
    public List<LessonInfo> readableLessons(String courseId) {
        return lessonRepository.findEnrolledReadableByCourse(courseId).stream().map(LessonInfo::of).toList();
    }

    @Override
    public List<LessonInfo> readableLessonsOfCourses(Collection<String> courseIds) {
        return lessonRepository.findEnrolledReadableByCourseIn(courseIds).stream().map(LessonInfo::of).toList();
    }

    @Override
    public List<LessonInfo> readableLessonsByStableIds(Collection<String> stableIds) {
        return lessonRepository.findReadableByStableIdIn(stableIds).stream().map(LessonInfo::of).toList();
    }

    @Override
    public List<LessonInfo> readableLessonsByStableId(String courseId, String stableId) {
        return lessonRepository.findReadableByCourseAndStableId(courseId, stableId).stream().map(LessonInfo::of).toList();
    }

    @Override
    public Optional<com.cinx.learning.catalog.domain.LessonPlace> lessonPlace(String stableId) {
        return lessonRepository.findPlaceByStableId(stableId);
    }

    @Override
    public List<LessonInfo> publishedLessons(String courseId) {
        return lessonRepository.findPublishedByCourse(courseId).stream().map(LessonInfo::of).toList();
    }

    @Override
    public List<LessonInfo> draftLessons(String draftId) {
        return lessonRepository.findDraftByDraft(draftId).stream().map(LessonInfo::of).toList();
    }

    @Override
    public Optional<VideoLessonInfo> videoLesson(String lessonId) {
        return videoLessonRepository.findByLessonId(lessonId).map(VideoLessonInfo::of);
    }

    @Override
    public List<VideoLessonInfo> videoLessons(Collection<String> lessonIds) {
        return videoLessonRepository.findAllByLessonIdIn(lessonIds).stream().map(VideoLessonInfo::of).toList();
    }

    @Override
    public Optional<AssignmentLessonInfo> assignmentLesson(String lessonId) {
        return assignmentLessonRepository.findById(lessonId).map(AssignmentLessonInfo::of);
    }

    @Override
    public Map<String, Long> quizQuestionCounts(Collection<String> quizLessonIds) {
        return quizQuestionRepository.countPerQuizLesson(quizLessonIds).stream()
                .collect(Collectors.toMap(QuizQuestionRepository.QuizCount::getLessonId, QuizQuestionRepository.QuizCount::getTotal));
    }

    @Override
    public int sentReviewNoteCount(String courseId) {
        return reviewNoteRepository.findAllByCourseIdAndStatusOrderByCreatedAtAsc(courseId, ReviewNoteStatus.SENT).size();
    }

    @Override
    public Optional<LocalDateTime> lastRejectedAt(String courseId) {
        return rejectCourseReasonRepository.findByCourse(courseId)
                .map(reason -> reason.getUpdatedAt() != null ? reason.getUpdatedAt() : reason.getCreatedAt());
    }

    @Override
    public Map<String, LocalDateTime> lastRejectedAtOfCourses(Collection<String> courseIds) {
        Map<String, LocalDateTime> result = new HashMap<>();
        rejectCourseReasonRepository.findByCourses(courseIds).forEach(reason -> {
            LocalDateTime at = reason.getUpdatedAt() != null ? reason.getUpdatedAt() : reason.getCreatedAt();
            if (at != null) {
                result.put(reason.getCourseId(), at);
            }
        });
        return result;
    }
}
