package com.cinx.user.profile.infrastructure.messaging;

import com.cinx.user.shared.infrastructure.messaging.OutboxEventPublisher;

import com.cinx.user.profile.domain.PartnershipTerminationReasonType;
import com.cinx.user.profile.domain.User;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class UserEventProducerTest {
    private final OutboxEventPublisher outbox = mock(OutboxEventPublisher.class);
    private final UserEventProducer producer = new UserEventProducer(outbox);

    @Test
    void rejectedInstructorEventCarriesFactsAndNoCopy() {
        producer.publishInstructorRejected(user());

        assertThat(capturedPayload()).containsEntry("userId", "user-1")
                .containsEntry("email", "user@example.com")
                .containsEntry("name", "User")
                .doesNotContainKeys("to", "subject", "body");
    }

    @Test
    void verifiedInstructorEventCarriesTheRoleAndNoCopy() {
        producer.publishInstructorVerified(user());

        assertThat(capturedPayload()).containsEntry("userId", "user-1")
                .containsEntry("role", "INSTRUCTOR")
                .containsEntry("email", "user@example.com")
                .doesNotContainKeys("to", "subject", "body");
    }

    @Test
    void terminatedInstructorEventCarriesTheReasonAsData() {
        User user = user();
        user.setPartnershipTerminationReasonType(PartnershipTerminationReasonType.POLICY_VIOLATION);
        user.setPartnershipTerminationReasonDetail("Repeated violations");

        producer.publishPartnershipTerminated(user);

        assertThat(capturedPayload()).containsEntry("userId", "user-1")
                .containsEntry("reasonType", "POLICY_VIOLATION")
                .containsEntry("reasonDetail", "Repeated violations")
                .doesNotContainKeys("to", "subject", "body");
    }

    @Test
    void terminatedInstructorEventOmitsAReasonThatWasNotGiven() {
        producer.publishPartnershipTerminated(user());

        assertThat(capturedPayload()).doesNotContainKeys("reasonType", "reasonDetail");
    }

    @Test
    void onboardingEventDoesNotDelegateIdentityRoleChoice() {
        producer.publishProfileOnboarded(user(), "auth-subject");

        assertThat(capturedPayload()).containsEntry("userId", "user-1")
                .containsEntry("keycloakSubject", "auth-subject")
                .doesNotContainKey("role");
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> capturedPayload() {
        ArgumentCaptor<Object> payload = ArgumentCaptor.forClass(Object.class);
        verify(outbox).enqueue(any(), any(), any(), any(), any(), any(), payload.capture());
        return (Map<String, Object>) payload.getValue();
    }

    private User user() {
        return User.builder()
                .userId("user-1")
                .email("user@example.com")
                .name("User")
                .build();
    }
}
