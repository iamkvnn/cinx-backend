package com.cinx.learning.enrollment.application;

import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.catalog.application.query.CourseInfo;
import com.cinx.learning.catalog.application.query.LessonInfo;
import com.cinx.learning.catalog.application.query.VideoLessonInfo;
import com.cinx.learning.enrollment.application.query.EnrolledVideoLessonsView;
import com.cinx.learning.enrollment.domain.CourseEntitlement;
import com.cinx.learning.enrollment.domain.CourseEntitlementRepository;
import com.cinx.learning.shared.domain.LessonType;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class EnrolledVideoLessonService implements IEnrolledVideoLessonService {
    private final CourseEntitlementRepository entitlementRepository;
    private final CatalogLookup catalogLookup;

    /** Courses the learner is entitled to, newest grant first, each with its readable video lessons that have a video. */
    @Override
    @Transactional(readOnly = true)
    public EnrolledVideoLessonsView videoLessonsOf(String userId) {
        return videoLessonsIn(entitlementRepository.findAllByUserIdOrderByGrantedAtDesc(userId).stream()
                .map(CourseEntitlement::getCourseId).distinct().toList());
    }

    /** Courses the instructor teaches, each with its video lessons that have a video; a zone host lectures from these. */
    @Override
    @Transactional(readOnly = true)
    public EnrolledVideoLessonsView taughtVideoLessonsOf(String instructorId) {
        return videoLessonsIn(catalogLookup.courseIdsOfInstructor(instructorId));
    }

    private EnrolledVideoLessonsView videoLessonsIn(List<String> courseIds) {
        if (courseIds.isEmpty()) {
            return new EnrolledVideoLessonsView(List.of());
        }
        Map<String, CourseInfo> courses = catalogLookup.courses(courseIds).stream()
                .collect(Collectors.toMap(CourseInfo::getId, Function.identity(), (a, b) -> a));
        Map<String, List<LessonInfo>> lessonsByCourse = new LinkedHashMap<>();
        for (String courseId : courseIds) {
            if (!courses.containsKey(courseId)) continue;
            lessonsByCourse.put(courseId, catalogLookup.readableLessons(courseId).stream()
                    .filter(lesson -> lesson.getLessonType() == LessonType.VIDEO).toList());
        }
        // video rows, like lesson links and the lecture's video lookup, key a lesson by its stable id
        Map<String, VideoLessonInfo> videos = catalogLookup.videoLessons(lessonsByCourse.values().stream()
                        .flatMap(List::stream).map(LessonInfo::getStableId).toList()).stream()
                .filter(video -> video.getVideoUrl() != null && !video.getVideoUrl().isBlank())
                .collect(Collectors.toMap(VideoLessonInfo::getLessonId, Function.identity(), (a, b) -> a));
        return new EnrolledVideoLessonsView(lessonsByCourse.entrySet().stream()
                .map(entry -> new EnrolledVideoLessonsView.Course(entry.getKey(), courses.get(entry.getKey()).getTitle(),
                        entry.getValue().stream()
                                .filter(lesson -> videos.containsKey(lesson.getStableId()))
                                .map(lesson -> new EnrolledVideoLessonsView.Lesson(lesson.getStableId(), lesson.getTitle(),
                                        durationOf(videos.get(lesson.getStableId()), lesson)))
                                .toList()))
                .filter(course -> !course.lessons().isEmpty())
                .toList());
    }

    private static long durationOf(VideoLessonInfo video, LessonInfo lesson) {
        if (video.getDuration() != null) return video.getDuration();
        return lesson.getDuration() == null ? 0L : lesson.getDuration();
    }
}
