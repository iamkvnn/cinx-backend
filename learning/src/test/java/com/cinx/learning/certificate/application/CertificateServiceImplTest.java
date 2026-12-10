package com.cinx.learning.certificate.application;

import com.cinx.common.paging.PageQuery;
import com.cinx.common.paging.PageResult;
import com.cinx.learning.certificate.application.mapper.CertificateRequestMapper;
import com.cinx.learning.certificate.application.query.CertificateRequestView;
import com.cinx.learning.certificate.domain.CertificateRequestRepository;
import com.cinx.learning.certificate.domain.CourseCertificateConditionsRepository;
import com.cinx.learning.courseview.application.CourseService;
import com.cinx.learning.instructor.application.IInstructorActivityService;
import com.cinx.learning.instructor.application.InstructorCourseLookup;
import com.cinx.learning.media.application.FileStorage;
import com.cinx.learning.notificationprojection.application.LearningNotifications;
import com.cinx.learning.shared.application.LearningAuthorizationService;
import com.cinx.learning.shared.application.UserDirectory;
import com.cinx.learning.shared.domain.CertificateStatus;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CertificateServiceImplTest {
    @Mock
    private CertificateRequestRepository certificateRequestRepository;
    @Mock
    private CertificateRequestMapper certificateRequestMapper;
    @Mock
    private CourseService courseService;
    @Mock
    private InstructorCourseLookup courseLookup;
    @Mock
    private UserDirectory userService;
    @Mock
    private CertificateGeneratorService certificateGeneratorService;
    @Mock
    private FileStorage s3Service;
    @Mock
    private LearningAuthorizationService authorizationService;
    @Mock
    private LearningNotifications notificationPublisher;
    @Mock
    private CertificateEligibilityService eligibilityService;
    @Mock
    private CourseCertificateConditionsRepository conditionsRepository;
    @Mock
    private IInstructorActivityService activityService;

    @org.mockito.Spy
    private org.springframework.transaction.support.TransactionOperations transactions =
            org.springframework.transaction.support.TransactionOperations.withoutTransaction();

    @InjectMocks
    private CertificateServiceImpl certificateService;

    @Test
    void aBatchApprovalIssuesEachRequestOnItsOwnAndARenderFailureStopsOnlyThatOne() {
        com.cinx.learning.certificate.domain.CertificateRequest first = pending("r1", "user-1");
        com.cinx.learning.certificate.domain.CertificateRequest second = pending("r2", "user-2");
        when(certificateRequestRepository.findById("r1")).thenReturn(java.util.Optional.of(first));
        when(certificateRequestRepository.findById("r2")).thenReturn(java.util.Optional.of(second));
        when(certificateRequestRepository.save(any())).thenAnswer(call -> call.getArgument(0));
        com.cinx.learning.courseview.application.query.CourseView course = org.mockito.Mockito.mock(com.cinx.learning.courseview.application.query.CourseView.class);
        when(course.title()).thenReturn("Course");
        when(courseService.getCourseById("course-1")).thenReturn(new com.cinx.common.dto.ApiResponse<>(true, "ok", course));
        com.cinx.learning.courseview.application.query.UserView learner = org.mockito.Mockito.mock(com.cinx.learning.courseview.application.query.UserView.class);
        when(learner.name()).thenReturn("Learner");
        when(userService.getUserById(any())).thenReturn(new com.cinx.common.dto.ApiResponse<>(true, "ok", learner));
        when(certificateGeneratorService.generateCertificate(any(), any(), any()))
                .thenReturn(new byte[]{1}).thenThrow(new IllegalStateException("renderer down"));
        when(s3Service.uploadFile(any(), any(), eq("image/png"))).thenReturn("https://files/cert.png");

        var result = certificateService.approveCertificates("instructor-1", java.util.List.of("r1", "r2"));

        assertThat(result.results()).extracting(r -> r.ok()).containsExactly(true, false);
        assertThat(first.getStatus()).isEqualTo(CertificateStatus.APPROVED);
        assertThat(first.getCertificateUrl()).isEqualTo("https://files/cert.png");
        assertThat(second.getStatus()).isEqualTo(CertificateStatus.PENDING);
        verify(notificationPublisher, org.mockito.Mockito.times(1)).publishCertificateApproved(any());
    }

    private static com.cinx.learning.certificate.domain.CertificateRequest pending(String id, String userId) {
        com.cinx.learning.certificate.domain.CertificateRequest request = com.cinx.learning.certificate.domain.CertificateRequest.builder()
                .userId(userId).courseId("course-1").status(CertificateStatus.PENDING).build();
        request.setId(id);
        return request;
    }

    @Test
    void getRequestsByCoursePassesQueryStatusAndSortToRepository() {
        ArgumentCaptor<PageQuery> pageCaptor = ArgumentCaptor.forClass(PageQuery.class);
        when(certificateRequestRepository.search(eq("course-1"), eq(CertificateStatus.PENDING), eq("user-1"), pageCaptor.capture()))
                .thenReturn(new PageResult<>(List.of(), 1, 10, 0));

        certificateService.getRequestsByCourse(
                "instructor-1",
                "course-1",
                CertificateStatus.PENDING,
                1,
                10,
                " user-1 ",
                "{\"requestedAt\":\"DESC\"}");

        // the search text is trimmed and the sort travels as the client wrote it
        assertThat(pageCaptor.getValue().sort()).isEqualTo("{\"requestedAt\":\"DESC\"}");
        assertThat(pageCaptor.getValue().page()).isEqualTo(1);
        assertThat(pageCaptor.getValue().size()).isEqualTo(10);
        verify(authorizationService).requireCourseInstructor("instructor-1", "course-1");
    }

    @Test
    void getAllRequestsLimitsResultsToCurrentInstructorCourses() {
        ArgumentCaptor<PageQuery> pageCaptor = ArgumentCaptor.forClass(PageQuery.class);
        List<String> instructorCourseIds = List.of("course-1", "course-2");
        when(courseLookup.managedCourses("instructor-1")).thenReturn(instructorCourseIds.stream()
                .map(id -> new InstructorCourseLookup.CourseCard(id, id, null, null, null, null))
                .toList());
        when(certificateRequestRepository.searchByCourseIds(
                eq(instructorCourseIds),
                eq(CertificateStatus.PENDING),
                eq("student-1"),
                pageCaptor.capture()))
                .thenReturn(new PageResult<>(List.of(), 1, 10, 0));

        certificateService.getAllRequests(
                "instructor-1",
                CertificateStatus.PENDING,
                1,
                10,
                " student-1 ",
                "{\"requestedAt\":\"DESC\"}");

        assertThat(pageCaptor.getValue().sort()).isEqualTo("{\"requestedAt\":\"DESC\"}");
        verify(certificateRequestRepository, never()).search(eq(null), any(), any(), any());
    }

    @Test
    void getAllRequestsReturnsEmptyPageWhenInstructorHasNoCourses() {
        when(courseLookup.managedCourses("instructor-1")).thenReturn(List.of());

        PageResult<CertificateRequestView> result = certificateService.getAllRequests(
                "instructor-1",
                null,
                1,
                10,
                null,
                null);

        assertThat(result.content()).isEmpty();
        assertThat(result.totalElements()).isZero();
        verify(certificateRequestRepository, never()).searchByCourseIds(any(), any(), any(), any());
        verify(certificateRequestRepository, never()).search(eq(null), any(), any(), any());
    }
}
