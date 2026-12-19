package com.cinx.commerce.payment.application;

import com.cinx.commerce.payment.domain.PaymentClient;
import com.cinx.commerce.payment.domain.PaymentProviderName;
import java.math.BigDecimal;
import java.time.Duration;
import java.time.LocalDateTime;

/** A gateway adapter that issues payment links for course orders. Domain services depend only on this. */
public interface OrderPaymentProvider {
    PaymentProviderName name();

    /** False while the gateway's keys are not configured; the order page then cannot offer it. */
    boolean available();

    /** How long a link stays payable. */
    Duration lifetime();

    /** Whether the gateway can take this amount (each has its own floor and ceiling). */
    boolean accepts(BigDecimal amount);

    CreatedPayment create(PaymentRequest request);

    /**
     * @param reference our own id for the attempt; the gateway echoes it back and the webhook finds the order by it
     * @param expiresAt when the link stops working, in business time
     * @param customerIp the payer's address, which VNPay asks for
     * @param client the app paying, which picks the return URL
     * @param customerRef the payer's customer at the gateway when it keeps one (Stripe), else null
     */
    record PaymentRequest(String reference, String orderId, BigDecimal amount, LocalDateTime expiresAt, String customerIp,
                          PaymentClient client, String customerRef) {
        public PaymentRequest(String reference, String orderId, BigDecimal amount, LocalDateTime expiresAt, String customerIp,
                              PaymentClient client) {
            this(reference, orderId, amount, expiresAt, customerIp, client, null);
        }

        public PaymentRequest withCustomer(String ref) {
            return new PaymentRequest(reference, orderId, amount, expiresAt, customerIp, client, ref);
        }

        /** A web payment. */
        public PaymentRequest(String reference, String orderId, BigDecimal amount, LocalDateTime expiresAt, String customerIp) {
            this(reference, orderId, amount, expiresAt, customerIp, PaymentClient.WEB);
        }
    }

    record CreatedPayment(String paymentUrl) {}
}
