package com.cinx.commerce.payment.application;

import com.cinx.commerce.order.application.PayableOrders;
import com.cinx.commerce.order.application.query.PayableOrder;
import com.cinx.commerce.payment.application.query.PaymentLink;
import com.cinx.commerce.payment.domain.PaymentAttempt;
import com.cinx.commerce.payment.domain.PaymentAttemptRepository;
import com.cinx.commerce.payment.domain.PaymentAttemptStatus;
import com.cinx.commerce.payment.domain.PaymentClient;
import com.cinx.commerce.payment.domain.PaymentProviderName;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ConflictException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class OrderPaymentService implements IOrderPaymentService {
    private final PayableOrders orders;
    private final PaymentAttemptRepository attemptRepository;
    private final Map<PaymentProviderName, OrderPaymentProvider> providers = new EnumMap<>(PaymentProviderName.class);
    private final Clock clock;
    private final TransactionOperations transactions;

    public OrderPaymentService(PayableOrders orders, PaymentAttemptRepository attemptRepository,
                               List<OrderPaymentProvider> adapters, Clock clock, TransactionOperations transactions) {
        this.orders = orders;
        this.attemptRepository = attemptRepository;
        this.clock = clock;
        this.transactions = transactions;
        adapters.forEach(adapter -> providers.put(adapter.name(), adapter));
    }

    /**
     * Issues a payment link in three parts, so the order lock and the connection are not held while the gateway
     * answers: reserve the attempt, call the gateway with no transaction open, then record the link.
     */
    @Override
    public PaymentLink createPayment(String userId, String orderId, PaymentProviderName name, PaymentClient client,
                                    String customerIp) {
        Reservation reservation = transactions.execute(status -> reserve(userId, orderId, name, client, customerIp));
        if (reservation.live() != null) return reservation.live();
        PaymentAttempt attempt = reservation.attempt();
        OrderPaymentProvider.CreatedPayment created;
        try {
            created = providers.get(name).create(reservation.request());
        } catch (RuntimeException failure) {
            transactions.executeWithoutResult(status -> {
                attempt.markFailed(LocalDateTime.now(clock));
                attemptRepository.save(attempt);
            });
            throw failure;
        }
        return transactions.execute(status -> {
            attempt.markCreated(created.paymentUrl(), LocalDateTime.now(clock));
            return PaymentLink.of(attemptRepository.save(attempt));
        });
    }

    /** Under the order lock: checks the order and the gateway, then stores the attempt as CREATING. */
    private Reservation reserve(String userId, String orderId, PaymentProviderName name, PaymentClient client,
                                String customerIp) {
        // another learner's order answers 404, like the other order endpoints
        PayableOrder order = orders.lockForUser(userId, orderId)
                .orElseThrow(() -> new NotFoundException("Order not found"));
        if (order.paid()) throw new ConflictException(ErrorCode.PAYMENT_ALREADY_PAID, "Order is already paid");
        if (!order.pending()) throw new BadRequestException("Only a pending order can be paid");
        OrderPaymentProvider provider = providers.get(name);
        if (provider == null || !provider.available() || !provider.accepts(order.totalAmount())) {
            throw new BadRequestException("This payment method is not available for this order");
        }
        LocalDateTime now = LocalDateTime.now(clock);
        // an attempt does not record its client, so a mobile request never reuses a link that may return to the web
        Optional<PaymentAttempt> live = client == PaymentClient.WEB
                ? attemptRepository.findLiveAttempt(orderId, name, now) : Optional.empty();
        if (live.isPresent()) return new Reservation(PaymentLink.of(live.get()), null, null);
        if (attemptRepository.findCreatingAttempt(orderId, name, now).isPresent()) {
            throw new ConflictException(ErrorCode.PAYMENT_IN_PROGRESS, "A payment link for this order is being created");
        }
        String id = UUID.randomUUID().toString();
        // the gateways accept short alphanumeric ids; this is the attempt id without its dashes
        String reference = id.replace("-", "");
        LocalDateTime expiresAt = now.plus(provider.lifetime());
        PaymentAttempt attempt = attemptRepository.save(PaymentAttempt.builder().id(id).orderId(orderId).provider(name)
                .providerReference(reference).status(PaymentAttemptStatus.CREATING).amount(order.totalAmount())
                .paymentUrl("").expiresAt(expiresAt).createdAt(now).updatedAt(now).build());
        return new Reservation(null, attempt,
                new OrderPaymentProvider.PaymentRequest(reference, orderId, order.totalAmount(), expiresAt, customerIp, client));
    }

    /** Either a live link to hand back as it is, or a reserved attempt and the request to send for it. */
    private record Reservation(PaymentLink live, PaymentAttempt attempt, OrderPaymentProvider.PaymentRequest request) {}
}
