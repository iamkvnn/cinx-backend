package com.cinx.notification.dispatch.application;

import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * The one door to notification copy. Each method hands over to the templates of its domain, so a listener never knows
 * which class words a message.
 */
@Component
public class NotificationFormatter {
    private final CourseTemplates course = new CourseTemplates();
    private final LearningTemplates learning = new LearningTemplates();
    private final ReminderTemplates reminder = new ReminderTemplates();
    private final PaymentTemplates payment = new PaymentTemplates();
    private final SocialTemplates social = new SocialTemplates();
    private final CampusTemplates campus = new CampusTemplates();
    private final LabTemplates lab = new LabTemplates();
    private final InstructorTemplates instructor = new InstructorTemplates();

    public NotificationMessage coursePublishedForInstructor(String courseId, String courseTitle, String instructorName) {
        return course.coursePublishedForInstructor(courseId, courseTitle, instructorName);
    }

    public NotificationMessage coursePublishedForLearners(String courseId, String courseTitle) {
        return course.coursePublishedForLearners(courseId, courseTitle);
    }

    public NotificationMessage courseApprovalRequested(String courseId, String courseTitle, String instructorName) {
        return course.courseApprovalRequested(courseId, courseTitle, instructorName);
    }

    public NotificationMessage courseCollaboratorInvited(String courseId, String courseTitle, String inviterName, String roleLabel) {
        return course.courseCollaboratorInvited(courseId, courseTitle, inviterName, roleLabel);
    }

    public NotificationMessage certificateRequested(String requestId, String studentName, String courseId, String courseTitle) {
        return learning.certificateRequested(requestId, studentName, courseId, courseTitle);
    }

    public NotificationMessage instructorWork(String kind, String courseId, String courseTitle, String lessonTitle) {
        return learning.instructorWork(kind, courseId, courseTitle, lessonTitle);
    }

    public NotificationMessage certificateApproved(String requestId, String userName, String courseId, String courseTitle, String certificateUrl) {
        return learning.certificateApproved(requestId, userName, courseId, courseTitle, certificateUrl);
    }

    public NotificationMessage courseCompleted(String courseId, String courseTitle) {
        return learning.courseCompleted(courseId, courseTitle);
    }

    public NotificationMessage subtitleJobFinished(String jobId, String outcome, String displayName,
            String lessonTitle, int warningCount, String actionUrl) {
        return learning.subtitleJobFinished(jobId, outcome, displayName, lessonTitle, warningCount, actionUrl);
    }

    public NotificationMessage lessonBuildFinished(String buildId, String courseId, String lessonId,
            String lessonTitle, String kind, String outcome) {
        return learning.lessonBuildFinished(buildId, courseId, lessonId, lessonTitle, kind, outcome);
    }

    public NotificationMessage dailyReminder(String goalType, int targetValue, int currentValue, String targetItemId) {
        return reminder.dailyReminder(goalType, targetValue, currentValue, targetItemId);
    }

    public NotificationMessage studyReminder(String reason, String title, String body, String actionUrl, String writtenBy) {
        return reminder.studyReminder(reason, title, body, actionUrl, writtenBy);
    }

    public NotificationMessage paymentSucceeded(String orderId, String formattedPrice, String userName) {
        return payment.paymentSucceeded(orderId, formattedPrice, userName);
    }

    public NotificationMessage orderCreated(String orderId) {
        return payment.orderCreated(orderId);
    }

    public NotificationMessage orderCancelled(String orderId, String formattedPrice, String userName) {
        return payment.orderCancelled(orderId, formattedPrice, userName);
    }

    public NotificationMessage courseReviewCreated(String courseId, String courseTitle, String reviewerName, Double rating) {
        return social.courseReviewCreated(courseId, courseTitle, reviewerName, rating);
    }

    public NotificationMessage courseQuestionCreated(String courseId, String courseTitle, String questionId, String questionTitle) {
        return social.courseQuestionCreated(courseId, courseTitle, questionId, questionTitle);
    }

    public NotificationMessage courseAnswerCreated(String courseId, String questionId, String answerId, boolean replyToAnswer) {
        return social.courseAnswerCreated(courseId, questionId, answerId, replyToAnswer);
    }

    public NotificationMessage friendRequested(String requestId, String fromUserId, String fromName) {
        return social.friendRequested(requestId, fromUserId, fromName);
    }

    public NotificationMessage friendAccepted(String requestId, String accepterId, String accepterName) {
        return social.friendAccepted(requestId, accepterId, accepterName);
    }

    public NotificationMessage campusEventScheduled(String eventId, String zoneId, String zoneTitle,
            String eventTitle, String kind, Instant startsAt) {
        return campus.campusEventScheduled(eventId, zoneId, zoneTitle, eventTitle, kind, startsAt);
    }

    public NotificationMessage campusEventReminder(String eventId, String zoneId, String zoneTitle,
            String eventTitle, String kind, Instant startsAt) {
        return campus.campusEventReminder(eventId, zoneId, zoneTitle, eventTitle, kind, startsAt);
    }

    public NotificationMessage campusEventChanged(String eventId, String zoneId, String zoneTitle,
            String eventTitle, String kind, Instant startsAt) {
        return campus.campusEventChanged(eventId, zoneId, zoneTitle, eventTitle, kind, startsAt);
    }

    public NotificationMessage campusEventCancelled(String eventId, String zoneId, String zoneTitle, String eventTitle, Instant startsAt) {
        return campus.campusEventCancelled(eventId, zoneId, zoneTitle, eventTitle, startsAt);
    }

    public NotificationMessage campusThreadReply(String threadId, String replyId, String placeKind,
            String placeId, String placeTitle, String threadTitle, String replierName) {
        return campus.campusThreadReply(threadId, replyId, placeKind, placeId, placeTitle, threadTitle, replierName);
    }

    public NotificationMessage labSessionReady(String sessionId, String courseId, String lessonId, String lessonTitle) {
        return lab.labSessionReady(sessionId, courseId, lessonId, lessonTitle);
    }

    public NotificationMessage labSessionEnding(String sessionId, String courseId, String lessonId, String lessonTitle, int minutesLeft) {
        return lab.labSessionEnding(sessionId, courseId, lessonId, lessonTitle, minutesLeft);
    }

    public NotificationMessage labReviewDecided(String releaseId, String courseId, String lessonId,
            String lessonTitle, boolean approved, String reason) {
        return lab.labReviewDecided(releaseId, courseId, lessonId, lessonTitle, approved, reason);
    }

    public NotificationMessage instructorPending() {
        return instructor.instructorPending();
    }

    public NotificationMessage instructorVerified(String userId, String name) {
        return instructor.instructorVerified(userId, name);
    }

    public NotificationMessage instructorRejected(String userId, String name) {
        return instructor.instructorRejected(userId, name);
    }

    public NotificationMessage partnershipTerminated(String userId, String name, String reasonType, String reasonDetail) {
        return instructor.partnershipTerminated(userId, name, reasonType, reasonDetail);
    }
}
