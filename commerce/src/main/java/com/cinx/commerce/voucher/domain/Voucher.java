package com.cinx.commerce.voucher.domain;

import com.cinx.commerce.shared.domain.DiscountType;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** Discount terms and usage limits for an order. */
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class Voucher {
    private String id;
    private String code;
    private DiscountType discountType;
    private BigDecimal discountValue;
    private BigDecimal maxDiscountAmount;
    private BigDecimal minimumEligibleAmount;
    private int minimumEligibleItems;
    private long totalUsageLimit;
    private long usedCount;
    private long perUserLimit;
    private boolean firstPurchaseOnly;
    private LocalDateTime validFrom;
    private LocalDateTime validTo;
    private boolean active;

    /** One more use of the voucher has been consumed by an order. */
    public void recordUse() {
        usedCount++;
    }
}
