package com.cinx.auth.identity.infrastructure.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;

import com.cinx.auth.AbstractMySqlContainerTest;
import com.cinx.auth.account.application.AccountService;
import com.cinx.auth.account.application.command.LoginCommand;
import com.cinx.auth.account.application.command.RegisterCommand;
import com.cinx.auth.account.application.command.VerifyEmailCommand;
import com.cinx.auth.account.application.port.MailCodeSender;
import com.cinx.auth.session.application.AuthOutcome;
import com.cinx.auth.shared.domain.Client;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/** A user.instructor.verified event grants INSTRUCTOR in the database, and the next login token carries it. */
class UserLifecycleListenerIT extends AbstractMySqlContainerTest {
    private static final String PASSWORD = "Str0ng-Pass-2026!";

    @Autowired AccountService accounts;
    @Autowired UserLifecycleListener listener;
    @MockitoBean MailCodeSender mail;

    @Test
    @Tag("TC-AUTH-04-03.1")
    void anInstructorApprovalEventMakesTheNextTokenCarryTheInstructorRole() {
        String email = "it-" + UUID.randomUUID() + "@cinx.test";
        accounts.register(new RegisterCommand(email, PASSWORD, "Test Teacher", "vi"));
        var learner = accounts.verifyEmail(new VerifyEmailCommand(email, lastCode(email), Client.WEB, "it")).user();
        assertThat(learner.roles()).containsExactly("LEARNER");

        listener.handle(Map.of("userId", learner.id()), "user.instructor.verified", "evt-" + UUID.randomUUID());

        AuthOutcome next = accounts.login(new LoginCommand(email, PASSWORD, Client.WEB, "it"));
        assertThat(next).isInstanceOfSatisfying(AuthOutcome.Authenticated.class,
                a -> assertThat(a.tokens().user().roles()).containsExactlyInAnyOrder("LEARNER", "INSTRUCTOR"));
    }

    private String lastCode(String email) {
        var code = ArgumentCaptor.forClass(String.class);
        verify(mail, atLeastOnce()).send(any(), eq(email), any(), any(), code.capture(), any(), any());
        return code.getValue();
    }
}
