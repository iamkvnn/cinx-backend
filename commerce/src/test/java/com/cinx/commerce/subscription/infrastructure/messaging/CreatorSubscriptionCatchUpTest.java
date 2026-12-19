package com.cinx.commerce.subscription.infrastructure.messaging;

import com.cinx.commerce.subscription.application.SubscriptionProvisioningService;
import com.cinx.commerce.subscription.infrastructure.persistence.AuthEligibilityProjection;
import com.cinx.commerce.subscription.infrastructure.persistence.AuthEligibilityProjectionRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class CreatorSubscriptionCatchUpTest {
    @Mock AuthEligibilityProjectionRepository projections;
    @Mock SubscriptionProvisioningService provisioning;

    @Test
    void everyInstructorGoesThroughTheAuthorizationStepWithItsStoredRoles() {
        when(projections.findByRolesJsonContaining("INSTRUCTOR")).thenReturn(List.of(
                projection("u1", "ACTIVE", "[\"LEARNER\",\"INSTRUCTOR\"]")));

        int done = new CreatorSubscriptionCatchUp(projections, provisioning, new ObjectMapper()).run();

        assertThat(done).isEqualTo(1);
        verify(provisioning).applyAuthorization("u1", "ACTIVE", List.of("LEARNER", "INSTRUCTOR"));
    }

    @Test
    void oneAccountThatFailsDoesNotStopTheRest() {
        when(projections.findByRolesJsonContaining("INSTRUCTOR")).thenReturn(List.of(
                projection("u1", "ACTIVE", "[\"INSTRUCTOR\"]"), projection("u2", "ACTIVE", "[\"INSTRUCTOR\"]")));
        doThrow(new IllegalStateException("boom")).when(provisioning).applyAuthorization(any(), any(), any());

        int done = new CreatorSubscriptionCatchUp(projections, provisioning, new ObjectMapper()).run();

        assertThat(done).isZero();
        verify(provisioning).applyAuthorization("u2", "ACTIVE", List.of("INSTRUCTOR"));
    }

    private static AuthEligibilityProjection projection(String userId, String status, String rolesJson) {
        return AuthEligibilityProjection.builder().userId(userId).accountStatus(status).rolesJson(rolesJson).build();
    }
}
