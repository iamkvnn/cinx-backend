package com.cinx.learning.assessment.application;

import com.cinx.learning.notificationprojection.application.InstructorWorkKind;
import com.cinx.learning.notificationprojection.application.InstructorWorkNotifier;
import com.cinx.learning.shared.application.Paging;
import com.cinx.common.paging.PageQuery;
import com.cinx.common.paging.PageResult;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.shared.domain.LessonType;
import com.cinx.learning.shared.domain.DailyGoalType;
import com.cinx.learning.assessment.application.command.CreateAssignmentSubmissionCommand;
import com.cinx.learning.assessment.application.command.GradeSubmissionCommand;
import com.cinx.learning.assessment.application.event.AssignmentSubmissionCreatedEvent;
import com.cinx.learning.instructor.application.InstructorCourseLookup;
import com.cinx.learning.assessment.application.query.AssignmentSubmissionView;
import com.cinx.learning.assessment.application.mapper.AssignmentSubmissionMapper;
import com.cinx.learning.assessment.domain.AssignmentSubmission;
import com.cinx.learning.assessment.domain.AssignmentSubmissionAttachment;
import com.cinx.learning.assessment.domain.AssignmentSubmissionRepository;
import com.cinx.learning.assessment.domain.AssignmentSubmissionAttachmentRepository;
import com.cinx.learning.engagement.application.IDailyGoalService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class AssignmentService implements IAssignmentService {
    private final AssignmentSubmissionAttachmentRepository assignmentSubmissionAttachmentRepository;
    private final AssignmentSubmissionRepository assignmentSubmissionRepository;
    private final AssignmentSubmissionMapper assignmentSubmissionMapper;
    private final IAssignmentGradingService gradingService;
    private final IDailyGoalService dailyGoalService;
    private final AssessmentAuthorization assessmentAuthorization;
    private final InstructorCourseLookup courseLookup;
    private final AssignmentEvents assignmentEvents;
    private final InstructorWorkNotifier instructorWork;
    private final Clock clock;

    @Value("${aws.s3.cdn-url}")
    private String cdnUrl;

    @Override
    public PageResult<AssignmentSubmissionView> getAssignmentSubmissions(String assignmentId, int page, int size, String sort) {
        Paging.validate(page, size);
        return assignmentSubmissionRepository.findAllByAssignmentId(assignmentId, new PageQuery(page, size, sort))
                .map(assignmentSubmissionMapper::toDto);
    }

    @Override
    public AssignmentSubmissionView getAssignmentSubmission(String userId, String assignmentId) {
        return assignmentSubmissionRepository.findByUserIdAndAssignmentId(userId, assignmentId)
                .map(assignmentSubmissionMapper::toDto)
                .orElseThrow(() -> new NotFoundException("Submission not found"));
    }

    @Transactional
    @Override
    public void submitAssignment(String userId, String assignmentId, CreateAssignmentSubmissionCommand request) {
        InstructorCourseLookup.LessonRef lesson = courseLookup.lessonsByStableId(List.of(assignmentId)).get(assignmentId);
        if (lesson != null) {
            if (lesson.type() != LessonType.ASSIGNMENT) {
                throw new NotFoundException("Assignment not found");
            }
            assessmentAuthorization.requireCourseParticipant(userId, lesson.courseId());
        }
        if (assignmentSubmissionRepository.findByUserIdAndAssignmentId(userId, assignmentId).isPresent()) {
            throw new BadRequestException(ErrorCode.ASSIGNMENT_ALREADY_SUBMITTED, "You have already submitted this assignment");
        }
        AssignmentSubmission assignmentSubmission = assignmentSubmissionRepository.save(
                AssignmentSubmission.builder()
                        .assignmentId(assignmentId)
                        .userId(userId)
                        .content(request.content())
                        .submissionTime(LocalDateTime.now())
                        .build()
        );

        if (request.attachments() != null && !request.attachments().isEmpty()) {
            assignmentSubmissionAttachmentRepository.saveAll(request.attachments().stream()
                    .<AssignmentSubmissionAttachment>map(file -> AssignmentSubmissionAttachment.builder()       
                            .assignmentSubmissionId(assignmentSubmission.getId())
                            .fileName(file.fileName())
                            .fileType(file.fileType())
                            .fileSize(file.fileSize())
                            .attachmentUrl(cdnUrl + "/" + file.fileKey())
                            .fileKey(file.fileKey())
                            .build())
                    .toList());
        }

        dailyGoalService.recordProgress(userId, DailyGoalType.ASSIGNMENTS_SUBMITTED, 1);

        if (lesson != null) {
            assignmentEvents.publishSubmissionCreated(AssignmentSubmissionCreatedEvent.builder()
                    .eventId(UUID.randomUUID().toString())
                    .submissionId(assignmentSubmission.getId())
                    .assignmentId(assignmentId)
                    .lessonId(lesson.lessonId())
                    .courseId(lesson.courseId())
                    .occurredAt(Instant.now(clock))
                    .build());
            instructorWork.notify(InstructorWorkKind.ASSIGNMENT_SUBMITTED, lesson.courseId(), lesson.title());
        }
    }

    /** A bare score is a grade with no criteria, adjustments or comment; {@code grade} owns every rule and the authorization. */
    @Transactional
    @Override
    public void scoreAssignmentSubmission(String currentUserId, String submissionId, Double score) {
        if (score == null) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, "Score must be between 0 and 10");
        }
        AssignmentSubmission submission = assignmentSubmissionRepository.findById(submissionId)
                .orElseThrow(() -> new NotFoundException("Submission not found"));
        gradingService.grade(currentUserId, submissionId, new GradeSubmissionCommand(
                List.of(), List.of(), score, submission.getFeedback(), submission.getVersion(), submission.getAiAssisted()));
    }

    @Override
    public void deleteAssignmentSubmission(String currentUserId, String submissionId) {
        assessmentAuthorization.requireAssignmentSubmissionDeleteAllowed(currentUserId, submissionId);
        assignmentSubmissionRepository.deleteById(submissionId);
    }
}
