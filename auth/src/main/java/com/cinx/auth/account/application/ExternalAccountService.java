package com.cinx.auth.account.application;

import com.cinx.auth.account.application.query.AccountView;
import com.cinx.auth.account.domain.Account;
import com.cinx.auth.account.domain.AccountRepository;
import com.cinx.auth.account.domain.ExternalIdentityRepository;
import com.cinx.auth.shared.application.AuthException;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/** Finds, links or creates the account behind an outside login whose provider already proved the email (BR-OA-08). */
@Service
@RequiredArgsConstructor
@Transactional(noRollbackFor = AuthException.class)
public class ExternalAccountService implements IExternalAccounts {
    private final AccountRepository accounts;
    private final ExternalIdentityRepository identities;
    private final AccountDirectory directory;
    private final Clock clock;

    @Override
    public AccountView resolve(String provider, String subject, String email, String name) {
        Instant now = clock.instant();
        String normalized = Emails.normalize(email);
        Account account = identities.findAccountId(provider, subject).flatMap(accounts::lockById).orElse(null);
        if (account == null) {
            account = accounts.lockByEmailNormalized(normalized).orElse(null);
            if (account == null) {
                account = Account.registerExternal(UUID.randomUUID().toString(), email.strip(), normalized,
                        displayName(name, normalized), now);
            } else {
                account.verifyByExternalProof(now);
            }
            account = accounts.save(account);
            identities.link(account.getId(), provider, subject, email.strip(), now);
        } else if (account.getStatus() == com.cinx.auth.account.domain.AccountStatus.PENDING_VERIFICATION) {
            throw new AuthException(HttpStatus.FORBIDDEN, "EMAIL_NOT_VERIFIED", "Verify your email first");
        }
        return directory.view(account);
    }

    private static String displayName(String name, String emailNormalized) {
        String value = name == null || name.isBlank() ? emailNormalized.substring(0, emailNormalized.indexOf('@')) : name.strip();
        return value.length() > 80 ? value.substring(0, 80) : value;
    }
}
