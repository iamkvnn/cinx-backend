package com.cinx.learning.certificate.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.AbstractMySqlContainerTest;
import com.cinx.learning.certificate.application.query.CertificateConditionsView;
import com.cinx.learning.certificate.application.query.CertificateRequestView;
import com.cinx.learning.certificate.application.query.CertificateRequestView.CertificateChecks;
import com.cinx.learning.certificate.domain.CertificateRequest;
import com.cinx.learning.certificate.domain.CertificateRequestRepository;
import com.cinx.learning.certificate.domain.CourseCertificateConditions;
import com.cinx.learning.courseview.application.CourseService;
import com.cinx.learning.courseview.application.query.CourseView;
import com.cinx.learning.courseview.application.query.UserView;
import com.cinx.learning.instructor.application.IInstructorActivityService;
import com.cinx.learning.instructor.application.InstructorCourseLookup;
import com.cinx.learning.media.application.FileStorage;
import com.cinx.learning.shared.application.LearningAuthorizationService;
import com.cinx.learning.shared.application.UserDirectory;
import com.cinx.learning.shared.domain.CertificateStatus;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.mock.mockito.MockBean;
import org.springframework.transaction.annotation.Transactional;

/**
 * Applying for, approving and rejecting a course certificate over real MySQL: one request per learner and course, a
 * refused request that can be reopened, the 5–500 character reason and a request someone else already settled.
 * Eligibility, rendering, storage, course and user lookups, the instructor check and notifications are mocked.
 */
@Transactional
class CertificateRequestIT extends AbstractMySqlContainerTest {
    @MockBean CourseService courseService;
    @MockBean UserDirectory userDirectory;
    @MockBean CertificateEligibilityService eligibility;
    @MockBean CertificateGeneratorService generator;
    @MockBean FileStorage storage;
    @MockBean LearningAuthorizationService authorization;
    @MockBean IInstructorActivityService activity;
    @MockBean InstructorCourseLookup courseLookup;

    @Autowired ICertificateService certificates;
    @Autowired CertificateRequestRepository requests;
    @Autowired EntityManager em;

    private String course;
    private String learner;
    private String teacher;

    @BeforeEach
    void aCourseWithACertificateAndAnEligibleLearner() {
        course = id("course");
        learner = id("learner");
        teacher = id("teacher");
        when(courseService.getCourseById(course)).thenReturn(ApiResponse.success("ok", courseView(true)));
        when(userDirectory.getUserById(anyString())).thenReturn(ApiResponse.success("ok", new UserView(learner, "Learner", "l@example.com", null)));
        when(eligibility.conditionsOf(anyString())).thenAnswer(call -> CourseCertificateConditions.defaults(call.getArgument(0)));
        when(eligibility.evaluate(anyString(), eq(course), any(), any())).thenReturn(checks(true));
        when(generator.generateCertificate(anyString(), anyString(), anyString())).thenReturn(new byte[] {1});
        when(storage.uploadFile(anyString(), any(), anyString())).thenReturn("https://files.test/cert.png");
    }

    @Test
    @Tag("TC-STU-09-02")
    void applyingTwiceIsRefusedWhileThePreviousRequestIsPendingOrIssued() {
        certificates.applyForCertificate(learner, course);
        em.flush();
        em.clear();

        assertThatThrownBy(() -> certificates.applyForCertificate(learner, course))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.CERTIFICATE_ALREADY_APPLIED));
        assertThat(requests.findAllByCourseId(course)).hasSize(1);
    }

    @Test
    @Tag("TC-STU-09-01")
    void aCourseWithoutACertificateOrALearnerWhoDoesNotMeetTheConditionsCannotApply() {
        String noCertificate = id("course");
        when(courseService.getCourseById(noCertificate)).thenReturn(ApiResponse.success("ok", courseView(false)));
        when(eligibility.evaluate(anyString(), eq(noCertificate), any(), any())).thenReturn(checks(true));

        assertThatThrownBy(() -> certificates.applyForCertificate(learner, noCertificate))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.CERTIFICATE_NOT_AVAILABLE));

        when(eligibility.evaluate(anyString(), eq(course), any(), any())).thenReturn(checks(false));
        assertThatThrownBy(() -> certificates.applyForCertificate(learner, course))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.COURSE_NOT_COMPLETED));
        assertThat(requests.findByUserIdAndCourseId(learner, course)).isEmpty();
        verify(notifications, never()).publishCertificateRequested(any());
    }

    @Test
    @Tag("TC-STU-09-01")
    void aReasonUnderFiveOrOverFiveHundredCharactersIsRefusedAndTheRequestStaysPending() {
        String requestId = pending();

        assertThatThrownBy(() -> certificates.rejectCertificate(teacher, requestId, "no"))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.REJECTION_REASON_REQUIRED));
        assertThatThrownBy(() -> certificates.rejectCertificate(teacher, requestId, "     ")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> certificates.rejectCertificate(teacher, requestId, null)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> certificates.rejectCertificate(teacher, requestId, "x".repeat(501))).isInstanceOf(BadRequestException.class);

        assertThat(requests.findById(requestId).orElseThrow().getStatus()).isEqualTo(CertificateStatus.PENDING);
    }

    @Test
    @Tag("TC-STU-09-01")
    void aRejectionKeepsTheTrimmedReasonAndTheLearnerCanReopenTheRequestWhichClearsIt() {
        String requestId = pending();

        CertificateRequestView rejected = certificates.rejectCertificate(teacher, requestId, "  Quiz score is too low  ");
        em.flush();
        em.clear();

        assertThat(rejected.status()).isEqualTo(CertificateStatus.REJECTED);
        CertificateRequest stored = requests.findById(requestId).orElseThrow();
        assertThat(stored.getRejectionReason()).isEqualTo("Quiz score is too low");
        assertThat(stored.getRejectedAt()).isNotNull();

        CertificateRequestView reopened = certificates.applyForCertificate(learner, course);
        em.flush();
        em.clear();

        assertThat(reopened.id()).isEqualTo(requestId);
        CertificateRequest again = requests.findById(requestId).orElseThrow();
        assertThat(again.getStatus()).isEqualTo(CertificateStatus.PENDING);
        assertThat(again.getRejectionReason()).isNull();
        assertThat(again.getRejectedAt()).isNull();
    }

    @Test
    @Tag("TC-STU-09-02")
    void aSettledRequestCanNeitherBeApprovedNorRejectedAgain() {
        String approvedId = pending();
        certificates.approveCertificate(teacher, approvedId);
        em.flush();
        em.clear();

        assertThatThrownBy(() -> certificates.approveCertificate(teacher, approvedId))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.CERTIFICATE_REQUEST_NOT_PENDING));
        assertThatThrownBy(() -> certificates.rejectCertificate(teacher, approvedId, "Too late to reject"))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.CERTIFICATE_REQUEST_NOT_PENDING));
        assertThat(requests.findById(approvedId).orElseThrow().getStatus()).isEqualTo(CertificateStatus.APPROVED);
        assertThat(requests.findById(approvedId).orElseThrow().getCertificateUrl()).isEqualTo("https://files.test/cert.png");
    }

    @Test
    @Tag("TC-STU-09-02")
    void anUnknownRequestIsNotFoundAndANonInstructorChangesNothing() {
        String requestId = pending();
        doThrow(new ForbiddenException(ErrorCode.FORBIDDEN, "not your course")).when(authorization).requireCourseInstructor(eq("stranger"), eq(course));

        assertThatThrownBy(() -> certificates.approveCertificate(teacher, "missing-" + UUID.randomUUID())).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> certificates.approveCertificate("stranger", requestId)).isInstanceOf(ForbiddenException.class);
        assertThatThrownBy(() -> certificates.rejectCertificate("stranger", requestId, "Not allowed anyway")).isInstanceOf(ForbiddenException.class);

        assertThat(requests.findById(requestId).orElseThrow().getStatus()).isEqualTo(CertificateStatus.PENDING);
        verify(notifications, never()).publishCertificateApproved(any());
    }

    @Test
    @Tag("TC-STU-09-02")
    void approvingInBatchReportsEachRequestAndOneFailureDoesNotStopTheRest() {
        String first = pending();
        String second = pendingFor(id("learner2"));
        String settled = pendingFor(id("learner3"));
        certificates.rejectCertificate(teacher, settled, "Does not qualify");
        em.flush();
        em.clear();

        CertificateConditionsView.BatchResult result = certificates.approveCertificates(teacher, List.of(first, settled, "missing", second, first));

        assertThat(result.results()).extracting(CertificateConditionsView.Result::requestId).containsExactly(first, settled, "missing", second);
        assertThat(result.results()).extracting(CertificateConditionsView.Result::ok).containsExactly(true, false, false, true);
        em.flush();
        em.clear();
        assertThat(requests.findById(second).orElseThrow().getStatus()).isEqualTo(CertificateStatus.APPROVED);
        assertThat(requests.findById(settled).orElseThrow().getStatus()).isEqualTo(CertificateStatus.REJECTED);
    }

    @Test
    @Tag("TC-STU-09-02")
    void aLearnerSeesOnlyTheirApprovedCertificates() {
        String approved = pending();
        String otherCourse = id("course2");
        requests.save(CertificateRequest.builder().userId(learner).courseId(otherCourse).status(CertificateStatus.REJECTED)
                .requestedAt(LocalDateTime.now()).build());
        certificates.approveCertificate(teacher, approved);
        em.flush();
        em.clear();

        assertThat(certificates.getMyCertificates(learner)).extracting(CertificateRequestView::id).containsExactly(approved);
        assertThat(certificates.getCertificate(learner, otherCourse).status()).isEqualTo(CertificateStatus.REJECTED);
        assertThatThrownBy(() -> certificates.getCertificate(id("nobody"), course)).isInstanceOf(NotFoundException.class);
    }

    private String pending() {
        return pendingFor(learner);
    }

    private String pendingFor(String user) {
        return requests.save(CertificateRequest.builder().userId(user).courseId(course).status(CertificateStatus.PENDING)
                .requestedAt(LocalDateTime.now()).build()).getId();
    }

    private CourseView courseView(boolean hasCertificate) {
        return new CourseView("c", "A course", null, null, null, List.of(), BigDecimal.TEN, null, null, null, null, null, null,
                hasCertificate, "Certificate", "PUBLISHED", "APPROVED", null, null);
    }

    private static CertificateChecks checks(boolean eligible) {
        return new CertificateChecks(100, 3, 3, null, null, null, null, null, null, eligible);
    }

    private static String id(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }
}
