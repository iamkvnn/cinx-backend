package com.cinx.commerce.payment.api.dto;

import com.cinx.commerce.payment.domain.PaymentClient;
import com.cinx.commerce.payment.domain.PaymentProviderName;
import jakarta.validation.constraints.NotNull;

/** @param client the app paying; absent means {@code WEB} */
public record CreatePaymentRequest(@NotNull PaymentProviderName provider, PaymentClient client) {
    public CreatePaymentRequest {
        if (client == null) client = PaymentClient.WEB;
    }
}
