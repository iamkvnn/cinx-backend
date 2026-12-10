package com.cinx.auth.account.application;

import com.cinx.auth.account.domain.Account;
import com.cinx.auth.account.domain.AccountRepository;
import com.cinx.auth.shared.application.AuthException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.Map;

@Service
@RequiredArgsConstructor
@Transactional(noRollbackFor = AuthException.class)
public class AccountGuard implements IAccountGuard {
    private final AccountRepository accounts;
    private final Clock clock;

    @Override
    public void requireUnlocked(String accountId) {
        Instant now = clock.instant();
        accounts.lockById(accountId).filter(account -> account.isLocked(now)).ifPresent(account -> {
            throw locked(account, now);
        });
    }

    @Override
    public void recordFailure(String accountId) {
        Instant now = clock.instant();
        accounts.lockById(accountId).ifPresent(account -> {
            account.recordFailedLogin(now);
            accounts.save(account);
            if (account.isLocked(now)) throw locked(account, now);
        });
    }

    @Override
    public void recordSuccess(String accountId) {
        Instant now = clock.instant();
        accounts.lockById(accountId).ifPresent(account -> {
            account.recordSuccessfulLogin(now);
            accounts.save(account);
        });
    }

    private static AuthException locked(Account account, Instant now) {
        return new AuthException(HttpStatus.LOCKED, "ACCOUNT_LOCKED_TEMPORARILY",
                "Too many wrong attempts. Try again later", Map.of("retryAfterSeconds", account.lockSecondsLeft(now)));
    }
}
