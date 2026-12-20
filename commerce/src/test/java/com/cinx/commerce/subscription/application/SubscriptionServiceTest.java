package com.cinx.commerce.subscription.application;

import com.cinx.commerce.catalog.application.PlanCatalogLookup;
import com.cinx.commerce.catalog.application.query.PlanFeatureGrant;
import com.cinx.commerce.catalog.application.query.PriceTerms;
import com.cinx.commerce.catalog.application.query.SaleableOffer;
import com.cinx.commerce.subscription.application.command.AdjustSubscriptionCommand;
import com.cinx.commerce.subscription.application.query.CheckoutSessionView;
import com.cinx.commerce.subscription.application.query.SubscriptionView;
import com.cinx.commerce.subscription.domain.CommerceSubscription;
import com.cinx.commerce.subscription.domain.CommerceSubscriptionRepository;
import com.cinx.commerce.subscription.domain.CurrentSubscriptionPointer;
import com.cinx.commerce.subscription.domain.CurrentSubscriptionPointerRepository;
import com.cinx.commerce.subscription.domain.SubscriptionAdjustment;
import com.cinx.commerce.subscription.domain.SubscriptionAdjustmentRepository;
import com.cinx.commerce.subscription.domain.SubscriptionCommand;
import com.cinx.commerce.subscription.domain.SubscriptionCommandRepository;
import com.cinx.commerce.subscription.domain.SubscriptionSubject;
import com.cinx.commerce.subscription.domain.SubscriptionSubjectRepository;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SubscriptionServiceTest {
    static final Instant NOW_INSTANT = Instant.parse("2026-10-07T03:00:00Z");
    static final LocalDateTime NOW = LocalDateTime.of(2026, 10, 7, 3, 0);

    @Mock SubscriptionSubjectRepository subjects;
    @Mock CurrentSubscriptionPointerRepository pointers;
    @Mock SubscriptionCommandRepository commands;
    @Mock CommerceSubscriptionRepository subscriptions;
    @Mock PlanCatalogLookup plans;
    @Mock ObjectProvider<BillingProvider> billingProvider;
    @Mock BillingProvider provider;
    @Mock SubscriptionAdjustmentRepository adjustments;
    SubscriptionService service;

    @BeforeEach
    void setUp() {
        service = new SubscriptionService(subjects, pointers, commands, subscriptions, plans, billingProvider,
                Clock.fixed(NOW_INSTANT, ZoneOffset.UTC), adjustments, new ObjectMapper(),
                org.springframework.transaction.support.TransactionOperations.withoutTransaction());
        lenient().when(billingProvider.getIfAvailable()).thenReturn(provider);
        lenient().when(subjects.findOrCreate(any(SubscriptionSubject.class))).thenReturn(subject());
    }

    // ---- read

    @Test
    void aUserWithoutASubjectHasNoSubscription() {
        when(subjects.findByTypeAndReference("USER", "user-1")).thenReturn(Optional.empty());

        assertThat(service.read("user-1")).isNull();
    }

    @Test
    void theCurrentSubscriptionIsTheOneThePointerNamesWithItsPlansCode() {
        when(subjects.findByTypeAndReference("USER", "user-1")).thenReturn(Optional.of(subject()));
        when(pointers.find("s1", "BASE")).thenReturn(Optional.of(CurrentSubscriptionPointer.builder().subjectId("s1").subscriptionSlotCode("BASE").subscriptionId("sub-1").build()));
        when(subscriptions.findById("sub-1")).thenReturn(Optional.of(subscription("ACTIVE", "ACTIVE")));
        when(plans.planCodeOfVersion("pv1")).thenReturn(Optional.of("LEARNER_PLUS"));

        SubscriptionView view = service.read("user-1");

        assertThat(view.subscriptionId()).isEqualTo("sub-1");
        assertThat(view.planCode()).isEqualTo("LEARNER_PLUS");
        assertThat(view.billingStatus()).isEqualTo("ACTIVE");
        assertThat(view.entitlementVersion()).isEqualTo(3L);
    }

    @Test
    void withoutAPointerTheNewestSubscriptionOfTheSubjectIsUsedAndAnUnknownPlanFallsBackToTheVersionId() {
        when(subjects.findByTypeAndReference("USER", "user-1")).thenReturn(Optional.of(subject()));
        when(pointers.find("s1", "BASE")).thenReturn(Optional.empty());
        when(subscriptions.findAllBySubjectId("s1")).thenReturn(List.of(subscription("ACTIVE", "ACTIVE")));
        when(plans.planCodeOfVersion("pv1")).thenReturn(Optional.empty());

        assertThat(service.read("user-1").planCode()).isEqualTo("pv1");
    }

    // ---- checkout

    @Test
    void aFreeOfferCompletesTheCommandWithoutTouchingTheProvider() {
        givenOffer("o1", null);
        givenNewCommand();

        CheckoutSessionView view = service.createCheckout("user-1", "key-1", "o1", "/plans");

        assertThat(view.status()).isEqualTo("COMPLETED");
        assertThat(view.checkoutUrl()).isNull();
        verify(commands).save(any(SubscriptionCommand.class));
        verify(provider, never()).createSubscriptionCheckout(any());
    }

    @Test
    void aPaidOfferStartsAProviderCheckoutAndKeepsItsUrlOnTheCommand() {
        ReflectionTestUtils.setField(service, "billingEnabled", true);
        givenOffer("o1", "price-1");
        AtomicReference<SubscriptionCommand> created = givenNewCommand();
        Instant expires = NOW_INSTANT.plusSeconds(1800);
        when(provider.createSubscriptionCheckout(any())).thenReturn(
                new BillingProvider.CheckoutSession("sess-1", "https://pay.example/session", expires));
        when(provider.providerName()).thenReturn("STRIPE");
        when(provider.createCustomer("user-1", null, "cinx_customer_s1")).thenReturn("cus_1");
        when(subjects.findById("s1")).thenReturn(Optional.of(subject()));

        CheckoutSessionView view = service.createCheckout("user-1", "key-1", "o1", "/plans");

        ArgumentCaptor<BillingProvider.CheckoutCommand> sent = ArgumentCaptor.forClass(BillingProvider.CheckoutCommand.class);
        verify(provider).createSubscriptionCheckout(sent.capture());
        assertThat(sent.getValue().providerPriceReference()).isEqualTo("stripe_price-1");
        assertThat(sent.getValue().customerReference()).isEqualTo("cus_1");
        ArgumentCaptor<SubscriptionSubject> stored = ArgumentCaptor.forClass(SubscriptionSubject.class);
        verify(subjects).save(stored.capture());
        assertThat(stored.getValue().getProviderCustomerRef()).isEqualTo("cus_1");
        assertThat(stored.getValue().getProviderCustomerProvider()).isEqualTo("STRIPE");
        assertThat(sent.getValue().commandId()).isEqualTo(created.get().getCommandId());
        assertThat(view.checkoutUrl()).isEqualTo("https://pay.example/session");
        assertThat(view.expiresAt()).isEqualTo(expires);
        assertThat(view.status()).isEqualTo("PROVIDER_PENDING");
        assertThat(created.get().getResponseReference()).isEqualTo("https://pay.example/session");
    }

    @Tag("TC-PLAN-08-05")
    @Test
    void customerForGivesTheCustomerStoredForTheAccount() {
        ReflectionTestUtils.setField(service, "billingEnabled", true);
        SubscriptionSubject known = subject();
        known.setProviderCustomerProvider("STRIPE");
        known.setProviderCustomerRef("cus_old");
        when(subjects.findById("s1")).thenReturn(Optional.of(known));
        when(provider.providerName()).thenReturn("STRIPE");

        assertThat(service.customerFor("user-1", "u@example.com")).contains("cus_old");
    }

    @Test
    void customerForIsEmptyWhileBillingIsOff() {
        assertThat(service.customerFor("user-1", "u@example.com")).isEmpty();

        verify(provider, never()).createCustomer(any(), any(), any());
    }

    @Test
    void customerForIsEmptyWithoutABillingProvider() {
        ReflectionTestUtils.setField(service, "billingEnabled", true);
        when(billingProvider.getIfAvailable()).thenReturn(null);

        assertThat(service.customerFor("user-1", "u@example.com")).isEmpty();
    }

    @Test
    void aSubjectWithACustomerAtTheProviderKeepsItForTheNextPurchase() {
        ReflectionTestUtils.setField(service, "billingEnabled", true);
        givenOffer("o1", "price-1");
        givenNewCommand();
        SubscriptionSubject known = subject();
        known.setProviderCustomerProvider("STRIPE");
        known.setProviderCustomerRef("cus_old");
        when(subjects.findById("s1")).thenReturn(Optional.of(known));
        when(provider.providerName()).thenReturn("STRIPE");
        when(provider.createSubscriptionCheckout(any())).thenReturn(
                new BillingProvider.CheckoutSession("sess-2", "https://pay.example/second", NOW_INSTANT.plusSeconds(1800)));

        service.createCheckout("user-1", "key-1", "o1", "/plans");

        ArgumentCaptor<BillingProvider.CheckoutCommand> sent = ArgumentCaptor.forClass(BillingProvider.CheckoutCommand.class);
        verify(provider).createSubscriptionCheckout(sent.capture());
        assertThat(sent.getValue().customerReference()).isEqualTo("cus_old");
        verify(provider, never()).createCustomer(any(), any(), any());
        verify(provider, never()).updateCustomerEmail(any(), any());
        verify(subjects, never()).save(any());
    }

    @Test
    void theAccountEmailGoesToANewCustomer() {
        ReflectionTestUtils.setField(service, "billingEnabled", true);
        givenOffer("o1", "price-1");
        givenNewCommand();
        when(subjects.findById("s1")).thenReturn(Optional.of(subject()));
        when(provider.providerName()).thenReturn("STRIPE");
        when(provider.createCustomer("user-1", "u@example.com", "cinx_customer_s1")).thenReturn("cus_new");
        when(provider.createSubscriptionCheckout(any())).thenReturn(
                new BillingProvider.CheckoutSession("sess-3", "https://pay.example/third", NOW_INSTANT.plusSeconds(1800)));

        service.createCheckout("user-1", "key-1", "o1", "/plans", "u@example.com");

        ArgumentCaptor<BillingProvider.CheckoutCommand> sent = ArgumentCaptor.forClass(BillingProvider.CheckoutCommand.class);
        verify(provider).createSubscriptionCheckout(sent.capture());
        assertThat(sent.getValue().customerReference()).isEqualTo("cus_new");
    }

    @Test
    void anExistingCustomerGetsTheAccountEmailAndAFailedUpdateDoesNotStopThePurchase() {
        ReflectionTestUtils.setField(service, "billingEnabled", true);
        givenOffer("o1", "price-1");
        givenNewCommand();
        SubscriptionSubject known = subject();
        known.setProviderCustomerProvider("STRIPE");
        known.setProviderCustomerRef("cus_old");
        when(subjects.findById("s1")).thenReturn(Optional.of(known));
        when(provider.providerName()).thenReturn("STRIPE");
        org.mockito.Mockito.doThrow(new IllegalStateException("stripe down")).when(provider).updateCustomerEmail("cus_old", "u@example.com");
        when(provider.createSubscriptionCheckout(any())).thenReturn(
                new BillingProvider.CheckoutSession("sess-4", "https://pay.example/fourth", NOW_INSTANT.plusSeconds(1800)));

        CheckoutSessionView view = service.createCheckout("user-1", "key-1", "o1", "/plans", "u@example.com");

        verify(provider).updateCustomerEmail("cus_old", "u@example.com");
        assertThat(view.checkoutUrl()).isEqualTo("https://pay.example/fourth");
    }

    @Test
    void aPaidOfferIsRefusedWhileBillingIsSwitchedOff() {
        givenOffer("o1", "price-1");
        givenNewCommand();

        assertThatThrownBy(() -> service.createCheckout("user-1", "key-1", "o1", "/plans"))
                .isInstanceOf(ForbiddenException.class).hasMessageContaining("billing is disabled");
        verify(provider, never()).createSubscriptionCheckout(any());
    }

    @Test
    void aRepeatedRequestReturnsTheStoredCheckoutAndDoesNotCreateAnother() {
        ReflectionTestUtils.setField(service, "billingEnabled", true);
        givenOffer("o1", "price-1");
        String fingerprint = IdempotencyFingerprint.sha256("user-1", "CREATE_CHECKOUT", "offer=o1&returnPath=/plans");
        SubscriptionCommand stored = SubscriptionCommand.builder().commandId("cmd-1").subjectId("s1").idempotencyKey("key-1")
                .requestFingerprint(fingerprint).status("PROVIDER_PENDING").responseReference("https://pay.example/stored").build();
        when(commands.findBySubjectIdAndIdempotencyKey("s1", "key-1")).thenReturn(Optional.of(stored));

        CheckoutSessionView view = service.createCheckout("user-1", "key-1", "o1", "/plans");

        assertThat(view.checkoutUrl()).isEqualTo("https://pay.example/stored");
        assertThat(view.commandId()).isEqualTo("cmd-1");
        verify(provider, never()).createSubscriptionCheckout(any());
        verify(commands, never()).insertIfAbsent(any());
    }

    @Test
    void theSameKeyForAnotherRequestIsRefused() {
        givenOffer("o1", "price-1");
        SubscriptionCommand stored = SubscriptionCommand.builder().commandId("cmd-1").subjectId("s1").idempotencyKey("key-1")
                .requestFingerprint("another-request").status("PENDING").build();
        when(commands.findBySubjectIdAndIdempotencyKey("s1", "key-1")).thenReturn(Optional.of(stored));

        assertThatThrownBy(() -> service.createCheckout("user-1", "key-1", "o1", "/plans"))
                .isInstanceOf(ConflictException.class).hasMessageContaining("Idempotency-Key");
    }

    @Test
    void whenTwoRequestsRaceTheLoserGetsTheWinnersCommand() {
        givenOffer("o1", null);
        String fingerprint = IdempotencyFingerprint.sha256("user-1", "CREATE_CHECKOUT", "offer=o1&returnPath=/plans");
        SubscriptionCommand winner = SubscriptionCommand.builder().commandId("cmd-win").subjectId("s1").idempotencyKey("key-1")
                .requestFingerprint(fingerprint).status("COMPLETED").responseReference("done").build();
        when(commands.findBySubjectIdAndIdempotencyKey("s1", "key-1")).thenReturn(Optional.empty(), Optional.of(winner));
        when(commands.insertIfAbsent(any())).thenReturn(Optional.empty());

        CheckoutSessionView view = service.createCheckout("user-1", "key-1", "o1", "/plans");

        assertThat(view.commandId()).isEqualTo("cmd-win");
    }

    @Test
    void theReturnPathMustStayOnTheSiteAndTheKeyIsRequired() {
        givenOffer("o1", null);

        for (String path : new String[]{null, "https://evil.example", "//evil.example", "/a\\b", "/a\nb"}) {
            assertThatThrownBy(() -> service.createCheckout("user-1", "key-1", "o1", path)).as(String.valueOf(path))
                    .isInstanceOf(ForbiddenException.class).hasMessageContaining("Return path");
        }
        for (String key : new String[]{null, " ", "k".repeat(256)}) {
            assertThatThrownBy(() -> service.createCheckout("user-1", key, "o1", "/plans")).isInstanceOf(BadRequestException.class);
        }
    }

    // ---- slots

    @Test
    void theCreatorSlotIsReadFromItsOwnPointer() {
        when(subjects.findByTypeAndReference("USER", "user-1")).thenReturn(Optional.of(subject()));
        when(pointers.find("s1", "CREATOR")).thenReturn(Optional.of(CurrentSubscriptionPointer.builder()
                .subjectId("s1").subscriptionSlotCode("CREATOR").subscriptionId("sub-c").build()));
        CommerceSubscription creator = subscription("ACTIVE", "ACTIVE");
        creator.setId("sub-c");
        creator.setPlanVersionId("pv-creator");
        when(subscriptions.findById("sub-c")).thenReturn(Optional.of(creator));
        when(plans.planCodeOfVersion("pv-creator")).thenReturn(Optional.of("INSTRUCTOR_PRO"));

        SubscriptionView view = service.read("user-1", "CREATOR");

        assertThat(view.subscriptionId()).isEqualTo("sub-c");
        assertThat(view.planCode()).isEqualTo("INSTRUCTOR_PRO");
    }

    @Test
    void anAccountWithoutACreatorSubscriptionHasNoneAndDoesNotFallBackToTheLearnerOne() {
        when(subjects.findByTypeAndReference("USER", "user-1")).thenReturn(Optional.of(subject()));
        when(pointers.find("s1", "CREATOR")).thenReturn(Optional.empty());

        assertThat(service.read("user-1", "CREATOR")).isNull();
        verify(subscriptions, never()).findAllBySubjectId(anyString());
    }

    @Test
    void anUnknownSlotIsRefused() {
        assertThatThrownBy(() -> service.read("user-1", "OTHER")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.cancel("user-1", "key-1", "OTHER")).isInstanceOf(BadRequestException.class);
    }

    @Test
    void cancellingTheCreatorSlotRecordsTheCommandInThatSlot() {
        when(subjects.findByTypeAndReference("USER", "user-1")).thenReturn(Optional.of(subject()));
        when(pointers.find("s1", "CREATOR")).thenReturn(Optional.of(CurrentSubscriptionPointer.builder()
                .subjectId("s1").subscriptionSlotCode("CREATOR").subscriptionId("sub-c").build()));
        CommerceSubscription creator = subscription("ACTIVE", "ACTIVE");
        creator.setId("sub-c");
        creator.setPlanVersionId("pv-creator");
        when(subscriptions.findById("sub-c")).thenReturn(Optional.of(creator));
        when(plans.planCodeOfVersion("pv-creator")).thenReturn(Optional.of("INSTRUCTOR_PRO"));
        AtomicReference<SubscriptionCommand> created = givenNewCommand();

        service.cancel("user-1", "key-1", "CREATOR");

        assertThat(created.get().getSubscriptionSlotCode()).isEqualTo("CREATOR");
        assertThat(creator.isCancelAtPeriodEnd()).isTrue();
    }

    // ---- cancel, change, resume

    @Test
    void cancellingAskstheProviderForTheEndOfThePeriodAndMarksTheSubscription() {
        ReflectionTestUtils.setField(service, "billingEnabled", true);
        CommerceSubscription current = givenCurrent("ACTIVE", "ACTIVE");
        current.setProviderSubscriptionRef("sub_ref");
        AtomicReference<SubscriptionCommand> created = givenNewCommand();
        Instant periodEnd = Instant.parse("2026-11-01T00:00:00Z");
        when(provider.cancelAtPeriodEnd(anyString(), anyString())).thenReturn(
                new BillingProvider.ProviderSubscription("sub_ref", "active", NOW_INSTANT, periodEnd, true, 7L));

        service.cancel("user-1", "key-1");

        assertThat(current.isCancelAtPeriodEnd()).isTrue();
        assertThat(current.getCurrentPeriodEnd()).isEqualTo(LocalDateTime.of(2026, 11, 1, 0, 0));
        assertThat(current.getProviderObjectVersion()).isEqualTo(7L);
        assertThat(created.get().getStatus()).isEqualTo("COMPLETED");
        verify(subscriptions).save(current);
    }

    @Test
    void aSubscriptionThatIsEndedCannotBeCancelled() {
        givenCurrent("ENDED", "ENDED");

        assertThatThrownBy(() -> service.cancel("user-1", "key-1")).isInstanceOf(ConflictException.class);
        verify(commands, never()).insertIfAbsent(any());
    }

    @Test
    void cancellingWithNoSubscriptionIsAConflict() {
        when(subjects.findByTypeAndReference("USER", "user-1")).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.cancel("user-1", "key-1")).isInstanceOf(ConflictException.class).hasMessageContaining("No current subscription");
    }

    @Test
    void aCancelThatAlreadyCompletedUnderTheSameKeyDoesNothingMore() {
        CommerceSubscription current = givenCurrent("ACTIVE", "ACTIVE");
        String fingerprint = IdempotencyFingerprint.sha256("user-1", "CANCEL", "sub-1");
        when(commands.findBySubjectIdAndIdempotencyKey("s1", "key-1")).thenReturn(Optional.of(SubscriptionCommand.builder()
                .commandId("cmd-1").requestFingerprint(fingerprint).status("COMPLETED").build()));

        service.cancel("user-1", "key-1");

        assertThat(current.isCancelAtPeriodEnd()).isFalse();
        verify(subscriptions, never()).save(any());
    }

    @Test
    void changingAPlanNeedsBillingAndAPaidOffer() {
        givenOffer("o1", "price-1");
        givenCurrent("ACTIVE", "ACTIVE");
        givenNewCommand();

        assertThatThrownBy(() -> service.change("user-1", "key-1", "o1")).isInstanceOf(ForbiddenException.class)
                .hasMessageContaining("require an enabled billing provider");
        verify(provider, never()).changeSubscription(any());
    }

    @Test
    void anUpgradeOnTheSameCycleIsAppliedAtOnce() {
        givenAChange("price-plus", "MONTH", "99000", "price-max", "MONTH", "199000");

        service.change("user-1", "key-1", "o-new");

        verify(provider).changeSubscription(any());
        verify(provider, never()).changeSubscriptionAtPeriodEnd(any());
    }

    @Test
    void aCheaperPlanWaitsForTheEndOfThePeriod() {
        givenAChange("price-max", "MONTH", "199000", "price-plus", "MONTH", "99000");

        service.change("user-1", "key-1", "o-new");

        verify(provider).changeSubscriptionAtPeriodEnd(any());
        verify(provider, never()).changeSubscription(any());
    }

    @Test
    void aChangeThatWaitsRemembersItsTargetAndWhenItApplies() {
        givenAChange("price-max", "MONTH", "199000", "price-plus", "MONTH", "99000");
        SubscriptionCommand older = waitingChange("cmd-old", "o-old");
        when(commands.findPendingChanges("s1")).thenReturn(List.of(older));

        service.change("user-1", "key-1", "o-new");

        ArgumentCaptor<SubscriptionCommand> saved = ArgumentCaptor.forClass(SubscriptionCommand.class);
        verify(commands, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        SubscriptionCommand recorded = saved.getAllValues().stream().filter(c -> "o-new".equals(c.getTargetOfferId())).findFirst().orElseThrow();
        assertThat(recorded.getEffectiveAt()).isEqualTo(NOW.plusDays(1));
        assertThat(recorded.getStatus()).isEqualTo("PROVIDER_PENDING");
        assertThat(older.getStatus()).isEqualTo("CANCELED");
    }

    @Test
    void anUpgradeRecordsNoScheduledChange() {
        givenAChange("price-plus", "MONTH", "99000", "price-max", "MONTH", "199000");

        service.change("user-1", "key-1", "o-new");

        ArgumentCaptor<SubscriptionCommand> saved = ArgumentCaptor.forClass(SubscriptionCommand.class);
        verify(commands, org.mockito.Mockito.atLeastOnce()).save(saved.capture());
        assertThat(saved.getAllValues()).allSatisfy(c -> assertThat(c.getTargetOfferId()).isNull());
    }

    @Test
    void theSubscriptionShowsTheChangeWaitingForThePeriodEnd() {
        givenCurrent("ACTIVE", "ACTIVE");
        when(commands.findPendingChanges("s1")).thenReturn(List.of(waitingChange("cmd-1", "o-plus")));
        when(plans.planCodeOfOffer("o-plus")).thenReturn(Optional.of("LEARNER_PLUS"));

        SubscriptionView view = service.read("user-1");

        assertThat(view.scheduledChange()).isEqualTo(new SubscriptionView.ScheduledChange("LEARNER_PLUS", "o-plus", NOW.plusDays(20)));
    }

    @Test
    void aPendingChangeWithoutATargetIsNotShownAsScheduled() {
        givenCurrent("ACTIVE", "ACTIVE");
        SubscriptionCommand upgrade = waitingChange("cmd-1", null);
        when(commands.findPendingChanges("s1")).thenReturn(List.of(upgrade));

        assertThat(service.read("user-1").scheduledChange()).isNull();
    }

    @Test
    void undoingAScheduledChangeReleasesItAtTheProviderAndCancelsTheWaitingCommand() {
        ReflectionTestUtils.setField(service, "billingEnabled", true);
        givenCurrent("ACTIVE", "ACTIVE").setProviderSubscriptionRef("sub_x");
        AtomicReference<SubscriptionCommand> undo = givenNewCommand();
        SubscriptionCommand waiting = waitingChange("cmd-w", "o-plus");
        when(commands.findPendingChanges("s1")).thenReturn(List.of(waiting));

        service.cancelScheduledChange("user-1", "key-1");

        verify(provider).releaseScheduledChange("sub_x", undo.get().getCommandId());
        assertThat(waiting.getStatus()).isEqualTo("CANCELED");
        assertThat(undo.get().getStatus()).isEqualTo("COMPLETED");
        assertThat(undo.get().getCommandType()).isEqualTo("CANCEL_SCHEDULED_CHANGE");
    }

    @Test
    void undoingWithNothingScheduledIsAConflictAndCallsNoProvider() {
        ReflectionTestUtils.setField(service, "billingEnabled", true);
        givenCurrent("ACTIVE", "ACTIVE").setProviderSubscriptionRef("sub_x");
        givenNewCommand();
        when(commands.findPendingChanges("s1")).thenReturn(List.of());

        assertThatThrownBy(() -> service.cancelScheduledChange("user-1", "key-1"))
                .isInstanceOf(ConflictException.class).hasMessageContaining("No plan change is scheduled");
        verify(provider, never()).releaseScheduledChange(anyString(), anyString());
    }

    @Test
    void undoingNeedsAnIdempotencyKey() {
        assertThatThrownBy(() -> service.cancelScheduledChange("user-1", " ")).isInstanceOf(BadRequestException.class);
    }

    @Test
    void aChangeOfCycleWaitsEvenWhenTheNewPlanCostsMore() {
        givenAChange("price-plus", "MONTH", "99000", "price-max-year", "YEAR", "1990000");

        service.change("user-1", "key-1", "o-new");

        verify(provider).changeSubscriptionAtPeriodEnd(any());
        verify(provider, never()).changeSubscription(any());
    }

    @Test
    void aChangeWhosePriceIsUnknownWaitsForTheEndOfThePeriod() {
        givenAChange("price-plus", "MONTH", "99000", "price-new", "MONTH", "199000");
        when(plans.priceTerms("price-new")).thenReturn(Optional.empty());

        service.change("user-1", "key-1", "o-new");

        verify(provider).changeSubscriptionAtPeriodEnd(any());
    }

    @Test
    void changingToThePlanAndCycleTheSubscriptionAlreadyHasIsRefused() {
        ReflectionTestUtils.setField(service, "billingEnabled", true);
        givenOffer("o-same", "price-plus");
        givenCurrent("ACTIVE", "ACTIVE").setPriceId("price-plus");

        assertThatThrownBy(() -> service.change("user-1", "key-1", "o-same"))
                .isInstanceOf(ConflictException.class).hasMessageContaining("already on this plan");
        verify(commands, never()).insertIfAbsent(any(SubscriptionCommand.class));
        verify(provider, never()).changeSubscription(any());
        verify(provider, never()).changeSubscriptionAtPeriodEnd(any());
    }

    @Test
    void aRetryOfAChangeAlreadyMadeIsNotRefusedAsAChangeToTheSamePlan() {
        ReflectionTestUtils.setField(service, "billingEnabled", true);
        givenOffer("o-new", "price-max");
        givenCurrent("ACTIVE", "ACTIVE").setPriceId("price-max");
        String fingerprint = IdempotencyFingerprint.sha256("user-1", "CHANGE", "current=sub-1&offer=o-new");
        when(commands.findBySubjectIdAndIdempotencyKey("s1", "key-1")).thenReturn(Optional.of(SubscriptionCommand.builder()
                .commandId("cmd-1").requestFingerprint(fingerprint).status("COMPLETED").build()));

        service.change("user-1", "key-1", "o-new");

        verify(provider, never()).changeSubscription(any());
        verify(provider, never()).changeSubscriptionAtPeriodEnd(any());
    }

    @Test
    void aPlanSetToEndIsNotChangedUntilTheUserAgreesToKeepIt() {
        ReflectionTestUtils.setField(service, "billingEnabled", true);
        givenOffer("o-new", "price-max");
        givenCurrent("ACTIVE", "ACTIVE").setCancelAtPeriodEnd(true);

        assertThatThrownBy(() -> service.change("user-1", "key-1", "o-new"))
                .isInstanceOf(ConflictException.class).hasMessageContaining("resume it");
        verify(provider, never()).resume(any(), any());
        verify(provider, never()).changeSubscription(any());
    }

    @Test
    void whenTheUserAgreesAPlanSetToEndIsKeptAndThenChanged() {
        CommerceSubscription current = givenAChange("price-plus", "MONTH", "99000", "price-max", "MONTH", "199000");
        current.setCancelAtPeriodEnd(true);

        service.change("user-1", "key-1", "o-new", true);

        org.mockito.InOrder order = org.mockito.Mockito.inOrder(provider);
        order.verify(provider).resume(eq("sub_x"), any());
        order.verify(provider).changeSubscription(any());
        assertThat(current.isCancelAtPeriodEnd()).isFalse();
    }

    @Test
    void anInstructorPlanIsNotSoldToAnAccountWithoutTheInstructorRole() {
        when(plans.resolveSaleableOffer("o-pro", NOW)).thenReturn(new SaleableOffer("o-pro", "price-pro", "stripe_pro", "VERIFIED_INSTRUCTOR"));

        assertThatThrownBy(() -> service.createCheckout("user-1", "key-1", "o-pro", "/plans"))
                .isInstanceOf(ForbiddenException.class).hasMessageContaining("instructor accounts");
        verify(provider, never()).createSubscriptionCheckout(any());
    }

    @Test
    void anInstructorPlanPassesTheCheckForAnInstructorAccount() {
        org.springframework.security.core.context.SecurityContextHolder.getContext().setAuthentication(
                new org.springframework.security.authentication.TestingAuthenticationToken("user-1", "n/a", "ROLE_INSTRUCTOR"));
        try {
            ReflectionTestUtils.setField(service, "billingEnabled", true);
            when(plans.resolveSaleableOffer("o-pro", NOW)).thenReturn(new SaleableOffer("o-pro", "price-pro", "stripe_pro", "VERIFIED_INSTRUCTOR"));
            givenNewCommand();
            when(subjects.findById("s1")).thenReturn(Optional.of(subject()));
            when(provider.providerName()).thenReturn("STRIPE");
            when(provider.createCustomer(any(), any(), any())).thenReturn("cus_1");
            when(provider.createSubscriptionCheckout(any())).thenReturn(
                    new BillingProvider.CheckoutSession("sess-9", "https://pay.example/pro", NOW_INSTANT.plusSeconds(1800)));

            CheckoutSessionView view = service.createCheckout("user-1", "key-1", "o-pro", "/plans");

            assertThat(view.checkoutUrl()).isEqualTo("https://pay.example/pro");
        } finally {
            org.springframework.security.core.context.SecurityContextHolder.clearContext();
        }
    }

    @Test
    void resumingClearsTheCancellationAndAsksTheProvider() {
        ReflectionTestUtils.setField(service, "billingEnabled", true);
        CommerceSubscription current = givenCurrent("ACTIVE", "ACTIVE");
        current.setCancelAtPeriodEnd(true);
        current.setProviderSubscriptionRef("sub_ref");
        givenNewCommand();
        when(provider.resume(anyString(), anyString())).thenReturn(
                new BillingProvider.ProviderSubscription("sub_ref", "active", NOW_INSTANT, null, false, 9L));

        service.resume("user-1", "key-1");

        assertThat(current.isCancelAtPeriodEnd()).isFalse();
        assertThat(current.getProviderObjectVersion()).isEqualTo(9L);
    }

    // ---- staff adjustment

    @Test
    void anAdjustmentIsRecordedAndMovesTheSubscriptionsVersionOnByOne() {
        CommerceSubscription subscription = subscription("ACTIVE", "ACTIVE");
        when(subscriptions.findById("sub-1")).thenReturn(Optional.of(subscription));
        when(subjects.findById("s1")).thenReturn(Optional.of(subject()));
        AtomicReference<SubscriptionCommand> created = givenNewCommand();

        SubscriptionView view = service.adjust("sub-1", "key-1", new AdjustSubscriptionCommand("a.quota", Map.of("limit", 500),
                "goodwill", NOW, NOW.plusDays(30)), "staff-7");

        ArgumentCaptor<SubscriptionAdjustment> saved = ArgumentCaptor.forClass(SubscriptionAdjustment.class);
        verify(adjustments).save(saved.capture());
        assertThat(saved.getValue().getSubscriptionId()).isEqualTo("sub-1");
        assertThat(saved.getValue().getFeatureKey()).isEqualTo("a.quota");
        assertThat(saved.getValue().getValueJson()).isEqualTo("{\"limit\":500}");
        assertThat(saved.getValue().getCreatedBy()).isEqualTo("staff-7");
        assertThat(subscription.getAggregateVersion()).isEqualTo(4L); // was 3
        assertThat(view.entitlementVersion()).isEqualTo(4L);
        assertThat(created.get().getStatus()).isEqualTo("COMPLETED");
    }

    @Test
    void anAdjustmentThatAlreadyCompletedIsNotAppliedTwice() {
        CommerceSubscription subscription = subscription("ACTIVE", "ACTIVE");
        when(subscriptions.findById("sub-1")).thenReturn(Optional.of(subscription));
        when(subjects.findById("s1")).thenReturn(Optional.of(subject()));
        AdjustSubscriptionCommand request = new AdjustSubscriptionCommand("a.quota", Map.of("limit", 500), "goodwill", NOW, null);
        String fingerprint = IdempotencyFingerprint.sha256("user-1", "ADJUST",
                "sub-1|a.quota|{limit=500}|goodwill|" + NOW + "|null");
        when(commands.findBySubjectIdAndIdempotencyKey("s1", "key-1")).thenReturn(Optional.of(SubscriptionCommand.builder()
                .commandId("cmd-1").requestFingerprint(fingerprint).status("COMPLETED").build()));

        service.adjust("sub-1", "key-1", request, "staff-7");

        verify(adjustments, never()).save(any());
        assertThat(subscription.getAggregateVersion()).isEqualTo(3L);
    }

    @Test
    void theEntitlementSnapshotOfAUserWithNothingIsInactiveAndEmpty() {
        when(subjects.findByTypeAndReference("USER", "user-1")).thenReturn(Optional.empty());

        Map<String, Object> snapshot = service.entitlementSnapshot("user-1");

        assertThat(snapshot).containsEntry("accessStatus", "INACTIVE").containsEntry("entitlementVersion", 0L)
                .containsEntry("userId", "user-1").containsEntry("subjectId", "user-1");
        assertThat((List<?>) snapshot.get("features")).isEmpty();
    }

    @Test
    void theEntitlementSnapshotOfASubscriberListsWhatTheirPlanGrants() {
        when(subjects.findByTypeAndReference("USER", "user-1")).thenReturn(Optional.of(subject()));
        when(pointers.find("s1", "BASE")).thenReturn(Optional.of(CurrentSubscriptionPointer.builder().subjectId("s1").subscriptionSlotCode("BASE").subscriptionId("sub-1").build()));
        CommerceSubscription subscription = subscription("ACTIVE", "ACTIVE");
        when(subscriptions.findById("sub-1")).thenReturn(Optional.of(subscription));
        when(plans.grantsOf("pv1")).thenReturn(List.of(
                new PlanFeatureGrant("a.on", "BOOLEAN", true, null, null, null, null),
                new PlanFeatureGrant("b.zero", "QUOTA", null, 0L, false, "REQUEST", "CALENDAR_MONTH"),
                new PlanFeatureGrant("c.unlimited", "QUOTA", null, null, true, "REQUEST", "CALENDAR_MONTH")));

        Map<String, Object> snapshot = service.entitlementSnapshot("user-1");

        assertThat(snapshot).containsEntry("accessStatus", "ACTIVE").containsEntry("entitlementVersion", 3L)
                .containsEntry("subscriptionId", "sub-1");
        // the subject and the subscription are each read once
        verify(subjects).findByTypeAndReference("USER", "user-1");
        verify(subscriptions).findById("sub-1");
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> features = (List<Map<String, Object>>) snapshot.get("features");
        assertThat(features).extracting(feature -> feature.get("key"), feature -> feature.get("enabled"))
                .containsExactly(org.assertj.core.groups.Tuple.tuple("a.on", true), org.assertj.core.groups.Tuple.tuple("b.zero", false),
                        org.assertj.core.groups.Tuple.tuple("c.unlimited", true));
    }

    // ---- fixtures

    /** A paid subscription on one price and a request to move to another, with what each price charges. */
    private CommerceSubscription givenAChange(String currentPrice, String currentInterval, String currentAmount,
                              String targetPrice, String targetInterval, String targetAmount) {
        ReflectionTestUtils.setField(service, "billingEnabled", true);
        givenOffer("o-new", targetPrice);
        CommerceSubscription current = givenCurrent("ACTIVE", "ACTIVE");
        current.setProviderSubscriptionRef("sub_x");
        current.setPriceId(currentPrice);
        givenNewCommand();
        lenient().when(plans.priceTerms(currentPrice)).thenReturn(Optional.of(new PriceTerms(new java.math.BigDecimal(currentAmount), currentInterval, 1)));
        lenient().when(plans.priceTerms(targetPrice)).thenReturn(Optional.of(new PriceTerms(new java.math.BigDecimal(targetAmount), targetInterval, 1)));
        BillingProvider.ProviderSubscription remote = new BillingProvider.ProviderSubscription("sub_x", "ACTIVE", NOW_INSTANT, NOW_INSTANT.plusSeconds(86400), false, 6L);
        lenient().when(provider.changeSubscription(any())).thenReturn(remote);
        lenient().when(provider.changeSubscriptionAtPeriodEnd(any())).thenReturn(remote);
        return current;
    }

    private void givenOffer(String offerId, String priceId) {
        when(plans.resolveSaleableOffer(offerId, NOW)).thenReturn(new SaleableOffer(offerId, priceId, priceId == null ? null : "stripe_" + priceId));
    }

    /** A command the store accepts: the lookup finds none and the insert keeps the one the service built. */
    private AtomicReference<SubscriptionCommand> givenNewCommand() {
        AtomicReference<SubscriptionCommand> created = new AtomicReference<>();
        when(commands.findBySubjectIdAndIdempotencyKey("s1", "key-1")).thenReturn(Optional.empty());
        when(commands.insertIfAbsent(any(SubscriptionCommand.class))).thenAnswer(invocation -> {
            created.set(invocation.getArgument(0));
            return Optional.of(created.get());
        });
        lenient().when(commands.save(any(SubscriptionCommand.class))).thenAnswer(invocation -> invocation.getArgument(0));
        return created;
    }

    private CommerceSubscription givenCurrent(String billingStatus, String accessStatus) {
        CommerceSubscription subscription = subscription(billingStatus, accessStatus);
        when(subjects.findByTypeAndReference("USER", "user-1")).thenReturn(Optional.of(subject()));
        when(pointers.find("s1", "BASE")).thenReturn(Optional.of(CurrentSubscriptionPointer.builder().subjectId("s1").subscriptionSlotCode("BASE").subscriptionId("sub-1").build()));
        when(subscriptions.findById("sub-1")).thenReturn(Optional.of(subscription));
        when(plans.planCodeOfVersion("pv1")).thenReturn(Optional.of("LEARNER_PLUS"));
        return subscription;
    }

    private static SubscriptionCommand waitingChange(String commandId, String targetOfferId) {
        return SubscriptionCommand.builder().commandId(commandId).subjectId("s1").subscriptionSlotCode("BASE").commandType("CHANGE").status("PROVIDER_PENDING")
                .targetOfferId(targetOfferId).effectiveAt(targetOfferId == null ? null : NOW.plusDays(20)).createdAt(NOW.minusDays(1)).build();
    }

    private static SubscriptionSubject subject() {
        return SubscriptionSubject.builder().id("s1").subjectType("USER").subjectReference("user-1").createdAt(NOW).build();
    }

    private static CommerceSubscription subscription(String billingStatus, String accessStatus) {
        return CommerceSubscription.builder().id("sub-1").subjectId("s1").planVersionId("pv1").billingStatus(billingStatus)
                .accessStatus(accessStatus).currentPeriodStart(NOW.minusDays(10)).currentPeriodEnd(NOW.plusDays(20))
                .aggregateVersion(3L).build();
    }
}
