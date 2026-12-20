package com.cinx.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

import com.cinx.auth.account.application.AccountService;
import com.cinx.auth.account.application.command.LoginCommand;
import com.cinx.auth.account.application.command.RegisterCommand;
import com.cinx.auth.account.application.command.VerifyEmailCommand;
import com.cinx.auth.account.application.port.MailCodeSender;
import com.cinx.auth.session.application.AuthOutcome;
import com.cinx.auth.shared.application.AuthException;
import com.cinx.auth.shared.domain.Client;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpStatus;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** Register, verify the mailed code, sign in and the guessing lock, against a real MySQL with the real migrations. */
class AccountFlowIT extends AbstractMySqlContainerTest {
    private static final String PASSWORD = "Str0ng-Pass-2026!";

    @Autowired AccountService accounts;
    @MockitoBean MailCodeSender mail;

    @Test
    void emptyDatabaseMigratesAndContextLoads() {
        assertThat(accounts).isNotNull();
    }

    @Test
    void registerThenVerifyCodeSignsInAsLearner() {
        String email = uniqueEmail();
        accounts.register(new RegisterCommand(email, PASSWORD, "Test Learner", "vi"));

        var tokens = accounts.verifyEmail(new VerifyEmailCommand(email, lastCode(email), Client.WEB, "it")).user();

        assertThat(tokens.email()).isEqualTo(email);
        assertThat(tokens.roles()).containsExactly("LEARNER");
    }

    @Test
    void verifiedAccountCanLogInAndWrongPasswordIsRefused() {
        String email = verifiedAccount();

        var ok = accounts.login(new LoginCommand(email, PASSWORD, Client.WEB, "it"));
        assertThat(ok).isInstanceOf(AuthOutcome.Authenticated.class);

        assertThatThrownBy(() -> accounts.login(new LoginCommand(email, "wrong-Password-1", Client.WEB, "it")))
                .isInstanceOfSatisfying(AuthException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.UNAUTHORIZED));
    }

    @Test
    @Tag("TC-AUTH-01-02.5")
    void registeringAVerifiedEmailAgainIsAConflict() {
        String email = verifiedAccount();

        assertThatThrownBy(() -> accounts.register(new RegisterCommand(email, PASSWORD, "Other", "vi")))
                .isInstanceOfSatisfying(AuthException.class, e -> {
                    assertThat(e.status()).isEqualTo(HttpStatus.CONFLICT);
                    assertThat(e.code()).isEqualTo("EMAIL_TAKEN");
                });
    }

    @Test
    void fiveWrongPasswordsLockTheAccountEvenForTheRightPassword() {
        String email = verifiedAccount();
        for (int i = 0; i < 4; i++) {
            assertThatThrownBy(() -> accounts.login(new LoginCommand(email, "wrong-Password-1", Client.WEB, "it")))
                    .isInstanceOfSatisfying(AuthException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.UNAUTHORIZED));
        }
        assertThatThrownBy(() -> accounts.login(new LoginCommand(email, "wrong-Password-1", Client.WEB, "it")))
                .isInstanceOfSatisfying(AuthException.class, e -> assertThat(e.status()).isEqualTo(HttpStatus.LOCKED));

        assertThatThrownBy(() -> accounts.login(new LoginCommand(email, PASSWORD, Client.WEB, "it")))
                .isInstanceOfSatisfying(AuthException.class, e -> assertThat(e.code()).isEqualTo("ACCOUNT_LOCKED_TEMPORARILY"));
    }

    @Test
    void wrongVerificationCodeDoesNotActivateTheAccount() {
        String email = uniqueEmail();
        accounts.register(new RegisterCommand(email, PASSWORD, "Test Learner", "vi"));
        String wrong = lastCode(email).equals("000000") ? "111111" : "000000";

        assertThatThrownBy(() -> accounts.verifyEmail(new VerifyEmailCommand(email, wrong, Client.WEB, "it")))
                .isInstanceOf(AuthException.class);
        assertThatThrownBy(() -> accounts.login(new LoginCommand(email, PASSWORD, Client.WEB, "it")))
                .isInstanceOf(AuthException.class);
    }

    private String verifiedAccount() {
        String email = uniqueEmail();
        accounts.register(new RegisterCommand(email, PASSWORD, "Test Learner", "vi"));
        accounts.verifyEmail(new VerifyEmailCommand(email, lastCode(email), Client.WEB, "it"));
        return email;
    }

    private String lastCode(String email) {
        var code = ArgumentCaptor.forClass(String.class);
        verify(mail, atLeastOnce()).send(any(), eq(email), any(), any(), code.capture(), any(), any());
        return code.getValue();
    }

    private static String uniqueEmail() {
        return "it-" + UUID.randomUUID() + "@cinx.test";
    }
}
