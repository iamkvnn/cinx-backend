package com.cinx.commerce.payment.application;

import com.cinx.commerce.payment.application.query.PaymentLink;
import com.cinx.commerce.payment.domain.PaymentClient;
import com.cinx.commerce.payment.domain.PaymentProviderName;

public interface IOrderPaymentService {
    /**
     * Issues, or reuses, a payment link for the caller's own pending order.
     *
     * @param email the account's email; Stripe gets it on the account's customer, so its page does not ask
     */
    PaymentLink createPayment(String userId, String orderId, PaymentProviderName provider, PaymentClient client, String customerIp,
                              String email);

    default PaymentLink createPayment(String userId, String orderId, PaymentProviderName provider, PaymentClient client, String customerIp) {
        return createPayment(userId, orderId, provider, client, customerIp, null);
    }
}
