package com.cinx.notification.auth.application;

import com.cinx.notification.auth.infrastructure.messaging.AuthMailCodeRequestedEvent;
import com.cinx.notification.dispatch.application.INotificationDispatchService;
import com.cinx.notification.notification.infrastructure.messaging.context.NotificationContext;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.util.List;
import java.util.Map;

/** Mails the code from an `AuthMailCodeRequested` event; email only, no in-app row, no push. */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthMailCodeService {

    private final INotificationDispatchService dispatchService;
    private final AuthMailCodeMessages messages;
    private final Clock clock;

    /** Returns true when a mail was sent, false when the code had already expired. */
    public boolean send(AuthMailCodeRequestedEvent event) {
        if (event.expiresAt() == null || !event.expiresAt().isAfter(clock.instant())) {
            log.warn("Skipping expired auth mail code, eventId={}, purpose={}, to={}",
                    event.eventId(), event.purpose(), maskEmail(event.email()));
            return false;
        }
        AuthMailCodeMessages.Mail mail = messages.build(event.purpose(), event.locale(), event.displayName(), event.code());
        dispatchService.dispatch(NotificationContext.builder()
                .channels(List.of("EMAIL"))
                .emailPayload(Map.of("to", event.email(), "subject", mail.subject(), "body", mail.htmlBody()))
                .build());
        log.info("Sent auth mail code, eventId={}, purpose={}, to={}",
                event.eventId(), event.purpose(), maskEmail(event.email()));
        return true;
    }

    /** `nolan@example.com` becomes `n***@example.com`. */
    static String maskEmail(String email) {
        if (email == null || email.isBlank()) {
            return "***";
        }
        int at = email.indexOf('@');
        return at <= 0 ? "***" : email.charAt(0) + "***" + email.substring(at);
    }
}
