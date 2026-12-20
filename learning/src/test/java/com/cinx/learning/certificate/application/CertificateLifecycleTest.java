package com.cinx.learning.certificate.application;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.common.paging.PageResult;
import com.cinx.learning.certificate.application.command.CertificateConditionsCommand;
import com.cinx.learning.certificate.application.mapper.CertificateRequestMapper;
import com.cinx.learning.certificate.application.query.CertificateRequestView;
import com.cinx.learning.certificate.application.query.CertificateRequestView.CertificateChecks;
import com.cinx.learning.certificate.domain.CertificateRequest;
import com.cinx.learning.certificate.domain.CertificateRequestRepository;
import com.cinx.learning.certificate.domain.CourseCertificateConditions;
import com.cinx.learning.certificate.domain.CourseCertificateConditionsRepository;
import com.cinx.learning.courseview.application.CourseService;
import com.cinx.learning.courseview.application.query.CourseView;
import com.cinx.learning.courseview.application.query.InstructorView;
import com.cinx.learning.courseview.application.query.UserView;
import com.cinx.learning.instructor.application.IInstructorActivityService;
import com.cinx.learning.instructor.application.InstructorCourseLookup;
import com.cinx.learning.media.application.FileStorage;
import com.cinx.learning.notificationprojection.application.LearningNotifications;
import com.cinx.learning.shared.application.LearningAuthorizationService;
import com.cinx.learning.shared.application.UserDirectory;
import com.cinx.learning.shared.domain.ActivityAction;
import com.cinx.learning.shared.domain.CertificateStatus;
import com.cinx.learning.shared.domain.InboxKind;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.transaction.support.TransactionOperations;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class CertificateLifecycleTest {
    @Mock
    private CertificateRequestRepository requests;
    @Mock
    private CertificateRequestMapper mapper;
    @Mock
    private CourseService courseService;
    @Mock
    private InstructorCourseLookup courseLookup;
    @Mock
    private UserDirectory userService;
    @Mock
    private CertificateGeneratorService generator;
    @Mock
    private FileStorage storage;
    @Mock
    private LearningAuthorizationService authorizationService;
    @Mock
    private LearningNotifications notifications;
    @Mock
    private CertificateEligibilityService eligibility;
    @Mock
    private CourseCertificateConditionsRepository conditionsRepository;
    @Mock
    private IInstructorActivityService activity;
    @Spy
    private TransactionOperations transactions = TransactionOperations.withoutTransaction();

    @InjectMocks
    private CertificateServiceImpl service;

    @Test
    @Tag("TC-LRN-09-02")
    void aPendingOrIssuedRequestCannotBeAppliedForAgain() {
        for (CertificateStatus status : new CertificateStatus[]{CertificateStatus.PENDING, CertificateStatus.APPROVED}) {
            when(requests.findByUserIdAndCourseId("u", "c")).thenReturn(Optional.of(request(status)));
            assertCode(() -> service.applyForCertificate("u", "c"), ErrorCode.CERTIFICATE_ALREADY_APPLIED);
        }
        verify(requests, never()).save(any());
    }

    @Test
    @Tag("TC-LRN-09-01")
    void aNewApplicationWaitsForApprovalAndNotifiesTheInstructor() {
        when(requests.findByUserIdAndCourseId("u", "c")).thenReturn(Optional.empty());
        course();
        eligible(true);
        saveReturnsArgument();
        user();

        when(mapper.toDto(any())).thenAnswer(call -> view(((CertificateRequest) call.getArgument(0)).getStatus()));

        CertificateRequestView result = service.applyForCertificate("u", "c");

        ArgumentCaptor<CertificateRequest> stored = ArgumentCaptor.forClass(CertificateRequest.class);
        verify(requests).save(stored.capture());
        assertThat(stored.getValue().getStatus()).isEqualTo(CertificateStatus.PENDING);
        assertThat(stored.getValue().getRequestedAt()).isNotNull();
        assertThat(result.status()).isEqualTo(CertificateStatus.PENDING);
        verify(notifications).publishCertificateRequested(any());
        verify(notifications, never()).publishCertificateApproved(any());
        verifyNoInteractions(generator);
    }

    @Test
    @Tag("TC-LRN-09-02")
    void aCourseWithoutCertificateRefusesTheApplication() {
        CourseView course = course();
        when(course.hasCertificate()).thenReturn(false);

        assertCode(() -> service.applyForCertificate("u", "c"), ErrorCode.CERTIFICATE_NOT_AVAILABLE);
        verify(requests, never()).save(any());
    }

    @Test
    @Tag("TC-LRN-09-02")
    void anIneligibleLearnerIsRefused() {
        course();
        eligible(false);

        assertCode(() -> service.applyForCertificate("u", "c"), ErrorCode.COURSE_NOT_COMPLETED);
        verify(requests, never()).save(any());
    }

    @Test
    void aRejectedRequestIsReopenedAsPending() {
        CertificateRequest refused = request(CertificateStatus.REJECTED);
        refused.setRejectionReason("not enough");
        refused.setRejectedAt(LocalDateTime.now());
        when(requests.findByUserIdAndCourseId("u", "c")).thenReturn(Optional.of(refused));
        course();
        eligible(true);
        saveReturnsArgument();
        user();

        service.applyForCertificate("u", "c");

        assertThat(refused.getStatus()).isEqualTo(CertificateStatus.PENDING);
        assertThat(refused.getRejectionReason()).isNull();
        assertThat(refused.getRejectedAt()).isNull();
        assertThat(refused.getRequestedAt()).isNotNull();
        verify(notifications).publishCertificateRequested(any());
        verify(notifications, never()).publishCertificateApproved(any());
    }

    @Test
    @Tag("TC-LRN-09-01")
    void autoApproveIssuesTheCertificateAtOnce() {
        CourseView course = course();
        InstructorView owner = mock(InstructorView.class);
        when(owner.id()).thenReturn("owner");
        when(course.instructor()).thenReturn(owner);
        when(course.certificateTitle()).thenReturn("Master");
        eligible(true).setAutoApprove(true);
        user();
        CertificateRequest[] saved = new CertificateRequest[1];
        when(requests.save(any())).thenAnswer(call -> {
            saved[0] = call.getArgument(0);
            saved[0].setId("r1");
            return saved[0];
        });
        when(requests.findById("r1")).thenAnswer(call -> Optional.of(saved[0]));
        when(generator.generateCertificate("Learner", "Course", "Master")).thenReturn(new byte[]{1});
        when(storage.uploadFile(any(), any(), eq("image/png"))).thenReturn("url");

        service.applyForCertificate("u", "c");

        assertThat(saved[0].getStatus()).isEqualTo(CertificateStatus.APPROVED);
        assertThat(saved[0].getCertificateUrl()).isEqualTo("url");
        verify(activity).record("owner", "c", InboxKind.CERTIFICATES, ActivityAction.CERTIFICATE_APPROVED, "c", 1, "Course · auto");
    }

    @Test
    void approvingMarksTheRequestAndRecordsTheActivity() {
        CertificateRequest pending = request(CertificateStatus.PENDING);
        when(requests.findById("r1")).thenReturn(Optional.of(pending));
        course();
        user();
        saveReturnsArgument();
        when(generator.generateCertificate(any(), any(), eq("Certificate of Completion"))).thenReturn(new byte[]{1});
        when(storage.uploadFile(any(), any(), eq("image/png"))).thenReturn("url");

        service.approveCertificate("teacher", "r1");

        assertThat(pending.getStatus()).isEqualTo(CertificateStatus.APPROVED);
        assertThat(pending.getApprovedAt()).isNotNull();
        verify(authorizationService).requireCourseInstructor("teacher", "c");
        verify(activity).record("teacher", "c", InboxKind.CERTIFICATES, ActivityAction.CERTIFICATE_APPROVED, "c", 1, "Course");
    }

    @Test
    void onlyPendingRequestsCanBeSettled() {
        when(requests.findById("r1")).thenReturn(Optional.of(request(CertificateStatus.APPROVED)));
        when(requests.findById("missing")).thenReturn(Optional.empty());

        assertCode(() -> service.approveCertificate("teacher", "r1"), ErrorCode.CERTIFICATE_REQUEST_NOT_PENDING);
        assertThatThrownBy(() -> service.rejectCertificate("teacher", "missing", "valid reason"))
                .isInstanceOf(NotFoundException.class);
        verifyNoInteractions(generator);
    }

    @Test
    void rejectionNeedsAReasonOfFiveToFiveHundredCharacters() {
        for (String reason : new String[]{null, "  abc ", "x".repeat(501)}) {
            assertCode(() -> service.rejectCertificate("teacher", "r1", reason), ErrorCode.REJECTION_REASON_REQUIRED);
        }
        verifyNoInteractions(requests);
    }

    @Test
    void rejectionStoresTheTrimmedReason() {
        CertificateRequest pending = request(CertificateStatus.PENDING);
        when(requests.findById("r1")).thenReturn(Optional.of(pending));
        saveReturnsArgument();

        service.rejectCertificate("teacher", "r1", "  missing quiz  ");

        assertThat(pending.getStatus()).isEqualTo(CertificateStatus.REJECTED);
        assertThat(pending.getRejectionReason()).isEqualTo("missing quiz");
        assertThat(pending.getRejectedAt()).isNotNull();
        verify(activity).record("teacher", "c", InboxKind.CERTIFICATES, ActivityAction.CERTIFICATE_REJECTED, "c", 1, "missing quiz");
    }

    @Test
    void learnerReadsOnlyExistingAndApprovedCertificates() {
        CertificateRequest approved = request(CertificateStatus.APPROVED);
        CertificateRequestView view = view(CertificateStatus.APPROVED);
        when(requests.findByUserIdAndCourseId("u", "c")).thenReturn(Optional.of(approved));
        when(requests.findByUserIdAndCourseId("u", "other")).thenReturn(Optional.empty());
        when(requests.findByUserIdAndStatus("u", CertificateStatus.APPROVED)).thenReturn(List.of(approved));
        when(mapper.toDto(approved)).thenReturn(view);

        assertThat(service.getCertificate("u", "c")).isSameAs(view);
        assertThat(service.getMyCertificates("u")).containsExactly(view);
        assertThatThrownBy(() -> service.getCertificate("u", "other")).isInstanceOf(NotFoundException.class);
    }

    @Test
    void instructorListsAttachChecksToPendingRowsOnlyAndLoadTheCourseOnce() {
        CertificateRequest first = request(CertificateStatus.PENDING);
        CertificateRequest second = request(CertificateStatus.PENDING);
        CertificateRequest done = request(CertificateStatus.APPROVED);
        second.setId("r2");
        done.setId("r3");
        when(requests.search(eq("c"), eq(null), eq(null), any()))
                .thenReturn(new PageResult<>(List.of(first, second, done), 1, 10, 3));
        when(mapper.toDto(first)).thenReturn(view(CertificateStatus.PENDING));
        when(mapper.toDto(second)).thenReturn(view(CertificateStatus.PENDING));
        when(mapper.toDto(done)).thenReturn(view(CertificateStatus.APPROVED));
        eligible(true);

        var page = service.getRequestsByCourse("teacher", "c", null, 1, 10, "  ", null);

        assertThat(page.content()).extracting(v -> v.checks() != null).containsExactly(true, true, false);
        verify(eligibility).conditionsOf("c");
    }

    @Test
    void anInstructorWithoutManagedCoursesGetsAnEmptyList() {
        when(courseLookup.managedCourses("teacher")).thenReturn(List.of());

        assertThat(service.getAllRequests("teacher", null, 1, 10, null, null).content()).isEmpty();
        verifyNoInteractions(requests);
    }

    @Test
    void conditionsAreShownWithTheDefaultLabScoreWhenNoneIsStored() {
        when(eligibility.conditionsOf("c")).thenReturn(CourseCertificateConditions.builder()
                .courseId("c").minCompletionPercent(80).minQuizScore(5.0).minAssignmentScore(5.0).updatedAt(LocalDateTime.of(2026, 1, 1, 0, 0)).build());

        var view = service.getConditions("teacher", "c");

        assertThat(view.minLabScore()).isEqualTo(CourseCertificateConditions.DEFAULT_MIN_LAB_SCORE);
        assertThat(view.autoApprove()).isFalse();
        assertThat(view.updatedAt()).isNotNull();
    }

    @Test
    void savingConditionsWithAutoApproveIssuesTheNowEligibleRequestsAndSkipsFailures() {
        when(conditionsRepository.findByCourseId("c")).thenReturn(Optional.empty());
        when(conditionsRepository.saveAndFlush(any())).thenAnswer(call -> call.getArgument(0));
        CertificateRequest first = request(CertificateStatus.PENDING);
        CertificateRequest second = request(CertificateStatus.PENDING);
        second.setId("r2");
        when(requests.findAllByCourseIdAndStatus("c", CertificateStatus.PENDING)).thenReturn(List.of(first, second));
        when(eligibility.evaluate(any(), eq("c"), any(), any())).thenReturn(checks(true));
        course();
        user();
        when(requests.findById("r1")).thenReturn(Optional.of(first));
        saveReturnsArgument();
        when(generator.generateCertificate(any(), any(), any()))
                .thenReturn(new byte[]{1}).thenThrow(new IllegalStateException("down"));
        when(storage.uploadFile(any(), any(), any())).thenReturn("url");

        var saved = service.saveConditions("teacher", "c", new CertificateConditionsCommand(90, 6.0, 7.0, null, true));

        assertThat(saved.autoApproved()).isEqualTo(1);
        assertThat(saved.conditions().minLabScore()).isEqualTo(CourseCertificateConditions.DEFAULT_MIN_LAB_SCORE);
        assertThat(saved.conditions().minCompletionPercent()).isEqualTo(90);
        assertThat(second.getStatus()).isEqualTo(CertificateStatus.PENDING);
        verify(activity).record("teacher", "c", InboxKind.CERTIFICATES, ActivityAction.CERTIFICATE_APPROVED, "c", 1, "Course · auto");
    }

    @Test
    void savingConditionsWithoutAutoApproveKeepsTheStoredLabScoreAndIssuesNothing() {
        when(conditionsRepository.findByCourseId("c")).thenReturn(Optional.of(
                CourseCertificateConditions.builder().courseId("c").minLabScore(8.0).build()));
        ArgumentCaptor<CourseCertificateConditions> stored = ArgumentCaptor.forClass(CourseCertificateConditions.class);
        when(conditionsRepository.saveAndFlush(stored.capture())).thenAnswer(call -> call.getArgument(0));

        var saved = service.saveConditions("teacher", "c", new CertificateConditionsCommand(100, 5.0, 5.0, null, false));

        assertThat(stored.getValue().getMinLabScore()).isEqualTo(8.0);
        assertThat(saved.autoApproved()).isZero();
        verifyNoInteractions(requests, generator);
    }

    private static CertificateRequest request(CertificateStatus status) {
        CertificateRequest request = CertificateRequest.builder().userId("u").courseId("c").status(status).build();
        request.setId("r1");
        return request;
    }

    private static CertificateRequestView view(CertificateStatus status) {
        return new CertificateRequestView("r1", "u", "c", status, null, null, null, null, null, null);
    }

    private static CertificateChecks checks(boolean eligible) {
        return new CertificateChecks(100, 1, 1, null, null, null, null, null, null, eligible);
    }

    private CourseView course() {
        CourseView course = mock(CourseView.class);
        org.mockito.Mockito.lenient().when(course.title()).thenReturn("Course");
        org.mockito.Mockito.lenient().when(course.hasCertificate()).thenReturn(true);
        when(courseService.getCourseById("c")).thenReturn(new ApiResponse<>(true, "ok", course));
        return course;
    }

    private void user() {
        when(userService.getUserById(any())).thenReturn(new ApiResponse<>(true, "ok", new UserView("u", "Learner", "l@x.test", null)));
    }

    private CourseCertificateConditions eligible(boolean eligible) {
        CourseCertificateConditions conditions = CourseCertificateConditions.defaults("c");
        when(eligibility.conditionsOf("c")).thenReturn(conditions);
        when(eligibility.evaluate(any(), eq("c"), any(), any())).thenReturn(checks(eligible));
        return conditions;
    }

    private void saveReturnsArgument() {
        when(requests.save(any())).thenAnswer(call -> call.getArgument(0));
    }

    private static void assertCode(ThrowingCallable call, ErrorCode code) {
        assertThatThrownBy(call).isInstanceOf(BadRequestException.class).extracting("errorCode").isEqualTo(code);
    }
}
