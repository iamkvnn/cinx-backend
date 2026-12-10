package com.cinx.auth.account.infrastructure.messaging;

import com.cinx.auth.account.application.port.MailCodeSender;
import com.cinx.auth.account.domain.EmailCodePurpose;
import com.cinx.auth.shared.infrastructure.messaging.OutboxEventPublisher;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** Writes AuthMailCodeRequested v1 to the outbox, in the transaction that stores the code. */
@Component
@RequiredArgsConstructor
public class MailCodePublisher implements MailCodeSender {
    static final String EXCHANGE = "auth.mail.exchange";
    static final String ROUTING_KEY = "auth.mail.code-requested";

    private final OutboxEventPublisher outbox;

    @Override
    @Transactional
    public void send(String accountId, String email, String displayName, EmailCodePurpose purpose, String code,
                     String locale, Instant expiresAt) {
        String eventId = UUID.randomUUID().toString();
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("eventId", eventId);
        payload.put("email", email);
        payload.put("displayName", displayName);
        payload.put("purpose", purpose.name());
        payload.put("code", code);
        payload.put("locale", locale);
        payload.put("expiresAt", expiresAt.toString());
        outbox.enqueue(eventId, "Account", accountId, "AuthMailCodeRequested", 1, EXCHANGE, ROUTING_KEY, payload, Map.of());
    }
}
