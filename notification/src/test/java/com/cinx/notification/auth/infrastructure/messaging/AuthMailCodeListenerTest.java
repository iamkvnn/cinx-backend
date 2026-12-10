package com.cinx.notification.auth.infrastructure.messaging;

import com.cinx.notification.auth.application.AuthMailCodeService;
import com.cinx.notification.auth.infrastructure.messaging.AuthMailCodeRequestedEvent.Purpose;
import com.cinx.notification.shared.infrastructure.messaging.IdempotencyService;
import com.rabbitmq.client.Channel;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.doThrow;

@ExtendWith(MockitoExtension.class)
class AuthMailCodeListenerTest {

    @Mock AuthMailCodeService service;
    @Mock IdempotencyService idempotencyService;
    @Mock Channel channel;
    AuthMailCodeListener listener;

    @BeforeEach
    void setUp() {
        listener = new AuthMailCodeListener(service, idempotencyService);
    }

    private AuthMailCodeRequestedEvent event(String eventId) {
        return new AuthMailCodeRequestedEvent(eventId, "nolan@example.com", "Nolan", Purpose.RESET_PASSWORD,
                "123456", "en", Instant.parse("2026-11-24T10:10:00Z"));
    }

    @Test
    void sendsMarksInboxThenAcks() throws Exception {
        AuthMailCodeRequestedEvent event = event("evt-1");

        listener.handle(event, channel, 7L);

        InOrder order = inOrder(service, idempotencyService, channel);
        order.verify(service).send(event);
        order.verify(idempotencyService).markSuccess("evt-1");
        order.verify(channel).basicAck(7L, false);
    }

    @Test
    void duplicateEventIdIsAckedWithoutSending() throws Exception {
        when(idempotencyService.isProcessed("evt-1")).thenReturn(true);

        listener.handle(event("evt-1"), channel, 7L);

        verify(service, never()).send(any());
        verify(idempotencyService, never()).markSuccess(any());
        verify(channel).basicAck(7L, false);
    }

    @Test
    void failedSendIsNackedWithoutRequeueAndNotMarked() throws Exception {
        doThrow(new RuntimeException("smtp down")).when(service).send(any());

        listener.handle(event("evt-1"), channel, 7L);

        verify(idempotencyService, never()).markSuccess(any());
        verify(channel).basicNack(7L, false, false);
        verify(channel, never()).basicAck(7L, false);
    }

    @Test
    void missingEventIdGoesToDeadLetter() throws Exception {
        listener.handle(event(" "), channel, 7L);

        verify(service, never()).send(any());
        verify(channel).basicNack(7L, false, false);
    }
}
