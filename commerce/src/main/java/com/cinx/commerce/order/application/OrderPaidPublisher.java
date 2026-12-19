package com.cinx.commerce.order.application;

import com.cinx.commerce.order.domain.CommerceOrder;
import com.cinx.commerce.shared.application.DomainEvents;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.Map;

/**
 * Records the order events (CommerceOrderPaid, CommerceOrderStatusChanged). The paid one is built the same way wherever an order becomes PAID (a provider callback, or
 * checkout of a 0đ order). Call it in the transaction that marks the order paid.
 */
@Component
@RequiredArgsConstructor
class OrderPaidPublisher {
    private final DomainEvents events;

    void publish(CommerceOrder order) {
        events.publish("CommerceOrderPaid", order.getId(), Map.of(
                "orderId", order.getId(), "userId", order.getUserId(), "totalAmount", order.getTotalAmount(),
                "originalAmount", order.getOriginalAmount(), "discountAmount", order.getDiscountAmount(),
                "items", order.getItems().stream().map(item -> Map.of(
                        "courseId", item.getCourseId(), "title", item.getTitleSnapshot(), "price", item.getPriceSnapshot(),
                        "allocatedAmount", item.getAllocatedAmount() == null ? item.getPriceSnapshot() : item.getAllocatedAmount(),
                        "platformFeePercent", item.getPlatformFeePercent() == null ? java.math.BigDecimal.ZERO : item.getPlatformFeePercent())).toList()));
    }

    /** An order that waits for payment, or was cancelled; reporting counts them against the paid ones. */
    void statusChanged(CommerceOrder order) {
        events.publish("CommerceOrderStatusChanged", order.getId(), Map.of(
                "orderId", order.getId(), "userId", order.getUserId(),
                "totalAmount", order.getTotalAmount() == null ? java.math.BigDecimal.ZERO : order.getTotalAmount(),
                "status", order.getStatus().name()));
    }
}
