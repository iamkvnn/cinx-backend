package com.cinx.auth.mfa.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

import com.cinx.auth.AbstractMySqlContainerTest;
import com.cinx.auth.account.application.AccountService;
import com.cinx.auth.account.application.command.LoginCommand;
import com.cinx.auth.account.application.command.RegisterCommand;
import com.cinx.auth.account.application.command.VerifyEmailCommand;
import com.cinx.auth.mfa.domain.Base32;
import com.cinx.auth.mfa.domain.Totp;
import com.cinx.auth.session.application.AuthOutcome;
import com.cinx.auth.session.application.ISessionService;
import com.cinx.auth.session.application.IssuedTokens;
import com.cinx.auth.shared.application.AuthException;
import com.cinx.auth.shared.domain.Client;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Authenticator-app enrolment and sign-in over real MySQL: confirm with a first code, ten recovery codes, a code that
 * is never accepted twice, and disabling. Codes are computed from the secret the service returns; only mail is mocked.
 */
class TotpEnrolmentIT extends AbstractMySqlContainerTest {
    private static final String PASSWORD = "Str0ng-Pass-2026!";

    @Autowired AccountService accounts;
    @Autowired TotpService totp;
    @Autowired ISessionService sessions;

    @Test
    @Tag("TC-ADM-01-01")
    void confirmingWithTheRightCodeTurnsItOnAndGivesTenRecoveryCodes() {
        Enrolled user = enrolled();

        assertThat(user.recoveryCodes).hasSize(10).doesNotHaveDuplicates();
        assertThatThrownBy(() -> totp.setup(user.session.user().id(), user.session.sessionId(), null))
                .isInstanceOfSatisfying(AuthException.class, e -> assertThat(e.code()).isEqualTo("TOTP_ALREADY_ENABLED"));
    }

    @Test
    @Tag("TC-ADM-01-01")
    void aWrongFirstCodeKeepsTheEnrolmentUnconfirmed() {
        IssuedTokens session = signUp();
        totp.setup(session.user().id(), session.sessionId(), null);

        assertThatThrownBy(() -> totp.confirm(session.user().id(), session.sessionId(), null, "12345a"))
                .isInstanceOfSatisfying(AuthException.class, e -> assertThat(e.code()).isEqualTo("TOTP_INVALID"));

        assertThat(accounts.login(new LoginCommand(emailOf(session), PASSWORD, Client.WEB, "x"))).isInstanceOf(AuthOutcome.Authenticated.class);
    }

    @Test
    @Tag("TC-ADM-01-01")
    void afterEnrolmentThePasswordAloneOnlyOpensAChallengeAndTheRightCodeFinishesIt() {
        Enrolled user = enrolled();

        var outcome = accounts.login(new LoginCommand(user.email, PASSWORD, Client.WEB, "phone"));
        assertThat(outcome).isInstanceOf(AuthOutcome.Challenged.class);
        String challenge = ((AuthOutcome.Challenged) outcome).challengeToken();

        IssuedTokens tokens = totp.loginMfa(challenge, nextCode(user.secret));

        assertThat(tokens.user().id()).isEqualTo(user.session.user().id());
        assertThatThrownBy(() -> totp.loginMfa(challenge, nextCode(user.secret))).isInstanceOfSatisfying(AuthException.class,
                e -> assertThat(e.code()).isEqualTo("CHALLENGE_INVALID"));
    }

    @Test
    @Tag("TC-ADM-01-01")
    void aCodeAlreadyUsedIsNotAcceptedAgain() {
        Enrolled user = enrolled();
        String challenge = challenge(user);
        totp.loginMfa(challenge, nextCode(user.secret));

        assertThatThrownBy(() -> totp.loginMfa(challenge(user), nextCode(user.secret))).isInstanceOfSatisfying(AuthException.class,
                e -> assertThat(e.code()).isEqualTo("TOTP_INVALID"));
    }

    @Test
    @Tag("TC-ADM-01-01")
    void aRecoveryCodeSignsInOnceAndIsThenSpent() {
        Enrolled user = enrolled();
        String recovery = user.recoveryCodes.get(0);

        assertThat(totp.loginMfa(challenge(user), recovery.toLowerCase()).sessionId()).isNotNull();

        assertThatThrownBy(() -> totp.loginMfa(challenge(user), recovery)).isInstanceOfSatisfying(AuthException.class,
                e -> assertThat(e.code()).isEqualTo("TOTP_INVALID"));
    }

    @Test
    @Tag("TC-ADM-01-01")
    void fiveWrongCodesVoidTheChallengeEvenForTheRightCode() {
        Enrolled user = enrolled();
        String challenge = challenge(user);

        for (int i = 0; i < 5; i++) {
            assertThatThrownBy(() -> totp.loginMfa(challenge, "000000")).isInstanceOf(AuthException.class);
        }

        assertThatThrownBy(() -> totp.loginMfa(challenge, nextCode(user.secret))).isInstanceOf(AuthException.class);
    }

    @Test
    @Tag("TC-ADM-01-01")
    void turningItOffNeedsAValidCodeEndsOtherSessionsAndRestoresPasswordOnlySignIn() {
        Enrolled user = enrolled();
        IssuedTokens other = totp.loginMfa(challenge(user), user.recoveryCodes.get(0));
        String accountId = user.session.user().id();

        assertThatThrownBy(() -> totp.disable(accountId, user.session.sessionId(), "000000")).isInstanceOfSatisfying(AuthException.class,
                e -> assertThat(e.code()).isEqualTo("TOTP_INVALID"));
        sessions.requireActive(accountId, other.sessionId());

        totp.disable(accountId, user.session.sessionId(), user.recoveryCodes.get(1));

        assertThatThrownBy(() -> sessions.requireActive(accountId, other.sessionId())).isInstanceOf(AuthException.class);
        assertThat(accounts.login(new LoginCommand(user.email, PASSWORD, Client.WEB, "x"))).isInstanceOf(AuthOutcome.Authenticated.class);
        assertThatThrownBy(() -> totp.disable(accountId, user.session.sessionId(), user.recoveryCodes.get(2)))
                .isInstanceOfSatisfying(AuthException.class, e -> assertThat(e.code()).isEqualTo("TOTP_NOT_ENABLED"));
    }

    private String challenge(Enrolled user) {
        return ((AuthOutcome.Challenged) accounts.login(new LoginCommand(user.email, PASSWORD, Client.WEB, "phone"))).challengeToken();
    }

    private Enrolled enrolled() {
        IssuedTokens session = signUp();
        var setup = totp.setup(session.user().id(), session.sessionId(), null);
        byte[] secret = Base32.decode(setup.secret());
        var done = totp.confirm(session.user().id(), session.sessionId(), null, Totp.generate(secret, Totp.stepAt(Instant.now())));
        return new Enrolled(emailOf(session), session, secret, done.recoveryCodes());
    }

    // one step ahead of the code used to confirm, still inside the accepted window
    private static String nextCode(byte[] secret) {
        return Totp.generate(secret, Totp.stepAt(Instant.now()) + 1);
    }

    private static String emailOf(IssuedTokens tokens) {
        return tokens.user().email();
    }

    private IssuedTokens signUp() {
        String email = "it-" + UUID.randomUUID() + "@cinx.test";
        accounts.register(new RegisterCommand(email, PASSWORD, "Test Learner", "vi"));
        var code = ArgumentCaptor.forClass(String.class);
        verify(mail, atLeastOnce()).send(any(), eq(email), any(), any(), code.capture(), any(), any());
        return accounts.verifyEmail(new VerifyEmailCommand(email, code.getValue(), Client.WEB, "it"));
    }

    private record Enrolled(String email, IssuedTokens session, byte[] secret, java.util.List<String> recoveryCodes) {
    }
}
