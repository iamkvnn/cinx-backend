package com.cinx.auth.identity.application;

import com.cinx.auth.identity.domain.IdentityAccount;
import com.cinx.auth.identity.domain.IdentityAccountRepository;
import com.cinx.auth.identity.domain.IdentityStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;

@Service
@RequiredArgsConstructor
public class IdentityRestrictionsService implements IdentityRestrictions {
    private final IdentityAccountRepository accounts;
    private final Clock clock;

    @Override
    @Transactional(readOnly = true)
    public Optional<ActiveBan> activeBan(String userId) {
        return accounts.findById(userId)
                .filter(account -> account.getStatus() == IdentityStatus.BANNED)
                .filter(account -> account.getBanExpiresAt() == null
                        || account.getBanExpiresAt().toInstant(ZoneOffset.UTC).isAfter(clock.instant()))
                .map(account -> new ActiveBan(expiry(account)));
    }

    private static Instant expiry(IdentityAccount account) {
        return account.getBanExpiresAt() == null ? null : account.getBanExpiresAt().toInstant(ZoneOffset.UTC);
    }
}
