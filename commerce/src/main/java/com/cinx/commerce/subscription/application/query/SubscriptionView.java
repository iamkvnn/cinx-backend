package com.cinx.commerce.subscription.application.query;

import java.time.LocalDateTime;

/** A subscription as its owner or an administrator reads it. */
public record SubscriptionView(String subscriptionId, String planCode, String billingStatus, String accessStatus,
                               LocalDateTime currentPeriodEnd, boolean cancelAtPeriodEnd, long entitlementVersion,
                               ScheduledChange scheduledChange) {
    public SubscriptionView(String subscriptionId, String planCode, String billingStatus, String accessStatus,
                            LocalDateTime currentPeriodEnd, boolean cancelAtPeriodEnd, long entitlementVersion) {
        this(subscriptionId, planCode, billingStatus, accessStatus, currentPeriodEnd, cancelAtPeriodEnd, entitlementVersion, null);
    }

    /** A plan change the billing provider will apply when the period ends. */
    public record ScheduledChange(String planCode, String offerId, LocalDateTime effectiveAt) {}
}
