package com.cinx.commerce.subscription.application;

import com.cinx.commerce.catalog.application.PlanCatalogLookup;
import com.cinx.commerce.catalog.application.query.PlanFeatureGrant;
import com.cinx.commerce.catalog.application.query.PlanVersionRef;
import com.cinx.commerce.subscription.domain.CommerceSubscription;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * The one place the entitlement snapshot of a subscription is built, so every publisher sends the same payload:
 * the plan's code and real version, never the plan-version id.
 */
final class EntitlementSnapshotBuilder {
    static final String PRODUCT_LINE = "DEFAULT_USER_BASE";
    static final String SLOT = "BASE";

    private EntitlementSnapshotBuilder() {
    }

    static Map<String, Object> build(CommerceSubscription subscription, String userId, PlanCatalogLookup plans,
                                     Instant emittedAt) {
        Instant start = toInstant(subscription.getCurrentPeriodStart());
        Instant end = toInstant(subscription.getCurrentPeriodEnd());
        long version = Math.max(1L, subscription.getAggregateVersion());
        PlanVersionRef plan = plans.versionById(subscription.getPlanVersionId()).orElse(null);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("subjectType", "USER");
        result.put("subjectId", subscription.getSubjectId());
        result.put("userId", userId);
        result.put("entitlementVersion", version);
        result.put("accessStatus", subscription.getAccessStatus());
        result.put("effectiveFrom", start == null ? emittedAt : start);
        result.put("accessEffectiveUntil", end);
        result.put("reconcileBy", end == null ? emittedAt.plusSeconds(300) : end);
        result.put("currentPeriodStart", start);
        result.put("currentPeriodEnd", end);
        result.put("sources", List.of(Map.of(
                "subscriptionId", subscription.getId(),
                "subscriptionAggregateVersion", version,
                "subscriptionSlot", SLOT,
                "productLine", PRODUCT_LINE,
                "planCode", plan == null ? subscription.getPlanVersionId() : plan.planCode(),
                "planVersion", plan == null ? 1L : plan.versionNumber())));
        result.put("features", plans.grantsOf(subscription.getPlanVersionId()).stream()
                .map(value -> feature(value, start, end)).toList());
        result.put("occurredAt", emittedAt);
        return result;
    }

    private static Map<String, Object> feature(PlanFeatureGrant value, Instant periodStart, Instant periodEnd) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("key", value.featureKey());
        result.put("type", value.grantType());
        result.put("enabled", "BOOLEAN".equalsIgnoreCase(value.grantType())
                ? Boolean.TRUE.equals(value.booleanValue())
                : Boolean.TRUE.equals(value.quotaUnlimited()) || (value.quotaLimit() != null && value.quotaLimit() > 0));
        result.put("limit", value.quotaLimit());
        result.put("unlimited", value.quotaUnlimited());
        result.put("unit", value.quotaUnit());
        result.put("resetPolicy", value.resetPolicy());
        result.put("periodStart", periodStart);
        result.put("periodEnd", periodEnd);
        result.put("effectiveUntil", periodEnd);
        return result;
    }

    private static Instant toInstant(LocalDateTime value) {
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
}
