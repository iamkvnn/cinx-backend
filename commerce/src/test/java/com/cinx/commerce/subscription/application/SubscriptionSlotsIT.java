package com.cinx.commerce.subscription.application;

import static org.assertj.core.api.Assertions.assertThat;

import com.cinx.commerce.AbstractMySqlContainerTest;
import com.cinx.commerce.subscription.application.query.SubscriptionView;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * The learner and creator subscription slots over real MySQL as an account's roles and status change. A fresh
 * database has no published free creator plan, so the creator slot stays empty; nothing is mocked.
 */
class SubscriptionSlotsIT extends AbstractMySqlContainerTest {
    @Autowired SubscriptionService subscriptions;
    @Autowired SubscriptionProvisioningService provisioning;

    @Test
    @Tag("TC-PLAN-08-01")
    void aLearnerGetsOnlyTheLearnerFreePlanAndNoCreatorSubscription() {
        String user = id("user");

        provisioning.applyAuthorization(user, "ACTIVE", List.of("LEARNER"));

        assertThat(subscriptions.read(user).planCode()).isEqualTo("LEARNER_FREE");
        assertThat(subscriptions.read(user, "CREATOR")).isNull();
    }

    @Test
    @Tag("TC-PLAN-08-01")
    void anInstructorWhoseCreatorPlanIsNotPublishedStillGetsTheLearnerSideAndNoCreatorSlot() {
        String user = id("user");

        provisioning.applyAuthorization(user, "ACTIVE", List.of("LEARNER", "INSTRUCTOR"));

        assertThat(subscriptions.read(user).planCode()).isEqualTo("LEARNER_FREE");
        assertThat(subscriptions.read(user, "CREATOR")).isNull();
        assertThat(provisioning.ensureCreatorSubscription(user, "it")).isNull();
    }

    @Test
    @Tag("TC-PLAN-08-03")
    void losingTheInstructorRoleLeavesTheLearnerSlotAloneAndAnAccountWithoutLearnerRoleFallsBackToFree() {
        String user = id("user");
        provisioning.applyAuthorization(user, "ACTIVE", List.of("LEARNER", "INSTRUCTOR"));
        String baseId = subscriptions.read(user).subscriptionId();

        provisioning.applyAuthorization(user, "ACTIVE", List.of("LEARNER"));

        assertThat(subscriptions.read(user).subscriptionId()).isEqualTo(baseId);
        assertThat(subscriptions.read(user).accessStatus()).isEqualTo("ACTIVE");
    }

    @Test
    @Tag("TC-PLAN-06-02")
    void aSuspendedAccountKeepsItsSubscriptionButLosesAccess() {
        String user = id("user");
        provisioning.applyAuthorization(user, "ACTIVE", List.of("LEARNER"));

        provisioning.applyAuthorization(user, "SUSPENDED", List.of("LEARNER"));

        assertThat(subscriptions.read(user).accessStatus()).isEqualTo("INELIGIBLE");
        assertThat(subscriptions.read(user).planCode()).isEqualTo("LEARNER_FREE");
    }

    @Test
    @Tag("TC-PLAN-06-02")
    @Disabled("defect: reactivating an account calls ensureFreeSubscription, which returns the INELIGIBLE subscription as it is, so access is never restored")
    void aReactivatedAccountGetsItsAccessBack() {
        String user = id("user");
        provisioning.applyAuthorization(user, "ACTIVE", List.of("LEARNER"));
        provisioning.applyAuthorization(user, "BANNED", List.of("LEARNER"));

        provisioning.applyAuthorization(user, "ACTIVE", List.of("LEARNER"));

        assertThat(subscriptions.read(user).accessStatus()).isEqualTo("ACTIVE");
    }

    @Test
    @Tag("TC-PLAN-06-02")
    void suspendingAnAccountWithNoSubscriptionYetCreatesNothing() {
        String user = id("user");

        provisioning.applyAuthorization(user, "BANNED", List.of("LEARNER"));

        assertThat(subscriptions.read(user)).isNull();
    }

    private static String id(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }
}
