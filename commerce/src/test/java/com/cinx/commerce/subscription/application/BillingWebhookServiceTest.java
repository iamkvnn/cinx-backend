package com.cinx.commerce.subscription.application;

import com.cinx.commerce.catalog.application.PlanCatalogLookup;
import com.cinx.commerce.catalog.application.query.PlanFeatureGrant;
import com.cinx.commerce.catalog.application.query.ProviderOffer;
import com.cinx.commerce.subscription.domain.BillingWebhookInbox;
import com.cinx.commerce.subscription.domain.BillingWebhookInboxRepository;
import com.cinx.commerce.subscription.domain.CommerceSubscription;
import com.cinx.commerce.subscription.domain.CommerceSubscriptionRepository;
import com.cinx.commerce.subscription.domain.CurrentSubscriptionPointer;
import com.cinx.commerce.subscription.domain.CurrentSubscriptionPointerRepository;
import com.cinx.commerce.subscription.domain.SubscriptionCommand;
import com.cinx.commerce.subscription.domain.SubscriptionCommandRepository;
import com.cinx.commerce.subscription.domain.SubscriptionSubject;
import com.cinx.commerce.subscription.domain.SubscriptionSubjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class BillingWebhookServiceTest {
    static final Instant NOW_INSTANT = Instant.parse("2026-10-07T03:00:00Z");
    static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 7, 3, 0);
    static final byte[] BODY = "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8);

    @Mock BillingWebhookInboxRepository inbox;
    @Mock SubscriptionCommandRepository commands;
    @Mock CurrentSubscriptionPointerRepository pointers;
    @Mock CommerceSubscriptionRepository subscriptions;
    @Mock SubscriptionSubjectRepository subjects;
    @Mock AuthEligibility eligibility;
    @Mock EntitlementSnapshots snapshots;
    @Mock PlanCatalogLookup plans;
    @Mock SubscriptionProvisioningService provisioning;
    BillingWebhookService service;

    @BeforeEach
    void setUp() {
        service = new BillingWebhookService(inbox, commands, pointers, subscriptions, subjects, eligibility, snapshots, plans, provisioning, Clock.fixed(NOW_INSTANT, ZoneOffset.UTC));
    }

    @Test
    void aRepeatedEventIsIgnoredWithoutRecordingAnything() {
        when(inbox.exists("STRIPE", "default", "evt-1")).thenReturn(true);

        service.accept("stripe", "default", BODY, event("evt-1", 5, "customer.subscription.updated", "active"));

        verify(inbox, never()).insertIfAbsent(any());
        verify(subscriptions, never()).save(any());
    }

    @Test
    void anEventAnotherRequestJustRecordedIsIgnored() {
        when(inbox.exists("STRIPE", "default", "evt-1")).thenReturn(false);
        when(inbox.insertIfAbsent(any())).thenReturn(false);

        service.accept("stripe", "default", BODY, event("evt-1", 5, "customer.subscription.updated", "active"));

        verify(subscriptions, never()).findByProviderRef(any(), any(), any());
        verify(inbox, never()).save(any());
    }

    @Test
    void anEventForASubscriptionWeDoNotKnowIsRecordedAsProcessed() {
        givenNewEvent();
        when(subscriptions.findByProviderRef("STRIPE", "default", "sub_ref")).thenReturn(Optional.empty());

        service.accept("stripe", "default", BODY, event("evt-1", 5, "customer.subscription.updated", "active"));

        BillingWebhookInbox saved = savedInbox();
        assertThat(saved.getProcessingStatus()).isEqualTo("PROCESSED");
        assertThat(saved.getProcessedAt()).isEqualTo(NOW);
        // SHA-256 of "{}", from `printf '{}' | shasum -a 256`
        assertThat(saved.getPayloadHash()).isEqualTo("44136fa355b3678a1146ad16f7e8649e94fb4fc21fe77e8310c060f61caaff8a");
        verify(subscriptions, never()).save(any());
    }

    @Test
    void anEventOlderThanWhatWeAlreadyHaveChangesNothing() {
        givenNewEvent();
        CommerceSubscription current = subscription("ACTIVE", "ACTIVE", 5);
        when(subscriptions.findByProviderRef("STRIPE", "default", "sub_ref")).thenReturn(Optional.of(current));

        service.accept("stripe", "default", BODY, event("evt-1", 5, "customer.subscription.updated", "past_due"));

        assertThat(current.getBillingStatus()).isEqualTo("ACTIVE");
        verify(subscriptions, never()).save(any());
        verify(snapshots, never()).publish(any(), any());
    }

    @Test
    void aTransitionTheLifecycleForbidsIsRecordedAsInvalidAndNotApplied() {
        givenNewEvent();
        CommerceSubscription ended = subscription("ENDED", "ENDED", 1);
        when(subscriptions.findByProviderRef("STRIPE", "default", "sub_ref")).thenReturn(Optional.of(ended));

        service.accept("stripe", "default", BODY, event("evt-1", 2, "customer.subscription.updated", "active"));

        BillingWebhookInbox saved = savedInbox();
        assertThat(saved.getProcessingStatus()).isEqualTo("INVALID_TRANSITION");
        assertThat(saved.getFailureCode()).isEqualTo("SUBSCRIPTION_TRANSITION_INVALID");
        assertThat(ended.getBillingStatus()).isEqualTo("ENDED");
        verify(snapshots, never()).publish(any(), any());
    }

    @Test
    void aLegalEventUpdatesTheSubscriptionAndAnnouncesTheNewEntitlements() {
        givenNewEvent();
        CommerceSubscription current = subscription("PENDING", "PENDING", 1);
        when(subscriptions.findByProviderRef("STRIPE", "default", "sub_ref")).thenReturn(Optional.of(current));
        when(subjects.findById("s1")).thenReturn(Optional.of(SubscriptionSubject.builder().id("s1").subjectReference("user-1").build()));
        when(eligibility.isActive("user-1")).thenReturn(true);
        when(plans.grantsOf("pv1")).thenReturn(List.of(new PlanFeatureGrant("a.on", "BOOLEAN", true, null, null, null, null)));

        service.accept("stripe", "default", BODY, event("evt-1", 4, "customer.subscription.updated", "active"));

        assertThat(current.getBillingStatus()).isEqualTo("ACTIVE");
        assertThat(current.getAccessStatus()).isEqualTo("ACTIVE");
        assertThat(current.getProviderObjectVersion()).isEqualTo(4L);
        assertThat(current.getAggregateVersion()).isEqualTo(3L);
        verify(subscriptions).save(current);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> snapshot = ArgumentCaptor.forClass(Map.class);
        verify(snapshots).publish(eq("s1"), snapshot.capture());
        assertThat(snapshot.getValue()).containsEntry("userId", "user-1").containsEntry("accessStatus", "ACTIVE");
        assertThat(savedInbox().getProcessingStatus()).isEqualTo("PROCESSED");
    }

    @Test
    void aPaidEventNeverGivesAccessToAnAccountTheAuthServiceDoesNotSayIsActive() {
        givenNewEvent();
        CommerceSubscription current = subscription("PENDING", "PENDING", 1);
        when(subscriptions.findByProviderRef("STRIPE", "default", "sub_ref")).thenReturn(Optional.of(current));
        when(subjects.findById("s1")).thenReturn(Optional.of(SubscriptionSubject.builder().id("s1").subjectReference("user-1").build()));
        when(eligibility.isActive("user-1")).thenReturn(false);

        service.accept("stripe", "default", BODY, event("evt-1", 4, "customer.subscription.updated", "active"));

        // the provider's status is kept for reconciliation, the local access fails closed
        assertThat(current.getBillingStatus()).isEqualTo("ACTIVE");
        assertThat(current.getAccessStatus()).isEqualTo("INELIGIBLE");
    }

    @Test
    void aFailedPaymentMovesTheSubscriptionToPastDueAndRevokesAccess() {
        givenNewEvent();
        CommerceSubscription current = subscription("ACTIVE", "ACTIVE", 1);
        when(subscriptions.findByProviderRef("STRIPE", "default", "sub_ref")).thenReturn(Optional.of(current));
        when(subjects.findById("s1")).thenReturn(Optional.of(SubscriptionSubject.builder().id("s1").subjectReference("user-1").build()));
        when(eligibility.isActive("user-1")).thenReturn(true);

        service.accept("stripe", "default", BODY, event("evt-1", 2, "invoice.payment_failed", "ignored"));

        assertThat(current.getBillingStatus()).isEqualTo("PAST_DUE");
        assertThat(current.getAccessStatus()).isEqualTo("INELIGIBLE");
    }

    private void givenNewEvent() {
        when(inbox.exists("STRIPE", "default", "evt-1")).thenReturn(false);
        when(inbox.insertIfAbsent(any())).thenReturn(true);
    }

    @Test
    void theFirstPaymentOfACheckoutMovesTheBaseSlotFromTheFreePlanToThePlanBought() {
        givenFreshEvent();
        CommerceSubscription free = freePlan();
        CurrentSubscriptionPointer pointer = pointerOn("free-1");
        SubscriptionCommand command = checkoutCommand();
        when(commands.findById("cmd-1")).thenReturn(Optional.of(command));
        when(plans.offerForProviderPrice("price_x")).thenReturn(Optional.of(new ProviderOffer("o2", "pv-paid", "price-1")));
        when(subjects.findById("s1")).thenReturn(Optional.of(subject()));
        when(pointers.lock("s1", "BASE")).thenReturn(Optional.of(pointer));
        when(subscriptions.findById("free-1")).thenReturn(Optional.of(free));
        when(eligibility.isActive("user-1")).thenReturn(true);
        when(subscriptions.save(any())).thenAnswer(call -> call.getArgument(0));

        service.accept("stripe", "default", BODY, activation("active"));

        ArgumentCaptor<CommerceSubscription> saved = ArgumentCaptor.forClass(CommerceSubscription.class);
        verify(subscriptions, atLeastOnce()).save(saved.capture());
        CommerceSubscription paid = saved.getAllValues().stream().filter(value -> "sub_new".equals(value.getProviderSubscriptionRef())).findFirst().orElseThrow();
        assertThat(paid.getPlanVersionId()).isEqualTo("pv-paid");
        assertThat(paid.getPriceId()).isEqualTo("price-1");
        assertThat(paid.getOrigin()).isEqualTo("PROVIDER");
        assertThat(paid.getProviderCustomerRef()).isEqualTo("cus_1");
        assertThat(paid.getBillingStatus()).isEqualTo("ACTIVE");
        assertThat(paid.getAccessStatus()).isEqualTo("ACTIVE");
        assertThat(paid.getCurrentPeriodEnd()).isEqualTo(LocalDateTime.of(2026, 11, 7, 3, 0));
        assertThat(free.getBillingStatus()).isEqualTo("ENDED");
        assertThat(free.getEndedAt()).isEqualTo(NOW);
        assertThat(pointer.getSubscriptionId()).isEqualTo(paid.getId());
        verify(pointers).save(pointer);
        assertThat(command.getStatus()).isEqualTo("COMPLETED");
        verify(snapshots).publish(eq("s1"), any());
        assertThat(savedInbox().getProcessingStatus()).isEqualTo("PROCESSED");
    }

    @Test
    void aSubscriptionThatIsNotPaidYetIsNotActivated() {
        givenFreshEvent();

        service.accept("stripe", "default", BODY, activation("incomplete"));

        verify(commands, never()).findById(any());
        verify(pointers, never()).save(any());
        assertThat(savedInbox().getProcessingStatus()).isEqualTo("PROCESSED");
    }

    @Test
    void aCheckoutWeDoNotKnowIsRecordedAsUnmatchedAndChangesNothing() {
        givenFreshEvent();
        when(commands.findById("cmd-1")).thenReturn(Optional.empty());

        service.accept("stripe", "default", BODY, activation("active"));

        verify(pointers, never()).save(any());
        verify(snapshots, never()).publish(any(), any());
        assertThat(savedInbox().getProcessingStatus()).isEqualTo("UNMATCHED");
        assertThat(savedInbox().getFailureCode()).isEqualTo("ACTIVATION_UNMATCHED");
    }

    @Test
    void aSlotThatAlreadyHoldsAPaidSubscriptionIsLeftAloneAndFlagged() {
        givenFreshEvent();
        CommerceSubscription paidAlready = freePlan();
        paidAlready.setProviderSubscriptionRef("sub_other");
        when(commands.findById("cmd-1")).thenReturn(Optional.of(checkoutCommand()));
        when(plans.offerForProviderPrice("price_x")).thenReturn(Optional.of(new ProviderOffer("o2", "pv-paid", "price-1")));
        when(subjects.findById("s1")).thenReturn(Optional.of(subject()));
        when(pointers.lock("s1", "BASE")).thenReturn(Optional.of(pointerOn("free-1")));
        when(subscriptions.findById("free-1")).thenReturn(Optional.of(paidAlready));

        service.accept("stripe", "default", BODY, activation("active"));

        verify(pointers, never()).save(any());
        verify(snapshots, never()).publish(any(), any());
        assertThat(savedInbox().getFailureCode()).isEqualTo("ACTIVATION_SLOT_TAKEN");
    }

    @Test
    void aSubscriptionThatNowChargesAnotherPriceMovesToThatPlanAndTakesTheNewPeriod() {
        givenFreshEvent();
        CommerceSubscription current = subscription("ACTIVE", "ACTIVE", 5);
        when(subscriptions.findByProviderRef("STRIPE", "default", "sub_ref")).thenReturn(Optional.of(current));
        when(eligibility.isActive(any())).thenReturn(true);
        when(subjects.findById("s1")).thenReturn(Optional.of(subject()));
        when(plans.offerForProviderPrice("price_max")).thenReturn(Optional.of(new ProviderOffer("o-max", "pv-max", "price-max-id")));

        service.accept("stripe", "default", BODY, new BillingProvider.NormalizedWebhook("evt-9", "sub_ref", 6, "customer.subscription.updated",
                "active", NOW_INSTANT, "cmd-1", "cus_1", "price_max", Instant.parse("2026-12-17T10:00:00Z"), Instant.parse("2027-01-17T10:00:00Z"), true));

        assertThat(current.getPlanVersionId()).isEqualTo("pv-max");
        assertThat(current.getPriceId()).isEqualTo("price-max-id");
        assertThat(current.getCurrentPeriodEnd()).isEqualTo(LocalDateTime.of(2027, 1, 17, 10, 0));
        assertThat(current.isCancelAtPeriodEnd()).isTrue();
        verify(snapshots).publish(eq("s1"), any());
    }

    @Test
    void whenThePlanSwitchesTheChangeThatWasWaitingIsCompleted() {
        givenFreshEvent();
        CommerceSubscription current = subscription("ACTIVE", "ACTIVE", 5);
        when(subscriptions.findByProviderRef("STRIPE", "default", "sub_ref")).thenReturn(Optional.of(current));
        when(eligibility.isActive(any())).thenReturn(true);
        when(subjects.findById("s1")).thenReturn(Optional.of(subject()));
        when(plans.offerForProviderPrice("price_plus")).thenReturn(Optional.of(new ProviderOffer("o-plus", "pv-plus", "price-plus-id")));
        SubscriptionCommand waiting = SubscriptionCommand.builder().commandId("cmd-w").commandType("CHANGE").status("PROVIDER_PENDING")
                .targetOfferId("o-plus").effectiveAt(LocalDateTime.of(2027, 1, 17, 10, 0)).build();
        when(commands.findPendingChanges("s1")).thenReturn(List.of(waiting));

        service.accept("stripe", "default", BODY, new BillingProvider.NormalizedWebhook("evt-9", "sub_ref", 6, "customer.subscription.updated",
                "active", NOW_INSTANT, null, "cus_1", "price_plus", null, null, false));

        assertThat(waiting.getStatus()).isEqualTo("COMPLETED");
        verify(commands).save(waiting);
    }

    @Test
    void aSubscriptionOnTheSamePriceKeepsItsPlan() {
        givenFreshEvent();
        CommerceSubscription current = subscription("ACTIVE", "ACTIVE", 5);
        when(subscriptions.findByProviderRef("STRIPE", "default", "sub_ref")).thenReturn(Optional.of(current));
        when(eligibility.isActive(any())).thenReturn(true);
        when(subjects.findById("s1")).thenReturn(Optional.of(subject()));
        when(plans.offerForProviderPrice("price_same")).thenReturn(Optional.of(new ProviderOffer("o1", "pv1", "price-1")));

        service.accept("stripe", "default", BODY, new BillingProvider.NormalizedWebhook("evt-9", "sub_ref", 6, "customer.subscription.updated",
                "active", NOW_INSTANT, null, "cus_1", "price_same", null, null, false));

        assertThat(current.getPlanVersionId()).isEqualTo("pv1");
        assertThat(current.isCancelAtPeriodEnd()).isFalse();
    }

    @Test
    void aSubscriptionThatIsDeletedSendsTheAccountBackToTheFreePlan() {
        givenFreshEvent();
        CommerceSubscription current = subscription("ACTIVE", "ACTIVE", 5);
        when(subscriptions.findByProviderRef("STRIPE", "default", "sub_ref")).thenReturn(Optional.of(current));
        when(eligibility.isActive(any())).thenReturn(true);
        when(subjects.findById("s1")).thenReturn(Optional.of(subject()));

        service.accept("stripe", "default", BODY, event("evt-9", 6, "customer.subscription.deleted", "canceled"));

        verify(provisioning).restoreFreeSubscription("user-1", "PAID_PLAN_ENDED");
    }

    private void givenFreshEvent() {
        when(inbox.exists("STRIPE", "default", "evt-9")).thenReturn(false);
        when(inbox.insertIfAbsent(any())).thenReturn(true);
    }

    private static BillingProvider.NormalizedWebhook activation(String status) {
        return new BillingProvider.NormalizedWebhook("evt-9", "sub_new", 100, "customer.subscription.created", status, NOW_INSTANT,
                "cmd-1", "cus_1", "price_x", Instant.parse("2026-10-07T03:00:00Z"), Instant.parse("2026-11-07T03:00:00Z"), false);
    }

    private static SubscriptionCommand checkoutCommand() {
        return SubscriptionCommand.builder().commandId("cmd-1").subjectId("s1").subscriptionSlotCode("BASE")
                .commandType("CREATE_CHECKOUT").status("PROVIDER_PENDING").build();
    }

    private static CurrentSubscriptionPointer pointerOn(String subscriptionId) {
        return CurrentSubscriptionPointer.builder().subjectId("s1").subscriptionSlotCode("BASE").subscriptionId(subscriptionId).build();
    }

    private static SubscriptionSubject subject() {
        return SubscriptionSubject.builder().id("s1").subjectType("USER").subjectReference("user-1").createdAt(NOW).build();
    }

    private static CommerceSubscription freePlan() {
        return CommerceSubscription.builder().id("free-1").subjectId("s1").planVersionId("pv-free").origin("INTERNAL_FREE")
                .billingStatus("ACTIVE").accessStatus("ACTIVE").aggregateVersion(1L).currentPeriodStart(NOW.minusDays(3)).currentPeriodEnd(NOW.plusDays(20)).build();
    }

    private BillingWebhookInbox savedInbox() {
        ArgumentCaptor<BillingWebhookInbox> saved = ArgumentCaptor.forClass(BillingWebhookInbox.class);
        verify(inbox, atLeastOnce()).save(saved.capture());
        return saved.getValue();
    }

    private static BillingProvider.NormalizedWebhook event(String id, long version, String type, String status) {
        return new BillingProvider.NormalizedWebhook(id, "sub_ref", version, type, status, NOW_INSTANT);
    }

    private static CommerceSubscription subscription(String billingStatus, String accessStatus, long providerVersion) {
        return CommerceSubscription.builder().id("sub-1").subjectId("s1").planVersionId("pv1").billingStatus(billingStatus)
                .accessStatus(accessStatus).providerObjectVersion(providerVersion).aggregateVersion(2L)
                .currentPeriodStart(NOW.minusDays(1)).currentPeriodEnd(NOW.plusDays(29)).build();
    }
}
