package com.cinx.commerce.shared.infrastructure.messaging;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** The outbox row a domain event becomes: routing key, aggregate type, and an eventId stamped into the payload. */
@ExtendWith(MockitoExtension.class)
class CommerceEventPublisherTest {
    @Mock private CommerceOutboxRepository repository;
    private final Clock clock = Clock.fixed(Instant.parse("2026-12-01T00:00:00Z"), ZoneOffset.UTC);

    private CommerceOutbox publish(String type) {
        new CommerceEventPublisher(repository, new ObjectMapper(), clock).publish(type, "agg-1", Map.of("k", "v"));
        ArgumentCaptor<CommerceOutbox> captor = ArgumentCaptor.forClass(CommerceOutbox.class);
        verify(repository).save(captor.capture());
        return captor.getValue();
    }

    @Test
    void orderPaid_routesToCommerceOrderPaid() {
        CommerceOutbox row = publish("CommerceOrderPaid");

        assertThat(row.getRoutingKey()).isEqualTo("commerce.order.paid");
        assertThat(row.getAggregateType()).isEqualTo("CommerceOrder");
        assertThat(row.getExchangeName()).isEqualTo("cinx.domain.events");
        assertThat(row.getPayloadJson()).contains("\"k\":\"v\"").contains("\"eventId\":\"" + row.getEventId() + "\"");
    }

    @Test
    void wishlistEvents_useTheWishlistRoutingKeysAndAggregate() {
        assertThat(publish("CommerceWishlistAdded").getRoutingKey()).isEqualTo("commerce.wishlist.added");
    }

    @Test
    void wishlistRemoved_routesToRemoved() {
        assertThat(publish("CommerceWishlistRemoved").getRoutingKey()).isEqualTo("commerce.wishlist.removed");
    }

    @Test
    void unknownEvent_fallsBackToGenericRoutingAndAggregate() {
        CommerceOutbox row = publish("Something");

        assertThat(row.getRoutingKey()).isEqualTo("commerce.event");
        assertThat(row.getAggregateType()).isEqualTo("Commerce");
    }

    @Test
    void entitlementChange_isAnEntitlementAggregateWithExplicitExchange() {
        new CommerceEventPublisher(repository, new ObjectMapper(), clock).publish("x.ex", "rk", 2,
                "commerce.subscription.entitlements.changed", "s1", Map.of(), Map.of("h", 1));
        ArgumentCaptor<CommerceOutbox> captor = ArgumentCaptor.forClass(CommerceOutbox.class);
        verify(repository).save(captor.capture());

        assertThat(captor.getValue().getAggregateType()).isEqualTo("SubjectEntitlement");
        assertThat(captor.getValue().getExchangeName()).isEqualTo("x.ex");
        assertThat(captor.getValue().getEventVersion()).isEqualTo(2);
        assertThat(captor.getValue().getHeadersJson()).isEqualTo("{\"h\":1}");
    }

    @Test
    void unserializablePayload_failsLoudlyWithoutSavingARow() throws Exception {
        ObjectMapper broken = mock(ObjectMapper.class);
        when(broken.writeValueAsString(org.mockito.ArgumentMatchers.any()))
                .thenThrow(new com.fasterxml.jackson.core.JsonProcessingException("boom") { });

        assertThatThrownBy(() -> new CommerceEventPublisher(repository, broken, clock).publish("E", "a", Map.of()))
                .isInstanceOf(IllegalStateException.class);
        org.mockito.Mockito.verifyNoInteractions(repository);
    }
}
