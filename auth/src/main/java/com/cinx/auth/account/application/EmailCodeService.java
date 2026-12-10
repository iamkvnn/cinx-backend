package com.cinx.auth.account.application;

import com.cinx.auth.account.application.port.CodeGenerator;
import com.cinx.auth.account.application.port.CodeHasher;
import com.cinx.auth.account.application.port.MailCodeSender;
import com.cinx.auth.account.domain.Account;
import com.cinx.auth.account.domain.EmailCode;
import com.cinx.auth.account.domain.EmailCodePurpose;
import com.cinx.auth.account.domain.EmailCodeRepository;
import com.cinx.auth.shared.application.AuthException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** Issues and checks the 6-digit email codes (BR-OA-04). Runs inside the caller's transaction. */
@Service
@RequiredArgsConstructor
public class EmailCodeService {
    private final EmailCodeRepository codes;
    private final CodeHasher hasher;
    private final CodeGenerator generator;
    private final MailCodeSender sender;
    private final Clock clock;

    /**
     * Voids any live code, stores a new one and queues the mail.
     *
     * @param strict true throws RESEND_TOO_SOON inside the 60-second window; false skips quietly and returns false
     */
    public boolean issue(Account account, EmailCodePurpose purpose, String locale, boolean strict) {
        Instant now = clock.instant();
        EmailCode existing = codes.lock(account.getId(), purpose).orElse(null);
        if (existing != null) {
            long wait = existing.resendWaitSeconds(now);
            if (wait > 0) {
                if (!strict) return false;
                throw new AuthException(HttpStatus.TOO_MANY_REQUESTS, "RESEND_TOO_SOON",
                        "Wait before asking for another code", Map.of("retryAfterSeconds", wait));
            }
        }
        String code = generator.next();
        String hash = hasher.hash(account.getId(), purpose, code);
        EmailCode stored;
        if (existing == null) {
            stored = EmailCode.issue(UUID.randomUUID().toString(), account.getId(), purpose, hash, now);
        } else {
            existing.replace(hash, now);
            stored = existing;
        }
        codes.save(stored);
        sender.send(account.getId(), account.getEmail(), account.getDisplayName(), purpose, code, locale,
                stored.getExpiresAt());
        return true;
    }

    /**
     * Checks and consumes a code. An unknown account, a missing, used, expired or exhausted code are all CODE_EXPIRED,
     * so the answer does not say whether the email exists.
     */
    public void verify(Account account, EmailCodePurpose purpose, String code) {
        EmailCode stored = account == null ? null : codes.lock(account.getId(), purpose).orElse(null);
        if (stored == null) throw expired();
        EmailCode.Check result = stored.check(hasher.hash(account.getId(), purpose, code), clock.instant());
        codes.save(stored);
        switch (result) {
            case OK -> { }
            case EXPIRED -> throw expired();
            case WRONG -> throw new AuthException(HttpStatus.BAD_REQUEST, "CODE_INVALID", "The code is not correct",
                    Map.of("attemptsLeft", stored.attemptsLeft()));
        }
    }

    private static AuthException expired() {
        return new AuthException(HttpStatus.GONE, "CODE_EXPIRED", "The code has expired. Ask for a new one");
    }
}
