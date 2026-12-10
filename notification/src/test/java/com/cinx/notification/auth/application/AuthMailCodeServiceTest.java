package com.cinx.notification.auth.application;

import com.cinx.notification.auth.infrastructure.messaging.AuthMailCodeRequestedEvent;
import com.cinx.notification.auth.infrastructure.messaging.AuthMailCodeRequestedEvent.Purpose;
import com.cinx.notification.dispatch.application.INotificationDispatchService;
import com.cinx.notification.notification.infrastructure.messaging.context.NotificationContext;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class AuthMailCodeServiceTest {

    static final Instant NOW = Instant.parse("2026-11-24T10:00:00Z");

    @Mock INotificationDispatchService dispatchService;
    AuthMailCodeService service;

    @BeforeEach
    void setUp() {
        service = new AuthMailCodeService(dispatchService, new AuthMailCodeMessages(), Clock.fixed(NOW, ZoneOffset.UTC));
    }

    private AuthMailCodeRequestedEvent event(Instant expiresAt) {
        return new AuthMailCodeRequestedEvent("evt-1", "nolan@example.com", "Nolan", Purpose.VERIFY_EMAIL,
                "123456", "vi", expiresAt);
    }

    @Test
    void sendsOnlyAnEmail() {
        boolean sent = service.send(event(NOW.plusSeconds(600)));

        ArgumentCaptor<NotificationContext> ctx = ArgumentCaptor.forClass(NotificationContext.class);
        verify(dispatchService).dispatch(ctx.capture());
        assertThat(sent).isTrue();
        assertThat(ctx.getValue().channels()).containsExactly("EMAIL");
        assertThat(ctx.getValue().inAppPayload()).isNull();
        assertThat(ctx.getValue().pushPayload()).isNull();
        assertThat(ctx.getValue().emailPayload())
                .containsEntry("to", "nolan@example.com")
                .containsEntry("subject", "Mã xác minh Cinx: 123456");
    }

    @Test
    void expiredCodeIsSkipped() {
        assertThat(service.send(event(NOW.minusSeconds(1)))).isFalse();
        assertThat(service.send(event(NOW))).isFalse();

        verify(dispatchService, never()).dispatch(any());
    }

    @Test
    void emailIsMasked() {
        assertThat(AuthMailCodeService.maskEmail("nolan@example.com")).isEqualTo("n***@example.com");
        assertThat(AuthMailCodeService.maskEmail("@example.com")).isEqualTo("***");
        assertThat(AuthMailCodeService.maskEmail(null)).isEqualTo("***");
    }
}
