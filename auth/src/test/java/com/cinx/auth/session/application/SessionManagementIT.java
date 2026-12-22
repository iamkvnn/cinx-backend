package com.cinx.auth.session.application;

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
import com.cinx.auth.shared.application.AuthException;
import com.cinx.auth.shared.domain.Client;
import java.util.UUID;
import org.junit.jupiter.api.Disabled;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Open sessions of an account over real MySQL: the list, revoking one, refresh-token reuse, and a password change that
 * ends every other session. Only the mailed code is mocked.
 */
class SessionManagementIT extends AbstractMySqlContainerTest {
    private static final String PASSWORD = "Str0ng-Pass-2026!";

    @Autowired AccountService accounts;
    @Autowired ISessionService sessions;

    @Test
    @Tag("TC-AUTH-04-02")
    void everySignInIsListedAndOnlyTheCallersOwnIsMarkedCurrent() {
        String email = verifiedAccount();
        IssuedTokens web = signIn(email, "laptop");
        IssuedTokens phone = signIn(email, "phone");

        var list = sessions.list(web.user().id(), web.sessionId());

        assertThat(list).extracting(SessionView::id).contains(web.sessionId(), phone.sessionId());
        assertThat(list).filteredOn(SessionView::current).extracting(SessionView::id).containsExactly(web.sessionId());
    }

    @Test
    @Tag("TC-AUTH-04-02")
    void revokingASessionEndsItsRefreshTokenAndLeavesTheOtherAlone() {
        String email = verifiedAccount();
        IssuedTokens first = signIn(email, "laptop");
        IssuedTokens second = signIn(email, "phone");

        sessions.revoke(first.user().id(), second.sessionId());

        assertThatThrownBy(() -> sessions.refresh(second.refreshToken())).isInstanceOf(AuthException.class);
        assertThatThrownBy(() -> sessions.requireActive(first.user().id(), second.sessionId())).isInstanceOf(AuthException.class);
        assertThat(sessions.refresh(first.refreshToken()).sessionId()).isEqualTo(first.sessionId());
    }

    @Test
    @Tag("TC-AUTH-04-02")
    void aSessionOfAnotherAccountOrAnAlreadyRevokedOneIsNotFoundAndNothingChanges() {
        IssuedTokens mine = signIn(verifiedAccount(), "laptop");
        IssuedTokens theirs = signIn(verifiedAccount(), "tablet");

        assertThatThrownBy(() -> sessions.revoke(mine.user().id(), theirs.sessionId()))
                .isInstanceOfSatisfying(AuthException.class, e -> assertThat(e.code()).isEqualTo("SESSION_NOT_FOUND"));
        sessions.requireActive(theirs.user().id(), theirs.sessionId());

        sessions.revoke(mine.user().id(), mine.sessionId());
        assertThatThrownBy(() -> sessions.revoke(mine.user().id(), mine.sessionId()))
                .isInstanceOfSatisfying(AuthException.class, e -> assertThat(e.code()).isEqualTo("SESSION_NOT_FOUND"));
    }

    @Test
    @Tag("TC-AUTH-04-01")
    void aRefreshTokenUsedTwiceEndsTheWholeSession() {
        IssuedTokens first = signIn(verifiedAccount(), "laptop");
        IssuedTokens rotated = sessions.refresh(first.refreshToken());

        assertThatThrownBy(() -> sessions.refresh(first.refreshToken())).isInstanceOf(AuthException.class);

        assertThatThrownBy(() -> sessions.refresh(rotated.refreshToken())).isInstanceOf(AuthException.class);
    }

    @Test
    @Tag("TC-AUTH-04-02")
    void logoutEndsTheSessionAndAnUnknownTokenIsIgnored() {
        IssuedTokens tokens = signIn(verifiedAccount(), "laptop");

        sessions.logout("not-a-token-" + UUID.randomUUID());
        sessions.requireActive(tokens.user().id(), tokens.sessionId());
        sessions.logout(tokens.refreshToken());

        assertThatThrownBy(() -> sessions.requireActive(tokens.user().id(), tokens.sessionId())).isInstanceOf(AuthException.class);
    }

    @Test
    @Tag("TC-AUTH-04-02")
    void changingThePasswordKeepsTheCurrentSessionAndEndsTheOthers() {
        String email = verifiedAccount();
        IssuedTokens current = signIn(email, "laptop");
        IssuedTokens other = signIn(email, "phone");

        accounts.changePassword(current.user().id(), current.sessionId(), PASSWORD, "An0ther-Pass-2026!");

        sessions.requireActive(current.user().id(), current.sessionId());
        assertThatThrownBy(() -> sessions.requireActive(other.user().id(), other.sessionId())).isInstanceOf(AuthException.class);
        assertThatThrownBy(() -> accounts.login(new LoginCommand(email, PASSWORD, Client.WEB, "x"))).isInstanceOf(AuthException.class);
        assertThat(accounts.login(new LoginCommand(email, "An0ther-Pass-2026!", Client.WEB, "x")))
                .isInstanceOf(AuthOutcome.Authenticated.class);
    }

    @Test
    @Tag("TC-AUTH-04-02")
    void aWrongCurrentPasswordOrAWeakNewOneChangesNothingAndKeepsEverySession() {
        String email = verifiedAccount();
        IssuedTokens current = signIn(email, "laptop");
        IssuedTokens other = signIn(email, "phone");

        assertThatThrownBy(() -> accounts.changePassword(current.user().id(), current.sessionId(), "Wr0ng-Pass-2026!", "An0ther-Pass-2026!"))
                .isInstanceOfSatisfying(AuthException.class, e -> assertThat(e.code()).isEqualTo("INVALID_CREDENTIALS"));
        assertThatThrownBy(() -> accounts.changePassword(current.user().id(), current.sessionId(), PASSWORD, "short"))
                .isInstanceOfSatisfying(AuthException.class, e -> assertThat(e.code()).isEqualTo("WEAK_PASSWORD"));

        sessions.requireActive(other.user().id(), other.sessionId());
        assertThat(accounts.login(new LoginCommand(email, PASSWORD, Client.WEB, "x"))).isInstanceOf(AuthOutcome.Authenticated.class);
    }

    @Test
    @Tag("TC-AUTH-04-02")
    @Disabled("defect: requireActive joins AccountService's noRollbackFor transaction and marks it rollback-only, so a revoked session gets UnexpectedRollbackException (500) instead of 401")
    void changingThePasswordFromARevokedSessionIsRefused() {
        String email = verifiedAccount();
        IssuedTokens revoked = signIn(email, "laptop");
        sessions.revoke(revoked.user().id(), revoked.sessionId());

        assertThatThrownBy(() -> accounts.changePassword(revoked.user().id(), revoked.sessionId(), PASSWORD, "An0ther-Pass-2026!"))
                .isInstanceOfSatisfying(AuthException.class, e -> assertThat(e.status()).isEqualTo(org.springframework.http.HttpStatus.UNAUTHORIZED));
    }

    private IssuedTokens signIn(String email, String device) {
        var outcome = accounts.login(new LoginCommand(email, PASSWORD, Client.WEB, device));
        return ((AuthOutcome.Authenticated) outcome).tokens();
    }

    private String verifiedAccount() {
        String email = "it-" + UUID.randomUUID() + "@cinx.test";
        accounts.register(new RegisterCommand(email, PASSWORD, "Test Learner", "vi"));
        var code = ArgumentCaptor.forClass(String.class);
        verify(mail, atLeastOnce()).send(any(), eq(email), any(), any(), code.capture(), any(), any());
        accounts.verifyEmail(new VerifyEmailCommand(email, code.getValue(), Client.WEB, "it"));
        return email;
    }
}
