package com.cinx.learning.featured.application;

import com.cinx.learning.featured.domain.FeaturedCourseRepository;
import com.cinx.learning.featured.domain.FeaturedLearningPathRepository;
import com.cinx.learning.featured.domain.FeaturedPathLesson;
import com.cinx.learning.shared.application.CourseDeletionHook;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;

@Component
@RequiredArgsConstructor
class FeaturedCourseDeletion implements CourseDeletionHook {
    private final FeaturedCourseRepository featuredCourseRepository;
    private final FeaturedLearningPathRepository featuredLearningPathRepository;

    @Override
    public void onCourseDeleted(String courseId, Collection<String> lessonStableIds) {
        featuredCourseRepository.deleteAll(featuredCourseRepository.findAllByCourseId(courseId));
        featuredLearningPathRepository.findAllContainingCourse(courseId).forEach(path -> {
            path.getCourseIds().removeIf(courseId::equals);
            if (path.getItems() != null) {
                List<FeaturedPathLesson> kept = path.getItems().stream()
                        .filter(item -> !courseId.equals(item.courseId()))
                        .toList();
                path.setItems(java.util.stream.IntStream.range(0, kept.size())
                        .mapToObj(index -> new FeaturedPathLesson(kept.get(index).courseId(), kept.get(index).lessonId(),
                                index, kept.get(index).phase()))
                        .toList());
            }
            featuredLearningPathRepository.save(path);
        });
    }
}
