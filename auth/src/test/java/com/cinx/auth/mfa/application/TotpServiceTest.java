package com.cinx.auth.mfa.application;

import com.cinx.auth.account.application.AccountGuard;
import com.cinx.auth.account.application.IAccountDirectory;
import com.cinx.auth.account.application.query.AccountView;
import com.cinx.auth.account.domain.Account;
import com.cinx.auth.account.domain.AccountStatus;
import com.cinx.auth.mfa.domain.Base32;
import com.cinx.auth.mfa.domain.RecoveryCodeRepository;
import com.cinx.auth.mfa.domain.Totp;
import com.cinx.auth.mfa.domain.TotpCredential;
import com.cinx.auth.mfa.domain.TotpCredentialRepository;
import com.cinx.auth.mfa.infrastructure.AesGcmSecretVault;
import com.cinx.auth.session.application.ChallengeInfo;
import com.cinx.auth.session.application.ISessionService;
import com.cinx.auth.session.application.IssuedTokens;
import com.cinx.auth.session.application.StartSessionCommand;
import com.cinx.auth.session.domain.MfaChallenge;
import com.cinx.auth.shared.application.AuthException;
import com.cinx.auth.shared.domain.Client;
import com.cinx.auth.testsupport.InMemoryStores;
import com.cinx.auth.testsupport.MutableClock;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class TotpServiceTest {
    static class Credentials implements TotpCredentialRepository {
        final Map<String, TotpCredential> byAccount = new HashMap<>();
        public Optional<TotpCredential> lock(String accountId) { return Optional.ofNullable(byAccount.get(accountId)); }
        public TotpCredential save(TotpCredential credential) { byAccount.put(credential.getAccountId(), credential); return credential; }
        public void delete(String accountId) { byAccount.remove(accountId); }
    }

    static class Recoveries implements RecoveryCodeRepository {
        final Map<String, Set<String>> unused = new HashMap<>();
        public void replaceAll(String accountId, List<String> hashes, Instant now) { unused.put(accountId, new HashSet<>(hashes)); }
        public boolean consume(String accountId, String hash, Instant now) { return unused.getOrDefault(accountId, new HashSet<>()).remove(hash); }
        public void deleteAll(String accountId) { unused.remove(accountId); }
    }

    private final MutableClock clock = new MutableClock(Instant.parse("2026-11-24T10:00:00Z"));
    private final Credentials credentials = new Credentials();
    private final Recoveries recoveries = new Recoveries();
    private final AesGcmSecretVault vault = AesGcmSecretVault.random();
    private final ISessionService sessions = mock(ISessionService.class);
    private final InMemoryStores.Accounts accountStore = new InMemoryStores.Accounts();
    private boolean staff;
    private AccountStatus status = AccountStatus.ACTIVE;
    private TotpService service;

    @BeforeEach
    void setUp() {
        Account account = Account.register("a1", "an@example.com", "an@example.com", "An", "h:x", clock.instant());
        account.activate(clock.instant());
        accountStore.save(account);
        IAccountDirectory directory = id -> Optional.of(new AccountView(id, "an@example.com", "An", status, null, true, staff,
                List.of("LEARNER"), List.of()));
        service = new TotpService(credentials, recoveries, vault, sessions, directory, new AccountGuard(accountStore, clock), clock);
        IssuedTokens tokens = new IssuedTokens("access", 900, "refresh", 2592000, "sid-new",
                new IssuedTokens.User("a1", "an@example.com", "An", List.of("LEARNER")));
        when(sessions.start(any())).thenReturn(tokens);
        when(sessions.stepUp("a1", "sid-1")).thenReturn(tokens);
    }

    private byte[] enroll() {
        TotpSetupView setup = service.setup("a1", "sid-1", null);
        byte[] secret = Base32.decode(setup.secret());
        service.confirm("a1", "sid-1", null, Totp.generate(secret, Totp.stepAt(clock.instant())));
        return secret;
    }

    private String code(byte[] secret, long stepOffset) {
        return Totp.generate(secret, Totp.stepAt(clock.instant()) + stepOffset);
    }

    private void challenge(MfaChallenge.Kind kind, String firstFactor) {
        when(sessions.openChallenge("challenge", kind)).thenReturn(new ChallengeInfo("a1", kind, Client.ADMIN, "Mac", firstFactor));
    }

    private AuthException failure(Runnable action) {
        try {
            action.run();
        } catch (AuthException e) {
            return e;
        }
        throw new AssertionError("expected AuthException");
    }

    @Test
    void setupGivesABase32SecretAnOtpauthUriAndStoresOnlyCiphertext() {
        TotpSetupView setup = service.setup("a1", "sid-1", null);

        assertThat(setup.secret()).matches("[A-Z2-7]{32}");
        assertThat(setup.otpauthUri()).startsWith("otpauth://totp/Cinx:an%40example.com?secret=" + setup.secret())
                .endsWith("&issuer=Cinx");
        TotpCredential stored = credentials.byAccount.get("a1");
        assertThat(stored.isConfirmed()).isFalse();
        assertThat(stored.getSecretCiphertext()).doesNotContain(setup.secret());
        assertThat(vault.decrypt(stored.getSecretCiphertext())).isEqualTo(Base32.decode(setup.secret())).hasSize(20);
        verify(sessions).requireActive("a1", "sid-1");
    }

    @Test
    void settingUpAgainBeforeConfirmingReplacesTheSecretButAfterConfirmingIsRefused() {
        String first = service.setup("a1", "sid-1", null).secret();
        String second = service.setup("a1", "sid-1", null).secret();
        assertThat(second).isNotEqualTo(first);

        enroll();
        AuthException e = failure(() -> service.setup("a1", "sid-1", null));
        assertThat(e.code()).isEqualTo("TOTP_ALREADY_ENABLED");
        assertThat(e.status().value()).isEqualTo(409);
    }

    @Test
    void confirmingWithTheFirstCodeTurnsItOnReturnsTenRecoveryCodesAndEndsOtherSessions() {
        byte[] secret = Base32.decode(service.setup("a1", "sid-1", null).secret());

        TotpEnrolledView enrolled = service.confirm("a1", "sid-1", null, code(secret, 0));

        assertThat(enrolled.tokens()).isNull();
        assertThat(enrolled.recoveryCodes()).hasSize(10).allMatch(c -> c.matches("[2-9A-Z]{4}-[2-9A-Z]{4}"));
        assertThat(credentials.byAccount.get("a1").isConfirmed()).isTrue();
        assertThat(recoveries.unused.get("a1")).hasSize(10).doesNotContainAnyElementsOf(enrolled.recoveryCodes());
        verify(sessions).revokeOthers("a1", "sid-1");
    }

    @Test
    void aWrongConfirmationCodeIsTotpInvalidAndLeavesItOff() {
        service.setup("a1", "sid-1", null);

        AuthException e = failure(() -> service.confirm("a1", "sid-1", null, "000000"));

        assertThat(e.code()).isEqualTo("TOTP_INVALID");
        assertThat(e.status().value()).isEqualTo(400);
        assertThat(credentials.byAccount.get("a1").isConfirmed()).isFalse();
        verify(sessions, never()).revokeOthers(any(), any());
    }

    @Test
    void confirmingWithoutSettingUpIsInvalid() {
        assertThat(failure(() -> service.confirm("a1", "sid-1", null, "123456")).code()).isEqualTo("TOTP_INVALID");
    }

    @Test
    void enrolmentInsideASetupChallengeReturnsALevelTwoSessionAndEndsEveryOtherSession() {
        challenge(MfaChallenge.Kind.MFA_SETUP_REQUIRED, "pwd");
        byte[] secret = Base32.decode(service.setup(null, null, "challenge").secret());

        TotpEnrolledView enrolled = service.confirm(null, null, "challenge", code(secret, 0));

        assertThat(enrolled.tokens()).isNotNull();
        ArgumentCaptor<StartSessionCommand> started = ArgumentCaptor.forClass(StartSessionCommand.class);
        verify(sessions).start(started.capture());
        assertThat(started.getValue().acr()).isEqualTo("urn:cinx:loa:2");
        assertThat(started.getValue().amr()).containsExactly("pwd", "otp");
        assertThat(started.getValue().client()).isEqualTo(Client.ADMIN);
        verify(sessions).finishChallenge("challenge");
        verify(sessions).revokeOthers("a1", null);
    }

    @Test
    void aWrongCodeInASetupChallengeCountsAgainstTheChallenge() {
        challenge(MfaChallenge.Kind.MFA_SETUP_REQUIRED, "pwd");
        service.setup(null, null, "challenge");

        assertThat(failure(() -> service.confirm(null, null, "challenge", "000000")).code()).isEqualTo("TOTP_INVALID");

        verify(sessions).failChallenge("challenge");
        verify(sessions, never()).finishChallenge(any());
    }

    @Test
    void setupAndConfirmWithoutABearerNeedAChallengeToken() {
        assertThat(failure(() -> service.setup(null, null, null)).code()).isEqualTo("UNAUTHORIZED");
        assertThat(failure(() -> service.confirm(null, null, " ", "123456")).code()).isEqualTo("UNAUTHORIZED");
    }

    @Test
    void aChallengeOfTheWrongKindOrAnExpiredOneIsRefused() {
        when(sessions.openChallenge("challenge", MfaChallenge.Kind.MFA_REQUIRED))
                .thenThrow(new AuthException(org.springframework.http.HttpStatus.UNAUTHORIZED, "CHALLENGE_INVALID", "x"));

        assertThat(failure(() -> service.loginMfa("challenge", "123456")).code()).isEqualTo("CHALLENGE_INVALID");
        verify(sessions, never()).start(any());
    }

    @Test
    void secondFactorSignInGivesALevelTwoSessionWithPwdAndOtp() {
        byte[] secret = enroll();
        clock.advance(Duration.ofSeconds(30));
        challenge(MfaChallenge.Kind.MFA_REQUIRED, "pwd");

        service.loginMfa("challenge", code(secret, 0));

        ArgumentCaptor<StartSessionCommand> started = ArgumentCaptor.forClass(StartSessionCommand.class);
        verify(sessions, org.mockito.Mockito.atLeastOnce()).start(started.capture());
        StartSessionCommand command = started.getValue();
        assertThat(command.acr()).isEqualTo("urn:cinx:loa:2");
        assertThat(command.amr()).containsExactly("pwd", "otp");
        verify(sessions).finishChallenge("challenge");
    }

    @Test
    void aGoogleFirstFactorKeepsGoogleInTheAmr() {
        byte[] secret = enroll();
        clock.advance(Duration.ofSeconds(30));
        challenge(MfaChallenge.Kind.MFA_REQUIRED, "google");

        service.loginMfa("challenge", code(secret, 0));

        ArgumentCaptor<StartSessionCommand> started = ArgumentCaptor.forClass(StartSessionCommand.class);
        verify(sessions, org.mockito.Mockito.atLeastOnce()).start(started.capture());
        assertThat(started.getValue().amr()).containsExactly("google", "otp");
    }

    @Test
    void aWrongCodeCountsAgainstTheChallengeAndGivesNoSession() {
        enroll();
        challenge(MfaChallenge.Kind.MFA_REQUIRED, "pwd");
        org.mockito.Mockito.clearInvocations(sessions);

        assertThat(failure(() -> service.loginMfa("challenge", "000000")).code()).isEqualTo("TOTP_INVALID");

        verify(sessions).failChallenge("challenge");
        verify(sessions, never()).start(any());
        verify(sessions, never()).finishChallenge(any());
    }

    @Test
    void aCodeCannotBeUsedTwiceNorAnEarlierOneAfterIt() {
        byte[] secret = enroll();
        clock.advance(Duration.ofSeconds(60));
        challenge(MfaChallenge.Kind.MFA_REQUIRED, "pwd");
        String code = code(secret, 0);

        service.loginMfa("challenge", code);

        assertThat(failure(() -> service.loginMfa("challenge", code)).code()).isEqualTo("TOTP_INVALID");
        assertThat(failure(() -> service.loginMfa("challenge", code(secret, -1))).code()).isEqualTo("TOTP_INVALID");
        assertThat(failure(() -> service.stepUp("a1", "sid-1", code)).code()).isEqualTo("TOTP_INVALID");
    }

    @Test
    void theCodeOfTheLastEnrolmentStepCannotBeReplayedEither() {
        byte[] secret = enroll();
        challenge(MfaChallenge.Kind.MFA_REQUIRED, "pwd");

        assertThat(failure(() -> service.loginMfa("challenge", code(secret, 0))).code()).isEqualTo("TOTP_INVALID");
    }

    @Test
    void aCodeOneStepOldIsAcceptedButTwoStepsOldIsNot() {
        byte[] secret = enroll();
        clock.advance(Duration.ofSeconds(90));
        challenge(MfaChallenge.Kind.MFA_REQUIRED, "pwd");

        assertThat(failure(() -> service.loginMfa("challenge", code(secret, -2))).code()).isEqualTo("TOTP_INVALID");
        service.loginMfa("challenge", code(secret, -1));
    }

    @Test
    void aRecoveryCodeWorksOnceAndTypingItLoosely() {
        byte[] secret = Base32.decode(service.setup("a1", "sid-1", null).secret());
        List<String> codes = service.confirm("a1", "sid-1", null, code(secret, 0)).recoveryCodes();
        challenge(MfaChallenge.Kind.MFA_REQUIRED, "pwd");
        String loose = " " + codes.get(0).toLowerCase().replace("-", "") + " ";

        service.loginMfa("challenge", loose);

        assertThat(failure(() -> service.loginMfa("challenge", codes.get(0))).code()).isEqualTo("TOTP_INVALID");
        assertThat(recoveries.unused.get("a1")).hasSize(9);
        service.loginMfa("challenge", codes.get(1));
    }

    @Test
    void fiveWrongCodesLockTheAccountForSignInToo() {
        enroll();
        challenge(MfaChallenge.Kind.MFA_REQUIRED, "pwd");
        for (int i = 0; i < 4; i++) assertThat(failure(() -> service.loginMfa("challenge", "000000")).code()).isEqualTo("TOTP_INVALID");

        AuthException locked = failure(() -> service.loginMfa("challenge", "000000"));

        assertThat(locked.status().value()).isEqualTo(423);
        assertThat(failure(() -> service.loginMfa("challenge", "000000")).code()).isEqualTo("ACCOUNT_LOCKED_TEMPORARILY");
    }

    @Test
    void aCorrectSecondFactorClearsTheMissCount() {
        byte[] secret = enroll();
        clock.advance(Duration.ofSeconds(60));
        challenge(MfaChallenge.Kind.MFA_REQUIRED, "pwd");
        for (int i = 0; i < 3; i++) failure(() -> service.loginMfa("challenge", "000000"));

        service.loginMfa("challenge", code(secret, 0));

        assertThat(accountStore.byId.get("a1").getFailedLoginCount()).isZero();
    }

    @Test
    void aSuspendedAccountCannotFinishASignIn() {
        byte[] secret = enroll();
        clock.advance(Duration.ofSeconds(60));
        challenge(MfaChallenge.Kind.MFA_REQUIRED, "pwd");
        status = AccountStatus.SUSPENDED;

        assertThat(failure(() -> service.loginMfa("challenge", code(secret, 0))).code()).isEqualTo("CHALLENGE_INVALID");
        verify(sessions, never()).finishChallenge(any());
    }

    @Test
    void stepUpGivesTheSameSessionALevelTwoToken() {
        byte[] secret = enroll();
        clock.advance(Duration.ofSeconds(60));

        IssuedTokens tokens = service.stepUp("a1", "sid-1", code(secret, 0));

        assertThat(tokens.accessToken()).isEqualTo("access");
        verify(sessions).stepUp("a1", "sid-1");
    }

    @Test
    void stepUpWithoutTotpIsNotEnabledAndAWrongCodeIsInvalid() {
        AuthException off = failure(() -> service.stepUp("a1", "sid-1", "123456"));
        assertThat(off.code()).isEqualTo("TOTP_NOT_ENABLED");
        assertThat(off.status().value()).isEqualTo(409);

        enroll();
        assertThat(failure(() -> service.stepUp("a1", "sid-1", "000000")).code()).isEqualTo("TOTP_INVALID");
        verify(sessions, never()).stepUp(any(), any());
    }

    @Test
    void disablingNeedsACurrentCodeThenRemovesTheSecretAndRecoveryCodesAndEndsOtherSessions() {
        byte[] secret = enroll();
        clock.advance(Duration.ofSeconds(60));
        assertThat(failure(() -> service.disable("a1", "sid-1", "000000")).code()).isEqualTo("TOTP_INVALID");
        assertThat(credentials.byAccount).containsKey("a1");
        org.mockito.Mockito.clearInvocations(sessions);

        service.disable("a1", "sid-1", code(secret, 0));

        assertThat(credentials.byAccount).doesNotContainKey("a1");
        assertThat(recoveries.unused).doesNotContainKey("a1");
        verify(sessions).revokeOthers("a1", "sid-1");
    }

    @Test
    void staffCannotDisableTotpEvenWithAValidCode() {
        byte[] secret = enroll();
        clock.advance(Duration.ofSeconds(60));
        staff = true;

        AuthException e = failure(() -> service.disable("a1", "sid-1", code(secret, 0)));

        assertThat(e.code()).isEqualTo("MFA_REQUIRED_FOR_ROLE");
        assertThat(e.status().value()).isEqualTo(403);
        assertThat(credentials.byAccount).containsKey("a1");
    }

    @Test
    void disablingWhenItIsOffIsNotEnabled() {
        assertThat(failure(() -> service.disable("a1", "sid-1", "123456")).code()).isEqualTo("TOTP_NOT_ENABLED");
    }

    @Test
    void signedOutSessionsCannotTouchTotp() {
        org.mockito.Mockito.doThrow(new AuthException(org.springframework.http.HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "ended"))
                .when(sessions).requireActive("a1", "dead");

        assertThat(failure(() -> service.setup("a1", "dead", null)).code()).isEqualTo("UNAUTHORIZED");
        assertThat(failure(() -> service.stepUp("a1", "dead", "123456")).code()).isEqualTo("UNAUTHORIZED");
        assertThat(failure(() -> service.disable("a1", "dead", "123456")).code()).isEqualTo("UNAUTHORIZED");
        assertThat(credentials.byAccount).isEmpty();
    }
}
