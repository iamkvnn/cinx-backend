package com.cinx.notification.notification.infrastructure.messaging.consumer;

import com.cinx.notification.notification.infrastructure.messaging.context.NotificationContext;
import com.cinx.notification.notification.infrastructure.messaging.event.learning.CertificateApprovedEvent;
import com.cinx.notification.notification.infrastructure.messaging.event.learning.CertificateRequestedEvent;
import com.cinx.notification.notification.infrastructure.messaging.event.learning.CourseCompletedEvent;
import com.cinx.notification.notification.infrastructure.messaging.event.learning.InstructorWorkEvent;
import com.cinx.notification.notification.infrastructure.messaging.event.learning.LabReviewDecidedEvent;
import com.cinx.notification.notification.infrastructure.messaging.event.learning.LabSessionEndingEvent;
import com.cinx.notification.notification.infrastructure.messaging.event.learning.LessonBuildFinishedEvent;
import com.cinx.notification.notification.infrastructure.messaging.event.learning.LabSessionReadyEvent;
import com.cinx.notification.notification.infrastructure.messaging.event.learning.DailyReminderDueEvent;
import com.cinx.notification.notification.infrastructure.messaging.event.learning.StudyReminderDueEvent;
import com.cinx.notification.notification.infrastructure.messaging.event.learning.SubtitleJobFinishedEvent;
import com.cinx.notification.dispatch.application.NotificationFormatter;
import com.cinx.notification.dispatch.application.NotificationMessage;
import com.cinx.notification.dispatch.application.INotificationDispatchService;
import com.cinx.notification.shared.infrastructure.messaging.IdempotencyService;
import com.rabbitmq.client.Channel;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitHandler;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

import static com.cinx.notification.notification.infrastructure.messaging.consumer.AckingConsumer.Outcome.PROCESSED;

@Slf4j
@Component
@RequiredArgsConstructor
@RabbitListener(queues = "notification.learning.queue", ackMode = "MANUAL")
public class LearningNotificationListener {

    private final INotificationDispatchService dispatchService;
    private final IdempotencyService idempotencyService;
    private final NotificationFormatter notificationFormatter;
    private final ObjectMapper objectMapper;

    private final EventTypeRegistry eventTypes = new EventTypeRegistry()
            .on(CertificateRequestedEvent.class, this::handleCertificateRequested,
                    "learning.certificate.requested", "CertificateRequested")
            .on(CertificateApprovedEvent.class, this::handleCertificateApproved,
                    "learning.certificate.approved", "CertificateApproved")
            .on(InstructorWorkEvent.class, this::handleInstructorWork,
                    "learning.instructor-work.created", "InstructorWorkCreated")
            .on(CourseCompletedEvent.class, this::handleCourseCompleted, "learning.course.completed", "CourseCompleted")
            .on(DailyReminderDueEvent.class, this::handleDailyReminderDue, "learning.reminder.due", "DailyReminderDue")
            .on(StudyReminderDueEvent.class, this::handleStudyReminderDue, "learning.study-reminder.due")
            .on(SubtitleJobFinishedEvent.class, this::handleSubtitleJobFinished, "learning.subtitle.job.finished")
            .on(LessonBuildFinishedEvent.class, this::handleLessonBuildFinished,
                    "learning.lesson.build.finished", "LessonBuildFinished")
            .on(LabSessionReadyEvent.class, this::handleLabSessionReady, "learning.lab.session.ready", "LabSessionReady")
            .on(LabSessionEndingEvent.class, this::handleLabSessionEnding, "learning.lab.session.ending", "LabSessionEnding")
            .on(LabReviewDecidedEvent.class, this::handleLabReviewDecided, "learning.lab.review.decided", "LabReviewDecided");

    @RabbitHandler(isDefault = true)
    public void handleGenericLearningEvent(Map<String, Object> payload, Channel channel,
                                           @Header(AmqpHeaders.DELIVERY_TAG) long tag,
                                           @Header(value = AmqpHeaders.MESSAGE_ID, required = false) String messageId,
                                           @Header(value = "eventType", required = false) String eventType) {
        String resolvedEventType = eventType != null ? eventType : inferEventType(payload);
        if (resolvedEventType == null) {
            log.warn("Ignoring unsupported learning notification eventType={} payload={}", eventType, payload);
            AckingConsumer.ack(channel, tag);
            return;
        }
        if (!eventTypes.dispatch(resolvedEventType, objectMapper, payload, channel, tag, messageId)) {
            log.warn("Ignoring unsupported learning notification eventType={} payload={}", eventType, payload);
            AckingConsumer.ack(channel, tag);
        }
    }

    @RabbitHandler
    public void handleCertificateRequested(CertificateRequestedEvent event, Channel channel,
                                           @Header(AmqpHeaders.DELIVERY_TAG) long tag,
                                           @Header(value = AmqpHeaders.MESSAGE_ID, required = false) String messageId) {
        log.info("Received certificate requested event for requestId={}, instructorId={}",
                event.getRequestId(), event.getInstructorId());
        AckingConsumer.consume(idempotencyService, channel, tag, messageId, "certificate requested event", () -> {
            String courseTitle = event.getCourseTitle() != null ? event.getCourseTitle() : "your course";
            String studentName = event.getUserName() != null ? event.getUserName() : "A student";
            if (event.getInstructorId() == null || event.getInstructorId().isBlank()) {
                throw new IllegalStateException("Certificate request event missing instructorId");
            }
            if (event.getInstructorEmail() == null || event.getInstructorEmail().isBlank()) {
                throw new IllegalStateException("Certificate request event missing instructorEmail");
            }
            NotificationMessage notification = notificationFormatter.certificateRequested(
                    event.getRequestId(), studentName, event.getCourseId(), courseTitle);

            NotificationContext ctx = NotificationContext.builder()
                    .channels(List.of("EMAIL", "IN_APP"))
                    .emailPayload(notification.emailPayload(event.getInstructorEmail()))
                    .inAppPayload(notification.inAppPayload(List.of(event.getInstructorId())))
                    .build();

            dispatchService.dispatch(ctx);
            return PROCESSED;
        });
    }

    @RabbitHandler
    public void handleCertificateApproved(CertificateApprovedEvent event, Channel channel,
                                          @Header(AmqpHeaders.DELIVERY_TAG) long tag,
                                          @Header(value = AmqpHeaders.MESSAGE_ID, required = false) String messageId) {
        log.info("Received certificate approved event for requestId={}, userId={}",
                event.getRequestId(), event.getUserId());
        AckingConsumer.consume(idempotencyService, channel, tag, messageId, "certificate approved event", () -> {
            String courseTitle = event.getCourseTitle() != null ? event.getCourseTitle() : "your course";
            if (event.getUserId() == null || event.getUserId().isBlank()) {
                throw new IllegalStateException("Certificate approved event missing userId");
            }
            if (event.getUserEmail() == null || event.getUserEmail().isBlank()) {
                throw new IllegalStateException("Certificate approved event missing userEmail");
            }
            NotificationMessage notification = notificationFormatter.certificateApproved(
                    event.getRequestId(), event.getUserName(), event.getCourseId(), courseTitle, event.getCertificateUrl());

            NotificationContext ctx = NotificationContext.builder()
                    .channels(List.of("EMAIL", "IN_APP"))
                    .emailPayload(notification.emailPayload(event.getUserEmail()))
                    .inAppPayload(notification.inAppPayload(List.of(event.getUserId())))
                    .build();

            dispatchService.dispatch(ctx);
            return PROCESSED;
        });
    }

    /** A submission, a quiz with essays or a rejected course: told in the app to the course's instructors. */
    @RabbitHandler
    public void handleInstructorWork(InstructorWorkEvent event, Channel channel,
                                     @Header(AmqpHeaders.DELIVERY_TAG) long tag,
                                     @Header(value = AmqpHeaders.MESSAGE_ID, required = false) String messageId) {
        log.info("Received instructor work event kind={} courseId={}", event.getKind(), event.getCourseId());
        AckingConsumer.consume(idempotencyService, channel, tag, messageId, "instructor work event", () -> {
            List<String> recipients = event.getRecipientIds() == null ? List.of()
                    : event.getRecipientIds().stream().filter(id -> id != null && !id.isBlank()).distinct().toList();
            NotificationMessage notification = recipients.isEmpty() ? null : notificationFormatter.instructorWork(
                    event.getKind(), event.getCourseId(), event.getCourseTitle(), event.getLessonTitle());
            if (notification == null) {
                log.warn("Ignoring instructor work event kind={} courseId={} without recipients or of an unknown kind",
                        event.getKind(), event.getCourseId());
                return PROCESSED;
            }
            dispatchService.dispatch(NotificationContext.builder()
                    .channels(List.of("IN_APP"))
                    .inAppPayload(notification.inAppPayload(recipients))
                    .build());
            return PROCESSED;
        });
    }

    @RabbitHandler
    public void handleCourseCompleted(CourseCompletedEvent event, Channel channel,
                                      @Header(AmqpHeaders.DELIVERY_TAG) long tag,
                                      @Header(value = AmqpHeaders.MESSAGE_ID, required = false) String messageId) {
        log.info("Received course completed event for userId={}, courseId={}", event.getUserId(), event.getCourseId());
        AckingConsumer.consume(idempotencyService, channel, tag, messageId, "course completed event", () -> {
            NotificationMessage notification = notificationFormatter.courseCompleted(
                    event.getCourseId(), event.getCourseTitle());

            NotificationContext ctx = NotificationContext.builder()
                    .channels(List.of("IN_APP", "PUSH"))
                    .inAppPayload(notification.inAppPayload(List.of(event.getUserId())))
                    .pushPayload(notification.pushPayload(List.of(event.getUserId())))
                    .build();

            dispatchService.dispatch(ctx);
            return PROCESSED;
        });
    }

    @RabbitHandler
    public void handleDailyReminderDue(DailyReminderDueEvent event, Channel channel,
                                       @Header(AmqpHeaders.DELIVERY_TAG) long tag,
                                       @Header(value = AmqpHeaders.MESSAGE_ID, required = false) String messageId) {
        log.info("Received daily reminder event for userId={}", event.getUserId());
        AckingConsumer.consume(idempotencyService, channel, tag, messageId, "daily reminder event", () -> {
            NotificationMessage notification = notificationFormatter.dailyReminder(
                    event.getGoalType(), event.getTargetValue(), event.getCurrentValue(), event.getTargetItemId());

            NotificationContext ctx = NotificationContext.builder()
                    .channels(List.of("IN_APP", "PUSH"))
                    .inAppPayload(notification.inAppPayload(List.of(event.getUserId())))
                    .pushPayload(notification.pushPayload(List.of(event.getUserId())))
                    .build();

            dispatchService.dispatch(ctx);
            return PROCESSED;
        });
    }

    @RabbitHandler
    public void handleStudyReminderDue(StudyReminderDueEvent event, Channel channel,
                                       @Header(AmqpHeaders.DELIVERY_TAG) long tag,
                                       @Header(value = AmqpHeaders.MESSAGE_ID, required = false) String messageId) {
        log.info("Received study reminder for userId={}, reason={}", event.getUserId(), event.getReason());
        AckingConsumer.consume(idempotencyService, channel, tag, messageId, "study reminder event", () -> {
            NotificationMessage notification = notificationFormatter.studyReminder(
                    event.getReason(), event.getTitle(), event.getBody(), event.getActionUrl(), event.getWrittenBy());
            NotificationContext ctx = NotificationContext.builder()
                    .channels(List.of("IN_APP", "PUSH"))
                    .inAppPayload(notification.inAppPayload(List.of(event.getUserId())))
                    .pushPayload(notification.pushPayload(List.of(event.getUserId())))
                    .build();
            dispatchService.dispatch(ctx);
            return PROCESSED;
        });
    }

    @RabbitHandler
    public void handleSubtitleJobFinished(SubtitleJobFinishedEvent event, Channel channel,
                                          @Header(AmqpHeaders.DELIVERY_TAG) long tag,
                                          @Header(value = AmqpHeaders.MESSAGE_ID, required = false) String messageId) {
        log.info("Received subtitle job finished for jobId={}, outcome={}", event.getJobId(), event.getOutcome());
        AckingConsumer.consume(idempotencyService, channel, tag, messageId, "subtitle job finished event", () -> {
            if (event.getUserId() == null || event.getUserId().isBlank()) {
                throw new IllegalStateException("Subtitle job event missing userId");
            }
            NotificationMessage notification = notificationFormatter.subtitleJobFinished(event.getJobId(), event.getOutcome(),
                    event.getDisplayName(), event.getLessonTitle(), event.getWarningCount(), event.getActionUrl());
            NotificationContext ctx = NotificationContext.builder()
                    .channels(List.of("IN_APP"))
                    .inAppPayload(notification.inAppPayload(List.of(event.getUserId())))
                    .build();
            dispatchService.dispatch(ctx);
            return PROCESSED;
        });
    }

    @RabbitHandler
    public void handleLessonBuildFinished(LessonBuildFinishedEvent event, Channel channel,
                                          @Header(AmqpHeaders.DELIVERY_TAG) long tag,
                                          @Header(value = AmqpHeaders.MESSAGE_ID, required = false) String messageId) {
        log.info("Received lesson build finished for buildId={}, outcome={}", event.getBuildId(), event.getOutcome());
        AckingConsumer.consume(idempotencyService, channel, tag, messageId, "lesson build finished event", () -> {
            if (event.getRecipientUserId() == null || event.getRecipientUserId().isBlank()) {
                throw new IllegalStateException("Lesson build event missing recipientUserId");
            }
            NotificationMessage notification = notificationFormatter.lessonBuildFinished(event.getBuildId(), event.getCourseId(),
                    event.getLessonId(), event.getLessonTitle(), event.getKind(), event.getOutcome());
            NotificationContext ctx = NotificationContext.builder()
                    .channels(List.of("IN_APP"))
                    .inAppPayload(notification.inAppPayload(List.of(event.getRecipientUserId())))
                    .build();
            dispatchService.dispatch(ctx);
            return PROCESSED;
        });
    }



    private void handleLabSessionReady(LabSessionReadyEvent e, Channel channel, long tag, String messageId) {
        toLearner(e.getUserId(), notificationFormatter.labSessionReady(e.getSessionId(), e.getCourseId(), e.getLessonId(), e.getLessonTitle()),
                channel, tag, messageId);
    }

    private void handleLabSessionEnding(LabSessionEndingEvent e, Channel channel, long tag, String messageId) {
        toLearner(e.getUserId(), notificationFormatter.labSessionEnding(e.getSessionId(), e.getCourseId(), e.getLessonId(), e.getLessonTitle(),
                e.getMinutesLeft()), channel, tag, messageId);
    }

    private void handleLabReviewDecided(LabReviewDecidedEvent e, Channel channel, long tag, String messageId) {
        toLearner(e.getInstructorId(), notificationFormatter.labReviewDecided(e.getReleaseId(), e.getCourseId(), e.getLessonId(), e.getLessonTitle(),
                "APPROVED".equals(e.getDecision()), e.getReason()), channel, tag, messageId);
    }

    /** A lab notification to one user (the learner, or the instructor of a reviewed release), in the app and as a push */
    private void toLearner(String userId, NotificationMessage notification, Channel channel, long tag, String messageId) {
        AckingConsumer.consume(idempotencyService, channel, tag, messageId, "lab notification " + notification.type(), () -> {
            if (userId == null || userId.isBlank()) {
                throw new IllegalStateException("Lab notification event missing its user");
            }
            NotificationContext ctx = NotificationContext.builder()
                    .channels(List.of("IN_APP", "PUSH"))
                    .inAppPayload(notification.inAppPayload(List.of(userId)))
                    .pushPayload(notification.pushPayload(List.of(userId)))
                    .build();
            dispatchService.dispatch(ctx);
            return PROCESSED;
        });
    }

    private String inferEventType(Map<String, Object> payload) {
        if (payload.containsKey("instructorId")) {
            return "learning.certificate.requested";
        }
        if (payload.containsKey("certificateUrl") || payload.containsKey("userEmail")) {
            return "learning.certificate.approved";
        }
        if (payload.containsKey("goalType")) {
            return "learning.reminder.due";
        }
        if (payload.containsKey("courseId") && payload.containsKey("courseTitle")) {
            return "learning.course.completed";
        }
        return null;
    }

}
