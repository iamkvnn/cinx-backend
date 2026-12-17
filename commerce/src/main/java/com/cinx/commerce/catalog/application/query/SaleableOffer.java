package com.cinx.commerce.catalog.application.query;

/** An offer a learner may subscribe to right now; {@code priceId} and {@code providerPriceRef} (the billing provider's id of that price) are null for a free offer. */
public record SaleableOffer(String offerId, String priceId, String providerPriceRef, String eligibilityPolicyKey) {

    /** An offer whose plan has no eligibility rule beyond a signed-in account. */
    public SaleableOffer(String offerId, String priceId, String providerPriceRef) {
        this(offerId, priceId, providerPriceRef, null);
    }
}
