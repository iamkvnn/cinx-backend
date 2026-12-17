package com.cinx.commerce.catalog.application.query;

import java.math.BigDecimal;

/** What a price charges: the amount per {@code intervalCount} units of {@code billingInterval} (MONTH or YEAR). */
public record PriceTerms(BigDecimal amount, String billingInterval, int intervalCount) {

    /** The amount spread over one month, so a yearly and a monthly price of one plan can be ranked. */
    public BigDecimal perMonth() {
        int months = ("YEAR".equalsIgnoreCase(billingInterval) ? 12 : 1) * Math.max(1, intervalCount);
        return amount.divide(BigDecimal.valueOf(months), 2, java.math.RoundingMode.HALF_UP);
    }
}
