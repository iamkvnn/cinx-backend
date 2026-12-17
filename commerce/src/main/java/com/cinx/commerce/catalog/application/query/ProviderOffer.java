package com.cinx.commerce.catalog.application.query;

/** The offer a billing provider's price belongs to; what a paid checkout is activated on. */
public record ProviderOffer(String offerId, String planVersionId, String priceId) {
}
