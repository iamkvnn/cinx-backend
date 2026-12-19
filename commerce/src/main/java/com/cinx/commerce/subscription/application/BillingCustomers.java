package com.cinx.commerce.subscription.application;

import java.util.Optional;

/** The account's customer at the billing provider, one per account, shared by plan subscriptions and one-time course payments. */
public interface BillingCustomers {
    /**
     * The customer id, created on first use and reused afterwards; empty while billing is off or has no provider.
     *
     * @param email the account's email, kept on the customer so the hosted checkout does not ask for it
     */
    Optional<String> customerFor(String userId, String email);
}
