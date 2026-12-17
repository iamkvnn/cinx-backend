package com.cinx.commerce.subscription.application;

import java.math.BigDecimal;
import java.time.Instant;

/** Provider-neutral boundary; domain code never switches on provider statuses. */
public interface BillingProvider {
    CheckoutSession createSubscriptionCheckout(CheckoutCommand command);

    ChangeQuote previewChange(ChangeCommand command);

    ProviderSubscription changeSubscription(ChangeCommand command);

    /** Moves the subscription to the price when its current period ends; nothing changes before then and nothing is prorated. */
    ProviderSubscription changeSubscriptionAtPeriodEnd(ChangeCommand command);

    /** Drops the change waiting for the period end, so the subscription stays on its current price; a no-op when none waits. */
    ProviderSubscription releaseScheduledChange(String providerSubscriptionRef, String commandId);

    ProviderSubscription cancelAtPeriodEnd(String providerSubscriptionRef);

    default ProviderSubscription cancelAtPeriodEnd(String providerSubscriptionRef, String commandId) {
        return cancelAtPeriodEnd(providerSubscriptionRef);
    }

    ProviderSubscription resume(String providerSubscriptionRef);

    default ProviderSubscription resume(String providerSubscriptionRef, String commandId) {
        return resume(providerSubscriptionRef);
    }

    ProviderSubscription fetchSubscription(String providerSubscriptionRef);

    NormalizedWebhook verifyAndParseWebhook(byte[] rawBody, ProviderHeaders headers);

    /** The name stored with a customer id, so an id is reused only with the provider that issued it. */
    default String providerName() {
        return "STRIPE";
    }

    /** Creates the provider's customer of one user, with the account's email when known; the same key returns the same customer. */
    String createCustomer(String subjectReference, String email, String idempotencyKey);

    /** Gives an existing customer the account's email, so the hosted checkout does not ask for one. */
    void updateCustomerEmail(String customerRef, String email);

    record CheckoutCommand(String commandId, String customerReference, String providerPriceReference,
                           String successPath, String cancelPath) {}

    record ChangeCommand(String commandId, String providerSubscriptionRef, String providerPriceReference) {}

    record CheckoutSession(String providerSessionReference, String checkoutUrl, Instant expiresAt) {}

    record ChangeQuote(BigDecimal amountDue, String currency, Instant expiresAt, String fingerprint) {}

    record ProviderSubscription(String reference, String status, Instant periodStart, Instant periodEnd,
                               boolean cancelAtPeriodEnd, long providerVersion) {}

    record ProviderHeaders(String signature, String timestamp, String accountKey) {}

    /**
     * A verified provider event. The last six fields are read from a subscription object and are null or false for
     * any other: the command that started the checkout, the provider's customer and price, the period and the cancel flag.
     */
    record NormalizedWebhook(String providerEventId, String objectReference, long objectVersion,
                             String eventType, String status, Instant occurredAt,
                             String commandId, String customerReference, String priceReference,
                             Instant periodStart, Instant periodEnd, boolean cancelAtPeriodEnd) {
        public NormalizedWebhook(String providerEventId, String objectReference, long objectVersion,
                                 String eventType, String status, Instant occurredAt) {
            this(providerEventId, objectReference, objectVersion, eventType, status, occurredAt, null, null, null, null, null, false);
        }
    }
}
