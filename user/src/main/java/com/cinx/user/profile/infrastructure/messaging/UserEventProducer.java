package com.cinx.user.profile.infrastructure.messaging;

import com.cinx.user.shared.infrastructure.messaging.OutboxEventPublisher;

import com.cinx.user.profile.application.UserEvents;
import com.cinx.user.profile.domain.LearnerProfile;
import com.cinx.user.profile.domain.User;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Slf4j
@Component
@RequiredArgsConstructor
public class UserEventProducer implements UserEvents {

    private static final String EXCHANGE = "user.events.exchange";

    private final OutboxEventPublisher outboxEventPublisher;

    /** The instructor application was approved; notification words the email. */
    @Override
    public void publishInstructorVerified(User user) {
        Map<String, Object> payload = recipientPayload(user);
        payload.put("role", "INSTRUCTOR");
        publish("user.instructor.verified", payload);
    }

    @Override
    public void publishInstructorRejected(User user) {
        publish("user.instructor.rejected", recipientPayload(user));
    }

    /** The partnership was terminated; the reason fields are data, notification words them. */
    @Override
    public void publishPartnershipTerminated(User user) {
        Map<String, Object> payload = recipientPayload(user);
        if (user.getPartnershipTerminationReasonType() != null) {
            payload.put("reasonType", user.getPartnershipTerminationReasonType().name());
        }
        if (user.getPartnershipTerminationReasonDetail() != null) {
            payload.put("reasonDetail", user.getPartnershipTerminationReasonDetail());
        }
        publish("user.instructor.terminated", payload);
    }

    private Map<String, Object> recipientPayload(User user) {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("userId", user.getUserId());
        payload.put("email", user.getEmail());
        if (user.getName() != null) {
            payload.put("name", user.getName());
        }
        return payload;
    }

    @Override
    public void publishInstructorApplicationSubmitted(User user) {
        publish("user.instructor.application.submitted", Map.of(
                "eventId", UUID.randomUUID().toString(),
                "userId", user.getUserId(),
                "email", user.getEmail(),
                "cvUrl", user.getCvUrl() == null ? "" : user.getCvUrl(),
                "submittedAt", LocalDateTime.now().toString()
        ));
    }

    @Override
    public void publishPreferredCategoriesUpdated(String userId, List<String> categoryIds) {
        publish("user.preference.updated", Map.of(
                "payload", Map.of(
                        "userId", userId,
                        "categoryIds", categoryIds
                )
        ));
    }

    @Override
    public void publishLearningProfileUpdated(LearnerProfile profile) {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("userId", profile.getUserId());
        payload.put("goal", profile.getGoal() == null ? null : profile.getGoal().name());
        payload.put("level", profile.getLevel() == null ? null : profile.getLevel().name());
        payload.put("minutesPerDay", profile.getMinutesPerDay());
        payload.put("contentLanguage", profile.getContentLanguage() == null ? null : profile.getContentLanguage().name());
        payload.put("categoryIds", profile.getCategoryIds());
        payload.put("personalizationConsent", profile.isPersonalizationConsent());
        payload.put("usageAnalyticsConsent", profile.isUsageAnalyticsConsent());
        payload.put("occurredAt", profile.getUpdatedAt().toString() + "Z");
        publish("user.learning-profile.updated", payload);
    }

    @Override
    public void publishProfileOnboarded(User user, String subject) {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("userId", user.getUserId());
        // the wire field keeps its v1 name until the own-auth flow versions the contract
        payload.put("keycloakSubject", subject);
        payload.put("email", user.getEmail());
        publish("user.profile.onboarded", payload);
    }

    private void publish(String routingKey, Map<String, Object> payload) {
        outboxEventPublisher.enqueue(
                UUID.randomUUID().toString(),
                "UserEvent",
                routingKey,
                routingKey,
                EXCHANGE,
                routingKey,
                payload
        );
        log.info("User event published -> routingKey={}", routingKey);
    }
}
