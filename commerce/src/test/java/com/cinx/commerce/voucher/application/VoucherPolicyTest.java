package com.cinx.commerce.voucher.application;

import com.cinx.commerce.shared.domain.DiscountType;
import com.cinx.commerce.voucher.domain.Voucher;
import com.cinx.commerce.voucher.domain.VoucherCalculation;

import com.cinx.commerce.catalog.application.query.SellableCourseView;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import java.time.*;
import java.util.*;
import java.math.BigDecimal;
import static org.assertj.core.api.Assertions.*;

class VoucherPolicyTest {
    private final LocalDateTime now = LocalDateTime.of(2026, 7, 11, 10, 0);
    private final VoucherPolicy policy = new VoucherPolicy(Clock.fixed(now.atZone(ZoneId.systemDefault()).toInstant(),
            ZoneId.systemDefault()));

    @Test void fixedDiscountIsLimitedToEligibleSubtotal() {
        Voucher voucher = voucher(DiscountType.FIXED, "500", null);
        VoucherCalculation result = policy.calculate(voucher, List.of(course("c1", "cat1", "i1", "300")));
        assertThat(result.discountAmount()).isEqualByComparingTo("300.00");
    }

    @Test void percentDiscountIsRoundedHalfUpAndCapped() {
        Voucher voucher = voucher(DiscountType.PERCENT, "33", "100");
        VoucherCalculation result = policy.calculate(voucher, List.of(course("c1", "cat1", "i1", "1000")));
        assertThat(result.discountAmount()).isEqualByComparingTo("100.00");
    }

    @Test void discountUsesAllSelectedCoursesAcrossCategoriesAndInstructors() {
        Voucher voucher = voucher(DiscountType.PERCENT, "10", "1000");
        VoucherCalculation result = policy.calculate(voucher, List.of(
                course("a", "cat1", "i1", "200"), course("b", "cat2", "i2", "300")));
        assertThat(result.eligibleSubtotal()).isEqualByComparingTo("500");
        assertThat(result.discountAmount()).isEqualByComparingTo("50");
    }

    @Test void validToIsExclusive() {
        Voucher voucher = voucher(DiscountType.FIXED, "50", null);
        voucher.setValidTo(now);
        assertThatThrownBy(() -> policy.calculate(voucher, List.of(course("c", "cat", "i", "100"))))
                .isInstanceOf(BadRequestException.class);
    }

    @Test void decimalPercentRoundsHalfUpToTwoPlaces() {
        Voucher voucher = voucher(DiscountType.PERCENT, "12.50", "1000.00");
        VoucherCalculation result = policy.calculate(voucher, List.of(course("c1", "cat1", "i1", "10.05")));
        assertThat(result.discountAmount()).isEqualByComparingTo("1.26");
    }

    @Test @Tag("TC-COM-03-02")
    void aVoucherThatIsOffNotYetValidExpiredOrSpentIsRefusedWithItsOwnCode() {
        assertThatThrownBy(() -> policy.validateAvailability(voucherWith(false, now.minusDays(1), now.plusDays(1), 0, 10)))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VOUCHER_NOT_ACTIVE));
        assertThatThrownBy(() -> policy.validateAvailability(voucherWith(true, now.plusDays(1), now.plusDays(2), 0, 10)))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VOUCHER_NOT_ACTIVE));
        assertThatThrownBy(() -> policy.validateAvailability(voucherWith(true, now.minusDays(2), now, 0, 10)))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VOUCHER_EXPIRED));
        assertThatThrownBy(() -> policy.validateAvailability(voucherWith(true, now.minusDays(1), now.plusDays(1), 10, 10)))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VOUCHER_OUT_OF_STOCK));
        Voucher needsTwo = voucherWith(true, now.minusDays(1), now.plusDays(1), 0, 10);
        needsTwo.setMinimumEligibleItems(2);
        assertThatThrownBy(() -> policy.calculate(needsTwo, List.of(course("c", "cat", "i", "100"))))
                .isInstanceOfSatisfying(BadRequestException.class, e -> assertThat(e.getErrorCode()).isEqualTo(ErrorCode.VOUCHER_MIN_PURCHASE_NOT_MET));
    }

    private Voucher voucherWith(boolean active, LocalDateTime from, LocalDateTime to, int used, int limit) {
        return Voucher.builder().id("v").code("CODE").discountType(DiscountType.FIXED).discountValue(new BigDecimal("50"))
                .minimumEligibleAmount(BigDecimal.ZERO).minimumEligibleItems(0).totalUsageLimit(limit).usedCount(used)
                .perUserLimit(1).validFrom(from).validTo(to).active(active).build();
    }

    private Voucher voucher(DiscountType type, String value, String max) {
        return Voucher.builder().id("v").code("CODE").discountType(type).discountValue(new BigDecimal(value))
                .maxDiscountAmount(max == null ? null : new BigDecimal(max)).minimumEligibleAmount(BigDecimal.ZERO).minimumEligibleItems(0)
                .totalUsageLimit(10).usedCount(0).perUserLimit(1).validFrom(now.minusDays(1))
                .validTo(now.plusDays(1)).active(true).build();
    }
    private SellableCourseView course(String id, String category, String instructor, String price) {
        return new SellableCourseView(id, id, new BigDecimal(price), category, instructor, true);
    }
}
