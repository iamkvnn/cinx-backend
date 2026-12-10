package com.cinx.learning.instructor.infrastructure.persistence;

import com.cinx.common.paging.PageResult;
import com.cinx.learning.instructor.application.CourseLearnerRows;
import com.cinx.learning.instructor.application.IInstructorCourseService.LearnerFilter;
import com.cinx.learning.instructor.application.IInstructorCourseService.LearnerSort;
import com.cinx.learning.instructor.application.query.CourseLearnersView;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Sort;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

/**
 * The upserts carry no {@code @Transactional} of their own: they run inside the caller's write, and an exception
 * crossing a transactional proxy here would mark that write for rollback.
 */
@Component
@RequiredArgsConstructor
class CourseLearnerRowsAdapter implements CourseLearnerRows {
    private final CourseLearnerRowJpaRepository jpa;

    static String idOf(String courseId, String userId) {
        return courseId + ":" + userId;
    }

    static int percent(int completed, int total) {
        return total == 0 ? 0 : (int) Math.round(completed * 100.0 / total);
    }

    @Override
    public void joined(String courseId, String userId, LocalDateTime joinedAt) {
        jpa.upsertJoined(idOf(courseId, userId), courseId, userId, joinedAt);
    }

    @Override
    public void progress(String courseId, String userId, int completedItems, int totalItems, Double avgScore) {
        jpa.upsertProgress(idOf(courseId, userId), courseId, userId, percent(completedItems, totalItems), completedItems,
                totalItems, avgScore);
    }

    @Override
    public void activity(String courseId, String userId, LocalDateTime at, long addedSeconds) {
        jpa.upsertActivity(idOf(courseId, userId), courseId, userId, at, addedSeconds);
    }

    @Override
    public void certificate(String courseId, String userId, CourseLearnersView.CertificateState state, String requestId) {
        jpa.upsertCertificate(idOf(courseId, userId), courseId, userId, state.name(), requestId);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<Stored> search(String courseId, String foldedNeedle, LearnerFilter filter, LocalDateTime inactiveBefore,
                                     LearnerSort sort, boolean ascending, int page, int size) {
        String property = switch (sort == null ? LearnerSort.JOINED : sort) {
            case JOINED -> "joinedAt";
            case PROGRESS -> "progressPercent";
            case LAST_ACTIVITY -> "lastActivityAt";
            case SCORE -> "avgScore";
        };
        // MySQL sorts NULL first ascending and last descending, as the list did in memory; userId keeps pages stable
        Sort order = Sort.by(ascending ? Sort.Direction.ASC : Sort.Direction.DESC, property).and(Sort.by("userId"));
        Page<CourseLearnerRowJpaEntity> found = jpa.search(courseId,
                foldedNeedle == null || foldedNeedle.isEmpty() ? null : "%" + escapeLike(foldedNeedle) + "%",
                (filter == null ? LearnerFilter.ALL : filter).name(), inactiveBefore, PageRequest.of(page - 1, size, order));
        return new PageResult<>(found.getContent().stream().map(CourseLearnerRowsAdapter::stored).toList(), page, size,
                found.getTotalElements());
    }

    @Override
    @Transactional(readOnly = true)
    public Totals totals(String courseId, LocalDateTime inactiveBefore, LocalDateTime joinedAfter) {
        List<Object[]> rows = jpa.totals(courseId, inactiveBefore, joinedAfter);
        if (rows.isEmpty()) return new Totals(0, 0, 0, 0);
        Object[] row = rows.get(0);
        return new Totals(number(row[0]), number(row[1]), number(row[2]), number(row[3]));
    }

    @Override
    @Transactional(readOnly = true)
    public List<String> userIdsWithoutName(String courseId) {
        return jpa.findUserIdsWithoutName(courseId);
    }

    @Override
    @Transactional
    public void name(String courseId, String userId, String name, String foldedName, String avatarUrl, LocalDateTime checkedAt) {
        jpa.updateName(idOf(courseId, userId), name, foldedName, avatarUrl, checkedAt);
    }

    private static Stored stored(CourseLearnerRowJpaEntity e) {
        return new Stored(new CourseLearnersView.Row(e.getUserId(), e.getName(), e.getAvatarUrl(), e.getJoinedAt(),
                e.getProgressPercent(), e.getCompletedItems(), e.getTotalItems(), e.getAvgScore(), e.getLastActivityAt(),
                e.getActiveSeconds(), CourseLearnersView.CertificateState.valueOf(e.getCertificateState()),
                e.getCertificateRequestId()), e.getNameCheckedAt());
    }

    private static long number(Object value) {
        return value == null ? 0 : ((Number) value).longValue();
    }

    private static String escapeLike(String text) {
        return text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }
}
