package com.cinx.commerce.shared.infrastructure.messaging;

import com.cinx.common.messaging.OutboxStatus;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CommerceOutboxRelayTest {
    final CommerceOutboxRepository repository = mock(CommerceOutboxRepository.class);
    final RabbitTemplate rabbitTemplate = mock(RabbitTemplate.class);

    @Test
    void relayPublishesRequiredDomainEventHeaders() {
        CommerceOutbox event = event("CommerceOrderPaid", "CommerceOrder", "commerce.order.paid");
        when(repository.lockPendingBatch()).thenReturn(List.of(event));
        brokerConfirms();

        new CommerceOutboxRelay(repository, rabbitTemplate, new ObjectMapper(), false).relay();

        ArgumentCaptor<Message> message = ArgumentCaptor.forClass(Message.class);
        verify(rabbitTemplate).send(eq("cinx.domain.events"), eq("commerce.order.paid"), message.capture(), any(CorrelationData.class));
        var headers = message.getValue().getMessageProperties().getHeaders();
        assertEquals("event-1", headers.get("eventId"));
        assertEquals("CommerceOrderPaid", headers.get("eventType"));
        assertEquals(1, headers.get("eventVersion"));
        assertEquals("CommerceOrder", headers.get("aggregateType"));
        assertEquals("order-1", headers.get("aggregateId"));
        assertEquals("2026-07-11T12:00", headers.get("occurredAt"));
        assertEquals(OutboxStatus.PUBLISHED, event.getStatus());
    }

    @Test
    void anEntitlementRowStaysPendingWhileItsPublicationIsSwitchedOff() {
        CommerceOutbox event = event(CommerceOutboxRelay.ENTITLEMENTS_CHANGED, "SubjectEntitlement", "commerce.subscription.entitlements.changed");
        when(repository.lockPendingBatch()).thenReturn(List.of(event));

        new CommerceOutboxRelay(repository, rabbitTemplate, new ObjectMapper(), false).relay();

        verify(rabbitTemplate, never()).send(any(), any(), any(Message.class), any(CorrelationData.class));
        assertEquals(OutboxStatus.PENDING, event.getStatus());
        assertEquals(0, event.getAttempts());
    }

    @Test
    void anEntitlementRowIsPublishedOnceTheSwitchIsOn() {
        CommerceOutbox event = event(CommerceOutboxRelay.ENTITLEMENTS_CHANGED, "SubjectEntitlement", "commerce.subscription.entitlements.changed");
        when(repository.lockPendingBatch()).thenReturn(List.of(event));
        brokerConfirms();

        new CommerceOutboxRelay(repository, rabbitTemplate, new ObjectMapper(), true).relay();

        assertEquals(OutboxStatus.PUBLISHED, event.getStatus());
    }

    @Test
    void theMigrationKeepsOldRowsPublishable() throws Exception {
        String sql = Files.readString(Path.of("src", "main", "resources", "db", "migration", "V24__commerce_outbox_common_shape.sql"));

        assertThat(sql).contains("SET id = event_id", "CHANGE COLUMN payload payload_json LONGTEXT NOT NULL",
                "next_attempt_at = COALESCE(next_attempt_at, created_at)", "WHEN 'CommerceOrderPaid' THEN 'CommerceOrder'",
                "ADD CONSTRAINT uk_commerce_outbox_event UNIQUE (event_id)");
    }

    @Test
    void theTextColumnsMatchTheCommonMapping() throws Exception {
        String sql = Files.readString(Path.of("src", "main", "resources", "db", "migration", "V25__commerce_outbox_text_columns.sql"));

        assertThat(sql).contains("MODIFY COLUMN payload_json TEXT NOT NULL", "MODIFY COLUMN headers_json TEXT");
    }

    private void brokerConfirms() {
        doAnswer(call -> {
            call.<CorrelationData>getArgument(3).getFuture().complete(new CorrelationData.Confirm(true, null));
            return null;
        }).when(rabbitTemplate).send(any(), any(), any(Message.class), any(CorrelationData.class));
    }

    private static CommerceOutbox event(String type, String aggregateType, String routingKey) {
        LocalDateTime created = LocalDateTime.parse("2026-07-11T12:00:00");
        return CommerceOutbox.builder().eventId("event-1").eventType(type).aggregateType(aggregateType)
                .aggregateId("order-1").payloadJson("{}").exchangeName("cinx.domain.events").routingKey(routingKey)
                .eventVersion(1).status(OutboxStatus.PENDING).attempts(0).createdAt(created).nextAttemptAt(created).build();
    }
}
