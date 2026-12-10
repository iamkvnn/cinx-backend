package com.cinx.auth.testsupport;

import com.cinx.auth.account.domain.Account;
import com.cinx.auth.account.domain.AccountRepository;
import com.cinx.auth.account.domain.EmailCode;
import com.cinx.auth.account.domain.EmailCodePurpose;
import com.cinx.auth.account.domain.EmailCodeRepository;
import com.cinx.auth.session.domain.AuthSession;
import com.cinx.auth.session.domain.MfaChallenge;
import com.cinx.auth.session.domain.MfaChallengeRepository;
import com.cinx.auth.session.domain.RefreshToken;
import com.cinx.auth.session.domain.RefreshTokenRepository;
import com.cinx.auth.session.domain.SessionRepository;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Hash-map ports for unit tests: no database, same contracts. */
public final class InMemoryStores {
    private InMemoryStores() {
    }

    public static class Accounts implements AccountRepository {
        public final Map<String, Account> byId = new HashMap<>();

        @Override
        public Optional<Account> findById(String id) {
            return Optional.ofNullable(byId.get(id)).map(Accounts::copy);
        }

        @Override
        public Optional<Account> findByEmailNormalized(String emailNormalized) {
            return byId.values().stream().filter(a -> a.getEmailNormalized().equals(emailNormalized)).findFirst()
                    .map(Accounts::copy);
        }

        /** Like a database row: callers get a copy and change nothing until they save. */
        private static Account copy(Account account) {
            return account.toBuilder().roles(new java.util.LinkedHashSet<>(account.getRoles())).build();
        }

        @Override
        public Optional<Account> lockByEmailNormalized(String emailNormalized) {
            return findByEmailNormalized(emailNormalized);
        }

        @Override
        public Optional<Account> lockById(String id) {
            return findById(id);
        }

        @Override
        public Account save(Account account) {
            byId.put(account.getId(), copy(account));
            return account;
        }

        @Override
        public java.util.List<String> findIdsByRoleAndStatus(String role, com.cinx.auth.account.domain.AccountStatus status) {
            return byId.values().stream().filter(a -> a.getStatus() == status && a.getRoles().contains(role))
                    .map(Account::getId).toList();
        }

        @Override
        public int deleteUnverifiedCreatedBefore(Instant cutoff) {
            return 0;
        }
    }

    public static class Codes implements EmailCodeRepository {
        public final Map<String, EmailCode> byKey = new HashMap<>();

        @Override
        public Optional<EmailCode> lock(String accountId, EmailCodePurpose purpose) {
            return Optional.ofNullable(byKey.get(accountId + purpose));
        }

        @Override
        public EmailCode save(EmailCode code) {
            byKey.put(code.getAccountId() + code.getPurpose(), code);
            return code;
        }
    }

    public static class Sessions implements SessionRepository {
        public final Map<String, AuthSession> byId = new HashMap<>();

        @Override
        public AuthSession save(AuthSession session) {
            byId.put(session.getId(), session);
            return session;
        }

        @Override
        public Optional<AuthSession> findById(String id) {
            return Optional.ofNullable(byId.get(id));
        }

        @Override
        public Optional<AuthSession> lockById(String id) {
            return findById(id);
        }

        @Override
        public List<AuthSession> findActiveByAccount(String accountId, Instant now) {
            return new ArrayList<>(byId.values().stream()
                    .filter(s -> s.getAccountId().equals(accountId) && s.isActive(now)).toList());
        }
    }

    public static class RefreshTokens implements RefreshTokenRepository {
        public final Map<String, RefreshToken> byHash = new HashMap<>();

        @Override
        public RefreshToken save(RefreshToken token) {
            byHash.put(token.getHash(), token);
            return token;
        }

        @Override
        public Optional<RefreshToken> lockByHash(String hash) {
            return Optional.ofNullable(byHash.get(hash));
        }
    }

    public static class Challenges implements MfaChallengeRepository {
        public final Map<String, MfaChallenge> byHash = new HashMap<>();

        @Override
        public MfaChallenge save(MfaChallenge challenge) {
            byHash.put(challenge.getHash(), challenge);
            return challenge;
        }

        @Override
        public Optional<MfaChallenge> lockByHash(String hash) {
            return Optional.ofNullable(byHash.get(hash));
        }
    }
}
