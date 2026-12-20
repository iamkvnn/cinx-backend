package com.cinx.learning.certificate.application;

import com.cinx.learning.shared.application.Text;
import com.cinx.learning.shared.application.CourseLearnerChanges;
import org.springframework.beans.factory.annotation.Autowired;
import com.cinx.common.paging.PageQuery;
import com.cinx.common.paging.PageResult;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.certificate.domain.CourseCertificateConditions;
import com.cinx.learning.catalog.application.query.LessonInfo;
import com.cinx.learning.certificate.domain.CourseCertificateConditionsRepository;
import com.cinx.learning.shared.domain.CertificateStatus;
import com.cinx.learning.certificate.application.command.CertificateConditionsCommand;
import com.cinx.learning.certificate.application.query.CertificateConditionsView;
import com.cinx.learning.certificate.application.query.CertificateRequestView;
import com.cinx.learning.certificate.application.query.CertificateRequestView.CertificateChecks;
import com.cinx.learning.courseview.application.query.CourseView;
import com.cinx.learning.courseview.application.query.UserView;
import com.cinx.learning.shared.domain.ActivityAction;
import com.cinx.learning.shared.domain.InboxKind;
import com.cinx.learning.instructor.application.IInstructorActivityService;
import com.cinx.learning.instructor.application.InstructorCourseLookup;
import com.cinx.learning.certificate.application.mapper.CertificateRequestMapper;
import com.cinx.learning.notificationprojection.application.LearningNotifications;
import com.cinx.learning.notificationprojection.application.event.CertificateApprovedEvent;
import com.cinx.learning.notificationprojection.application.event.CertificateRequestedEvent;
import com.cinx.learning.certificate.domain.CertificateRequest;
import com.cinx.learning.certificate.domain.CertificateRequestRepository;
import com.cinx.learning.courseview.application.CourseService;
import com.cinx.learning.media.application.FileStorage;
import com.cinx.learning.shared.application.UserDirectory;
import com.cinx.learning.shared.application.LearningAuthorizationService;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;
import java.time.LocalDateTime;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.UUID;
import java.util.List;
import java.util.Map;

@Slf4j
@Service
@RequiredArgsConstructor
public class CertificateServiceImpl implements ICertificateService {
    static final int MIN_REASON = 5;
    static final int MAX_REASON = 500;

    private final CertificateRequestRepository certificateRequestRepository;
    private final CertificateRequestMapper certificateRequestMapper;
    private final CourseService courseService;
    private final InstructorCourseLookup courseLookup;
    private final UserDirectory userService;
    private final CertificateGeneratorService certificateGeneratorService;
    private final FileStorage s3Service;
    private final LearningAuthorizationService authorizationService;
    private final LearningNotifications notificationPublisher;
    private final CertificateEligibilityService eligibilityService;
    private final CourseCertificateConditionsRepository conditionsRepository;
    private final IInstructorActivityService activityService;
    private final TransactionOperations transactions;

    private CourseLearnerChanges learnerChanges = CourseLearnerChanges.NONE;

    /** Optional hook; unit tests and callers without it keep the no-op. */
    @Autowired(required = false)
    void setLearnerChanges(CourseLearnerChanges learnerChanges) {
        this.learnerChanges = learnerChanges;
    }

    private void tellLearnerChanges(CertificateRequest request) {
        learnerChanges.certificateChanged(request.getCourseId(), request.getUserId(), request.getId(), request.getStatus());
    }

    @Override
    @Transactional
    public CertificateRequestView applyForCertificate(String userId, String courseId) {
        // a refused request is reopened; a pending or issued one stays as it is
        CertificateRequest refused = certificateRequestRepository.findByUserIdAndCourseId(userId, courseId)
                .map(existing -> {
                    if (existing.getStatus() != CertificateStatus.REJECTED) {
                        throw new BadRequestException(ErrorCode.CERTIFICATE_ALREADY_APPLIED, "You have already applied for a certificate for this course");
                    }
                    return existing;
                })
                .orElse(null);

        CourseView course = courseService.getCourseById(courseId).data();
        if (Boolean.FALSE.equals(course.hasCertificate())) {
            throw new BadRequestException(ErrorCode.CERTIFICATE_NOT_AVAILABLE, "This course does not offer a certificate");
        }

        // the course's own conditions decide, not "every item passed"; a course without conditions uses the defaults
        CourseCertificateConditions conditions = eligibilityService.conditionsOf(courseId);
        CertificateChecks checks = eligibilityService.evaluate(userId, courseId, conditions, eligibilityService.lessonsOf(courseId));
        if (!checks.eligible()) {
            throw new BadRequestException(ErrorCode.COURSE_NOT_COMPLETED, "You have not met this course's certificate conditions yet");
        }

        CertificateRequest request;
        if (refused != null) {
            request = refused;
            request.setStatus(CertificateStatus.PENDING);
            request.setRequestedAt(LocalDateTime.now());
            request.setRejectionReason(null);
            request.setRejectedAt(null);
        } else {
            request = CertificateRequest.builder()
                    .userId(userId)
                    .courseId(courseId)
                    .status(CertificateStatus.PENDING)
                    .requestedAt(LocalDateTime.now())
                    .build();
        }
        CertificateRequest savedRequest = certificateRequestRepository.save(request);
        tellLearnerChanges(savedRequest);
        UserView user = userService.getUserById(userId).data();
        notificationPublisher.publishCertificateRequested(CertificateRequestedEvent.builder()
                .requestId(savedRequest.getId())
                .userId(userId)
                .userName(user != null ? user.name() : null)
                .courseId(courseId)
                .courseTitle(course.title())
                .instructorId(course.instructor() != null ? course.instructor().id() : null)
                .instructorEmail(course.instructor() != null ? course.instructor().email() : null)
                .occurredAt(Instant.now())
                .build());

        if (Boolean.TRUE.equals(conditions.getAutoApprove())) {
            String ownerId = course.instructor() != null ? course.instructor().id() : null;
            // one certificate, in the learner's own request: left inside this transaction as before
            CertificateRequest issued = markApproved(savedRequest.getId(), renderAndUpload(courseId, course, user), course, user);
            if (ownerId != null) {
                activityService.record(ownerId, courseId, InboxKind.CERTIFICATES, ActivityAction.CERTIFICATE_APPROVED,
                        courseId, 1, course.title() + " · auto");
            }
            return certificateRequestMapper.toDto(issued);
        }
        return certificateRequestMapper.toDto(savedRequest);
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<CertificateRequestView> getRequestsByCourse(String currentUserId, String courseId, CertificateStatus status, int page, int size, String query, String sort) {
        authorizationService.requireCourseInstructor(currentUserId, courseId);
        PageResult<CertificateRequest> requests = certificateRequestRepository.search(courseId, status, Text.trimToNull(query), new PageQuery(page, size, sort));
        Map<String, CourseChecks> perCourse = new HashMap<>();
        return requests.map(request -> withChecks(request, perCourse));
    }

    @Override
    @Transactional(readOnly = true)
    public PageResult<CertificateRequestView> getAllRequests(String currentUserId, CertificateStatus status, int page, int size, String query, String sort) {
        PageQuery pageable = new PageQuery(page, size, sort);
        // only courses the caller manages: approving and rejecting need the same role, so an editor's list would be rows they cannot act on
        List<String> courseIds = courseLookup.managedCourses(currentUserId).stream()
                .map(InstructorCourseLookup.CourseCard::id)
                .toList();
        if (courseIds.isEmpty()) {
            return new PageResult<>(List.of(), page, size, 0);
        }
        Map<String, CourseChecks> perCourse = new HashMap<>();
        return certificateRequestRepository.searchByCourseIds(courseIds, status, Text.trimToNull(query), pageable)
                .map(request -> withChecks(request, perCourse));
    }

    /**
     * Approvals render and upload the certificate with no transaction open: the request is checked in one short
     * transaction and marked approved in another, so a slow renderer or object store never holds a connection.
     */
    @Override
    public CertificateRequestView approveCertificate(String currentUserId, String requestId) {
        CertificateRequest request = transactions.execute(status -> requirePending(currentUserId, requestId));
        CourseView courseDto = courseService.getCourseById(request.getCourseId()).data();
        UserView userDto = userService.getUserById(request.getUserId()).data();
        String url = renderAndUpload(request.getCourseId(), courseDto, userDto);
        return transactions.execute(status -> {
            CertificateRequest saved = markApproved(requestId, url, courseDto, userDto);
            activityService.record(currentUserId, saved.getCourseId(), InboxKind.CERTIFICATES, ActivityAction.CERTIFICATE_APPROVED,
                    saved.getCourseId(), 1, courseDto.title());
            return certificateRequestMapper.toDto(saved);
        });
    }

    /** Approves each request on its own: one that fails (not pending, not yours, generation error) does not stop the rest. */
    @Override
    public CertificateConditionsView.BatchResult approveCertificates(String currentUserId, List<String> requestIds) {
        List<CertificateConditionsView.Result> results = new ArrayList<>();
        Map<String, Integer> approvedPerCourse = new LinkedHashMap<>();
        Map<String, CourseView> courses = new HashMap<>();
        for (String requestId : requestIds.stream().distinct().toList()) {
            try {
                CertificateRequest request = transactions.execute(status -> requirePending(currentUserId, requestId));
                CourseView course = courses.computeIfAbsent(request.getCourseId(), id -> courseService.getCourseById(id).data());
                UserView user = userService.getUserById(request.getUserId()).data();
                String url = renderAndUpload(request.getCourseId(), course, user);
                transactions.executeWithoutResult(status -> markApproved(requestId, url, course, user));
                approvedPerCourse.merge(request.getCourseId(), 1, Integer::sum);
                results.add(new CertificateConditionsView.Result(requestId, true, null));
            } catch (RuntimeException e) {
                log.warn("Certificate request {} was not approved: {}", requestId, e.getMessage());
                results.add(new CertificateConditionsView.Result(requestId, false, e.getMessage()));
            }
        }
        if (!approvedPerCourse.isEmpty()) {
            transactions.executeWithoutResult(status -> approvedPerCourse.forEach((courseId, count) -> activityService.record(
                    currentUserId, courseId, InboxKind.CERTIFICATES, ActivityAction.CERTIFICATE_APPROVED, courseId, count,
                    courses.get(courseId).title())));
        }
        return new CertificateConditionsView.BatchResult(results);
    }

    @Override
    @Transactional
    public CertificateRequestView rejectCertificate(String currentUserId, String requestId, String reason) {
        String trimmed = reason == null ? "" : reason.trim();
        if (trimmed.length() < MIN_REASON || trimmed.length() > MAX_REASON) {
            throw new BadRequestException(ErrorCode.REJECTION_REASON_REQUIRED, "A reason of 5 to 500 characters is required");
        }
        CertificateRequest request = requirePending(currentUserId, requestId);
        request.setStatus(CertificateStatus.REJECTED);
        request.setRejectionReason(trimmed);
        request.setRejectedAt(LocalDateTime.now());
        CertificateRequest saved = certificateRequestRepository.save(request);
        tellLearnerChanges(saved);
        activityService.record(currentUserId, saved.getCourseId(), InboxKind.CERTIFICATES, ActivityAction.CERTIFICATE_REJECTED,
                saved.getCourseId(), 1, trimmed);
        return certificateRequestMapper.toDto(saved);
    }

    @Override
    public CertificateRequestView getCertificate(String userId, String courseId) {
        return certificateRequestRepository.findByUserIdAndCourseId(userId, courseId)
                .map(certificateRequestMapper::toDto)
                .orElseThrow(() -> new NotFoundException("Certificate not found for this user and course"));
    }

    @Override
    public List<CertificateRequestView> getMyCertificates(String userId) {
        return certificateRequestRepository.findByUserIdAndStatus(userId, CertificateStatus.APPROVED)
                .stream()
                .map(certificateRequestMapper::toDto)
                .toList();
    }

    @Override
    @Transactional(readOnly = true)
    public CertificateConditionsView getConditions(String currentUserId, String courseId) {
        authorizationService.requireCourseInstructor(currentUserId, courseId);
        return toResponse(eligibilityService.conditionsOf(courseId));
    }

    @Override
    @Transactional(readOnly = true)
    public CertificateConditionsView.Impact previewConditions(String currentUserId, String courseId, CertificateConditionsCommand request) {
        authorizationService.requireCourseInstructor(currentUserId, courseId);
        CourseCertificateConditions proposed = conditionsRepository.findByCourseId(courseId)
                .orElseGet(() -> CourseCertificateConditions.defaults(courseId));
        proposed.setMinCompletionPercent(request.minCompletionPercent());
        proposed.setMinQuizScore(request.minQuizScore());
        proposed.setMinAssignmentScore(request.minAssignmentScore());
        proposed.setMinLabScore(request.minLabScore() != null ? request.minLabScore()
                : proposed.getMinLabScore() != null ? proposed.getMinLabScore() : CourseCertificateConditions.DEFAULT_MIN_LAB_SCORE);
        proposed.setAutoApprove(request.autoApprove());

        List<LessonInfo> lessons = eligibilityService.lessonsOf(courseId);
        List<CertificateRequest> pending = certificateRequestRepository.findAllByCourseIdAndStatus(courseId, CertificateStatus.PENDING);
        int eligible = (int) pending.stream()
                .filter(requestRow -> eligibilityService.evaluate(requestRow.getUserId(), courseId, proposed, lessons).eligible())
                .count();
        return new CertificateConditionsView.Impact(pending.size(), eligible);
    }

    /**
     * Saves the conditions and re-checks the course's pending requests; with auto-approve on, those that now pass are
     * approved at once, as the caller. The conditions commit first; each certificate is then rendered outside any
     * transaction and approved in its own.
     */
    @Override
    public CertificateConditionsView.Saved saveConditions(String currentUserId, String courseId, CertificateConditionsCommand request) {
        List<CertificateRequest> eligible = new ArrayList<>();
        CourseCertificateConditions saved = transactions.execute(status -> {
            authorizationService.requireCourseInstructor(currentUserId, courseId);
            CourseCertificateConditions conditions = conditionsRepository.findByCourseId(courseId)
                    .orElseGet(() -> CourseCertificateConditions.builder().courseId(courseId).build());
            conditions.setMinCompletionPercent(request.minCompletionPercent());
            conditions.setMinQuizScore(request.minQuizScore());
            conditions.setMinAssignmentScore(request.minAssignmentScore());
            conditions.setMinLabScore(request.minLabScore() != null ? request.minLabScore()
                    : conditions.getMinLabScore() != null ? conditions.getMinLabScore() : CourseCertificateConditions.DEFAULT_MIN_LAB_SCORE);
            conditions.setAutoApprove(request.autoApprove());
            CourseCertificateConditions stored = conditionsRepository.saveAndFlush(conditions);
            if (Boolean.TRUE.equals(stored.getAutoApprove())) {
                List<LessonInfo> lessons = eligibilityService.lessonsOf(courseId);
                for (CertificateRequest pending : certificateRequestRepository.findAllByCourseIdAndStatus(courseId, CertificateStatus.PENDING)) {
                    if (eligibilityService.evaluate(pending.getUserId(), courseId, stored, lessons).eligible()) {
                        eligible.add(pending);
                    }
                }
            }
            activityService.record(currentUserId, courseId, InboxKind.CERTIFICATES, ActivityAction.CONDITIONS_CHANGED, courseId, 1,
                    stored.getMinCompletionPercent() + "% · quiz " + stored.getMinQuizScore() + " · assignment " + stored.getMinAssignmentScore() + " · lab " + stored.getMinLabScore());
            return stored;
        });

        int approved = 0;
        if (!eligible.isEmpty()) {
            CourseView course = courseService.getCourseById(courseId).data();
            for (CertificateRequest pending : eligible) {
                try {
                    UserView user = userService.getUserById(pending.getUserId()).data();
                    String url = renderAndUpload(courseId, course, user);
                    transactions.executeWithoutResult(status -> markApproved(pending.getId(), url, course, user));
                    approved++;
                } catch (RuntimeException e) {
                    // the conditions are saved; a request that could not be issued stays pending for a manual approval
                    log.warn("Certificate request {} was not auto-approved: {}", pending.getId(), e.getMessage());
                }
            }
            if (approved > 0) {
                int count = approved;
                transactions.executeWithoutResult(status -> activityService.record(currentUserId, courseId, InboxKind.CERTIFICATES,
                        ActivityAction.CERTIFICATE_APPROVED, courseId, count, course.title() + " · auto"));
            }
        }
        return new CertificateConditionsView.Saved(toResponse(saved), approved);
    }

    private CertificateRequest requirePending(String currentUserId, String requestId) {
        CertificateRequest request = certificateRequestRepository.findById(requestId)
                .orElseThrow(() -> new NotFoundException("Certificate request not found"));
        authorizationService.requireCourseInstructor(currentUserId, request.getCourseId());
        if (request.getStatus() != CertificateStatus.PENDING) {
            throw new BadRequestException(ErrorCode.CERTIFICATE_REQUEST_NOT_PENDING, "Request is not in PENDING state");
        }
        return request;
    }

    /** Generates the certificate image and stores it; called with no transaction open. */
    private String renderAndUpload(String courseId, CourseView courseDto, UserView userDto) {
        String title = courseDto.certificateTitle() != null ? courseDto.certificateTitle() : "Certificate of Completion";
        byte[] certificateImage = certificateGeneratorService.generateCertificate(userDto.name(), courseDto.title(), title);
        String objectKey = "certificates/" + courseId + "/" + UUID.randomUUID() + ".png";
        return s3Service.uploadFile(objectKey, certificateImage, "image/png");
    }

    /** Marks the request approved and tells the learner; refuses a request someone else settled meanwhile. */
    private CertificateRequest markApproved(String requestId, String uploadedUrl, CourseView courseDto, UserView userDto) {
        CertificateRequest request = certificateRequestRepository.findById(requestId)
                .orElseThrow(() -> new NotFoundException("Certificate request not found"));
        if (request.getStatus() != CertificateStatus.PENDING) {
            throw new BadRequestException(ErrorCode.CERTIFICATE_REQUEST_NOT_PENDING, "Request is not in PENDING state");
        }
        request.setStatus(CertificateStatus.APPROVED);
        request.setCertificateUrl(uploadedUrl);
        request.setApprovedAt(LocalDateTime.now());

        CertificateRequest savedRequest = certificateRequestRepository.save(request);
        tellLearnerChanges(savedRequest);
        notificationPublisher.publishCertificateApproved(CertificateApprovedEvent.builder()
                .requestId(savedRequest.getId())
                .userId(savedRequest.getUserId())
                .userName(userDto.name())
                .userEmail(userDto.email())
                .courseId(savedRequest.getCourseId())
                .courseTitle(courseDto.title())
                .certificateUrl(uploadedUrl)
                .occurredAt(Instant.now())
                .build());
        return savedRequest;
    }

    private record CourseChecks(CourseCertificateConditions conditions, List<LessonInfo> lessons) {
    }

    private CertificateRequestView withChecks(CertificateRequest request, Map<String, CourseChecks> perCourse) {
        CertificateRequestView dto = certificateRequestMapper.toDto(request);
        if (request.getStatus() != CertificateStatus.PENDING) {
            return dto;
        }
        CourseChecks course = perCourse.computeIfAbsent(request.getCourseId(),
                id -> new CourseChecks(eligibilityService.conditionsOf(id), eligibilityService.lessonsOf(id)));
        return dto.withChecks(eligibilityService.evaluate(request.getUserId(), request.getCourseId(), course.conditions(), course.lessons()));
    }

    private static CertificateConditionsView toResponse(CourseCertificateConditions c) {
        return new CertificateConditionsView(
                c.getCourseId(),
                c.getMinCompletionPercent(),
                c.getMinQuizScore(),
                c.getMinAssignmentScore(),
                c.getMinLabScore() == null ? CourseCertificateConditions.DEFAULT_MIN_LAB_SCORE : c.getMinLabScore(),
                Boolean.TRUE.equals(c.getAutoApprove()),
                c.getUpdatedAt() == null ? null : c.getUpdatedAt().atZone(ZoneOffset.UTC).toInstant());
    }
}
