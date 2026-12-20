package com.cinx.commerce.order.application;

import com.cinx.commerce.order.domain.CommerceOrderItem;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;

/**
 * Splits an order's discount across all order lines, in proportion to their list price, rounded HALF_UP to
 * the cent; the last line takes the rounding remainder so the shares add up to the discount exactly.
 */
public final class OrderLineShares {
    private OrderLineShares() {
    }

    static void allocate(List<CommerceOrderItem> items, BigDecimal discount, BigDecimal feePercent) {
        BigDecimal subtotal = items.stream().map(CommerceOrderItem::getPriceSnapshot).reduce(BigDecimal.ZERO, BigDecimal::add);
        BigDecimal remaining = discount == null ? BigDecimal.ZERO : discount;
        for (CommerceOrderItem item : items) {
            item.setPlatformFeePercent(feePercent);
            item.setAllocatedAmount(item.getPriceSnapshot());
        }
        if (remaining.signum() <= 0 || subtotal.signum() <= 0) {
            return;
        }
        BigDecimal total = remaining;
        for (int i = 0; i < items.size(); i++) {
            CommerceOrderItem item = items.get(i);
            BigDecimal share = i == items.size() - 1
                    ? remaining
                    : total.multiply(item.getPriceSnapshot()).divide(subtotal, 2, RoundingMode.HALF_UP);
            share = share.min(item.getPriceSnapshot()).min(remaining);
            item.setAllocatedAmount(item.getPriceSnapshot().subtract(share));
            remaining = remaining.subtract(share);
        }
    }
}
