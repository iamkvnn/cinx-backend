package com.cinx.commerce.voucher.application;

import com.cinx.commerce.shared.domain.DiscountType;
import com.cinx.commerce.voucher.domain.Voucher;
import com.cinx.commerce.voucher.domain.VoucherCalculation;

import com.cinx.commerce.catalog.application.query.SellableCourseView;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import org.springframework.stereotype.Component;
import java.time.*;
import java.util.List;
import java.math.BigDecimal;
import java.math.RoundingMode;

@Component
public class VoucherPolicy {
    private final Clock clock;

    public VoucherPolicy(Clock clock) { this.clock = clock; }

    public VoucherCalculation calculate(Voucher voucher, List<SellableCourseView> courses) {
        validateAvailability(voucher);
        if (courses.isEmpty()) throw new BadRequestException("Cart is empty");
        BigDecimal subtotal = courses.stream().map(SellableCourseView::price)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        if (courses.size() < voucher.getMinimumEligibleItems()
                || subtotal.compareTo(voucher.getMinimumEligibleAmount()) < 0)
            throw new BadRequestException(ErrorCode.VOUCHER_MIN_PURCHASE_NOT_MET, "Voucher minimum eligible purchase is not met");
        BigDecimal discount = voucher.getDiscountType() == DiscountType.FIXED
                ? voucher.getDiscountValue().min(subtotal)
                : subtotal.multiply(voucher.getDiscountValue())
                        .divide(BigDecimal.valueOf(100), 2, RoundingMode.HALF_UP)
                        .min(voucher.getMaxDiscountAmount());
        return new VoucherCalculation(subtotal, courses.size(), discount);
    }

    public void validateAvailability(Voucher voucher) {
        LocalDateTime now = LocalDateTime.now(clock);
        if (!voucher.isActive()) throw new BadRequestException(ErrorCode.VOUCHER_NOT_ACTIVE, "Voucher is not active");
        if (now.isBefore(voucher.getValidFrom()))
            throw new BadRequestException(ErrorCode.VOUCHER_NOT_ACTIVE, "Voucher is not valid yet");
        if (!now.isBefore(voucher.getValidTo()))
            throw new BadRequestException(ErrorCode.VOUCHER_EXPIRED, "Voucher has expired");
        if (voucher.getUsedCount() >= voucher.getTotalUsageLimit())
            throw new BadRequestException(ErrorCode.VOUCHER_OUT_OF_STOCK, "Voucher usage limit has been reached");
    }
}
