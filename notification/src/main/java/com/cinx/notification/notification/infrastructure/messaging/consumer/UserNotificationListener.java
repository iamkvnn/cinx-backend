package com.cinx.notification.notification.infrastructure.messaging.consumer;

import com.cinx.notification.notification.infrastructure.messaging.context.NotificationContext;
import com.cinx.notification.notification.infrastructure.messaging.event.user.InstructorDecisionEvent;
import com.cinx.notification.notification.infrastructure.messaging.event.user.InstructorApplicationSubmittedEvent;
import com.cinx.notification.notification.infrastructure.client.IdentityClient;
import com.cinx.common.dto.ApiResponse;
import com.cinx.notification.dispatch.application.INotificationDispatchService;
import com.cinx.notification.dispatch.application.NotificationFormatter;
import com.cinx.notification.dispatch.application.NotificationMessage;
import com.cinx.notification.shared.infrastructure.messaging.IdempotencyService;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.rabbitmq.client.Channel;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

import static com.cinx.notification.notification.infrastructure.messaging.consumer.AckingConsumer.Outcome.PROCESSED;

@Slf4j
@Component
@RequiredArgsConstructor
public class UserNotificationListener {

    private final INotificationDispatchService dispatchService;
    private final IdempotencyService idempotencyService;
    private final NotificationFormatter notificationFormatter;
    private final ObjectMapper objectMapper;
    private final IdentityClient identityClient;

    private final EventTypeRegistry eventTypes = new EventTypeRegistry()
            .on(InstructorApplicationSubmittedEvent.class, this::handleApplicationSubmitted, "user.instructor.application.submitted")
            .on(InstructorDecisionEvent.class, this::handleInstructorVerified, "user.instructor.verified")
            .on(InstructorDecisionEvent.class, this::handleInstructorRejected, "user.instructor.rejected")
            .on(InstructorDecisionEvent.class, this::handlePartnershipTerminated, "user.instructor.terminated");

    @RabbitListener(queues = "notification.user.queue", ackMode = "MANUAL",
            containerFactory = "rabbitListenerContainerFactory")
    public void handleUserEvent(Map<String, Object> payload, Channel channel,
                                @Header(AmqpHeaders.DELIVERY_TAG) long tag,
                                @Header(AmqpHeaders.RECEIVED_ROUTING_KEY) String routingKey,
                                @Header(value = AmqpHeaders.MESSAGE_ID, required = false) String messageId) {
        log.info("Received user event, routingKey={}", routingKey);
        // FriendNotificationListener owns these on notification.friend.queue; marking the shared inbox here would hide them from it
        if (routingKey != null && routingKey.startsWith("user.friend.")) {
            AckingConsumer.ack(channel, tag);
            return;
        }
        if (routingKey != null && eventTypes.dispatch(routingKey, objectMapper, payload, channel, tag, messageId)) {
            return;
        }
        AckingConsumer.consume(idempotencyService, channel, tag, messageId, "user event, routingKey=" + routingKey, () -> {
            log.debug("Ignoring user event without a notification delivery contract, routingKey={}", routingKey);
            return PROCESSED;
        });
    }

    private void handleApplicationSubmitted(InstructorApplicationSubmittedEvent event, Channel channel, long tag, String messageId) {
        log.info("Received instructor application submitted event for userId={}", event.getUserId());
        AckingConsumer.consume(idempotencyService, channel, tag, messageId, "instructor application submitted event", () -> {
            // auth owns roles, so the reviewers are whoever holds the review permission right now
            ApiResponse<List<String>> reviewers = identityClient.getInstructorReviewerUserIds();
            if (reviewers == null || !reviewers.success() || reviewers.data() == null || reviewers.data().isEmpty()) {
                log.warn("No reviewers found for instructor application, userId={}", event.getUserId());
                return PROCESSED;
            }
            NotificationMessage notice = notificationFormatter.instructorPending();
            dispatchService.dispatch(NotificationContext.builder()
                    .channels(List.of("IN_APP", "PUSH"))
                    .inAppPayload(Map.of(
                            "userIds", reviewers.data(),
                            "title", notice.title(),
                            "message", notice.message()))
                    .pushPayload(Map.of(
                            "userIds", reviewers.data(),
                            "title", notice.title(),
                            "message", notice.message(),
                            "data", Map.of()))
                    .build());
            return PROCESSED;
        });
    }

    private void handleInstructorVerified(InstructorDecisionEvent event, Channel channel, long tag, String messageId) {
        sendInstructorEmail("instructor verified", event, channel, tag, messageId,
                e -> notificationFormatter.instructorVerified(e.getUserId(), e.getName()));
    }

    private void handleInstructorRejected(InstructorDecisionEvent event, Channel channel, long tag, String messageId) {
        sendInstructorEmail("instructor rejected", event, channel, tag, messageId,
                e -> notificationFormatter.instructorRejected(e.getUserId(), e.getName()));
    }

    private void handlePartnershipTerminated(InstructorDecisionEvent event, Channel channel, long tag, String messageId) {
        sendInstructorEmail("partnership terminated", event, channel, tag, messageId,
                e -> notificationFormatter.partnershipTerminated(
                        e.getUserId(), e.getName(), e.getReasonType(), e.getReasonDetail()));
    }

    private void sendInstructorEmail(String what, InstructorDecisionEvent event, Channel channel, long tag,
                                     String messageId, Function<InstructorDecisionEvent, NotificationMessage> copy) {
        log.info("Received {} event for userId={}", what, event.getUserId());
        AckingConsumer.consume(idempotencyService, channel, tag, messageId, what + " event", () -> {
            if (event.getEmail() == null || event.getEmail().isBlank()) {
                throw new IllegalStateException("Instructor event missing email, userId=" + event.getUserId());
            }
            dispatchService.dispatch(NotificationContext.builder()
                    .channels(List.of("EMAIL"))
                    .emailPayload(copy.apply(event).emailPayload(event.getEmail()))
                    .build());
            return PROCESSED;
        });
    }
}
