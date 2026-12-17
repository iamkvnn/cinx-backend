package com.cinx.commerce.subscription.domain;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;

import java.time.LocalDateTime;

@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class SubscriptionSubject {
    private String id;
    private String subjectType;
    private String subjectReference;
    private LocalDateTime createdAt;
    /** The billing provider that holds this subject's customer, and the customer's id there; null before a first purchase. */
    private String providerCustomerProvider;
    private String providerCustomerRef;
}
