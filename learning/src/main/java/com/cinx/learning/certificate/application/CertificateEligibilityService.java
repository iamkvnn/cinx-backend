package com.cinx.learning.certificate.application;

import com.cinx.learning.catalog.application.CatalogLookup;

import com.cinx.learning.progress.application.ProgressLookup;

import com.cinx.learning.shared.domain.LessonType;
import com.cinx.learning.certificate.domain.CourseCertificateConditions;
import com.cinx.learning.catalog.application.query.LessonInfo;
import com.cinx.learning.certificate.domain.CourseCertificateConditionsRepository;
import com.cinx.learning.certificate.application.query.CertificateRequestView.CertificateChecks;
import com.cinx.learning.progress.application.query.LearningItemProgressInfo;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Checks a learner against a course's certificate conditions: the share of lessons completed and the lowest quiz,
 * assignment and lab score (on the 0–10 item scale; a quiz not taken, an assignment not graded or a lab not submitted
 * counts as 0). A course without conditions uses the defaults, which match the old "every item completed and passed" rule
 * for assignments.
 */
@Component
@RequiredArgsConstructor
public class CertificateEligibilityService {
    private final CatalogLookup catalogLookup;
    private final ProgressLookup progressLookup;
    private final CourseCertificateConditionsRepository conditionsRepository;

    @Transactional(readOnly = true)
    public CourseCertificateConditions conditionsOf(String courseId) {
        return conditionsRepository.findByCourseId(courseId).orElseGet(() -> CourseCertificateConditions.defaults(courseId));
    }

    /** The course's readable lessons, loaded once per course when several learners are checked. */
    @Transactional(readOnly = true)
    public List<LessonInfo> lessonsOf(String courseId) {
        return catalogLookup.readableLessons(courseId);
    }

    @Transactional(readOnly = true)
    public CertificateChecks evaluate(String userId, String courseId, CourseCertificateConditions conditions, List<LessonInfo> lessons) {
        Map<String, LearningItemProgressInfo> items = progressLookup.itemProgressOfUser(userId, courseId).stream()
                .collect(Collectors.toMap(LearningItemProgressInfo::getItemId, item -> item, (a, b) -> a));
        return check(lessons, items, conditions);
    }

    /** The lowest score seen for one scored lesson type, and the title of the lowest one that is below the bar. */
    private static final class Lowest {
        Double min;
        String failing;
    }

    /** The minimum score a lesson of this type needs, or null when its score does not bar the certificate. */
    private static Double barFor(LessonType type, CourseCertificateConditions conditions) {
        if (type == null) {
            return null;
        }
        return switch (type) {
            case QUIZ -> conditions.getMinQuizScore();
            case ASSIGNMENT -> conditions.getMinAssignmentScore();
            case LAB -> conditions.getMinLabScore() == null ? CourseCertificateConditions.DEFAULT_MIN_LAB_SCORE : conditions.getMinLabScore();
            case VIDEO, ARTICLE -> null;
        };
    }

    static CertificateChecks check(List<LessonInfo> lessons, Map<String, LearningItemProgressInfo> items, CourseCertificateConditions conditions) {
        int total = lessons.size();
        int done = 0;
        Map<LessonType, Lowest> lowest = new EnumMap<>(LessonType.class);
        for (LessonInfo lesson : lessons) {
            LearningItemProgressInfo item = items.get(lesson.getStableId());
            if (item != null && Boolean.TRUE.equals(item.getIsCompleted())) {
                done++;
            }
            Double bar = barFor(lesson.getLessonType(), conditions);
            if (bar == null) {
                continue;
            }
            double score = item == null || item.getScore() == null ? 0.0 : item.getScore();
            Lowest seen = lowest.computeIfAbsent(lesson.getLessonType(), type -> new Lowest());
            if (seen.min == null || score < seen.min) {
                seen.min = score;
                seen.failing = score < bar ? lesson.getTitle() : seen.failing;
            }
        }
        int percent = total == 0 ? 100 : (int) Math.floor(done * 100.0 / total);
        Lowest quiz = lowest.getOrDefault(LessonType.QUIZ, new Lowest());
        Lowest assignment = lowest.getOrDefault(LessonType.ASSIGNMENT, new Lowest());
        Lowest lab = lowest.getOrDefault(LessonType.LAB, new Lowest());
        boolean eligible = percent >= conditions.getMinCompletionPercent()
                && passes(quiz, barFor(LessonType.QUIZ, conditions))
                && passes(assignment, barFor(LessonType.ASSIGNMENT, conditions))
                && passes(lab, barFor(LessonType.LAB, conditions));
        return new CertificateChecks(percent, done, total, quiz.min, quiz.failing, assignment.min, assignment.failing, lab.min, lab.failing, eligible);
    }

    private static boolean passes(Lowest lowest, Double bar) {
        return lowest.min == null || lowest.min >= bar;
    }
}
