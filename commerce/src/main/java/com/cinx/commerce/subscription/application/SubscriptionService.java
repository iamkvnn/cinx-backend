package com.cinx.commerce.subscription.application;

import com.cinx.commerce.catalog.application.PlanCatalogLookup;
import com.cinx.commerce.catalog.application.query.PriceTerms;
import com.cinx.commerce.catalog.application.query.SaleableOffer;
import com.cinx.commerce.subscription.application.command.AdjustSubscriptionCommand;
import com.cinx.commerce.subscription.application.query.CheckoutSessionView;
import com.cinx.commerce.subscription.application.query.SubscriptionView;
import com.cinx.commerce.subscription.domain.CommerceSubscription;
import com.cinx.commerce.subscription.domain.CommerceSubscriptionRepository;
import com.cinx.commerce.subscription.domain.CurrentSubscriptionPointerRepository;
import com.cinx.commerce.subscription.domain.SubscriptionAdjustment;
import com.cinx.commerce.subscription.domain.SubscriptionAdjustmentRepository;
import com.cinx.commerce.subscription.domain.SubscriptionCommand;
import com.cinx.commerce.subscription.domain.SubscriptionCommandRepository;
import com.cinx.commerce.subscription.domain.SubscriptionCommandType;
import com.cinx.commerce.subscription.domain.SubscriptionSubject;
import com.cinx.commerce.subscription.domain.SubscriptionSubjectRepository;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.common.utils.AuthenticationUtil;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class SubscriptionService implements BillingCustomers {
    private static final String PROVIDER_PENDING = "PROVIDER_PENDING";
    private static final String COMPLETED = "COMPLETED";
    private static final String CANCELED = "CANCELED";

    private final SubscriptionSubjectRepository subjects;
    private final CurrentSubscriptionPointerRepository pointers;
    private final SubscriptionCommandRepository commands;
    private final CommerceSubscriptionRepository subscriptions;
    private final PlanCatalogLookup plans;
    private final ObjectProvider<BillingProvider> billingProvider;
    private final Clock clock;
    private final SubscriptionAdjustmentRepository adjustments;
    private final ObjectMapper objectMapper;
    private final TransactionOperations transactions;

    @Value("${cinx.subscription.billing-enabled:false}")
    private boolean billingEnabled;

    @Transactional(readOnly = true)
    public SubscriptionView read(String userId) {
        return read(userId, EntitlementSnapshotBuilder.SLOT);
    }

    /** The current subscription in one slot ({@code BASE} for the learner line, {@code CREATOR} for the instructor line). */
    @Transactional(readOnly = true)
    public SubscriptionView read(String userId, String slot) {
        requireSlot(slot);
        SubscriptionSubject subject = subjects.findByTypeAndReference("USER", userId).orElse(null);
        return subject == null ? null : view(currentOf(subject, slot), slot);
    }

    private String requireSlot(String slot) {
        if (slot == null || !EntitlementSnapshotBuilder.SLOTS.contains(slot)) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, "Unknown subscription slot");
        }
        return slot;
    }

    /** The subscription the slot's pointer names; for {@code BASE} else the subject's first one. Null when there is none. */
    private CommerceSubscription currentOf(SubscriptionSubject subject, String slot) {
        CommerceSubscription named = pointers.find(subject.getId(), slot)
                .flatMap(pointer -> subscriptions.findById(pointer.getSubscriptionId())).orElse(null);
        if (named != null || !EntitlementSnapshotBuilder.SLOT.equals(slot)) return named;
        return subscriptions.findAllBySubjectId(subject.getId()).stream().findFirst().orElse(null);
    }

    private SubscriptionView view(CommerceSubscription current, String slot) {
        if (current == null) return null;
        String planCode = plans.planCodeOfVersion(current.getPlanVersionId()).orElse(current.getPlanVersionId());
        return new SubscriptionView(current.getId(), planCode, current.getBillingStatus(),
                current.getAccessStatus(), current.getCurrentPeriodEnd(), current.isCancelAtPeriodEnd(), current.getAggregateVersion(),
                scheduledChangeOf(current.getSubjectId(), slot));
    }

    /** The change waiting for the period end, read from the command that recorded it, so no provider call is made. */
    private SubscriptionView.ScheduledChange scheduledChangeOf(String subjectId, String slot) {
        return scheduledChanges(subjectId, slot).stream().findFirst()
                .flatMap(command -> plans.planCodeOfOffer(command.getTargetOfferId())
                        .map(code -> new SubscriptionView.ScheduledChange(code, command.getTargetOfferId(), command.getEffectiveAt())))
                .orElse(null);
    }

    private List<SubscriptionCommand> scheduledChanges(String subjectId, String slot) {
        return commands.findPendingChanges(subjectId).stream()
                .filter(command -> slot.equals(command.getSubscriptionSlotCode()))
                .filter(command -> command.getTargetOfferId() != null && command.getEffectiveAt() != null).toList();
    }

    @Transactional(readOnly = true)
    public Map<String, Object> entitlementSnapshot(String userId) {
        Map<String, Object> snapshot = new LinkedHashMap<>();
        Instant emittedAt = nowInstant();
        snapshot.put("subjectType", "USER");
        SubscriptionSubject subject = subjects.findByTypeAndReference("USER", userId).orElse(null);
        snapshot.put("subjectId", subject == null ? userId : subject.getId());
        snapshot.put("userId", userId);
        snapshot.put("entitlementVersion", 0L);
        snapshot.put("accessStatus", "INACTIVE");
        snapshot.put("effectiveFrom", emittedAt);
        snapshot.put("accessEffectiveUntil", null);
        snapshot.put("reconcileBy", emittedAt.plusSeconds(300));
        snapshot.put("currentPeriodStart", null);
        snapshot.put("currentPeriodEnd", null);
        snapshot.put("sources", List.of());
        snapshot.put("features", List.of());
        CommerceSubscription subscription = subject == null ? null : currentOf(subject, EntitlementSnapshotBuilder.SLOT);
        if (subscription != null) {
            snapshot.putAll(EntitlementSnapshotBuilder.build(
                    EntitlementSnapshotBuilder.currentOf(subscription, pointers, subscriptions), userId, plans, emittedAt));
            snapshot.put("subscriptionId", subscription.getId());
        }
        snapshot.put("occurredAt", emittedAt);
        return snapshot;
    }

    /**
     * The four commands below reserve their command row in one transaction, call the billing provider with no
     * transaction open, and record the answer in a second one. A retry with the same key reaches the provider with
     * the same command id, which the provider treats as the same request.
     */
    public CheckoutSessionView createCheckout(String userId, String idempotencyKey, String offerId, String returnPath) {
        return createCheckout(userId, idempotencyKey, offerId, returnPath, null);
    }

    /** {@code email} is the signed-in account's, so the provider's checkout does not ask for one; null when the token has none. */
    public CheckoutSessionView createCheckout(String userId, String idempotencyKey, String offerId, String returnPath, String email) {
        requireKey(idempotencyKey);
        CheckoutStart start = transactions.execute(status -> startCheckout(userId, idempotencyKey, offerId, returnPath));
        if (start.answer() != null) return start.answer();
        SubscriptionCommand command = start.command();
        BillingProvider.CheckoutSession session = start.provider().createSubscriptionCheckout(
                new BillingProvider.CheckoutCommand(command.getCommandId(), customerOf(command.getSubjectId(), userId, email, start.provider()),
                        start.providerPriceRef(), start.returnPath(), start.returnPath()));
        return transactions.execute(status -> {
            command.setResponseReference(session.checkoutUrl());
            command.setStatus(PROVIDER_PENDING);
            commands.save(command);
            return new CheckoutSessionView(command.getCommandId(), session.checkoutUrl(), session.expiresAt(), command.getStatus());
        });
    }

    @Override
    public Optional<String> customerFor(String userId, String email) {
        BillingProvider provider = billingProvider.getIfAvailable();
        if (provider == null || !billingEnabled) return Optional.empty();
        return Optional.of(customerOf(subject(userId).getId(), userId, email, provider));
    }

    /** The subject's customer at the billing provider: created at the first purchase, then reused for every later one. */
    private String customerOf(String subjectId, String userId, String email, BillingProvider provider) {
        String providerName = provider.providerName();
        SubscriptionSubject stored = subjects.findById(subjectId).orElseThrow(() -> new ConflictException(
                ErrorCode.SUBSCRIPTION_TRANSITION_INVALID, "Subscription subject is unavailable"));
        if (stored.getProviderCustomerRef() != null && providerName.equals(stored.getProviderCustomerProvider())) {
            keepEmail(provider, stored.getProviderCustomerRef(), email);
            return stored.getProviderCustomerRef();
        }
        String created = provider.createCustomer(userId, email, "cinx_customer_" + subjectId);
        return transactions.execute(status -> {
            SubscriptionSubject current = subjects.findById(subjectId).orElse(stored);
            if (current.getProviderCustomerRef() != null && providerName.equals(current.getProviderCustomerProvider())) {
                return current.getProviderCustomerRef();
            }
            current.setProviderCustomerProvider(providerName);
            current.setProviderCustomerRef(created);
            subjects.save(current);
            return created;
        });
    }

    /** A failed email update must not stop a purchase: the checkout then simply asks for the email. */
    private void keepEmail(BillingProvider provider, String customerRef, String email) {
        if (email == null || email.isBlank()) return;
        try {
            provider.updateCustomerEmail(customerRef, email);
        } catch (RuntimeException failure) {
            org.slf4j.LoggerFactory.getLogger(SubscriptionService.class).warn("Could not set the customer email at the billing provider", failure);
        }
    }

    private CheckoutStart startCheckout(String userId, String idempotencyKey, String offerId, String returnPath) {
        SaleableOffer offer = plans.resolveSaleableOffer(offerId, now());
        requireEligible(offer);
        String normalizedPath = validateReturnPath(returnPath);
        String fingerprint = IdempotencyFingerprint.sha256(userId, SubscriptionCommandType.CREATE_CHECKOUT.name(),
                "offer=" + offer.offerId() + "&returnPath=" + normalizedPath);
        SubscriptionSubject subject = subject(userId);
        SubscriptionCommand command = reserve(subject, idempotencyKey, fingerprint, SubscriptionCommandType.CREATE_CHECKOUT, offer.slotCode());
        if (command.getResponseReference() != null) {
            return CheckoutStart.answered(new CheckoutSessionView(command.getCommandId(), command.getResponseReference(), null, command.getStatus()));
        }
        BillingProvider provider = billingProvider.getIfAvailable();
        if (offer.priceId() == null) {
            command.setStatus(COMPLETED);
            commands.save(command);
            return CheckoutStart.answered(new CheckoutSessionView(command.getCommandId(), null, null, command.getStatus()));
        }
        if (!billingEnabled) {
            throw new ForbiddenException(ErrorCode.PLAN_OR_PRICE_UNAVAILABLE,
                    "Subscription billing is disabled");
        }
        if (provider == null) {
            throw new ForbiddenException(ErrorCode.PLAN_OR_PRICE_UNAVAILABLE, "Billing provider is not enabled");
        }
        return new CheckoutStart(null, command, provider, offer.providerPriceRef(), normalizedPath);
    }

    private record CheckoutStart(CheckoutSessionView answer, SubscriptionCommand command, BillingProvider provider,
                                 String providerPriceRef, String returnPath) {
        static CheckoutStart answered(CheckoutSessionView answer) {
            return new CheckoutStart(answer, null, null, null, null);
        }
    }

    public void cancel(String userId, String idempotencyKey) {
        cancel(userId, idempotencyKey, EntitlementSnapshotBuilder.SLOT);
    }

    public void cancel(String userId, String idempotencyKey, String slot) {
        requireKey(idempotencyKey);
        ProviderStep step = transactions.execute(status -> startOnCurrent(userId, idempotencyKey, "CANCEL",
                SubscriptionCommandType.CANCEL, "Subscription cannot be canceled from its current state", requireSlot(slot)));
        if (step == null) return;
        BillingProvider.ProviderSubscription remote = step.providerRef() == null ? null
                : step.provider().cancelAtPeriodEnd(step.providerRef(), step.command().getCommandId());
        transactions.executeWithoutResult(status -> {
            subscriptions.findById(step.subscriptionId()).ifPresent(value -> {
                if (remote != null) {
                    value.setCurrentPeriodEnd(remote.periodEnd() == null ? value.getCurrentPeriodEnd()
                            : LocalDateTime.ofInstant(remote.periodEnd(), ZoneOffset.UTC));
                    value.setProviderObjectVersion(Math.max(value.getProviderObjectVersion(), remote.providerVersion()));
                }
                value.setCancelAtPeriodEnd(true);
                value.setUpdatedAt(now());
                subscriptions.save(value);
            });
            step.command().setStatus(COMPLETED);
            commands.save(step.command());
        });
    }

    /** Drops the plan change waiting for the period end: the provider releases its schedule and the waiting command is canceled. */
    public void cancelScheduledChange(String userId, String idempotencyKey) {
        cancelScheduledChange(userId, idempotencyKey, EntitlementSnapshotBuilder.SLOT);
    }

    public void cancelScheduledChange(String userId, String idempotencyKey, String slot) {
        requireKey(idempotencyKey);
        String slotCode = requireSlot(slot);
        ProviderStep step = transactions.execute(status -> {
            ProviderStep started = startOnCurrent(userId, idempotencyKey, "CANCEL_SCHEDULED_CHANGE",
                    SubscriptionCommandType.CANCEL_SCHEDULED_CHANGE, "Subscription cannot be changed from its current state", slotCode);
            if (started != null && scheduledChanges(started.command().getSubjectId(), slotCode).isEmpty()) {
                throw new ConflictException(ErrorCode.SUBSCRIPTION_TRANSITION_INVALID, "No plan change is scheduled");
            }
            return started;
        });
        if (step == null) return;
        if (step.providerRef() != null) {
            step.provider().releaseScheduledChange(step.providerRef(), step.command().getCommandId());
        }
        transactions.executeWithoutResult(status -> {
            scheduledChanges(step.command().getSubjectId(), slotCode).forEach(waiting -> {
                waiting.setStatus(CANCELED);
                commands.save(waiting);
            });
            step.command().setStatus(COMPLETED);
            commands.save(step.command());
        });
    }

    public SubscriptionView change(String userId, String idempotencyKey, String offerId) {
        return change(userId, idempotencyKey, offerId, false);
    }

    /**
     * A plan that is set to end is not changed behind the user's back: without {@code resumeIfCancelling} the call is
     * refused, and with it the plan is kept (the provider cancellation is lifted) and then changed by the usual rule.
     */
    public SubscriptionView change(String userId, String idempotencyKey, String offerId, boolean resumeIfCancelling) {
        requireKey(idempotencyKey);
        ChangeStart start = transactions.execute(status -> startChange(userId, idempotencyKey, offerId, resumeIfCancelling));
        if (start.command() == null) return start.current();
        SubscriptionCommand command = start.command();
        if (start.resume()) {
            start.provider().resume(start.providerRef(), command.getCommandId() + "_resume");
        }
        BillingProvider.ChangeCommand change = new BillingProvider.ChangeCommand(
                command.getCommandId(), start.providerRef(), start.providerPriceRef());
        BillingProvider.ProviderSubscription remote = start.immediate()
                ? start.provider().changeSubscription(change)
                : start.provider().changeSubscriptionAtPeriodEnd(change);
        return transactions.execute(status -> {
            subscriptions.findById(start.current().subscriptionId()).ifPresent(value -> {
                value.setProviderObjectVersion(Math.max(value.getProviderObjectVersion(), remote.providerVersion()));
                if (start.resume()) value.setCancelAtPeriodEnd(false);
                value.setUpdatedAt(now());
                subscriptions.save(value);
            });
            if (!start.immediate()) {
                // a newer waiting change replaces the older one at the provider, so the older one is no longer shown
                scheduledChanges(command.getSubjectId(), command.getSubscriptionSlotCode()).forEach(older -> {
                    older.setStatus(CANCELED);
                    commands.save(older);
                });
                command.setTargetOfferId(start.offerId());
                command.setEffectiveAt(remote.periodEnd() == null ? start.current().currentPeriodEnd()
                        : LocalDateTime.ofInstant(remote.periodEnd(), ZoneOffset.UTC));
            }
            // Access is intentionally unchanged until the confirmation webhook.
            command.setStatus(PROVIDER_PENDING);
            commands.save(command);
            return start.current();
        });
    }

    private ChangeStart startChange(String userId, String idempotencyKey, String offerId, boolean resumeIfCancelling) {
        SaleableOffer offer = plans.resolveSaleableOffer(offerId, now());
        requireEligible(offer);
        SubscriptionSubject subject = subject(userId);
        SubscriptionView current = read(userId, offer.slotCode());
        if (current == null) throw new ConflictException(ErrorCode.SUBSCRIPTION_TRANSITION_INVALID, "No current subscription");
        if (!isChangeable(current.billingStatus())) {
            throw new ConflictException(ErrorCode.SUBSCRIPTION_TRANSITION_INVALID,
                    "Subscription cannot be changed from its current state");
        }
        CommerceSubscription currentSubscription = subscriptions.findById(current.subscriptionId())
                .orElseThrow(() -> new ConflictException(ErrorCode.SUBSCRIPTION_TRANSITION_INVALID,
                        "Current subscription is unavailable"));
        // A retry under the key of a change already made is answered by the command, not refused as a change to nothing.
        boolean retry = commands.findBySubjectIdAndIdempotencyKey(subject.getId(), idempotencyKey).isPresent();
        if (!retry && offer.priceId() != null && offer.priceId().equals(currentSubscription.getPriceId())) {
            throw new ConflictException(ErrorCode.SUBSCRIPTION_TRANSITION_INVALID, "The subscription is already on this plan and cycle");
        }
        if (current.cancelAtPeriodEnd() && !resumeIfCancelling) {
            throw new ConflictException(ErrorCode.SUBSCRIPTION_CANCEL_PENDING,
                    "The subscription ends at the end of the period; resume it to change the plan");
        }
        String fingerprint = IdempotencyFingerprint.sha256(userId, SubscriptionCommandType.CHANGE.name(),
                "current=" + current.subscriptionId() + "&offer=" + offer.offerId());
        SubscriptionCommand command = reserve(subject, idempotencyKey, fingerprint, SubscriptionCommandType.CHANGE, offer.slotCode());
        if (COMPLETED.equals(command.getStatus())) return new ChangeStart(current, null, null, null, null, false, false, null);
        if (!billingEnabled || offer.priceId() == null) {
            throw new ForbiddenException(ErrorCode.PLAN_OR_PRICE_UNAVAILABLE,
                    "Subscription changes require an enabled billing provider");
        }
        BillingProvider provider = billingProvider.getIfAvailable();
        if (provider == null || currentSubscription.getProviderSubscriptionRef() == null) {
            throw new ForbiddenException(ErrorCode.PLAN_OR_PRICE_UNAVAILABLE,
                    "Subscription provider state is unavailable");
        }
        boolean immediate = upgradesNow(currentSubscription.getPriceId(), offer.priceId());
        return new ChangeStart(current, command, provider, currentSubscription.getProviderSubscriptionRef(), offer.providerPriceRef(), immediate,
                current.cancelAtPeriodEnd(), offer.offerId());
    }

    private record ChangeStart(SubscriptionView current, SubscriptionCommand command, BillingProvider provider,
                               String providerRef, String providerPriceRef, boolean immediate, boolean resume, String offerId) {}

    /**
     * Buying more, on the same billing cycle, takes effect at once and Stripe prorates it. A cheaper plan or another
     * cycle waits for the end of the period the customer has paid for; when a price is unknown the change waits too.
     */
    private boolean upgradesNow(String currentPriceId, String targetPriceId) {
        PriceTerms current = plans.priceTerms(currentPriceId).orElse(null);
        PriceTerms target = plans.priceTerms(targetPriceId).orElse(null);
        if (current == null || target == null) return false;
        boolean sameCycle = current.billingInterval().equalsIgnoreCase(target.billingInterval())
                && current.intervalCount() == target.intervalCount();
        return sameCycle && target.perMonth().compareTo(current.perMonth()) > 0;
    }

    /** A plan of the instructor product line is sold to instructor accounts only. */
    private void requireEligible(SaleableOffer offer) {
        if ("VERIFIED_INSTRUCTOR".equals(offer.eligibilityPolicyKey()) && !AuthenticationUtil.hasRole("INSTRUCTOR")) {
            throw new ForbiddenException(ErrorCode.PLAN_OR_PRICE_UNAVAILABLE, "This plan is for instructor accounts");
        }
    }

    public void resume(String userId, String idempotencyKey) {
        resume(userId, idempotencyKey, EntitlementSnapshotBuilder.SLOT);
    }

    public void resume(String userId, String idempotencyKey, String slot) {
        requireKey(idempotencyKey);
        ProviderStep step = transactions.execute(status -> startOnCurrent(userId, idempotencyKey, "RESUME",
                SubscriptionCommandType.RESUME, "Subscription cannot be resumed from its current state", requireSlot(slot)));
        if (step == null) return;
        BillingProvider.ProviderSubscription remote = step.providerRef() == null ? null
                : step.provider().resume(step.providerRef(), step.command().getCommandId());
        transactions.executeWithoutResult(status -> {
            subscriptions.findById(step.subscriptionId()).ifPresent(value -> {
                if (remote != null) {
                    value.setProviderObjectVersion(Math.max(value.getProviderObjectVersion(), remote.providerVersion()));
                }
                value.setCancelAtPeriodEnd(false);
                value.setUpdatedAt(now());
                subscriptions.save(value);
            });
            step.command().setStatus(COMPLETED);
            commands.save(step.command());
        });
    }

    /** Cancel and resume share their first part; null means the command already completed under this key. */
    private ProviderStep startOnCurrent(String userId, String idempotencyKey, String action, SubscriptionCommandType type,
                                        String refusal, String slot) {
        SubscriptionSubject subject = subject(userId);
        SubscriptionView current = read(userId, slot);
        if (current == null) throw new ConflictException(ErrorCode.SUBSCRIPTION_TRANSITION_INVALID, "No current subscription");
        if (!isCancelable(current.billingStatus())) {
            throw new ConflictException(ErrorCode.SUBSCRIPTION_TRANSITION_INVALID, refusal);
        }
        SubscriptionCommand command = reserve(subject, idempotencyKey,
                IdempotencyFingerprint.sha256(userId, action, current.subscriptionId()), type, slot);
        if (COMPLETED.equals(command.getStatus())) return null;
        BillingProvider provider = billingProvider.getIfAvailable();
        // the provider is asked only when billing is on and the subscription exists there
        String providerRef = !billingEnabled || provider == null ? null
                : subscriptions.findById(current.subscriptionId()).map(CommerceSubscription::getProviderSubscriptionRef).orElse(null);
        return new ProviderStep(command, current.subscriptionId(), provider, providerRef);
    }

    private record ProviderStep(SubscriptionCommand command, String subscriptionId, BillingProvider provider, String providerRef) {}

    @Transactional
    public SubscriptionView adjust(String subscriptionId, AdjustSubscriptionCommand request, String actor) {
        return adjust(subscriptionId, "legacy-adjust-" + UUID.randomUUID(), request, actor);
    }

    @Transactional
    public SubscriptionView adjust(String subscriptionId, String idempotencyKey,
                                   AdjustSubscriptionCommand request, String actor) {
        requireKey(idempotencyKey);
        CommerceSubscription subscription = subscriptions.findById(subscriptionId)
                .orElseThrow(() -> new ConflictException(ErrorCode.SUBSCRIPTION_TRANSITION_INVALID, "Subscription not found"));
        SubscriptionSubject subject = subjects.findById(subscription.getSubjectId())
                .orElseThrow(() -> new ConflictException(ErrorCode.SUBSCRIPTION_TRANSITION_INVALID,
                        "Subscription subject is unavailable"));
        String fingerprint = IdempotencyFingerprint.sha256(subject.getSubjectReference(),
                SubscriptionCommandType.ADJUST.name(), subscriptionId + "|" + requestFingerprint(request));
        SubscriptionCommand command = reserve(subject, idempotencyKey, fingerprint, SubscriptionCommandType.ADJUST);
        if (COMPLETED.equals(command.getStatus())) {
            return toView(subscription);
        }
        String valueJson;
        try {
            valueJson = objectMapper.writeValueAsString(request.value() == null ? Map.of() : request.value());
        } catch (Exception exception) {
            throw new IllegalArgumentException("Adjustment value is not serializable", exception);
        }
        adjustments.save(SubscriptionAdjustment.builder()
                .id(UUID.randomUUID().toString())
                .subscriptionId(subscriptionId)
                .featureKey(request.featureKey())
                .valueJson(valueJson)
                .reason(request.reason())
                .effectiveFrom(request.effectiveFrom())
                .expiresAt(request.expiresAt())
                .createdBy(actor == null ? "staff" : actor)
                .createdAt(now())
                .build());
        subscription.setAggregateVersion(subscription.getAggregateVersion() + 1);
        subscription.setUpdatedAt(now());
        subscriptions.save(subscription);
        command.setStatus(COMPLETED);
        commands.save(command);
        return toView(subscription);
    }

    private String requestFingerprint(AdjustSubscriptionCommand request) {
        return String.join("|", request.featureKey() == null ? "" : request.featureKey(),
                request.value() == null ? "{}" : request.value().toString(), request.reason(),
                String.valueOf(request.effectiveFrom()), String.valueOf(request.expiresAt()));
    }

    private SubscriptionView toView(CommerceSubscription subscription) {
        return new SubscriptionView(subscription.getId(), subscription.getPlanVersionId(),
                subscription.getBillingStatus(), subscription.getAccessStatus(), subscription.getCurrentPeriodEnd(),
                subscription.isCancelAtPeriodEnd(), subscription.getAggregateVersion());
    }

    private SubscriptionSubject subject(String userId) {
        if (userId == null || userId.isBlank()) throw new ForbiddenException("Authenticated user is required");
        return subjects.findOrCreate(SubscriptionSubject.builder().id(UUID.randomUUID().toString())
                .subjectType("USER").subjectReference(userId).createdAt(now()).build());
    }

    private SubscriptionCommand reserve(SubscriptionSubject subject, String key, String fingerprint,
                                        SubscriptionCommandType type) {
        return reserve(subject, key, fingerprint, type, EntitlementSnapshotBuilder.SLOT);
    }

    private SubscriptionCommand reserve(SubscriptionSubject subject, String key, String fingerprint,
                                        SubscriptionCommandType type, String slot) {
        Optional<SubscriptionCommand> existing = commands.findBySubjectIdAndIdempotencyKey(subject.getId(), key);
        if (existing.isPresent()) {
            return sameRequest(existing.get(), fingerprint);
        }
        String commandId = UUID.randomUUID().toString();
        SubscriptionCommand candidate = SubscriptionCommand.builder()
                .commandId(commandId).subjectId(subject.getId()).subscriptionSlotCode(slot)
                .idempotencyKey(key).requestFingerprint(fingerprint).commandType(type.name())
                .providerIdempotencyKey("cinx_" + commandId).status("PENDING")
                .createdAt(now()).build();
        // another request with the same key may have won the race: then its command is the answer
        return commands.insertIfAbsent(candidate).orElseGet(() -> commands.findBySubjectIdAndIdempotencyKey(subject.getId(), key)
                .map(raced -> sameRequest(raced, fingerprint))
                .orElseThrow(() -> new IllegalStateException("Subscription command could not be recorded")));
    }

    private SubscriptionCommand sameRequest(SubscriptionCommand existing, String fingerprint) {
        if (!existing.getRequestFingerprint().equals(fingerprint)) {
            throw new ConflictException(ErrorCode.IDEMPOTENCY_KEY_REUSED, "Idempotency-Key was already used with another request");
        }
        return existing;
    }

    private void requireKey(String key) {
        if (key == null || key.isBlank() || key.length() > 255) {
            throw new BadRequestException(ErrorCode.BAD_REQUEST, "A valid Idempotency-Key header is required");
        }
    }

    private boolean isCancelable(String status) {
        return "PENDING".equalsIgnoreCase(status) || "TRIALING".equalsIgnoreCase(status)
                || "ACTIVE".equalsIgnoreCase(status) || "PAST_DUE".equalsIgnoreCase(status)
                || "GRACE".equalsIgnoreCase(status);
    }

    private boolean isChangeable(String status) {
        return "TRIALING".equalsIgnoreCase(status) || "ACTIVE".equalsIgnoreCase(status)
                || "PAST_DUE".equalsIgnoreCase(status) || "GRACE".equalsIgnoreCase(status);
    }

    private String validateReturnPath(String path) {
        if (path == null || !path.startsWith("/") || path.startsWith("//") || path.contains("\\") || path.contains("\n")) {
            throw new ForbiddenException(ErrorCode.PLAN_OR_PRICE_UNAVAILABLE, "Return path is not allowed");
        }
        return path;
    }

    private LocalDateTime now() {
        return LocalDateTime.ofInstant(nowInstant(), ZoneOffset.UTC);
    }

    private Instant nowInstant() {
        return Instant.now(clock);
    }
}
