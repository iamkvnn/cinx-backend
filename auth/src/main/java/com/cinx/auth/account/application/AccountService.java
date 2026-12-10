package com.cinx.auth.account.application;

import com.cinx.auth.account.application.command.LoginCommand;
import com.cinx.auth.account.application.command.RegisterCommand;
import com.cinx.auth.account.application.command.ResendCodeCommand;
import com.cinx.auth.account.application.command.ResetPasswordCommand;
import com.cinx.auth.account.application.command.VerifyEmailCommand;
import com.cinx.auth.account.application.port.AccountSecurityLookup;
import com.cinx.auth.account.application.query.AccountView;
import com.cinx.auth.account.application.query.CodeSentView;
import com.cinx.auth.account.application.query.SecuritySummary;
import com.cinx.auth.account.domain.Account;
import com.cinx.auth.account.domain.AccountRepository;
import com.cinx.auth.account.domain.AccountStatus;
import com.cinx.auth.account.domain.EmailCode;
import com.cinx.auth.account.domain.EmailCodePurpose;
import com.cinx.auth.account.domain.PasswordHasher;
import com.cinx.auth.account.domain.PasswordPolicy;
import com.cinx.auth.session.application.AuthOutcome;
import com.cinx.auth.session.application.ISessionService;
import com.cinx.auth.session.application.IssuedTokens;
import com.cinx.auth.session.application.StartSessionCommand;
import com.cinx.auth.session.domain.MfaChallenge;
import com.cinx.auth.shared.application.AuthException;
import com.cinx.auth.shared.domain.Client;
import com.cinx.auth.token.application.AccessTokenSpec;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Registration, email codes, password sign-in, and password reset and change. Every method runs with
 * {@code noRollbackFor} {@link AuthException}, so a wrong guess still counts toward its limit.
 */
@Service
@Transactional(noRollbackFor = AuthException.class)
public class AccountService {
    private static final String DEFAULT_LOCALE = "vi";

    private final AccountRepository accounts;
    private final PasswordHasher hasher;
    private final PasswordPolicy policy;
    private final EmailCodeService codes;
    private final AccountDirectory directory;
    private final AccountSecurityLookup security;
    private final ISessionService sessions;
    private final Clock clock;
    private volatile String dummyHash;

    public AccountService(AccountRepository accounts, PasswordHasher hasher, PasswordPolicy policy, EmailCodeService codes,
                          AccountDirectory directory, AccountSecurityLookup security, ISessionService sessions,
                          Clock clock) {
        this.accounts = accounts;
        this.hasher = hasher;
        this.policy = policy;
        this.codes = codes;
        this.directory = directory;
        this.security = security;
        this.sessions = sessions;
        this.clock = clock;
    }

    public CodeSentView register(RegisterCommand command) {
        String email = command.email().strip();
        String normalized = Emails.normalize(email);
        requireStrong(command.password(), normalized);
        Instant now = clock.instant();
        Account existing = accounts.lockByEmailNormalized(normalized).orElse(null);
        if (existing != null && existing.getStatus() != AccountStatus.PENDING_VERIFICATION) {
            throw new AuthException(HttpStatus.CONFLICT, "EMAIL_TAKEN", "This email already has an account");
        }
        String hash = hasher.hash(PasswordPolicy.normalize(command.password()));
        String locale = localeOrDefault(command.locale());
        if (existing == null) {
            Account created = accounts.save(Account.register(UUID.randomUUID().toString(), email, normalized,
                    command.displayName().strip(), hash, now));
            codes.issue(created, EmailCodePurpose.VERIFY_EMAIL, locale, true);
        } else {
            existing.overwritePending(email, command.displayName().strip(), hash, now);
            codes.issue(existing, EmailCodePurpose.VERIFY_EMAIL, locale, true);
            accounts.save(existing);
        }
        return codeSent(email);
    }

    public IssuedTokens verifyEmail(VerifyEmailCommand command) {
        Account account = accounts.lockByEmailNormalized(Emails.normalize(command.email())).orElse(null);
        codes.verify(account, EmailCodePurpose.VERIFY_EMAIL, command.code());
        if (account.getStatus() != AccountStatus.PENDING_VERIFICATION) {
            throw new AuthException(HttpStatus.GONE, "CODE_EXPIRED", "The code has expired. Ask for a new one");
        }
        account.activate(clock.instant());
        accounts.save(account);
        return sessions.start(new StartSessionCommand(account.getId(), command.client(), command.deviceName(),
                AccessTokenSpec.ACR_LEVEL_1, List.of("pwd")));
    }

    /** Always answers the same for an unknown email (BR-OA-11); only the 60-second limit can differ. */
    public CodeSentView resendCode(ResendCodeCommand command) {
        Account account = accounts.lockByEmailNormalized(Emails.normalize(command.email())).orElse(null);
        boolean eligible = account != null && (command.purpose() == EmailCodePurpose.VERIFY_EMAIL
                ? account.getStatus() == AccountStatus.PENDING_VERIFICATION
                : account.getStatus() == AccountStatus.ACTIVE);
        if (eligible) codes.issue(account, command.purpose(), localeOrDefault(command.locale()), true);
        return codeSent(command.email().strip());
    }

    public CodeSentView forgotPassword(String email, String locale) {
        return resendCode(new ResendCodeCommand(email, EmailCodePurpose.RESET_PASSWORD, locale));
    }

    public AuthOutcome login(LoginCommand command) {
        Instant now = clock.instant();
        Account account = accounts.lockByEmailNormalized(Emails.normalize(command.email())).orElse(null);
        String password = PasswordPolicy.normalize(command.password());
        if (account == null) {
            hasher.matches(password, dummyHash());
            throw invalidCredentials();
        }
        if (account.isLocked(now)) throw locked(account, now);
        if (!account.hasPassword()) {
            hasher.matches(password, dummyHash());
            throw invalidCredentials();
        }
        if (!hasher.matches(password, account.getPasswordHash())) {
            account.recordFailedLogin(now);
            accounts.save(account);
            if (account.isLocked(now)) throw locked(account, now);
            throw invalidCredentials();
        }
        AccountView view = directory.view(account);
        requireSignable(account, view);
        // with a second factor pending the miss count stays until that code is accepted, so TOTP guesses count too
        if (!security.facts(account.getId()).totpConfirmed()) {
            account.recordSuccessfulLogin(now);
            accounts.save(account);
        }
        return completeSignIn(view, command.client(), command.deviceName(), List.of("pwd"));
    }

    public AuthOutcome resetPassword(ResetPasswordCommand command) {
        String normalized = Emails.normalize(command.email());
        requireStrong(command.newPassword(), normalized);
        Account account = accounts.lockByEmailNormalized(normalized).orElse(null);
        codes.verify(account, EmailCodePurpose.RESET_PASSWORD, command.code());
        AccountView view = directory.view(account);
        requireSignable(account, view);
        account.changePassword(hasher.hash(PasswordPolicy.normalize(command.newPassword())), clock.instant());
        accounts.save(account);
        sessions.revokeOthers(account.getId(), null);
        return completeSignIn(view, command.client(), command.deviceName(), List.of("pwd"));
    }

    public void changePassword(String accountId, String sessionId, String currentPassword, String newPassword) {
        sessions.requireActive(accountId, sessionId);
        Instant now = clock.instant();
        Account account = accounts.lockById(accountId)
                .orElseThrow(() -> new AuthException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Please sign in again"));
        if (account.isLocked(now)) throw locked(account, now);
        if (!account.hasPassword()) {
            throw new AuthException(HttpStatus.BAD_REQUEST, "PASSWORD_NOT_SET",
                    "This account has no password yet. Use the forgot-password flow to set one");
        }
        if (!hasher.matches(PasswordPolicy.normalize(currentPassword), account.getPasswordHash())) {
            account.recordFailedLogin(now);
            accounts.save(account);
            if (account.isLocked(now)) throw locked(account, now);
            throw new AuthException(HttpStatus.BAD_REQUEST, "INVALID_CREDENTIALS", "The current password is not correct");
        }
        requireStrong(newPassword, account.getEmailNormalized());
        account.changePassword(hasher.hash(PasswordPolicy.normalize(newPassword)), now);
        accounts.save(account);
        sessions.revokeOthers(accountId, sessionId);
    }

    @Transactional(readOnly = true)
    public SecuritySummary securitySummary(String accountId, String sessionId) {
        sessions.requireActive(accountId, sessionId);
        Account account = accounts.findById(accountId)
                .orElseThrow(() -> new AuthException(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Please sign in again"));
        AccountSecurityLookup.Facts facts = security.facts(accountId);
        return new SecuritySummary(account.getEmail(), account.hasPassword(), facts.googleLinked(),
                facts.totpConfirmed(), account.isStaff(), facts.recoveryCodesLeft());
    }

    /**
     * Ends a successful first factor: a confirmed TOTP asks for the code, a staff account without one must enrol, and
     * everyone else gets a session. Google sign-in finishes through here too.
     */
    public AuthOutcome completeSignIn(AccountView view, Client client, String deviceName, List<String> amr) {
        if (security.facts(view.id()).totpConfirmed()) {
            return sessions.challenge(view.id(), MfaChallenge.Kind.MFA_REQUIRED, client, deviceName, amr.get(0));
        }
        if (view.staff()) {
            return sessions.challenge(view.id(), MfaChallenge.Kind.MFA_SETUP_REQUIRED, client, deviceName, amr.get(0));
        }
        return new AuthOutcome.Authenticated(sessions.start(new StartSessionCommand(view.id(), client, deviceName,
                AccessTokenSpec.ACR_LEVEL_1, amr)));
    }

    /** Google (or another external) sign-in: the same status and second-factor gates, no password and no code mail. */
    public AuthOutcome signInExternal(AccountView view, Client client, String deviceName, String firstFactor) {
        requireSignable(null, view);
        return completeSignIn(view, client, deviceName, List.of(firstFactor));
    }

    /** Status gate after a correct password: unverified mails a new code, suspended and banned are refused. */
    private void requireSignable(Account account, AccountView view) {
        switch (view.status()) {
            case ACTIVE -> { }
            case PENDING_VERIFICATION -> {
                if (account != null) codes.issue(account, EmailCodePurpose.VERIFY_EMAIL, DEFAULT_LOCALE, false);
                throw new AuthException(HttpStatus.FORBIDDEN, "EMAIL_NOT_VERIFIED", "Verify your email with the code we sent");
            }
            case SUSPENDED -> throw new AuthException(HttpStatus.FORBIDDEN, "ACCOUNT_SUSPENDED", "This account is suspended");
            case BANNED -> {
                Map<String, Object> properties = new LinkedHashMap<>();
                properties.put("banExpiresAt", view.banExpiresAt() == null ? null : view.banExpiresAt().toString());
                throw new AuthException(HttpStatus.FORBIDDEN, "ACCOUNT_BANNED", "This account is banned", properties);
            }
        }
    }

    private void requireStrong(String password, String emailNormalized) {
        policy.violation(password, emailNormalized).ifPresent(rule -> {
            throw new AuthException(HttpStatus.BAD_REQUEST, "WEAK_PASSWORD", "The password is not allowed",
                    Map.of("errors", Map.of("password", rule)));
        });
    }

    private static AuthException invalidCredentials() {
        return new AuthException(HttpStatus.UNAUTHORIZED, "INVALID_CREDENTIALS", "Email or password is not correct");
    }

    private static AuthException locked(Account account, Instant now) {
        return new AuthException(HttpStatus.LOCKED, "ACCOUNT_LOCKED_TEMPORARILY",
                "Too many wrong attempts. Try again later", Map.of("retryAfterSeconds", account.lockSecondsLeft(now)));
    }

    private static CodeSentView codeSent(String email) {
        return new CodeSentView(email, EmailCode.LIFETIME.toSeconds(), EmailCode.RESEND_INTERVAL.toSeconds());
    }

    private static String localeOrDefault(String locale) {
        return "en".equals(locale) ? "en" : DEFAULT_LOCALE;
    }

    /** A hash to compare against when no account matched, so an unknown email costs the same time. */
    private String dummyHash() {
        String hash = dummyHash;
        if (hash == null) {
            hash = hasher.hash("timing-equalizer-" + UUID.randomUUID());
            dummyHash = hash;
        }
        return hash;
    }
}
