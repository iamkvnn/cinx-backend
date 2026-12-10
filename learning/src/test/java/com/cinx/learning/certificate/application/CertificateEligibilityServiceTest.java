package com.cinx.learning.certificate.application;

import com.cinx.learning.catalog.application.query.LessonInfo;
import com.cinx.learning.certificate.application.query.CertificateRequestView.CertificateChecks;
import com.cinx.learning.certificate.domain.CourseCertificateConditions;
import com.cinx.learning.progress.application.query.LearningItemProgressInfo;
import com.cinx.learning.shared.domain.LessonType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class CertificateEligibilityServiceTest {
    private static LessonInfo lesson(String id, LessonType type, String title) {
        return LessonInfo.builder().id("row-" + id).stableId(id).lessonType(type).title(title).build();
    }

    private static LearningItemProgressInfo item(String id, boolean completed, Double score) {
        return LearningItemProgressInfo.builder().itemId(id).isCompleted(completed).isPassed(completed).score(score).build();
    }

    private static CourseCertificateConditions conditions(double minLab) {
        CourseCertificateConditions c = CourseCertificateConditions.defaults("c1");
        c.setMinCompletionPercent(50);
        c.setMinLabScore(minLab);
        return c;
    }

    @Test
    void theLowestLabScoreMustReachTheLabBar() {
        List<LessonInfo> lessons = List.of(lesson("v1", LessonType.VIDEO, "Mở đầu"), lesson("lab1", LessonType.LAB, "Lab xếp hạng"),
                lesson("lab2", LessonType.LAB, "Lab gộp khoảng"));
        Map<String, LearningItemProgressInfo> items = Map.of("v1", item("v1", true, 10.0), "lab1", item("lab1", true, 8.0),
                "lab2", item("lab2", false, 4.5));

        CertificateChecks checks = CertificateEligibilityService.check(lessons, items, conditions(5));

        assertThat(checks.minLabScore()).isEqualTo(4.5);
        assertThat(checks.failingLab()).isEqualTo("Lab gộp khoảng");
        assertThat(checks.eligible()).isFalse();
        assertThat(CertificateEligibilityService.check(lessons, items, conditions(4)).eligible()).isTrue();
    }

    @Test
    void aLabNotSubmittedCountsAsZeroAndACourseWithoutLabsIsUnaffected() {
        List<LessonInfo> withLab = List.of(lesson("lab1", LessonType.LAB, "Lab"));
        assertThat(CertificateEligibilityService.check(withLab, Map.of(), conditions(0.5)).minLabScore()).isZero();

        List<LessonInfo> noLab = List.of(lesson("v1", LessonType.VIDEO, "Mở đầu"));
        CertificateChecks checks = CertificateEligibilityService.check(noLab, Map.of("v1", item("v1", true, 10.0)), conditions(10));
        assertThat(checks.minLabScore()).isNull();
        assertThat(checks.eligible()).isTrue();
    }

    @Test
    void conditionsStoredBeforeLabsExistedUseTheDefaultBar() {
        CourseCertificateConditions old = conditions(5);
        old.setMinLabScore(null);
        List<LessonInfo> lessons = List.of(lesson("lab1", LessonType.LAB, "Lab"));

        assertThat(CertificateEligibilityService.check(lessons, Map.of("lab1", item("lab1", true, 4.9)), old).eligible()).isFalse();
        assertThat(CertificateEligibilityService.check(lessons, Map.of("lab1", item("lab1", true, 5.0)), old).eligible()).isTrue();
    }
}
