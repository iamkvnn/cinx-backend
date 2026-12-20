package com.cinx.learning.enrollment.application;

import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.catalog.application.CurriculumLookup;
import com.cinx.learning.catalog.application.ICourseService;
import com.cinx.learning.catalog.application.query.CourseView;
import com.cinx.learning.catalog.application.query.LessonInfo;
import com.cinx.learning.catalog.application.query.SectionPlace;
import com.cinx.learning.certificate.application.CertificateLookup;
import com.cinx.learning.certificate.application.query.CertificateRequestInfo;
import com.cinx.learning.engagement.application.EngagementLookup;
import com.cinx.learning.engagement.application.query.LearningActivityDailyInfo;
import com.cinx.learning.enrollment.application.query.MyCourseView;
import com.cinx.learning.enrollment.domain.CourseEntitlement;
import com.cinx.learning.enrollment.domain.CourseEntitlementRepository;
import com.cinx.learning.progress.application.ProgressLookup;
import com.cinx.learning.progress.application.query.CourseProgressInfo;
import com.cinx.learning.shared.domain.CertificateStatus;
import com.cinx.learning.shared.domain.LessonType;
import com.cinx.learning.studyplan.application.NextLessonResolver;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class MyCoursesServiceTest {
    @Mock
    private EngagementLookup engagementLookup;
    @Mock
    private CertificateLookup certificateLookup;
    @Mock
    private CatalogLookup catalogLookup;
    @Mock
    private ProgressLookup progressLookup;
    @Mock
    private CourseEntitlementRepository entitlementRepository;
    @Mock
    private ICourseService courseService;
    @Mock
    private CurriculumLookup curriculum;

    private final NextLessonResolver nextLessonResolver = mock(NextLessonResolver.class);
    private MyCoursesService service;

    @Test
    @Tag("TC-LRN-03-01")
    void myCoursesAreOrderedByLastActivityWithProgressNextLessonAndCertificate() {
        service = new MyCoursesService(engagementLookup, certificateLookup, catalogLookup, progressLookup,
                entitlementRepository, courseService, curriculum, nextLessonResolver);
        when(entitlementRepository.findAllByUserIdOrderByGrantedAtDesc("u")).thenReturn(List.of(
                CourseEntitlement.builder().userId("u").courseId("B").grantedAt(LocalDateTime.of(2026, 12, 5, 9, 0)).build(),
                CourseEntitlement.builder().userId("u").courseId("A").grantedAt(LocalDateTime.of(2026, 12, 1, 9, 0)).build()));
        when(courseService.getReadableCourseByIds(eq("u"), anyList())).thenReturn(List.of(
                course("A", "Java nền tảng", true), course("B", "Git cơ bản", false)));
        when(progressLookup.courseProgressOfUser(eq("u"), anyList())).thenReturn(List.of(
                CourseProgressInfo.builder().courseId("A").isCompleted(false).totalItems(3).completedItems(1).build(),
                CourseProgressInfo.builder().courseId("B").isCompleted(true).totalItems(2).completedItems(2).build()));
        when(engagementLookup.latestActivityWithLessonPerCourse(eq("u"), anyCollection())).thenReturn(List.of(
                LearningActivityDailyInfo.builder().courseId("A").lastActivityAt(LocalDateTime.of(2026, 12, 20, 10, 0)).lastItemId("a1").build(),
                LearningActivityDailyInfo.builder().courseId("B").lastActivityAt(LocalDateTime.of(2026, 12, 10, 10, 0)).lastItemId("b1").build()));
        when(certificateLookup.requestsOfUser("u")).thenReturn(List.of(
                CertificateRequestInfo.builder().id("cert-1").userId("u").courseId("A").status(CertificateStatus.PENDING)
                        .requestedAt(LocalDateTime.of(2026, 12, 19, 8, 0)).build()));
        LessonInfo a1 = lesson("a1", "Biến");
        LessonInfo a2 = lesson("a2", "Hàm");
        when(catalogLookup.readableLessonsOfCourses(anyCollection())).thenReturn(List.of(a1, a2));
        when(curriculum.sectionPlaces(anyCollection())).thenReturn(Map.of("s1", new SectionPlace("s1", "sec-1", "Chương 1", "A", "d1")));
        when(nextLessonResolver.resolve(eq("u"), anyList(), anySet(), eq("a1")))
                .thenReturn(new NextLessonResolver.Next(a2, 1, 2, 120, 5));

        List<MyCourseView> courses = service.myCourses("u");

        assertThat(courses).extracting(MyCourseView::courseId).containsExactly("A", "B");
        MyCourseView first = courses.get(0);
        assertThat(first.totalItems()).isEqualTo(3);
        assertThat(first.completedItems()).isEqualTo(1);
        assertThat(first.completed()).isFalse();
        assertThat(first.next().lessonId()).isEqualTo("a2");
        assertThat(first.next().remainingMinutes()).isEqualTo(5);
        assertThat(first.hasCertificate()).isTrue();
        assertThat(first.certificate().id()).isEqualTo("cert-1");
        assertThat(first.certificate().status()).isEqualTo(CertificateStatus.PENDING);
        MyCourseView second = courses.get(1);
        assertThat(second.completedItems()).isEqualTo(2);
        assertThat(second.completed()).isTrue();
        assertThat(second.next()).isNull();
        assertThat(second.hasCertificate()).isFalse();
        assertThat(second.certificate()).isNull();
    }

    private static CourseView course(String id, String title, boolean hasCertificate) {
        return new CourseView(id, title, null, null, null, List.of(), null, null, null, null, null, null, null, null,
                hasCertificate, null, null, null, null, null, null, null, null, null, null, null, null);
    }

    private static LessonInfo lesson(String stableId, String title) {
        return LessonInfo.builder().stableId(stableId).title(title).lessonType(LessonType.VIDEO).sectionId("s1").build();
    }
}
