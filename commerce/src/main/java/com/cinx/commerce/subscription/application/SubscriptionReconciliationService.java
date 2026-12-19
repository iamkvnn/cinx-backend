package com.cinx.commerce.subscription.application;

import com.cinx.commerce.catalog.application.PlanCatalogLookup;
import com.cinx.commerce.subscription.domain.CommerceSubscription;
import com.cinx.commerce.subscription.domain.CommerceSubscriptionRepository;
import com.cinx.commerce.subscription.domain.CurrentSubscriptionPointerRepository;
import com.cinx.commerce.subscription.domain.SubscriptionSubject;
import com.cinx.commerce.subscription.domain.SubscriptionSubjectRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneOffset;

/**
 * Authenticated provider reconciliation for the interval between webhooks.
 * It is deliberately disabled while billing is disabled, and only observes
 * provider state through the BillingProvider port.
 */
@Component
@Slf4j
@RequiredArgsConstructor
@ConditionalOnProperty(name = "cinx.subscription.billing-enabled", havingValue = "true")
public class SubscriptionReconciliationService {
    private final CommerceSubscriptionRepository subscriptions;
    private final SubscriptionSubjectRepository subjects;
    private final AuthEligibility eligibility;
    private final PlanCatalogLookup plans;
    private final ObjectProvider<BillingProvider> provider;
    private final EntitlementSnapshots snapshotPublisher;
    private final Clock clock;
    private final TransactionOperations transactions;
    private final CurrentSubscriptionPointerRepository pointers;

    /** Asks the provider outside any transaction, then saves each changed subscription in its own. */
    @Scheduled(fixedDelayString = "${cinx.subscription.reconciliation-interval-ms:60000}")
    public void reconcile() {
        BillingProvider billingProvider = provider.getIfAvailable();
        if (billingProvider == null) return;
        for (CommerceSubscription subscription : subscriptions.findReconcilable()) {
            try {
                BillingProvider.ProviderSubscription remote = billingProvider.fetchSubscription(
                        subscription.getProviderSubscriptionRef());
                if (remote == null || isStale(remote, subscription)) continue;
                boolean eligible = eligible(subscription);
                transactions.executeWithoutResult(status -> apply(subscription.getId(), remote, eligible));
            } catch (RuntimeException exception) {
                // A single provider/API failure must not prevent the bounded
                // worker from reconciling other subjects on the next pass.
                log.warn("Subscription reconciliation failed subscriptionId={}", subscription.getId(), exception);
            }
        }
    }

    private void apply(String subscriptionId, BillingProvider.ProviderSubscription remote, boolean eligible) {
        CommerceSubscription subscription = subscriptions.findById(subscriptionId).orElse(null);
        // a webhook may have written the same or a newer provider version while the provider was being asked
        if (subscription == null || isStale(remote, subscription)) return;
        if (remote.providerVersion() > 0) {
            subscription.setProviderObjectVersion(remote.providerVersion());
        }
        subscription.setBillingStatus(normalizeBillingStatus(remote.status()));
        subscription.setAccessStatus(eligible ? normalizeAccessStatus(remote.status()) : "INELIGIBLE");
        if (remote.periodStart() != null) {
            subscription.setCurrentPeriodStart(LocalDateTime.ofInstant(remote.periodStart(), ZoneOffset.UTC));
        }
        if (remote.periodEnd() != null) {
            subscription.setCurrentPeriodEnd(LocalDateTime.ofInstant(remote.periodEnd(), ZoneOffset.UTC));
        }
        subscription.setCancelAtPeriodEnd(remote.cancelAtPeriodEnd());
        subscription.advanceVersion();
        subscription.setUpdatedAt(LocalDateTime.ofInstant(clock.instant(), ZoneOffset.UTC));
        subscriptions.save(subscription);
        String userId = subjects.findById(subscription.getSubjectId())
                .map(SubscriptionSubject::getSubjectReference).orElse(subscription.getSubjectId());
        snapshotPublisher.publish(subscription.getSubjectId(),
                EntitlementSnapshotBuilder.build(EntitlementSnapshotBuilder.currentOf(subscription, pointers, subscriptions),
                        userId, plans, clock.instant()));
    }

    private boolean isStale(BillingProvider.ProviderSubscription remote, CommerceSubscription subscription) {
        return remote.providerVersion() > 0 && remote.providerVersion() <= subscription.getProviderObjectVersion();
    }

    private boolean eligible(CommerceSubscription subscription) {
        return subjects.findById(subscription.getSubjectId())
                .map(subject -> eligibility.isActive(subject.getSubjectReference()))
                .orElse(false);
    }

    private String normalizeBillingStatus(String status) {
        if (status == null || status.isBlank()) return "PENDING";
        return switch (status.toLowerCase(java.util.Locale.ROOT)) {
            case "active" -> "ACTIVE";
            case "trialing" -> "TRIALING";
            case "past_due" -> "PAST_DUE";
            case "canceled", "cancelled" -> "CANCELED";
            case "incomplete", "incomplete_expired" -> "PENDING";
            default -> status.toUpperCase(java.util.Locale.ROOT);
        };
    }

    private String normalizeAccessStatus(String status) {
        if (status == null) return "INELIGIBLE";
        return switch (status.toLowerCase(java.util.Locale.ROOT)) {
            case "active", "trialing" -> "ACTIVE";
            case "past_due" -> "GRACE";
            default -> "INELIGIBLE";
        };
    }
}
