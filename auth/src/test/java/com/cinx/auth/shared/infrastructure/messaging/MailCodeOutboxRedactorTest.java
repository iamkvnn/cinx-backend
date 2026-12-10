package com.cinx.auth.shared.infrastructure.messaging;

import com.cinx.auth.account.domain.EmailCodePurpose;
import com.cinx.auth.account.infrastructure.messaging.MailCodePublisher;
import com.cinx.common.messaging.OutboxStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MailCodeOutboxRedactorTest {
    private final ObjectMapper json = new ObjectMapper();
    private final OutboxMessageRepository outbox = mock(OutboxMessageRepository.class);
    private final MailCodeOutboxRedactor redactor = new MailCodeOutboxRedactor(outbox, json);

    private OutboxMessage row(String eventId, String payload) {
        OutboxMessage message = new OutboxMessage();
        message.setEventId(eventId);
        message.setPayloadJson(payload);
        message.setStatus(OutboxStatus.PUBLISHED);
        return message;
    }

    @Test
    void aPublishedMailRowLosesItsPlainCodeAndKeepsTheRest() throws Exception {
        OutboxMessage published = row("e1", "{\"eventId\":\"e1\",\"email\":\"an@example.com\",\"purpose\":\"VERIFY_EMAIL\",\"code\":\"123456\",\"locale\":\"vi\"}");
        when(outbox.findTop100ByEventTypeAndStatusAndPayloadJsonContaining("AuthMailCodeRequested", OutboxStatus.PUBLISHED, "\"code\""))
                .thenReturn(List.of(published));

        assertThat(redactor.redactPublished()).isEqualTo(1);

        JsonNode payload = json.readTree(published.getPayloadJson());
        assertThat(published.getPayloadJson()).doesNotContain("123456");
        assertThat(payload.has("code")).isFalse();
        assertThat(payload.get("email").asText()).isEqualTo("an@example.com");
        assertThat(payload.get("eventId").asText()).isEqualTo("e1");
        verify(outbox).save(published);
    }

    @Test
    void onlyPublishedRowsOfTheMailEventAreLookedAtSoAPendingCodeSurvivesUntilItIsSent() {
        redactor.redactPublished();

        verify(outbox).findTop100ByEventTypeAndStatusAndPayloadJsonContaining(eq("AuthMailCodeRequested"),
                eq(OutboxStatus.PUBLISHED), anyString());
        verify(outbox, never()).findAll();
    }

    @Test
    void aRowWithoutACodeOrWithBrokenJsonIsLeftAlone() {
        OutboxMessage clean = row("e2", "{\"eventId\":\"e2\"}");
        OutboxMessage broken = row("e3", "{not json \"code\"");
        when(outbox.findTop100ByEventTypeAndStatusAndPayloadJsonContaining(anyString(), any(), anyString()))
                .thenReturn(List.of(clean, broken));

        assertThat(redactor.redactPublished()).isZero();

        verify(outbox, never()).save(any());
    }

    @Test
    void thePublisherPutsTheSameEventIdInThePayloadAndTheOutboxRowAndMatchesTheContract() {
        OutboxEventPublisher events = mock(OutboxEventPublisher.class);
        new MailCodePublisher(events).send("a1", "an@example.com", "An", EmailCodePurpose.RESET_PASSWORD, "654321", "en",
                Instant.parse("2026-11-24T10:10:00Z"));

        ArgumentCaptor<String> eventId = ArgumentCaptor.forClass(String.class);
        @SuppressWarnings("unchecked")
        ArgumentCaptor<Map<String, Object>> payload = ArgumentCaptor.forClass(Map.class);
        verify(events).enqueue(eventId.capture(), eq("Account"), eq("a1"), eq("AuthMailCodeRequested"), eq(1),
                eq("auth.mail.exchange"), eq("auth.mail.code-requested"), payload.capture(), any());
        assertThat(payload.getValue().get("eventId")).isEqualTo(eventId.getValue());
        assertThat(payload.getValue().keySet()).containsExactlyInAnyOrder("eventId", "email", "displayName", "purpose",
                "code", "locale", "expiresAt");
        assertThat(payload.getValue()).containsEntry("purpose", "RESET_PASSWORD").containsEntry("code", "654321")
                .containsEntry("expiresAt", "2026-11-24T10:10:00Z");
    }
}
