package com.cinx.commerce.payment.infrastructure.persistence;

import com.cinx.commerce.payment.domain.PaymentAttemptStatus;
import com.cinx.commerce.payment.domain.PaymentProviderName;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.Optional;
import com.cinx.commerce.payment.domain.PaymentClient;

interface PaymentAttemptJpaRepository extends JpaRepository<PaymentAttemptJpaEntity, String> {
    Optional<PaymentAttemptJpaEntity> findByProviderAndProviderReference(PaymentProviderName provider, String providerReference);

    Optional<PaymentAttemptJpaEntity> findFirstByOrderIdAndProviderAndClientAndStatusAndExpiresAtAfterOrderByCreatedAtDesc(
            String orderId, PaymentProviderName provider, PaymentClient client, PaymentAttemptStatus status, LocalDateTime now);

    Optional<PaymentAttemptJpaEntity> findFirstByOrderIdAndProviderAndStatusAndExpiresAtAfterOrderByCreatedAtDesc(
            String orderId, PaymentProviderName provider, PaymentAttemptStatus status, LocalDateTime now);
}
