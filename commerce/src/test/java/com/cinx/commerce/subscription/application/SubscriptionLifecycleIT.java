package com.cinx.commerce.subscription.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cinx.commerce.AbstractMySqlContainerTest;
import com.cinx.commerce.catalog.application.PlanCatalogService;
import com.cinx.commerce.catalog.application.query.PublishedPlanView;
import com.cinx.commerce.subscription.application.query.SubscriptionView;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The free tier and the cancel/resume commands over real MySQL with billing switched off: provisioning once, the
 * snapshot, the idempotency key on each command, and the refusals. No billing provider is involved.
 */
class SubscriptionLifecycleIT extends AbstractMySqlContainerTest {
    @Autowired SubscriptionService subscriptions;
    @Autowired SubscriptionProvisioningService provisioning;
    @Autowired PlanCatalogService catalog;

    @Test
    @Tag("TC-PLAN-06-02")
    void aLearnerWithNothingProvisionedHasNoSubscriptionAndAnInactiveSnapshot() {
        String user = id("user");

        assertThat(subscriptions.read(user)).isNull();
        Map<String, Object> snapshot = subscriptions.entitlementSnapshot(user);

        assertThat(snapshot).containsEntry("accessStatus", "INACTIVE").containsEntry("userId", user);
        assertThat((java.util.List<?>) snapshot.get("features")).isEmpty();
    }

    @Test
    @Tag("TC-PLAN-02-01")
    void provisioningTheFreeTierTwiceKeepsTheSameSubscriptionOnTheLearnerFreePlan() {
        String user = id("user");

        var first = provisioning.ensureFreeSubscription(user, "it");
        var second = provisioning.ensureFreeSubscription(user, "it");

        assertThat(second.getId()).isEqualTo(first.getId());
        SubscriptionView view = subscriptions.read(user);
        assertThat(view.planCode()).isEqualTo("LEARNER_FREE");
        assertThat(view.accessStatus()).isEqualTo("ACTIVE");
        assertThat(view.cancelAtPeriodEnd()).isFalse();
        assertThat(subscriptions.entitlementSnapshot(user)).containsEntry("accessStatus", "ACTIVE");
    }

    @Test
    @Tag("TC-PLAN-02-01")
    void aBlankUserIsRefusedWhenProvisioning() {
        assertThatThrownBy(() -> provisioning.ensureFreeSubscription(" ", "it")).isInstanceOf(ConflictException.class);
    }

    @Test
    @Tag("TC-PLAN-02-01")
    void fallingBackToFreeFromTheFreePlanChangesNothing() {
        String user = id("user");
        var free = provisioning.ensureFreeSubscription(user, "it");

        assertThat(provisioning.fallbackToFreeSubscription(user, "lost eligibility").getId()).isEqualTo(free.getId());
        assertThat(provisioning.restoreFreeSubscription(user, "ended").getId()).isEqualTo(free.getId());
    }

    @Test
    @Tag("TC-PLAN-04-01")
    void cancelAtPeriodEndThenResumeTogglesTheFlagAndAReplayWithTheSameKeyIsQuiet() {
        String user = id("user");
        provisioning.ensureFreeSubscription(user, "it");
        String cancelKey = id("key");

        subscriptions.cancel(user, cancelKey);
        subscriptions.cancel(user, cancelKey);
        assertThat(subscriptions.read(user).cancelAtPeriodEnd()).isTrue();

        subscriptions.resume(user, id("key"));
        assertThat(subscriptions.read(user).cancelAtPeriodEnd()).isFalse();
    }

    @Test
    @Tag("TC-PLAN-04-02")
    void theSameKeyUsedForADifferentActionIsRefused() {
        String user = id("user");
        provisioning.ensureFreeSubscription(user, "it");
        String key = id("key");
        subscriptions.cancel(user, key);

        assertThatThrownBy(() -> subscriptions.resume(user, key))
                .isInstanceOfSatisfying(ConflictException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.IDEMPOTENCY_KEY_REUSED));
    }

    @Test
    @Tag("TC-PLAN-04-01")
    void aMissingOrTooLongKeyAndAnUnknownSlotAreRefusedBeforeAnythingChanges() {
        String user = id("user");
        provisioning.ensureFreeSubscription(user, "it");

        assertThatThrownBy(() -> subscriptions.cancel(user, " ")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> subscriptions.cancel(user, "k".repeat(256))).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> subscriptions.cancel(user, id("key"), "WHATEVER")).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> subscriptions.read(user, "WHATEVER")).isInstanceOf(BadRequestException.class);
        assertThat(subscriptions.read(user).cancelAtPeriodEnd()).isFalse();
    }

    @Test
    @Tag("TC-PLAN-07-03")
    void cancellingWithNoSubscriptionOrNoScheduledChangeIsAConflict() {
        String without = id("user");
        String free = id("user");
        provisioning.ensureFreeSubscription(free, "it");

        assertThatThrownBy(() -> subscriptions.cancel(without, id("key"))).isInstanceOf(ConflictException.class);
        assertThatThrownBy(() -> subscriptions.cancelScheduledChange(free, id("key"))).isInstanceOf(ConflictException.class)
                .hasMessageContaining("No plan change is scheduled");
    }

    @Test
    @Tag("TC-PLAN-01-01")
    void theFreePlanIsPublishedWithItsFeaturesAndAnUnknownPlanIsNotFound() {
        PublishedPlanView free = catalog.publishedPlan("LEARNER_FREE", "VN", "vi");

        assertThat(free.code()).isEqualTo("LEARNER_FREE");
        assertThat(free.offers()).allSatisfy(offer -> assertThat(offer.amount() == null || offer.amount().signum() == 0).isTrue());
        assertThat(catalog.publishedPlans("VN", "vi")).extracting(PublishedPlanView::code).contains("LEARNER_FREE");
        assertThatThrownBy(() -> catalog.publishedPlan("NO_SUCH_PLAN", "VN", "vi")).isInstanceOf(NotFoundException.class);
    }

    private static String id(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }
}
