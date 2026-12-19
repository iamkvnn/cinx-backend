package com.cinx.commerce.subscription.application;

import com.cinx.commerce.catalog.application.PlanCatalogLookup;
import com.cinx.commerce.catalog.application.query.ProviderOffer;
import com.cinx.commerce.subscription.domain.BillingWebhookInbox;
import com.cinx.commerce.subscription.domain.BillingWebhookInboxRepository;
import com.cinx.commerce.subscription.domain.CommerceSubscription;
import com.cinx.commerce.subscription.domain.CommerceSubscriptionRepository;
import com.cinx.commerce.subscription.domain.CurrentSubscriptionPointer;
import com.cinx.commerce.subscription.domain.CurrentSubscriptionPointerRepository;
import com.cinx.commerce.subscription.domain.SubscriptionCommand;
import com.cinx.commerce.subscription.domain.SubscriptionCommandRepository;
import com.cinx.commerce.subscription.domain.SubscriptionBillingStatus;
import com.cinx.commerce.subscription.domain.SubscriptionSubject;
import com.cinx.commerce.subscription.domain.SubscriptionSubjectRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.security.MessageDigest;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class BillingWebhookService {
    private static final String COMPLETED = "COMPLETED";
    private static final String CANCELED = "CANCELED";

    private final BillingWebhookInboxRepository inbox;
    private final SubscriptionCommandRepository commands;
    private final CurrentSubscriptionPointerRepository pointers;
    private final CommerceSubscriptionRepository subscriptions;
    private final SubscriptionSubjectRepository subjects;
    private final AuthEligibility eligibility;
    private final EntitlementSnapshots snapshotPublisher;
    private final PlanCatalogLookup plans;
    private final SubscriptionProvisioningService provisioning;
    private final Clock clock;

    @Transactional
    public void accept(String provider, String account, byte[] rawBody, BillingProvider.NormalizedWebhook event) {
        String normalizedProvider = provider.toUpperCase(java.util.Locale.ROOT);
        if (inbox.exists(normalizedProvider, account, event.providerEventId())) return;
        BillingWebhookInbox record = BillingWebhookInbox.builder()
                .provider(normalizedProvider)
                .providerAccountKey(account)
                .providerEventId(event.providerEventId())
                .payloadHash(hash(rawBody))
                .providerObjectRef(event.objectReference())
                .providerObjectVersion(event.objectVersion())
                .receivedAt(now())
                .processingStatus("RECEIVED")
                .build();
        if (!inbox.insertIfAbsent(record)) {
            return;
        }
        Optional<CommerceSubscription> known = subscriptions.findByProviderRef(normalizedProvider, account, event.objectReference());
        known.ifPresent(subscription -> {
            long incomingVersion = event.objectVersion();
            if (incomingVersion > 0 && incomingVersion <= subscription.getProviderObjectVersion()) {
                record.setProcessingStatus("STALE");
                record.setProcessedAt(now());
                inbox.save(record);
                return;
            }
            if (incomingVersion > 0) {
                subscription.setProviderObjectVersion(incomingVersion);
            }
            String nextBillingStatus = normalizeBillingStatus(event.eventType(), event.status());
            if (!isLegalBillingTransition(subscription.getBillingStatus(), nextBillingStatus)) {
                record.setProcessingStatus("INVALID_TRANSITION");
                record.setFailureCode("SUBSCRIPTION_TRANSITION_INVALID");
                record.setProcessedAt(now());
                inbox.save(record);
                return;
            }
            subscription.advanceVersion();
            subscription.setBillingStatus(nextBillingStatus);
            boolean subscriptionEvent = event.eventType() != null && event.eventType().startsWith("customer.subscription.");
            if (subscriptionEvent) {
                followSubscription(subscription, event, nextBillingStatus);
            }
            String accessStatus = normalizeAccessStatus(event.eventType(), event.status());
            if (!eligible(subscription)) {
                // Billing confirmation never bypasses the latest committed
                // authorization projection. Keep the provider status for
                // reconciliation, but fail closed for local access.
                accessStatus = "INELIGIBLE";
            }
            subscription.setAccessStatus(accessStatus);
            subscription.setUpdatedAt(now());
            subscriptions.save(subscription);
            snapshotPublisher.publish(subscription.getSubjectId(), snapshot(subscription));
            if (subscriptionEvent && event.eventType().endsWith(".deleted")) {
                closePendingChanges(subscription.getSubjectId(), CANCELED);
                subjects.findById(subscription.getSubjectId()).ifPresent(subject ->
                        provisioning.restoreFreeSubscription(subject.getSubjectReference(), "PAID_PLAN_ENDED"));
            }
        });
        if (known.isEmpty()) {
            activateFirstPayment(normalizedProvider, account, event, record);
        }
        if (!"INVALID_TRANSITION".equals(record.getProcessingStatus()) && !"UNMATCHED".equals(record.getProcessingStatus())) {
            record.setProcessingStatus("PROCESSED");
            record.setProcessedAt(now());
        }
        inbox.save(record);
    }

    /**
     * Keeps the row in step with what Stripe says about its subscription: the period, the cancel-at-period-end flag, and
     * the plan version of the price it now charges. Stripe does the arithmetic, so an upgrade shows here at once and a
     * downgrade or a change of cycle shows when Stripe moves the subscription to the new price at the end of the period.
     */
    private void followSubscription(CommerceSubscription subscription, BillingProvider.NormalizedWebhook event, String billingStatus) {
        if (event.periodStart() != null) subscription.setCurrentPeriodStart(utc(event.periodStart()));
        if (event.periodEnd() != null) subscription.setCurrentPeriodEnd(utc(event.periodEnd()));
        subscription.setCancelAtPeriodEnd(event.cancelAtPeriodEnd());
        if (!"ACTIVE".equals(billingStatus) && !"TRIALING".equals(billingStatus)) return;
        plans.offerForProviderPrice(event.priceReference())
                .filter(offer -> !offer.planVersionId().equals(subscription.getPlanVersionId()))
                .ifPresent(offer -> {
                    subscription.setPlanVersionId(offer.planVersionId());
                    subscription.setPriceId(offer.priceId());
                    closePendingChanges(subscription.getSubjectId(), COMPLETED);
                });
    }

    /** The plan switched (or the subscription ended), so the changes the provider had accepted are no longer waiting. */
    private void closePendingChanges(String subjectId, String status) {
        commands.findPendingChanges(subjectId).forEach(command -> {
            command.setStatus(status);
            commands.save(command);
        });
    }

    /**
     * The first confirmed payment of a checkout: the subscription Stripe created is matched to the checkout command
     * through its metadata, and the subject's BASE slot moves from the free plan to the plan that was bought.
     */
    private void activateFirstPayment(String provider, String account, BillingProvider.NormalizedWebhook event, BillingWebhookInbox record) {
        if (event.commandId() == null || event.eventType() == null || !event.eventType().startsWith("customer.subscription.")) {
            return;
        }
        String status = event.status() == null ? "" : event.status().toLowerCase(java.util.Locale.ROOT);
        if (!status.equals("active") && !status.equals("trialing")) {
            return;
        }
        SubscriptionCommand command = commands.findById(event.commandId()).orElse(null);
        ProviderOffer offer = plans.offerForProviderPrice(event.priceReference()).orElse(null);
        SubscriptionSubject subject = command == null ? null : subjects.findById(command.getSubjectId()).orElse(null);
        CurrentSubscriptionPointer pointer = subject == null ? null : pointers.lock(subject.getId(), command.getSubscriptionSlotCode()).orElse(null);
        if (command == null || !"CREATE_CHECKOUT".equals(command.getCommandType()) || offer == null || subject == null || pointer == null) {
            unmatched(record, "ACTIVATION_UNMATCHED");
            return;
        }
        // an event of the same subscription may have activated it while this one waited for the slot
        if (subscriptions.findByProviderRef(provider, account, event.objectReference()).isPresent()) {
            return;
        }
        CommerceSubscription current = subscriptions.findById(pointer.getSubscriptionId()).orElse(null);
        if (current == null || current.getProviderSubscriptionRef() != null) {
            unmatched(record, "ACTIVATION_SLOT_TAKEN");
            return;
        }
        LocalDateTime now = now();
        CommerceSubscription paid = subscriptions.save(CommerceSubscription.builder()
                .id(UUID.randomUUID().toString()).subjectId(subject.getId()).planVersionId(offer.planVersionId()).priceId(offer.priceId())
                .origin("PROVIDER").provider(provider).providerAccountKey(account)
                .providerCustomerRef(event.customerReference()).providerSubscriptionRef(event.objectReference())
                .billingStatus(status.equals("trialing") ? "TRIALING" : "ACTIVE")
                .accessStatus(eligibility.isActive(subject.getSubjectReference()) ? "ACTIVE" : "INELIGIBLE")
                .currentPeriodStart(utc(event.periodStart())).currentPeriodEnd(utc(event.periodEnd()))
                .cancelAtPeriodEnd(event.cancelAtPeriodEnd()).providerObjectVersion(event.objectVersion())
                .aggregateVersion(Math.max(1L, current.getAggregateVersion()) + 1).optimisticVersion(0L)
                .createdAt(now).updatedAt(now).build());
        current.setBillingStatus("ENDED");
        current.setAccessStatus("ENDED");
        current.setEndedAt(now);
        current.advanceVersion();
        current.setUpdatedAt(now);
        subscriptions.save(current);
        pointer.setSubscriptionId(paid.getId());
        pointer.setActiveCommandId(null);
        pointer.setActiveCommandStartedAt(now);
        pointers.save(pointer);
        command.setStatus(COMPLETED);
        commands.save(command);
        snapshotPublisher.publish(subject.getId(), snapshot(paid));
    }

    private void unmatched(BillingWebhookInbox record, String code) {
        record.setProcessingStatus("UNMATCHED");
        record.setFailureCode(code);
        record.setProcessedAt(now());
    }

    private LocalDateTime utc(java.time.Instant instant) {
        return instant == null ? null : LocalDateTime.ofInstant(instant, ZoneOffset.UTC);
    }

    private boolean eligible(CommerceSubscription subscription) {
        return subjects.findById(subscription.getSubjectId())
                .map(subject -> eligibility.isActive(subject.getSubjectReference()))
                .orElse(false);
    }

    private boolean isLegalBillingTransition(String current, String next) {
        if (current == null || current.isBlank() || current.equalsIgnoreCase(next)) return true;
        try {
            SubscriptionLifecycle.requireTransition(
                    SubscriptionBillingStatus.valueOf(current.toUpperCase(java.util.Locale.ROOT)),
                    SubscriptionBillingStatus.valueOf(next.toUpperCase(java.util.Locale.ROOT)));
            return true;
        } catch (IllegalArgumentException | IllegalStateException exception) {
            return false;
        }
    }

    private Map<String, Object> snapshot(CommerceSubscription subscription) {
        String userId = subjects.findById(subscription.getSubjectId())
                .map(SubscriptionSubject::getSubjectReference).orElse(subscription.getSubjectId());
        Map<String, Object> payload = EntitlementSnapshotBuilder.build(
                EntitlementSnapshotBuilder.currentOf(subscription, pointers, subscriptions), userId, plans, nowInstant());
        payload.put("validUntil", payload.get("currentPeriodEnd"));
        return payload;
    }

    private String normalizeBillingStatus(String eventType, String providerStatus) {
        if (eventType != null && eventType.contains("invoice.payment_failed")) return "PAST_DUE";
        if (eventType != null && eventType.contains("deleted")) return "CANCELED";
        return providerStatus == null || providerStatus.isBlank() ? "ACTIVE" : providerStatus.toUpperCase(java.util.Locale.ROOT);
    }

    private String normalizeAccessStatus(String eventType, String providerStatus) {
        if (eventType != null && (eventType.contains("deleted") || eventType.contains("payment_failed"))) return "INELIGIBLE";
        return "ACTIVE";
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(nowInstant(), ZoneOffset.UTC);
    }

    private Instant nowInstant() {
        return Instant.now(clock);
    }

    private String hash(byte[] rawBody) {
        try {
            return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(rawBody == null ? new byte[0] : rawBody));
        } catch (Exception exception) {
            throw new IllegalStateException("Unable to hash billing webhook", exception);
        }
    }
}
