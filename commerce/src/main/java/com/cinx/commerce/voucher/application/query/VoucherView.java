package com.cinx.commerce.voucher.application.query;

import com.cinx.commerce.shared.domain.DiscountType;
import com.cinx.commerce.voucher.domain.Voucher;

import java.math.BigDecimal;
import java.time.LocalDateTime;

/** A voucher as the administrators see it. */
public record VoucherView(String id, String code, DiscountType discountType, BigDecimal discountValue,
                          BigDecimal maxDiscountAmount, BigDecimal minimumEligibleAmount, int minimumEligibleItems,
                          long totalUsageLimit, long usedCount, long perUserLimit, boolean firstPurchaseOnly,
                          LocalDateTime validFrom, LocalDateTime validTo, boolean active) {

    public static VoucherView of(Voucher voucher) {
        return new VoucherView(voucher.getId(), voucher.getCode(), voucher.getDiscountType(), voucher.getDiscountValue(),
                voucher.getMaxDiscountAmount(), voucher.getMinimumEligibleAmount(), voucher.getMinimumEligibleItems(),
                voucher.getTotalUsageLimit(), voucher.getUsedCount(), voucher.getPerUserLimit(), voucher.isFirstPurchaseOnly(),
                voucher.getValidFrom(), voucher.getValidTo(), voucher.isActive());
    }
}
