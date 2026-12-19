package com.cinx.commerce.subscription.application;

import com.cinx.commerce.catalog.application.PlanCatalogLookup;
import com.cinx.commerce.catalog.application.query.PlanVersionRef;
import com.cinx.commerce.subscription.domain.CommerceSubscription;
import com.cinx.commerce.subscription.domain.CommerceSubscriptionRepository;
import com.cinx.commerce.subscription.domain.CurrentSubscriptionPointer;
import com.cinx.commerce.subscription.domain.CurrentSubscriptionPointerRepository;
import com.cinx.commerce.subscription.domain.SubscriptionSubject;
import com.cinx.commerce.subscription.domain.SubscriptionSubjectRepository;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Explicit repair/provisioning seam used by onboarding and auth reconciliation. */
@Service
@RequiredArgsConstructor
@Slf4j
public class SubscriptionProvisioningService {
    private static final String BASE = "BASE";
    private static final String FREE_PLAN = "LEARNER_FREE";
    private static final String CREATOR = EntitlementSnapshotBuilder.CREATOR_SLOT;
    private static final String CREATOR_FREE_PLAN = "INSTRUCTOR_FREE";

    private final SubscriptionSubjectRepository subjects;
    private final CurrentSubscriptionPointerRepository pointers;
    private final CommerceSubscriptionRepository subscriptions;
    private final PlanCatalogLookup plans;
    private final EntitlementSnapshots snapshotPublisher;
    private final ObjectProvider<BillingProvider> billingProvider;
    private final Clock clock;

    @Value("${cinx.subscription.billing-enabled:false}")
    private boolean billingEnabled;

    @Transactional
    public CommerceSubscription ensureFreeSubscription(String userId, String reason) {
        if (userId == null || userId.isBlank()) {
            throw new ConflictException(ErrorCode.SUBSCRIPTION_TRANSITION_INVALID, "User identity is required");
        }
        SubscriptionSubject subject = subjects.lockOrCreate(SubscriptionSubject.builder().id(UUID.randomUUID().toString())
                .subjectType("USER").subjectReference(userId).createdAt(now()).build());
        CurrentSubscriptionPointer pointer = pointers.lock(subject.getId(), BASE).orElse(null);
        if (pointer != null) {
            return subscriptions.findById(pointer.getSubscriptionId()).orElseThrow(() ->
                    new ConflictException(ErrorCode.SUBSCRIPTION_TRANSITION_INVALID, "Current subscription pointer is broken"));
        }
        PlanVersionRef version = freePlanVersion();
        CommerceSubscription subscription = createFreeSubscription(subject, version);
        pointers.save(CurrentSubscriptionPointer.builder().subjectId(subject.getId()).subscriptionSlotCode(BASE)
                .subscriptionId(subscription.getId()).activeCommandStartedAt(subscription.getCreatedAt()).optimisticVersion(0L).build());
        snapshotPublisher.publish(subject.getId(), snapshot(subscription, userId));
        return subscription;
    }

    /** Replace an ineligible current paid subscription through the data-managed free binding. */
    @Transactional
    public CommerceSubscription fallbackToFreeSubscription(String userId, String reason) {
        return replaceWithFree(userId, reason, "INELIGIBLE", true);
    }

    /** A paid subscription that ran to its end: the account goes back to the free plan, nothing is left to cancel at the provider. */
    @Transactional
    public CommerceSubscription restoreFreeSubscription(String userId, String reason) {
        return replaceWithFree(userId, reason, "ENDED", false);
    }

    private CommerceSubscription replaceWithFree(String userId, String reason, String endStatus, boolean cancelAtProvider) {
        SubscriptionSubject subject = subjects.lockByTypeAndReference("USER", userId)
                .orElse(null);
        if (subject == null) return ensureFreeSubscription(userId, reason);
        CurrentSubscriptionPointer pointer = pointers.lock(subject.getId(), BASE)
                .orElse(null);
        if (pointer == null) return ensureFreeSubscription(userId, reason);
        CommerceSubscription current = subscriptions.findById(pointer.getSubscriptionId()).orElseThrow(() ->
                new ConflictException(ErrorCode.SUBSCRIPTION_TRANSITION_INVALID, "Current subscription pointer is broken"));
        PlanVersionRef freeVersion = freePlanVersion();
        if (current.getPlanVersionId().equals(freeVersion.id())) {
            return current;
        }
        BillingProvider provider = billingProvider.getIfAvailable();
        if (cancelAtProvider && billingEnabled && provider != null && current.getProviderSubscriptionRef() != null) {
            try {
                provider.cancelAtPeriodEnd(current.getProviderSubscriptionRef(),
                        "eligibility-loss-" + current.getId());
            } catch (RuntimeException exception) {
                // Access is still revoked immediately. Reconciliation will
                // retry the provider cancellation without reopening access.
                log.warn("Unable to schedule provider cancellation subscriptionId={}", current.getId(), exception);
            }
        }
        current.setAccessStatus(endStatus);
        current.setBillingStatus(endStatus);
        if ("ENDED".equals(endStatus)) current.setEndedAt(now());
        current.advanceVersion();
        current.setUpdatedAt(now());
        subscriptions.save(current);
        CommerceSubscription free = createFreeSubscription(subject, freeVersion);
        free.setAggregateVersion(Math.max(1L, current.getAggregateVersion() + 1));
        free.setUpdatedAt(now());
        subscriptions.save(free);
        pointer.setSubscriptionId(free.getId());
        pointer.setActiveCommandStartedAt(free.getCreatedAt());
        pointers.save(pointer);
        snapshotPublisher.publish(subject.getId(), snapshot(free, userId));
        return free;
    }

    private PlanVersionRef freePlanVersion() {
        return plans.findVersion(FREE_PLAN, 1).orElseThrow(() -> new ConflictException(ErrorCode.PLAN_OR_PRICE_UNAVAILABLE,
                plans.planExists(FREE_PLAN) ? "LEARNER_FREE version is unavailable" : "LEARNER_FREE bootstrap is unavailable"));
    }

    private CommerceSubscription createFreeSubscription(SubscriptionSubject subject, PlanVersionRef version) {
        LocalDateTime start = now();
        LocalDateTime end = YearMonth.from(start).plusMonths(1).atDay(1).atStartOfDay();
        return subscriptions.save(CommerceSubscription.builder()
                .id(UUID.randomUUID().toString()).subjectId(subject.getId()).planVersionId(version.id())
                .origin("INTERNAL_FREE").billingStatus("ACTIVE").accessStatus("ACTIVE")
                .currentPeriodStart(start).currentPeriodEnd(end).cancelAtPeriodEnd(false)
                .aggregateVersion(1L).optimisticVersion(0L).createdAt(start).updatedAt(start).build());
    }

    /**
     * The learner slot follows the LEARNER role and the creator slot the INSTRUCTOR role, each on its own: losing one
     * never touches the other. A suspended account keeps both subscriptions but loses their access.
     */
    @Transactional
    public void applyAuthorization(String userId, String status, List<String> roles) {
        boolean active = "ACTIVE".equalsIgnoreCase(status);
        boolean learner = hasRole(roles, "LEARNER");
        boolean instructor = hasRole(roles, "INSTRUCTOR");
        if (!active) {
            EntitlementSnapshotBuilder.SLOTS.forEach(slot -> markIneligible(userId, slot));
            return;
        }
        if (learner) {
            ensureFreeSubscription(userId, "AUTHORIZATION_RECONCILIATION");
        } else {
            fallbackToFreeSubscription(userId, "AUTHORIZATION_ELIGIBILITY_LOSS");
        }
        if (instructor) {
            ensureCreatorSubscription(userId, "AUTHORIZATION_RECONCILIATION");
        } else {
            endCreatorSubscription(userId, "AUTHORIZATION_ELIGIBILITY_LOSS");
        }
    }

    private static boolean hasRole(List<String> roles, String role) {
        return roles != null && roles.stream().anyMatch(value -> role.equalsIgnoreCase(value));
    }

    private void markIneligible(String userId, String slot) {
        subjects.findByTypeAndReference("USER", userId).ifPresent(subject ->
                pointers.lock(subject.getId(), slot).ifPresent(pointer ->
                        subscriptions.findById(pointer.getSubscriptionId()).ifPresent(subscription -> {
                            if (!"INELIGIBLE".equals(subscription.getAccessStatus())) {
                                subscription.setAccessStatus("INELIGIBLE");
                                subscription.advanceVersion();
                                subscription.setUpdatedAt(now());
                                subscriptions.save(subscription);
                                snapshotPublisher.publish(subject.getId(), snapshot(subscription, userId));
                            }
                        })));
    }

    /**
     * A verified instructor holds a creator subscription: the free creator plan when there is none in force. A missing
     * free creator plan is logged, not thrown, so the learner side of the same authorization event still lands.
     */
    @Transactional
    public CommerceSubscription ensureCreatorSubscription(String userId, String reason) {
        PlanVersionRef version = plans.latestPublished(CREATOR_FREE_PLAN).orElse(null);
        if (version == null) {
            log.warn("The free creator plan {} is not published; user {} gets no creator subscription", CREATOR_FREE_PLAN, userId);
            return null;
        }
        SubscriptionSubject subject = subjects.lockOrCreate(SubscriptionSubject.builder().id(UUID.randomUUID().toString())
                .subjectType("USER").subjectReference(userId).createdAt(now()).build());
        CurrentSubscriptionPointer pointer = pointers.lock(subject.getId(), CREATOR).orElse(null);
        CommerceSubscription previous = pointer == null ? null : subscriptions.findById(pointer.getSubscriptionId()).orElse(null);
        if (previous != null && !isOver(previous)) {
            return previous;
        }
        CommerceSubscription created = createFreeSubscription(subject, version);
        if (previous != null) {
            created.setAggregateVersion(Math.max(1L, previous.getAggregateVersion() + 1));
            subscriptions.save(created);
            pointer.setSubscriptionId(created.getId());
            pointer.setActiveCommandStartedAt(created.getCreatedAt());
            pointers.save(pointer);
        } else {
            pointers.save(CurrentSubscriptionPointer.builder().subjectId(subject.getId()).subscriptionSlotCode(CREATOR)
                    .subscriptionId(created.getId()).activeCommandStartedAt(created.getCreatedAt()).optimisticVersion(0L).build());
        }
        snapshotPublisher.publish(subject.getId(), snapshot(created, userId));
        return created;
    }

    /** The account is no longer a verified instructor: its creator subscription ends (a paid one is cancelled at the provider); the learner one stays. */
    @Transactional
    public void endCreatorSubscription(String userId, String reason) {
        SubscriptionSubject subject = subjects.lockByTypeAndReference("USER", userId).orElse(null);
        if (subject == null) return;
        CurrentSubscriptionPointer pointer = pointers.lock(subject.getId(), CREATOR).orElse(null);
        CommerceSubscription current = pointer == null ? null : subscriptions.findById(pointer.getSubscriptionId()).orElse(null);
        if (current == null || isOver(current)) return;
        BillingProvider provider = billingProvider.getIfAvailable();
        if (billingEnabled && provider != null && current.getProviderSubscriptionRef() != null) {
            try {
                provider.cancelAtPeriodEnd(current.getProviderSubscriptionRef(), "eligibility-loss-" + current.getId());
            } catch (RuntimeException exception) {
                // Access is revoked at once; reconciliation retries the provider cancellation.
                log.warn("Unable to schedule provider cancellation subscriptionId={}", current.getId(), exception);
            }
        }
        current.setAccessStatus("ENDED");
        current.setBillingStatus("ENDED");
        current.setEndedAt(now());
        current.advanceVersion();
        current.setUpdatedAt(now());
        subscriptions.save(current);
        snapshotPublisher.publish(subject.getId(), snapshot(current, userId));
    }

    private static boolean isOver(CommerceSubscription subscription) {
        return "ENDED".equals(subscription.getAccessStatus());
    }

    /**
     * Publishes a fresh snapshot for every subject's current subscription on this plan version, under a new entitlement
     * version (consumers drop a version they have seen): how a change to the version's grants reaches them.
     */
    @Transactional
    public int republish(String planVersionId) {
        PlanVersionRef version = plans.versionById(planVersionId).orElse(null);
        if (version == null) {
            return 0;
        }
        int published = 0;
        for (CommerceSubscription subscription : subscriptions.findCurrentOnPlanVersion(planVersionId)) {
            String userId = subjects.findById(subscription.getSubjectId()).map(SubscriptionSubject::getSubjectReference).orElse(null);
            if (userId == null) {
                continue;
            }
            subscription.advanceVersion();
            subscription.setUpdatedAt(now());
            subscriptions.save(subscription);
            snapshotPublisher.publish(subscription.getSubjectId(), snapshot(subscription, userId));
            published++;
        }
        return published;
    }

    private Map<String, Object> snapshot(CommerceSubscription subscription, String userId) {
        return EntitlementSnapshotBuilder.build(
                EntitlementSnapshotBuilder.currentOf(subscription, pointers, subscriptions), userId, plans, clock.instant());
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC);
    }
}
