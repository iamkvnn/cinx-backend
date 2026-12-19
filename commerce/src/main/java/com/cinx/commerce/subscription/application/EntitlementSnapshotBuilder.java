package com.cinx.commerce.subscription.application;

import com.cinx.commerce.catalog.application.PlanCatalogLookup;
import com.cinx.commerce.catalog.application.query.PlanFeatureGrant;
import com.cinx.commerce.catalog.application.query.PlanVersionRef;
import com.cinx.commerce.subscription.domain.CommerceSubscription;
import com.cinx.commerce.subscription.domain.CommerceSubscriptionRepository;
import com.cinx.commerce.subscription.domain.CurrentSubscriptionPointerRepository;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;

/**
 * The one place the entitlement snapshot of a subject is built, so every publisher sends the same payload: the
 * plans' codes and real versions, never the plan-version ids. A subject holds one current subscription per slot
 * ({@code BASE} for the learner line, {@code CREATOR} for the instructor line) and the snapshot merges them.
 */
final class EntitlementSnapshotBuilder {
    static final String PRODUCT_LINE = "DEFAULT_USER_BASE";
    static final String SLOT = "BASE";
    static final String CREATOR_SLOT = "CREATOR";
    /** The slots a subject can hold a current subscription in, in the order the snapshot lists them. */
    static final List<String> SLOTS = List.of(SLOT, CREATOR_SLOT);
    private static final Set<String> EFFECTIVE = Set.of("ACTIVE", "GRACE");

    /** A current subscription and the slot it sits in. */
    record Current(String slot, CommerceSubscription subscription) {
    }

    private EntitlementSnapshotBuilder() {
    }

    /** The snapshot of one {@code BASE} subscription. */
    static Map<String, Object> build(CommerceSubscription subscription, String userId, PlanCatalogLookup plans,
                                     Instant emittedAt) {
        return build(List.of(new Current(SLOT, subscription)), userId, plans, emittedAt);
    }

    /**
     * The current subscriptions of {@code primary}'s subject: the one just changed, in the slot its pointer names, and
     * the other slot's. The primary is always included, even before any pointer names it.
     */
    static List<Current> currentOf(CommerceSubscription primary, CurrentSubscriptionPointerRepository pointers,
                                   CommerceSubscriptionRepository subscriptions) {
        String primarySlot = null;
        Map<String, CommerceSubscription> bySlot = new LinkedHashMap<>();
        for (String slot : SLOTS) {
            var pointer = pointers.find(primary.getSubjectId(), slot);
            if (pointer == null || pointer.isEmpty()) continue;
            if (Objects.equals(pointer.get().getSubscriptionId(), primary.getId())) {
                primarySlot = slot;
                bySlot.put(slot, primary);
            } else {
                subscriptions.findById(pointer.get().getSubscriptionId()).ifPresent(other -> bySlot.put(slot, other));
            }
        }
        if (primarySlot == null) {
            bySlot.put(SLOT, primary);
        }
        List<Current> result = new ArrayList<>();
        SLOTS.forEach(slot -> {
            if (bySlot.containsKey(slot)) result.add(new Current(slot, bySlot.get(slot)));
        });
        return result;
    }

    static Map<String, Object> build(List<Current> current, String userId, PlanCatalogLookup plans, Instant emittedAt) {
        CommerceSubscription first = current.get(0).subscription();
        List<Current> effective = current.stream().filter(value -> EFFECTIVE.contains(value.subscription().getAccessStatus())).toList();
        // with nothing in force the first subscription speaks alone, so its status reaches the consumers as it always did
        List<Current> used = effective.isEmpty() ? List.of(current.get(0)) : effective;
        CommerceSubscription lead = used.get(0).subscription();
        Instant start = toInstant(lead.getCurrentPeriodStart());
        Instant end = toInstant(lead.getCurrentPeriodEnd());
        Instant earliestEnd = used.stream().map(value -> toInstant(value.subscription().getCurrentPeriodEnd()))
                .filter(Objects::nonNull).min(Comparator.naturalOrder()).orElse(null);
        Instant latestEnd = used.stream().anyMatch(value -> value.subscription().getCurrentPeriodEnd() == null) ? null
                : used.stream().map(value -> toInstant(value.subscription().getCurrentPeriodEnd())).max(Comparator.naturalOrder()).orElse(null);
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("subjectType", "USER");
        result.put("subjectId", first.getSubjectId());
        result.put("userId", userId);
        result.put("entitlementVersion", current.stream().mapToLong(value -> Math.max(1L, value.subscription().getAggregateVersion())).sum());
        result.put("accessStatus", accessStatus(current, effective));
        result.put("effectiveFrom", start == null ? emittedAt : start);
        result.put("accessEffectiveUntil", used.size() == 1 ? end : latestEnd);
        result.put("reconcileBy", earliestEnd == null ? emittedAt.plusSeconds(300) : earliestEnd);
        result.put("currentPeriodStart", start);
        result.put("currentPeriodEnd", end);
        result.put("sources", current.stream().map(value -> source(value, plans)).toList());
        result.put("features", features(used, plans));
        result.put("occurredAt", emittedAt);
        return result;
    }

    private static String accessStatus(List<Current> current, List<Current> effective) {
        if (effective.stream().anyMatch(value -> "ACTIVE".equals(value.subscription().getAccessStatus()))) return "ACTIVE";
        if (!effective.isEmpty()) return "GRACE";
        return current.get(0).subscription().getAccessStatus();
    }

    private static Map<String, Object> source(Current value, PlanCatalogLookup plans) {
        CommerceSubscription subscription = value.subscription();
        long version = Math.max(1L, subscription.getAggregateVersion());
        PlanVersionRef plan = plans.versionById(subscription.getPlanVersionId()).orElse(null);
        Map<String, Object> source = new LinkedHashMap<>();
        source.put("subscriptionId", subscription.getId());
        source.put("subscriptionAggregateVersion", version);
        source.put("subscriptionSlot", value.slot());
        source.put("productLine", SLOT.equals(value.slot()) ? PRODUCT_LINE : "DEFAULT_INSTRUCTOR_CREATOR");
        source.put("planCode", plan == null ? subscription.getPlanVersionId() : plan.planCode());
        source.put("planVersion", plan == null ? 1L : plan.versionNumber());
        return source;
    }

    /** One plan: its grants in feature-key order. Several: merged by each feature's composition rule, in key order. */
    private static List<Map<String, Object>> features(List<Current> used, PlanCatalogLookup plans) {
        if (used.size() == 1) {
            CommerceSubscription only = used.get(0).subscription();
            Instant start = toInstant(only.getCurrentPeriodStart());
            Instant end = toInstant(only.getCurrentPeriodEnd());
            return plans.grantsOf(only.getPlanVersionId()).stream().map(value -> feature(value, start, end)).toList();
        }
        Map<String, Map<String, Object>> merged = new TreeMap<>();
        List<List<PlanFeatureGrant>> grants = used.stream().map(value -> plans.grantsOf(value.subscription().getPlanVersionId())).toList();
        Map<String, String> composition = plans.compositionOf(grants.stream().flatMap(List::stream).map(PlanFeatureGrant::featureKey).distinct().toList());
        for (int i = 0; i < used.size(); i++) {
            CommerceSubscription subscription = used.get(i).subscription();
            Instant start = toInstant(subscription.getCurrentPeriodStart());
            Instant end = toInstant(subscription.getCurrentPeriodEnd());
            for (PlanFeatureGrant grant : grants.get(i)) {
                Map<String, Object> next = feature(grant, start, end);
                merged.merge(grant.featureKey(), next, (held, other) -> merge(held, other, composition.get(grant.featureKey())));
            }
        }
        return new ArrayList<>(merged.values());
    }

    private static Map<String, Object> merge(Map<String, Object> held, Map<String, Object> other, String rule) {
        boolean bool = "BOOLEAN".equalsIgnoreCase(String.valueOf(held.get("type")));
        Map<String, Object> result = new LinkedHashMap<>(held);
        if (bool) {
            result.put("enabled", Boolean.TRUE.equals(held.get("enabled")) || Boolean.TRUE.equals(other.get("enabled")));
            return result;
        }
        boolean unlimited = Boolean.TRUE.equals(held.get("unlimited")) || Boolean.TRUE.equals(other.get("unlimited"));
        Long a = (Long) held.get("limit");
        Long b = (Long) other.get("limit");
        Long limit = a == null ? b : b == null ? a : "SUM".equals(rule) ? Long.valueOf(a + b) : Long.valueOf(Math.max(a, b));
        result.put("unlimited", unlimited ? Boolean.TRUE : held.get("unlimited"));
        result.put("limit", limit);
        result.put("enabled", unlimited || (limit != null && limit > 0));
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
