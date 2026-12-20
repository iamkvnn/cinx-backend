package com.cinx.commerce.payment.domain;

import java.time.LocalDateTime;
import java.util.Optional;

/** Port: where the payment links issued for orders are stored. */
public interface PaymentAttemptRepository {
    Optional<PaymentAttempt> findByProviderAndProviderReference(PaymentProviderName provider, String providerReference);

    /** The newest link for this order, gateway and app that a customer can still use. */
    Optional<PaymentAttempt> findLiveAttempt(String orderId, PaymentProviderName provider, PaymentClient client, LocalDateTime now);

    /** An attempt for this order and gateway whose link the gateway has not answered yet, and that has not expired. */
    Optional<PaymentAttempt> findCreatingAttempt(String orderId, PaymentProviderName provider, LocalDateTime now);

    PaymentAttempt save(PaymentAttempt attempt);
}
