package com.cinx.auth.account.application.port;

import com.cinx.auth.account.domain.EmailCodePurpose;

import java.time.Instant;

/** Port: asks the notification service to mail a code. Written in the caller's transaction. */
public interface MailCodeSender {
    void send(String accountId, String email, String displayName, EmailCodePurpose purpose, String code,
              String locale, Instant expiresAt);
}
