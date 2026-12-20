package com.cinx.commerce.subscription.application;

import com.cinx.commerce.catalog.application.PlanCatalogLookup;
import com.cinx.commerce.catalog.application.query.PlanVersionRef;
import com.cinx.commerce.subscription.domain.CommerceSubscription;
import com.cinx.commerce.subscription.domain.CommerceSubscriptionRepository;
import com.cinx.commerce.subscription.domain.CurrentSubscriptionPointer;
import com.cinx.commerce.subscription.domain.CurrentSubscriptionPointerRepository;
import com.cinx.commerce.subscription.domain.SubscriptionSubject;
import com.cinx.commerce.subscription.domain.SubscriptionSubjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Instructor (CREATOR slot) entitlements of US-PLAN-08. The acceptance criteria are asserted as written; the three
 * tests are disabled because commerce has no CREATOR slot and ignores the INSTRUCTOR role (defect candidates).
 */
@ExtendWith(MockitoExtension.class)
class InstructorPlanSlotTest {
    static final Instant NOW_INSTANT = Instant.parse("2026-10-07T03:00:00Z");
    static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 7, 3, 0);
    static final PlanVersionRef FREE = new PlanVersionRef("free-v1", "free-plan", "LEARNER_FREE", 1);
    static final PlanVersionRef INSTRUCTOR = new PlanVersionRef("instr-v1", "instr-plan", "INSTRUCTOR_FREE", 1);

    @Mock SubscriptionSubjectRepository subjects;
    @Mock CurrentSubscriptionPointerRepository pointers;
    @Mock CommerceSubscriptionRepository subscriptions;
    @Mock PlanCatalogLookup plans;
    @Mock EntitlementSnapshots snapshots;
    @Mock ObjectProvider<BillingProvider> billingProvider;
    SubscriptionProvisioningService service;

    @BeforeEach
    void setUp() {
        service = new SubscriptionProvisioningService(subjects, pointers, subscriptions, plans, snapshots, billingProvider,
                Clock.fixed(NOW_INSTANT, ZoneOffset.UTC));
        lenient().when(subscriptions.save(any(CommerceSubscription.class))).thenAnswer(invocation -> invocation.getArgument(0));
        lenient().when(plans.findVersion("LEARNER_FREE", 1)).thenReturn(Optional.of(FREE));
        lenient().when(plans.findVersion("INSTRUCTOR_FREE", 1)).thenReturn(Optional.of(INSTRUCTOR));
        lenient().when(subjects.lockOrCreate(any(SubscriptionSubject.class))).thenReturn(subject());
        lenient().when(subjects.findByTypeAndReference("USER", "user-1")).thenReturn(Optional.of(subject()));
    }

    @Disabled("Defect candidate: an active instructor gets no CREATOR slot; applyAuthorization only reads the LEARNER role")
    @Tag("TC-PLAN-08-01")
    @Test
    void anApprovedInstructorGetsOneInstructorFreePlanInTheCreatorSlot() {
        service.applyAuthorization("user-1", "ACTIVE", List.of("LEARNER", "INSTRUCTOR"));

        ArgumentCaptor<CurrentSubscriptionPointer> saved = ArgumentCaptor.forClass(CurrentSubscriptionPointer.class);
        verify(pointers, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        assertThat(saved.getAllValues()).extracting(CurrentSubscriptionPointer::getSubscriptionSlotCode).contains("CREATOR");
    }

    @Disabled("Defect candidate: the snapshot carries only the BASE source; no second plan is ever added")
    @Tag("TC-PLAN-08-02")
    @Test
    void anInstructorWithTwoPlansGetsASnapshotWithBothSources() {
        service.applyAuthorization("user-1", "ACTIVE", List.of("LEARNER", "INSTRUCTOR"));

        ArgumentCaptor<Map<String, Object>> snapshot = ArgumentCaptor.forClass(Map.class);
        verify(snapshots, org.mockito.Mockito.atLeastOnce()).publish(eq("s1"), snapshot.capture());
        List<?> sources = (List<?>) snapshot.getValue().get("sources");
        assertThat(sources).hasSize(2);
    }

    @Disabled("Defect candidate: losing the instructor role leaves the CREATOR subscription ACTIVE; only BASE is handled")
    @Tag("TC-PLAN-08-03")
    @Test
    void losingTheInstructorRoleEndsTheCreatorSlotAndKeepsTheLearnerPlan() {
        CurrentSubscriptionPointer creatorPointer = CurrentSubscriptionPointer.builder().subjectId("s1")
                .subscriptionSlotCode("CREATOR").subscriptionId("creator-sub").activeCommandStartedAt(NOW)
                .optimisticVersion(0L).build();
        CommerceSubscription creator = CommerceSubscription.builder().id("creator-sub").subjectId("s1")
                .planVersionId("instr-v1").origin("INTERNAL_FREE").billingStatus("ACTIVE").accessStatus("ACTIVE")
                .currentPeriodStart(NOW).currentPeriodEnd(NOW.plusMonths(1)).cancelAtPeriodEnd(false)
                .aggregateVersion(1L).optimisticVersion(0L).createdAt(NOW).updatedAt(NOW).build();
        lenient().when(pointers.lock("s1", "CREATOR")).thenReturn(Optional.of(creatorPointer));
        lenient().when(subscriptions.findById("creator-sub")).thenReturn(Optional.of(creator));

        service.applyAuthorization("user-1", "ACTIVE", List.of("LEARNER"));

        assertThat(creator.getAccessStatus()).isEqualTo("ENDED");
    }

    private static SubscriptionSubject subject() {
        return SubscriptionSubject.builder().id("s1").subjectType("USER").subjectReference("user-1").createdAt(NOW).build();
    }
}
