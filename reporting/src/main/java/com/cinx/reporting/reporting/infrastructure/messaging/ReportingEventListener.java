package com.cinx.reporting.reporting.infrastructure.messaging;

import com.cinx.reporting.reporting.infrastructure.persistence.AccountProjection;
import com.cinx.reporting.reporting.infrastructure.persistence.CourseTitleProjection;
import com.cinx.reporting.reporting.infrastructure.persistence.CourseTitleProjectionRepository;
import com.cinx.reporting.reporting.infrastructure.persistence.EnrollmentProjection;
import com.cinx.reporting.reporting.infrastructure.persistence.OrderLineProjection;
import com.cinx.reporting.reporting.infrastructure.persistence.OrderLineProjectionRepository;
import com.cinx.reporting.reporting.infrastructure.persistence.OrderProjection;
import com.cinx.reporting.reporting.infrastructure.persistence.AccountProjectionRepository;
import com.cinx.reporting.reporting.infrastructure.persistence.EnrollmentProjectionRepository;
import com.cinx.reporting.reporting.infrastructure.persistence.OrderProjectionRepository;
import com.cinx.reporting.shared.infrastructure.messaging.InboxMessage;
import com.cinx.reporting.shared.infrastructure.messaging.InboxMessageRepository;
import com.cinx.common.messaging.InboxGuard;
import lombok.RequiredArgsConstructor;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.support.AmqpHeaders;
import org.springframework.messaging.handler.annotation.Header;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

@Component
@RequiredArgsConstructor
public class ReportingEventListener {
    private final AccountProjectionRepository accounts;
    private final OrderProjectionRepository orders;
    private final EnrollmentProjectionRepository enrollments;
    private final OrderLineProjectionRepository orderLines;
    private final CourseTitleProjectionRepository courseTitles;
    private final InboxMessageRepository inbox;

    @RabbitListener(queues = "reporting.auth.queue")
    @Transactional
    public void auth(Map<String, Object> event, @Header(AmqpHeaders.MESSAGE_ID) String eventId) {
        processOnce(eventId, () -> {
            String userId = value(event, "userId");
            AccountProjection account = accounts.findById(userId)
                    .orElseGet(() -> AccountProjection.builder().userId(userId).build());
            if (event.get("changedAt") != null) {
                LocalDateTime changedAt = LocalDateTime.ofInstant(Instant.parse(value(event, "changedAt")), ZoneOffset.UTC);
                if (account.getChangedAt() != null && !changedAt.isAfter(account.getChangedAt())) return;
                account.setChangedAt(changedAt);
                account.setRolesJson(String.valueOf(event.get("roles")));
            }
            if (event.get("status") != null) account.setStatus(value(event, "status"));
            if (event.get("role") != null) account.setRole(value(event, "role"));
            account.setUpdatedAt(LocalDateTime.now());
            accounts.save(account);
        });
    }

    @RabbitListener(queues = "reporting.commerce.queue")
    @Transactional
    public void commerce(Map<String, Object> event, @Header(AmqpHeaders.MESSAGE_ID) String eventId) {
        processOnce(eventId, () -> {
            String orderId = value(event, "orderId");
            LocalDateTime now = LocalDateTime.now(java.time.ZoneOffset.UTC);
            OrderProjection order = orders.findById(orderId)
                    .orElseGet(() -> OrderProjection.builder().orderId(orderId).build());
            order.setUserId(value(event, "userId"));
            BigDecimal totalAmount = number(event.get("totalAmount"));
            order.setTotalPrice(event.get("originalAmount") == null ? totalAmount : number(event.get("originalAmount")));
            order.setDiscounted(event.get("discountAmount") == null ? BigDecimal.ZERO : number(event.get("discountAmount")));
            order.setStatus("PAID");
            order.setOrderDate(now);
            if (order.getPlacedAt() == null) order.setPlacedAt(now);
            order.setPaidAt(now);
            order.setPlatformFee(storeLines(orderId, event.get("items")));
            order.setUpdatedAt(now);
            orders.save(order);
        });
    }

    /** An order placed and waiting, or cancelled; a paid order is never taken back to either. */
    @RabbitListener(queues = "reporting.order-status.queue")
    @Transactional
    public void orderStatus(Map<String, Object> event, @Header(AmqpHeaders.MESSAGE_ID) String eventId) {
        processOnce(eventId, () -> {
            String orderId = value(event, "orderId");
            LocalDateTime now = LocalDateTime.now(java.time.ZoneOffset.UTC);
            OrderProjection order = orders.findById(orderId)
                    .orElseGet(() -> OrderProjection.builder().orderId(orderId).build());
            if ("PAID".equals(order.getStatus())) return;
            order.setUserId(value(event, "userId"));
            order.setStatus(value(event, "status"));
            if (order.getTotalPrice() == null) order.setTotalPrice(number(event.get("totalAmount")));
            if (order.getDiscounted() == null) order.setDiscounted(BigDecimal.ZERO);
            if (order.getPlacedAt() == null) order.setPlacedAt(now);
            if (order.getOrderDate() == null) order.setOrderDate(now);
            order.setUpdatedAt(now);
            orders.save(order);
        });
    }

    /** The latest title of each course that is on sale, for the rankings. */
    @RabbitListener(queues = "reporting.course.queue")
    @Transactional
    public void courseTitle(Map<String, Object> event, @Header(AmqpHeaders.MESSAGE_ID) String eventId) {
        processOnce(eventId, () -> courseTitles.save(CourseTitleProjection.builder()
                .courseId(value(event, "courseId")).title(value(event, "title")).updatedAt(LocalDateTime.now()).build()));
    }

    /** Replaces the order's lines; returns the platform's share of the order, or null when a line has no fee recorded. */
    @SuppressWarnings("unchecked")
    private BigDecimal storeLines(String orderId, Object items) {
        orderLines.deleteByOrderId(orderId);
        if (!(items instanceof List<?> list)) return null;
        BigDecimal fee = BigDecimal.ZERO;
        boolean complete = true;
        for (Object raw : list) {
            Map<String, Object> item = (Map<String, Object>) raw;
            String courseId = value(item, "courseId");
            BigDecimal price = number(item.get("price"));
            BigDecimal allocated = item.get("allocatedAmount") == null ? price : number(item.get("allocatedAmount"));
            BigDecimal percent = item.get("platformFeePercent") == null ? BigDecimal.ZERO : number(item.get("platformFeePercent"));
            if (item.get("platformFeePercent") == null) complete = false;
            fee = fee.add(allocated.multiply(percent).divide(BigDecimal.valueOf(100), 2, java.math.RoundingMode.HALF_UP));
            orderLines.save(OrderLineProjection.builder().id(orderId + ":" + courseId).orderId(orderId).courseId(courseId)
                    .title(String.valueOf(item.get("title"))).allocatedAmount(allocated).platformFeePercent(percent).build());
        }
        return complete ? fee : null;
    }

    @RabbitListener(queues = "reporting.user.queue")
    @Transactional
    public void user(Map<String, Object> event,
                     @Header(AmqpHeaders.MESSAGE_ID) String eventId,
                     @Header(AmqpHeaders.RECEIVED_ROUTING_KEY) String routingKey) {
        processOnce(eventId, () -> {
            String userId = value(event, "userId");
            AccountProjection account = accounts.findById(userId)
                    .orElseGet(() -> AccountProjection.builder().userId(userId).status("ACTIVE").build());
            account.setRole(switch (routingKey) {
                case "user.instructor.verified" -> "INSTRUCTOR";
                case "user.instructor.application.submitted" -> "INSTRUCTOR_APPLICANT";
                case "user.instructor.rejected", "user.instructor.terminated" -> "STUDENT";
                default -> account.getRole();
            });
            account.setUpdatedAt(LocalDateTime.now());
            accounts.save(account);
        });
    }

    @RabbitListener(queues = "reporting.learning.queue")
    @Transactional
    public void enrollment(Map<String, Object> event, @Header(AmqpHeaders.MESSAGE_ID) String eventId) {
        processOnce(eventId, () -> {
            String userId = value(event, "userId");
            String courseId = value(event, "courseId");
            enrollments.save(EnrollmentProjection.builder()
                    .id(userId + ":" + courseId)
                    .userId(userId)
                    .courseId(courseId)
                    .grantedAt(date(event.get("grantedAt")))
                    .build());
        });
    }

    private void processOnce(String eventId, Runnable handler) {
        if (!InboxGuard.claim(() -> inbox.saveAndFlush(InboxMessage.builder()
                .messageId(eventId)
                .processedAt(LocalDateTime.now())
                .build()))) {
            return;
        }
        handler.run();
    }

    private String value(Map<String, Object> event, String key) {
        Object value = event.get(key);
        if (value == null) throw new IllegalArgumentException("Missing event field: " + key);
        return String.valueOf(value);
    }

    private BigDecimal number(Object value) {
        if (value == null) throw new IllegalArgumentException("Missing monetary event field");
        return value instanceof BigDecimal decimal ? decimal : new BigDecimal(String.valueOf(value));
    }

    private LocalDateTime date(Object value) {
        return value == null ? LocalDateTime.now() : LocalDateTime.parse(String.valueOf(value));
    }
}
