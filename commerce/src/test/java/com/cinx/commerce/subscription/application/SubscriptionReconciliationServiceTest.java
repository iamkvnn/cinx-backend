package com.cinx.commerce.subscription.application;

import com.cinx.commerce.catalog.application.PlanCatalogLookup;
import com.cinx.commerce.subscription.domain.CommerceSubscription;
import com.cinx.commerce.subscription.domain.CommerceSubscriptionRepository;
import com.cinx.commerce.subscription.domain.CurrentSubscriptionPointerRepository;
import com.cinx.commerce.subscription.domain.SubscriptionSubjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.transaction.support.TransactionOperations;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class SubscriptionReconciliationServiceTest {
    static final Instant NOW = Instant.parse("2026-10-07T03:00:00Z");

    @Mock CommerceSubscriptionRepository subscriptions;
    @Mock SubscriptionSubjectRepository subjects;
    @Mock AuthEligibility eligibility;
    @Mock PlanCatalogLookup plans;
    @Mock ObjectProvider<BillingProvider> providers;
    @Mock BillingProvider provider;
    @Mock EntitlementSnapshots snapshots;
    @Mock CurrentSubscriptionPointerRepository pointers;
    SubscriptionReconciliationService service;

    @BeforeEach
    void setUp() {
        service = new SubscriptionReconciliationService(subscriptions, subjects, eligibility, plans, providers, snapshots,
                Clock.fixed(NOW, ZoneOffset.UTC), TransactionOperations.withoutTransaction(), pointers);
        lenient().when(providers.getIfAvailable()).thenReturn(provider);
    }

    @Test
    void aProviderFailureOnOneSubscriptionDoesNotStopTheNext() {
        CommerceSubscription broken = subscription("sub-1", "ref-1");
        CommerceSubscription fine = subscription("sub-2", "ref-2");
        when(subscriptions.findReconcilable()).thenReturn(List.of(broken, fine));
        when(provider.fetchSubscription("ref-1")).thenThrow(new IllegalStateException("provider down"));
        when(provider.fetchSubscription("ref-2")).thenReturn(remote(5, "active"));
        when(subscriptions.findById("sub-2")).thenReturn(Optional.of(fine));

        service.reconcile();

        verify(subscriptions).save(fine);
        verify(subscriptions, never()).save(broken);
        verify(snapshots).publish(eq("s1"), any());
        assertThat(fine.getBillingStatus()).isEqualTo("ACTIVE");
        assertThat(fine.getProviderObjectVersion()).isEqualTo(5);
    }

    @Test
    void aProviderVersionAlreadyAppliedChangesNothing() {
        CommerceSubscription current = subscription("sub-1", "ref-1");
        current.setProviderObjectVersion(5);
        when(subscriptions.findReconcilable()).thenReturn(List.of(current));
        when(provider.fetchSubscription("ref-1")).thenReturn(remote(5, "active"));

        service.reconcile();

        verify(subscriptions, never()).save(any());
        verify(snapshots, never()).publish(any(), any());
    }

    private static BillingProvider.ProviderSubscription remote(long version, String status) {
        return new BillingProvider.ProviderSubscription("ref", status, null, null, false, version);
    }

    private static CommerceSubscription subscription(String id, String providerRef) {
        return CommerceSubscription.builder().id(id).subjectId("s1").planVersionId("pv1").billingStatus("PENDING")
                .accessStatus("INELIGIBLE").providerSubscriptionRef(providerRef).aggregateVersion(1).build();
    }
}
