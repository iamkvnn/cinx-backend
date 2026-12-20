package com.cinx.auth.account.application;

import com.cinx.auth.account.application.command.LoginCommand;
import com.cinx.auth.account.application.command.RegisterCommand;
import com.cinx.auth.account.application.command.ResendCodeCommand;
import com.cinx.auth.account.application.command.ResetPasswordCommand;
import com.cinx.auth.account.application.command.VerifyEmailCommand;
import com.cinx.auth.account.application.port.AccountSecurityLookup;
import com.cinx.auth.account.domain.Account;
import com.cinx.auth.account.domain.AccountStatus;
import com.cinx.auth.account.domain.EmailCodePurpose;
import com.cinx.auth.account.domain.PasswordHasher;
import com.cinx.auth.account.domain.PasswordPolicy;
import com.cinx.auth.account.domain.RoleCatalog;
import com.cinx.auth.identity.application.IdentityRestrictions;
import com.cinx.auth.session.application.AuthOutcome;
import com.cinx.auth.session.application.ISessionService;
import com.cinx.auth.session.application.IssuedTokens;
import com.cinx.auth.session.application.StartSessionCommand;
import com.cinx.auth.session.domain.MfaChallenge;
import com.cinx.auth.shared.application.AuthException;
import com.cinx.auth.shared.domain.Client;
import com.cinx.auth.testsupport.InMemoryStores;
import com.cinx.auth.testsupport.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AccountServiceTest {
    private static final String PASSWORD = "correct horse battery";

    record Mail(String email, EmailCodePurpose purpose, String code) {
    }

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-24T10:00:00Z"));
    private final InMemoryStores.Accounts accounts = new InMemoryStores.Accounts();
    private final InMemoryStores.Codes codeStore = new InMemoryStores.Codes();
    private final List<Mail> mails = new ArrayList<>();
    private final ISessionService sessions = mock(ISessionService.class);
    private AccountSecurityLookup.Facts facts = new AccountSecurityLookup.Facts(false, false, 0);
    private IdentityRestrictions restrictions = id -> Optional.empty();
    private int codeCounter = 100000;
    private AccountService service;

    @BeforeEach
    void setUp() {
        PasswordHasher hasher = new PasswordHasher() {
            public String hash(String password) { return "h:" + password; }
            public boolean matches(String password, String hash) { return hash.equals("h:" + password); }
        };
        EmailCodeService codes = new EmailCodeService(codeStore, (id, purpose, code) -> id + purpose + code,
                () -> String.valueOf(codeCounter++),
                (id, email, name, purpose, code, locale, expiresAt) -> mails.add(new Mail(email, purpose, code)), clock);
        RoleCatalog catalog = new RoleCatalog(Map.of("PLATFORM_ADMIN", Set.of("SUPPORT_AGENT")),
                Map.of("LEARNER", Set.of("notification.read.self"), "SUPPORT_AGENT", Set.of("user.profile.read.any")));
        AccountDirectory directory = new AccountDirectory(accounts, () -> catalog, id -> restrictions.activeBan(id));
        service = new AccountService(accounts, hasher, new PasswordPolicy(Set.of("matkhau123")), codes, directory,
                id -> facts, sessions, clock);
        IssuedTokens tokens = new IssuedTokens("access", 900, "refresh", 2592000, "sid-1",
                new IssuedTokens.User("id", "e", "n", List.of("LEARNER")));
        when(sessions.start(any())).thenReturn(tokens);
        when(sessions.challenge(any(), any(), any(), any(), any())).thenAnswer(inv ->
                new AuthOutcome.Challenged(inv.getArgument(1), "challenge", 300));
    }

    private Account activeAccount(String email, String password, String... roles) {
        Account account = Account.register("id-" + email, email, email, "An", "h:" + password, clock.instant());
        account.activate(clock.instant());
        if (roles.length > 0) account.setRoles(Set.of(roles));
        return accounts.save(account);
    }

    private Account stored(Account account) {
        return accounts.byId.get(account.getId());
    }

    private Account googleOnly(String email) {
        Account account = activeAccount(email, PASSWORD);
        account.setPasswordHash(null);
        return accounts.save(account);
    }

    private LoginCommand login(String email, String password) {
        return new LoginCommand(email, password, Client.WEB, "Chrome");
    }

    private AuthException capture(Runnable action) {
        try {
            action.run();
        } catch (AuthException e) {
            return e;
        }
        throw new AssertionError("expected AuthException");
    }

    // register

    @Test
    void registerCreatesAPendingLearnerAndMailsACode() {
        var sent = service.register(new RegisterCommand(" An@Example.com ", PASSWORD, "An", "en"));
        Account account = accounts.findByEmailNormalized("an@example.com").orElseThrow();
        assertThat(account.getStatus()).isEqualTo(AccountStatus.PENDING_VERIFICATION);
        assertThat(account.getRoles()).containsExactly("LEARNER");
        assertThat(account.getPasswordHash()).isEqualTo("h:" + PASSWORD).doesNotContain(" An");
        assertThat(sent.expiresInSeconds()).isEqualTo(600);
        assertThat(sent.resendAfterSeconds()).isEqualTo(60);
        assertThat(mails).containsExactly(new Mail("An@Example.com", EmailCodePurpose.VERIFY_EMAIL, "100000"));
    }

    @Test
    void registerRefusesAWeakPasswordNamingTheRule() {
        AuthException e = capture(() -> service.register(new RegisterCommand("an@example.com", "matkhau123", "An", "vi")));
        assertThat(e.code()).isEqualTo("WEAK_PASSWORD");
        assertThat(e.properties()).containsEntry("errors", Map.of("password", "COMMON"));
        assertThat(capture(() -> service.register(new RegisterCommand("an@example.com", "short", "An", "vi")))
                .properties()).containsEntry("errors", Map.of("password", "LENGTH"));
        assertThat(accounts.byId).isEmpty();
        assertThat(mails).isEmpty();
    }

    @Test
    void registerOnAnActiveEmailIsATakenConflict() {
        activeAccount("an@example.com", PASSWORD);
        AuthException e = capture(() -> service.register(new RegisterCommand("AN@example.com", PASSWORD, "An", "vi")));
        assertThat(e.status().value()).isEqualTo(409);
        assertThat(e.code()).isEqualTo("EMAIL_TAKEN");
    }

    @Test
    void registerOnAPendingEmailOverwritesNameAndPasswordAndSendsANewCode() {
        service.register(new RegisterCommand("an@example.com", PASSWORD, "First", "vi"));
        clock.advance(Duration.ofSeconds(61));
        service.register(new RegisterCommand("an@example.com", "another long password", "Second", "vi"));
        Account account = accounts.findByEmailNormalized("an@example.com").orElseThrow();
        assertThat(accounts.byId).hasSize(1);
        assertThat(account.getDisplayName()).isEqualTo("Second");
        assertThat(account.getPasswordHash()).isEqualTo("h:another long password");
        assertThat(mails).hasSize(2);
        assertThat(mails.get(1).code()).isEqualTo("100001");
    }

    @Test
    void registerWithinSixtySecondsAgainIsRefusedWithoutTouchingTheAccount() {
        service.register(new RegisterCommand("an@example.com", PASSWORD, "First", "vi"));
        AuthException e = capture(() -> service.register(new RegisterCommand("an@example.com", "another long password", "Second", "vi")));
        assertThat(e.code()).isEqualTo("RESEND_TOO_SOON");
        assertThat(e.properties()).containsEntry("retryAfterSeconds", 60L);
        assertThat(accounts.findByEmailNormalized("an@example.com").orElseThrow().getDisplayName()).isEqualTo("First");
    }

    // verify email

    @Test
    @Tag("TC-OA-02-01")
    void anUnverifiedLoginGetsNoTokenUntilTheLatestMailedCodeSignsIn() {
        service.register(new RegisterCommand("an@example.com", PASSWORD, "An", "vi"));
        clock.advance(Duration.ofSeconds(61));
        AuthException refused = capture(() -> service.login(login("an@example.com", PASSWORD)));
        assertThat(refused.code()).isEqualTo("EMAIL_NOT_VERIFIED");
        verify(sessions, never()).start(any());

        IssuedTokens tokens = service.verifyEmail(new VerifyEmailCommand("an@example.com",
                mails.get(mails.size() - 1).code(), Client.WEB, "Chrome"));
        assertThat(tokens.sessionId()).isEqualTo("sid-1");
        assertThat(accounts.findByEmailNormalized("an@example.com").orElseThrow().getStatus()).isEqualTo(AccountStatus.ACTIVE);
        verify(sessions).start(any());
    }

    @Test
    void theRightCodeActivatesTheAccountAndStartsASession() {
        service.register(new RegisterCommand("an@example.com", PASSWORD, "An", "vi"));
        IssuedTokens tokens = service.verifyEmail(new VerifyEmailCommand("an@example.com", "100000", Client.MOBILE, "iPhone"));
        assertThat(tokens.sessionId()).isEqualTo("sid-1");
        Account account = accounts.findByEmailNormalized("an@example.com").orElseThrow();
        assertThat(account.getStatus()).isEqualTo(AccountStatus.ACTIVE);
        assertThat(account.getVerifiedAt()).isEqualTo(clock.instant());
        ArgumentCaptor<StartSessionCommand> started = ArgumentCaptor.forClass(StartSessionCommand.class);
        verify(sessions).start(started.capture());
        assertThat(started.getValue().client()).isEqualTo(Client.MOBILE);
        assertThat(started.getValue().acr()).isEqualTo("urn:cinx:loa:1");
        assertThat(started.getValue().amr()).containsExactly("pwd");
    }

    @Test
    void aWrongCodeReportsAttemptsLeftThenTheCodeDies() {
        service.register(new RegisterCommand("an@example.com", PASSWORD, "An", "vi"));
        VerifyEmailCommand wrong = new VerifyEmailCommand("an@example.com", "000000", Client.WEB, null);
        for (int left = 4; left >= 0; left--) {
            AuthException e = capture(() -> service.verifyEmail(wrong));
            assertThat(e.code()).isEqualTo("CODE_INVALID");
            assertThat(e.properties()).containsEntry("attemptsLeft", left);
        }
        // the right code no longer works after the fifth miss
        AuthException dead = capture(() -> service.verifyEmail(new VerifyEmailCommand("an@example.com", "100000", Client.WEB, null)));
        assertThat(dead.code()).isEqualTo("CODE_EXPIRED");
        assertThat(dead.status().value()).isEqualTo(410);
        verify(sessions, never()).start(any());
    }

    @Test
    void aCodeOlderThanTenMinutesIsExpired() {
        service.register(new RegisterCommand("an@example.com", PASSWORD, "An", "vi"));
        clock.advance(Duration.ofMinutes(10));
        AuthException e = capture(() -> service.verifyEmail(new VerifyEmailCommand("an@example.com", "100000", Client.WEB, null)));
        assertThat(e.code()).isEqualTo("CODE_EXPIRED");
        assertThat(accounts.findByEmailNormalized("an@example.com").orElseThrow().getStatus())
                .isEqualTo(AccountStatus.PENDING_VERIFICATION);
    }

    @Test
    void aCodeWorksOnceAndAnUnknownEmailAnswersLikeAnExpiredCode() {
        service.register(new RegisterCommand("an@example.com", PASSWORD, "An", "vi"));
        VerifyEmailCommand right = new VerifyEmailCommand("an@example.com", "100000", Client.WEB, null);
        service.verifyEmail(right);
        assertThat(capture(() -> service.verifyEmail(right)).code()).isEqualTo("CODE_EXPIRED");
        assertThat(capture(() -> service.verifyEmail(new VerifyEmailCommand("who@example.com", "100000", Client.WEB, null))).code())
                .isEqualTo("CODE_EXPIRED");
    }

    @Test
    void aNewCodeVoidsTheOldOne() {
        service.register(new RegisterCommand("an@example.com", PASSWORD, "An", "vi"));
        clock.advance(Duration.ofSeconds(61));
        service.resendCode(new ResendCodeCommand("an@example.com", EmailCodePurpose.VERIFY_EMAIL, "vi"));
        assertThat(capture(() -> service.verifyEmail(new VerifyEmailCommand("an@example.com", "100000", Client.WEB, null))).code())
                .isEqualTo("CODE_INVALID");
        assertThat(service.verifyEmail(new VerifyEmailCommand("an@example.com", "100001", Client.WEB, null))).isNotNull();
    }

    // resend and forgot

    @Test
    void resendIsLimitedToOncePerSixtySeconds() {
        service.register(new RegisterCommand("an@example.com", PASSWORD, "An", "vi"));
        clock.advance(Duration.ofSeconds(20));
        AuthException e = capture(() -> service.resendCode(new ResendCodeCommand("an@example.com", EmailCodePurpose.VERIFY_EMAIL, "vi")));
        assertThat(e.code()).isEqualTo("RESEND_TOO_SOON");
        assertThat(e.status().value()).isEqualTo(429);
        assertThat(e.properties()).containsEntry("retryAfterSeconds", 40L);
        clock.advance(Duration.ofSeconds(40));
        service.resendCode(new ResendCodeCommand("an@example.com", EmailCodePurpose.VERIFY_EMAIL, "vi"));
        assertThat(mails).hasSize(2);
    }

    @Test
    void forgotAnswersTheSameForAnUnknownEmailAndSendsNothing() {
        activeAccount("known@example.com", PASSWORD);
        var known = service.forgotPassword("known@example.com", "vi");
        var unknown = service.forgotPassword("unknown@example.com", "vi");
        assertThat(unknown.expiresInSeconds()).isEqualTo(known.expiresInSeconds());
        assertThat(unknown.resendAfterSeconds()).isEqualTo(known.resendAfterSeconds());
        assertThat(mails).extracting(Mail::email).containsExactly("known@example.com");
        assertThat(mails.get(0).purpose()).isEqualTo(EmailCodePurpose.RESET_PASSWORD);
    }

    // login

    @Test
    void anUnknownEmailAndAWrongPasswordGetTheSameAnswer() {
        activeAccount("an@example.com", PASSWORD);
        AuthException unknown = capture(() -> service.login(login("who@example.com", PASSWORD)));
        AuthException wrong = capture(() -> service.login(login("an@example.com", "not the password")));
        assertThat(unknown.status()).isEqualTo(wrong.status());
        assertThat(unknown.code()).isEqualTo("INVALID_CREDENTIALS").isEqualTo(wrong.code());
        assertThat(unknown.getMessage()).isEqualTo(wrong.getMessage());
        assertThat(unknown.properties()).isEqualTo(wrong.properties());
    }

    @Test
    void aGoogleOnlyAccountAnswersTheSameGenericError() {
        Account account = googleOnly("g@example.com");
        assertThat(capture(() -> service.login(login("g@example.com", PASSWORD))).code()).isEqualTo("INVALID_CREDENTIALS");
    }

    @Test
    void loginIsCaseInsensitiveOnTheEmailAndStartsALevelOneSession() {
        activeAccount("an@example.com", PASSWORD);
        AuthOutcome outcome = service.login(login(" AN@Example.COM ", PASSWORD));
        assertThat(outcome).isInstanceOf(AuthOutcome.Authenticated.class);
        verify(sessions).start(any());
    }

    @Test
    void fiveMissesLockTheAccountEvenAgainstTheRightPassword() {
        Account account = activeAccount("an@example.com", PASSWORD);
        for (int i = 0; i < 4; i++) {
            assertThat(capture(() -> service.login(login("an@example.com", "bad password"))).code()).isEqualTo("INVALID_CREDENTIALS");
        }
        AuthException locked = capture(() -> service.login(login("an@example.com", "bad password")));
        assertThat(locked.status().value()).isEqualTo(423);
        assertThat(locked.code()).isEqualTo("ACCOUNT_LOCKED_TEMPORARILY");
        assertThat(locked.properties()).containsEntry("retryAfterSeconds", 60L);

        clock.advance(Duration.ofSeconds(20));
        AuthException still = capture(() -> service.login(login("an@example.com", PASSWORD)));
        assertThat(still.code()).isEqualTo("ACCOUNT_LOCKED_TEMPORARILY");
        assertThat(still.properties()).containsEntry("retryAfterSeconds", 40L);
        assertThat(stored(account).getFailedLoginCount()).isEqualTo(5);
        verify(sessions, never()).start(any());
    }

    @Test
    void afterTheLockEndsTheRightPasswordWorksAndResetsTheCount() {
        Account account = activeAccount("an@example.com", PASSWORD);
        for (int i = 0; i < 5; i++) capture(() -> service.login(login("an@example.com", "bad password")));
        clock.advance(Duration.ofSeconds(61));
        assertThat(service.login(login("an@example.com", PASSWORD))).isInstanceOf(AuthOutcome.Authenticated.class);
        assertThat(stored(account).getFailedLoginCount()).isZero();
        assertThat(stored(account).isLocked(clock.instant())).isFalse();
    }

    @Test
    void theSecondLockLastsFiveMinutes() {
        activeAccount("an@example.com", PASSWORD);
        for (int i = 0; i < 5; i++) capture(() -> service.login(login("an@example.com", "bad password")));
        clock.advance(Duration.ofSeconds(61));
        AuthException e = null;
        for (int i = 0; i < 5; i++) e = capture(() -> service.login(login("an@example.com", "bad password")));
        assertThat(e.status().value()).isEqualTo(423);
        assertThat(e.properties()).containsEntry("retryAfterSeconds", 300L);
    }

    @Test
    void anUnverifiedAccountWithTheRightPasswordGetsANewCodeAndIsToldToVerify() {
        service.register(new RegisterCommand("an@example.com", PASSWORD, "An", "vi"));
        clock.advance(Duration.ofSeconds(61));
        AuthException e = capture(() -> service.login(login("an@example.com", PASSWORD)));
        assertThat(e.status().value()).isEqualTo(403);
        assertThat(e.code()).isEqualTo("EMAIL_NOT_VERIFIED");
        assertThat(mails).hasSize(2);
        verify(sessions, never()).start(any());
    }

    @Test
    void suspendedAndBannedAccountsGetNoToken() {
        Account suspended = activeAccount("s@example.com", PASSWORD);
        suspended.setStatus(AccountStatus.SUSPENDED);
        accounts.save(suspended);
        assertThat(capture(() -> service.login(login("s@example.com", PASSWORD))).code()).isEqualTo("ACCOUNT_SUSPENDED");

        Account banned = activeAccount("b@example.com", PASSWORD);
        Instant until = clock.instant().plus(Duration.ofDays(3));
        restrictions = id -> id.equals(banned.getId()) ? Optional.of(new IdentityRestrictions.ActiveBan(until)) : Optional.empty();
        AuthException e = capture(() -> service.login(login("b@example.com", PASSWORD)));
        assertThat(e.code()).isEqualTo("ACCOUNT_BANNED");
        assertThat(e.properties()).containsEntry("banExpiresAt", until.toString());
        verify(sessions, never()).start(any());
    }

    @Test
    void anAccountWithAConfirmedTotpGetsAChallengeNotATokenAndNoSession() {
        activeAccount("an@example.com", PASSWORD);
        facts = new AccountSecurityLookup.Facts(false, true, 10);
        AuthOutcome outcome = service.login(login("an@example.com", PASSWORD));
        assertThat(outcome).isInstanceOfSatisfying(AuthOutcome.Challenged.class,
                c -> assertThat(c.kind()).isEqualTo(MfaChallenge.Kind.MFA_REQUIRED));
        verify(sessions, never()).start(any());
    }

    @Test
    @Tag("TC-ADM-01-01.2")
    void aStaffAccountWithoutTotpMustSetItUp() {
        activeAccount("admin@example.com", PASSWORD, "LEARNER", "PLATFORM_ADMIN");
        AuthOutcome outcome = service.login(login("admin@example.com", PASSWORD));
        assertThat(outcome).isInstanceOfSatisfying(AuthOutcome.Challenged.class,
                c -> assertThat(c.kind()).isEqualTo(MfaChallenge.Kind.MFA_SETUP_REQUIRED));
        verify(sessions, never()).start(any());

        // once TotpService has confirmed the secret (its own test), the next password login asks for the code
        facts = new AccountSecurityLookup.Facts(false, true, 10);
        AuthOutcome next = service.login(login("admin@example.com", PASSWORD));
        assertThat(next).isInstanceOfSatisfying(AuthOutcome.Challenged.class,
                c -> assertThat(c.kind()).isEqualTo(MfaChallenge.Kind.MFA_REQUIRED));
        verify(sessions, never()).start(any());
    }

    @Test
    void anInstructorIsNotStaff() {
        activeAccount("i@example.com", PASSWORD, "LEARNER", "INSTRUCTOR");
        assertThat(service.login(login("i@example.com", PASSWORD))).isInstanceOf(AuthOutcome.Authenticated.class);
    }

    // reset and change

    @Test
    @Tag("TC-OA-04-01")
    void resetSetsTheNewPasswordRevokesEverySessionAndSignsInHere() {
        Account account = activeAccount("an@example.com", PASSWORD);
        account.recordFailedLogin(clock.instant());
        accounts.save(account);
        service.forgotPassword("an@example.com", "vi");
        AuthOutcome outcome = service.resetPassword(new ResetPasswordCommand("an@example.com", "100000",
                "a brand new password", Client.WEB, "Chrome"));
        assertThat(outcome).isInstanceOf(AuthOutcome.Authenticated.class);
        assertThat(stored(account).getPasswordHash()).isEqualTo("h:a brand new password");
        assertThat(stored(account).getFailedLoginCount()).isZero();
        verify(sessions).revokeOthers(account.getId(), null);

        // a TOTP account gets the MFA_REQUIRED challenge instead of a token on the next reset
        facts = new AccountSecurityLookup.Facts(false, true, 10);
        clock.advance(Duration.ofSeconds(61));
        service.forgotPassword("an@example.com", "vi");
        AuthOutcome second = service.resetPassword(new ResetPasswordCommand("an@example.com",
                mails.get(mails.size() - 1).code(), "another new password", Client.WEB, "Chrome"));
        assertThat(second).isInstanceOfSatisfying(AuthOutcome.Challenged.class,
                c -> assertThat(c.kind()).isEqualTo(MfaChallenge.Kind.MFA_REQUIRED));
        verify(sessions, times(1)).start(any());
    }

    @Test
    void resetWithAWeakPasswordKeepsTheCodeUsable() {
        activeAccount("an@example.com", PASSWORD);
        service.forgotPassword("an@example.com", "vi");
        assertThat(capture(() -> service.resetPassword(new ResetPasswordCommand("an@example.com", "100000", "matkhau123",
                Client.WEB, null))).code()).isEqualTo("WEAK_PASSWORD");
        assertThat(service.resetPassword(new ResetPasswordCommand("an@example.com", "100000", "a brand new password",
                Client.WEB, null))).isNotNull();
    }

    @Test
    void resetOfAGoogleOnlyAccountSetsItsFirstPasswordAndAWrongCodeCountsAnAttempt() {
        Account account = googleOnly("g@example.com");
        service.forgotPassword("g@example.com", "vi");
        assertThat(capture(() -> service.resetPassword(new ResetPasswordCommand("g@example.com", "999999",
                "a brand new password", Client.WEB, null))).code()).isEqualTo("CODE_INVALID");
        service.resetPassword(new ResetPasswordCommand("g@example.com", "100000", "a brand new password", Client.WEB, null));
        assertThat(stored(account).hasPassword()).isTrue();
    }

    @Test
    void changePasswordRevokesTheOtherSessionsOnly() {
        Account account = activeAccount("an@example.com", PASSWORD);
        service.changePassword(account.getId(), "sid-9", PASSWORD, "a brand new password");
        assertThat(stored(account).getPasswordHash()).isEqualTo("h:a brand new password");
        verify(sessions).requireActive(account.getId(), "sid-9");
        verify(sessions).revokeOthers(account.getId(), "sid-9");
    }

    @Test
    void changePasswordWithAWrongCurrentPasswordChangesNothingAndCounts() {
        Account account = activeAccount("an@example.com", PASSWORD);
        AuthException e = capture(() -> service.changePassword(account.getId(), "sid-9", "wrong password", "a brand new password"));
        assertThat(e.code()).isEqualTo("INVALID_CREDENTIALS");
        assertThat(stored(account).getPasswordHash()).isEqualTo("h:" + PASSWORD);
        assertThat(stored(account).getFailedLoginCount()).isEqualTo(1);
        verify(sessions, never()).revokeOthers(any(), any());
    }

    @Test
    void changePasswordOnAGoogleOnlyAccountAsksForTheForgotFlow() {
        Account account = googleOnly("g@example.com");
        assertThat(capture(() -> service.changePassword(account.getId(), "sid-9", "x", "a brand new password")).code())
                .isEqualTo("PASSWORD_NOT_SET");
    }

    @Test
    void changePasswordChecksThePolicyAgainstTheEmail() {
        Account account = activeAccount("an@example.com", PASSWORD);
        assertThat(capture(() -> service.changePassword(account.getId(), "sid-9", PASSWORD, "an@example.com")).properties())
                .containsEntry("errors", Map.of("password", "MATCHES_EMAIL"));
    }

    @Test
    void securitySummaryCombinesAccountAndSecondFactorFacts() {
        Account account = activeAccount("admin@example.com", PASSWORD, "PLATFORM_ADMIN");
        facts = new AccountSecurityLookup.Facts(true, true, 8);
        var summary = service.securitySummary(account.getId(), "sid-9");
        assertThat(summary.hasPassword()).isTrue();
        assertThat(summary.googleLinked()).isTrue();
        assertThat(summary.totpEnabled()).isTrue();
        assertThat(summary.totpRequired()).isTrue();
        assertThat(summary.recoveryCodesLeft()).isEqualTo(8);
    }

    @Test
    void theDirectoryExpandsCompositeRolesIntoRolesAndEntitlements() {
        Account account = activeAccount("admin@example.com", PASSWORD, "LEARNER", "PLATFORM_ADMIN");
        var view = new AccountDirectory(accounts, () -> new RoleCatalog(Map.of("PLATFORM_ADMIN", Set.of("SUPPORT_AGENT")),
                Map.of("LEARNER", Set.of("notification.read.self"), "SUPPORT_AGENT", Set.of("user.profile.read.any"))),
                id -> Optional.empty()).view(account);
        assertThat(view.roles()).containsExactly("LEARNER", "PLATFORM_ADMIN", "SUPPORT_AGENT");
        assertThat(view.entitlements()).containsExactly("notification.read.self", "user.profile.read.any");
        assertThat(view.staff()).isTrue();
    }

    // external sign-in and second-factor interplay

    private com.cinx.auth.account.application.query.AccountView view(AccountStatus status, boolean staff) {
        return new com.cinx.auth.account.application.query.AccountView("id-g", "g@example.com", "G", status,
                status == AccountStatus.BANNED ? clock.instant().plusSeconds(60) : null, false, staff, List.of("LEARNER"), List.of());
    }

    @Test
    void anExternalSignInStartsALevelOneSessionWithTheProviderAsAmr() {
        AuthOutcome outcome = service.signInExternal(view(AccountStatus.ACTIVE, false), Client.MOBILE, "Pixel", "google");

        assertThat(outcome).isInstanceOf(AuthOutcome.Authenticated.class);
        ArgumentCaptor<StartSessionCommand> started = ArgumentCaptor.forClass(StartSessionCommand.class);
        verify(sessions).start(started.capture());
        assertThat(started.getValue().amr()).containsExactly("google");
        assertThat(started.getValue().acr()).isEqualTo("urn:cinx:loa:1");
    }

    @Test
    void anExternalSignInStillMeetsTheSecondFactorGates() {
        facts = new AccountSecurityLookup.Facts(true, true, 10);
        service.signInExternal(view(AccountStatus.ACTIVE, false), Client.WEB, null, "google");
        verify(sessions).challenge("id-g", MfaChallenge.Kind.MFA_REQUIRED, Client.WEB, null, "google");

        facts = new AccountSecurityLookup.Facts(true, false, 0);
        service.signInExternal(view(AccountStatus.ACTIVE, true), Client.ADMIN, null, "google");
        verify(sessions).challenge("id-g", MfaChallenge.Kind.MFA_SETUP_REQUIRED, Client.ADMIN, null, "google");
        verify(sessions, never()).start(any());
    }

    @Test
    void anExternalSignInOfASuspendedOrBannedAccountGetsNoToken() {
        assertThat(capture(() -> service.signInExternal(view(AccountStatus.SUSPENDED, false), Client.WEB, null, "google")).code())
                .isEqualTo("ACCOUNT_SUSPENDED");
        AuthException banned = capture(() -> service.signInExternal(view(AccountStatus.BANNED, false), Client.WEB, null, "google"));
        assertThat(banned.code()).isEqualTo("ACCOUNT_BANNED");
        assertThat(banned.properties()).containsKey("banExpiresAt");
        verify(sessions, never()).start(any());
    }

    @Test
    void withTotpOnTheMissCountSurvivesTheCorrectPasswordUntilTheCodeIsAccepted() {
        Account account = activeAccount("an@example.com", PASSWORD);
        account.recordFailedLogin(clock.instant());
        account.recordFailedLogin(clock.instant());
        accounts.save(account);
        facts = new AccountSecurityLookup.Facts(false, true, 10);

        service.login(login("an@example.com", PASSWORD));

        assertThat(stored(account).getFailedLoginCount()).isEqualTo(2);
    }
}
