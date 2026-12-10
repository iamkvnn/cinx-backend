package com.cinx.auth.mfa.application;

import com.cinx.auth.account.application.IAccountDirectory;
import com.cinx.auth.account.application.IAccountGuard;
import com.cinx.auth.account.application.query.AccountView;
import com.cinx.auth.account.domain.AccountStatus;
import com.cinx.auth.mfa.domain.Base32;
import com.cinx.auth.mfa.domain.RecoveryCodeRepository;
import com.cinx.auth.mfa.domain.RecoveryCodes;
import com.cinx.auth.mfa.domain.Totp;
import com.cinx.auth.mfa.domain.TotpCredential;
import com.cinx.auth.mfa.domain.TotpCredentialRepository;
import com.cinx.auth.session.application.ChallengeInfo;
import com.cinx.auth.session.application.ISessionService;
import com.cinx.auth.session.application.IssuedTokens;
import com.cinx.auth.session.application.StartSessionCommand;
import com.cinx.auth.session.domain.MfaChallenge;
import com.cinx.auth.shared.application.AuthException;
import com.cinx.auth.token.application.AccessTokenSpec;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.OptionalLong;

/**
 * TOTP enrolment, second-factor sign-in, step-up and disabling. Wrong codes count toward the account lock; a wrong
 * code in a challenge also counts toward the challenge's five. Runs with {@code noRollbackFor} so counts persist.
 */
@Service
@RequiredArgsConstructor
@Transactional(noRollbackFor = AuthException.class)
public class TotpService {
    private static final SecureRandom RANDOM = new SecureRandom();

    private final TotpCredentialRepository credentials;
    private final RecoveryCodeRepository recoveries;
    private final SecretVault vault;
    private final ISessionService sessions;
    private final IAccountDirectory accounts;
    private final IAccountGuard guard;
    private final Clock clock;

    /** Starts (or restarts) enrolment: a new secret, unconfirmed. Signed in, or inside a MFA_SETUP_REQUIRED challenge. */
    public TotpSetupView setup(String accountId, String sessionId, String challengeToken) {
        if (accountId != null) sessions.requireActive(accountId, sessionId);
        String id = accountId != null ? accountId : sessions.openChallenge(requireChallenge(challengeToken),
                MfaChallenge.Kind.MFA_SETUP_REQUIRED).accountId();
        AccountView view = accounts.find(id).orElseThrow(TotpService::unauthorized);
        TotpCredential existing = credentials.lock(id).orElse(null);
        if (existing != null && existing.isConfirmed()) {
            throw new AuthException(HttpStatus.CONFLICT, "TOTP_ALREADY_ENABLED", "Two-step verification is already on");
        }
        byte[] secret = new byte[20];
        RANDOM.nextBytes(secret);
        credentials.save(TotpCredential.begin(id, vault.encrypt(secret), clock.instant()));
        String base32 = Base32.encode(secret);
        String label = "Cinx:" + URLEncoder.encode(view.email(), StandardCharsets.UTF_8).replace("+", "%20");
        return new TotpSetupView(base32, "otpauth://totp/" + label + "?secret=" + base32 + "&issuer=Cinx");
    }

    /** Confirms enrolment with a first code; returns 10 recovery codes, and tokens when it finished a challenge. */
    public TotpEnrolledView confirm(String accountId, String sessionId, String challengeToken, String code) {
        ChallengeInfo challenge = null;
        String id = accountId;
        if (id != null) sessions.requireActive(id, sessionId);
        if (id == null) {
            challenge = sessions.openChallenge(requireChallenge(challengeToken), MfaChallenge.Kind.MFA_SETUP_REQUIRED);
            id = challenge.accountId();
            requireActive(id);
        }
        guard.requireUnlocked(id);
        TotpCredential credential = credentials.lock(id).orElseThrow(() -> invalid());
        if (credential.isConfirmed()) {
            throw new AuthException(HttpStatus.CONFLICT, "TOTP_ALREADY_ENABLED", "Two-step verification is already on");
        }
        Instant now = clock.instant();
        OptionalLong step = Totp.match(vault.decrypt(credential.getSecretCiphertext()), code, now, null);
        if (step.isEmpty()) throw failed(id, challengeToken, challenge != null);
        credential.confirm(now, step.getAsLong());
        credentials.save(credential);
        guard.recordSuccess(id);

        List<String> codes = RecoveryCodes.generate();
        final String owner = id;
        recoveries.replaceAll(id, codes.stream().map(plain -> vault.hash(owner, RecoveryCodes.normalize(plain))).toList(), now);
        sessions.revokeOthers(id, sessionId);

        IssuedTokens tokens = null;
        if (challenge != null) {
            sessions.finishChallenge(challengeToken);
            tokens = sessions.start(new StartSessionCommand(id, challenge.client(), challenge.deviceName(),
                    AccessTokenSpec.ACR_LEVEL_2, List.of(challenge.firstFactor(), "otp")));
        }
        return new TotpEnrolledView(codes, tokens);
    }

    /** Finishes a MFA_REQUIRED sign-in with a TOTP or recovery code: a level-2 session. */
    public IssuedTokens loginMfa(String challengeToken, String code) {
        ChallengeInfo challenge = sessions.openChallenge(challengeToken, MfaChallenge.Kind.MFA_REQUIRED);
        requireActive(challenge.accountId());
        guard.requireUnlocked(challenge.accountId());
        TotpCredential credential = credentials.lock(challenge.accountId()).filter(TotpCredential::isConfirmed)
                .orElseThrow(() -> new AuthException(HttpStatus.UNAUTHORIZED, "CHALLENGE_INVALID", "The sign-in step expired. Sign in again"));
        if (!acceptCode(challenge.accountId(), credential, code)) throw failed(challenge.accountId(), challengeToken, true);
        sessions.finishChallenge(challengeToken);
        guard.recordSuccess(challenge.accountId());
        return sessions.start(new StartSessionCommand(challenge.accountId(), challenge.client(), challenge.deviceName(),
                AccessTokenSpec.ACR_LEVEL_2, List.of(challenge.firstFactor(), "otp")));
    }

    /** Proves a code on the current session: a level-2 access token with auth_time = now. */
    public IssuedTokens stepUp(String accountId, String sessionId, String code) {
        sessions.requireActive(accountId, sessionId);
        guard.requireUnlocked(accountId);
        TotpCredential credential = credentials.lock(accountId).filter(TotpCredential::isConfirmed)
                .orElseThrow(TotpService::notEnabled);
        if (!acceptCode(accountId, credential, code)) throw failed(accountId, null, false);
        guard.recordSuccess(accountId);
        return sessions.stepUp(accountId, sessionId);
    }

    /** Turns TOTP off with a current code. Staff accounts must keep it. */
    public void disable(String accountId, String sessionId, String code) {
        sessions.requireActive(accountId, sessionId);
        AccountView view = accounts.find(accountId).orElseThrow(TotpService::unauthorized);
        guard.requireUnlocked(accountId);
        TotpCredential credential = credentials.lock(accountId).filter(TotpCredential::isConfirmed)
                .orElseThrow(TotpService::notEnabled);
        if (view.staff()) {
            throw new AuthException(HttpStatus.FORBIDDEN, "MFA_REQUIRED_FOR_ROLE", "Your role requires two-step verification");
        }
        if (!acceptCode(accountId, credential, code)) throw failed(accountId, null, false);
        guard.recordSuccess(accountId);
        credentials.delete(accountId);
        recoveries.deleteAll(accountId);
        sessions.revokeOthers(accountId, sessionId);
    }

    /** A 6-digit TOTP (never replayed) or an unused recovery code. */
    private boolean acceptCode(String accountId, TotpCredential credential, String code) {
        String trimmed = code == null ? "" : code.strip();
        Instant now = clock.instant();
        if (RecoveryCodes.looksLikeRecoveryCode(trimmed)) {
            return recoveries.consume(accountId, vault.hash(accountId, RecoveryCodes.normalize(trimmed)), now);
        }
        if (!trimmed.matches("[0-9]{6}")) return false;
        OptionalLong step = Totp.match(vault.decrypt(credential.getSecretCiphertext()), trimmed, now, credential.getLastUsedStep());
        if (step.isEmpty()) return false;
        credential.used(step.getAsLong());
        credentials.save(credential);
        return true;
    }

    /** Counts the miss against the challenge and the account, then answers TOTP_INVALID (or the lock, when it starts). */
    private AuthException failed(String accountId, String challengeToken, boolean inChallenge) {
        if (inChallenge) sessions.failChallenge(challengeToken);
        guard.recordFailure(accountId);
        return invalid();
    }

    private void requireActive(String accountId) {
        AccountView view = accounts.find(accountId).orElseThrow(TotpService::unauthorized);
        if (view.status() != AccountStatus.ACTIVE) {
            throw new AuthException(HttpStatus.UNAUTHORIZED, "CHALLENGE_INVALID", "The sign-in step expired. Sign in again");
        }
    }

    private static String requireChallenge(String challengeToken) {
        if (challengeToken == null || challengeToken.isBlank()) throw unauthorized();
        return challengeToken;
    }

    private static AuthException invalid() {
        return new AuthException(HttpStatus.BAD_REQUEST, "TOTP_INVALID", "The code is not correct");
    }

    private static AuthException notEnabled() {
        return new AuthException(HttpStatus.CONFLICT, "TOTP_NOT_ENABLED", "Two-step verification is not on");
    }

    private static AuthException unauthorized() {
        return new AuthException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Please sign in again");
    }
}
