package com.cinx.commerce.catalog.application;

import com.cinx.commerce.catalog.application.query.PlanFeatureGrant;
import com.cinx.commerce.catalog.application.query.PlanVersionRef;
import com.cinx.commerce.catalog.application.query.PriceTerms;
import com.cinx.commerce.catalog.application.query.ProviderOffer;
import com.cinx.commerce.catalog.application.query.SaleableOffer;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

/** What the subscriptions may ask the plan catalog. */
public interface PlanCatalogLookup {
    /**
     * The offer when it can be bought at {@code now}: active, inside its sales window, on a published version of an
     * active plan, and with a reconciled price when it is not free.
     *
     * @throws com.cinx.common.exception.ForbiddenException with PLAN_OR_PRICE_UNAVAILABLE and the reason otherwise
     */
    SaleableOffer resolveSaleableOffer(String offerId, LocalDateTime now);

    /** The active offer of a price the billing provider knows; no sales window is applied, since the payment is already made. */
    Optional<ProviderOffer> offerForProviderPrice(String providerPriceRef);

    /** What the price charges, to tell an upgrade from a downgrade or a change of cycle. */
    Optional<PriceTerms> priceTerms(String priceId);

    /** The code of the plan an offer sells, whatever the offer's sales window. */
    Optional<String> planCodeOfOffer(String offerId);

    /** The code of the plan a plan version belongs to. */
    Optional<String> planCodeOfVersion(String planVersionId);

    boolean planExists(String planCode);

    /** The merge rule of each given feature that names one (SUM, MAX, ANY_TRUE); a feature without one is absent and takes its type's default. */
    java.util.Map<String, String> compositionOf(java.util.Collection<String> featureKeys);

    Optional<PlanVersionRef> findVersion(String planCode, long versionNumber);

    /** The highest published version of a plan, whatever its number. */
    Optional<PlanVersionRef> latestPublished(String planCode);

    /** What the plan version grants, in feature-key order. */
    List<PlanFeatureGrant> grantsOf(String planVersionId);

    Optional<PlanVersionRef> versionById(String planVersionId);
}
