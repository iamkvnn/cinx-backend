package com.cinx.auth.identity.application;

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
import com.cinx.auth.identity.application.command.BanUserCommand;
import com.cinx.auth.identity.domain.BanReasonType;
import com.cinx.auth.identity.domain.IdentityStatus;
import com.cinx.auth.session.application.ISessionService;
import com.cinx.auth.session.application.IssuedTokens;
import com.cinx.auth.shared.application.AuthException;
import com.cinx.auth.shared.domain.Client;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.NotFoundException;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Banning and reactivating an account over real MySQL: the duration allowed per reason, sessions ended by a ban,
 * sign-in refused while banned, and a reactivation that cannot skip email verification. Only mail is mocked.
 */
class AccountBanIT extends AbstractMySqlContainerTest {
    private static final String PASSWORD = "Str0ng-Pass-2026!";

    @Autowired AccountService accounts;
    @Autowired IIdentityService identities;
    @Autowired ISessionService sessions;
    @Autowired com.cinx.auth.account.domain.AccountRepository accountRepository;

    @Test
    @Tag("TC-ADM-05-01")
    void aBanEndsEverySessionAndSignInIsRefusedWithTheBannedCodeUntilItIsLifted() {
        String email = verifiedAccount();
        IssuedTokens session = signIn(email);

        var view = identities.ban(session.user().id(), new BanUserCommand(BanReasonType.SPAM, "links", 3));

        assertThat(view.status()).isEqualTo(IdentityStatus.BANNED);
        assertThat(view.banExpiresAt()).isNotNull();
        assertThatThrownBy(() -> sessions.requireActive(session.user().id(), session.sessionId())).isInstanceOf(AuthException.class);
        assertThatThrownBy(() -> accounts.login(new LoginCommand(email, PASSWORD, Client.WEB, "x")))
                .isInstanceOfSatisfying(AuthException.class, e -> assertThat(e.code()).isEqualTo("ACCOUNT_BANNED"));
    }

    @Test
    @Tag("TC-ADM-05-02")
    void liftingTheBanMakesTheAccountActiveAndSignInWorksAgain() {
        String email = verifiedAccount();
        String id = signIn(email).user().id();
        identities.ban(id, new BanUserCommand(BanReasonType.POLICY_ABUSE, "abuse", null));
        assertThat(identities.findAccount(id).banExpiresAt()).isNull();

        var view = identities.unban(id);

        assertThat(view.status()).isEqualTo(IdentityStatus.ACTIVE);
        assertThat(view.banExpiresAt()).isNull();
        assertThat(accounts.login(new LoginCommand(email, PASSWORD, Client.WEB, "x"))).isNotNull();
    }

    @Test
    @Tag("TC-ADM-05-01")
    void aTimedReasonNeedsADurationWithinItsLimitAndOnlyPolicyAbuseMayBeIndefinite() {
        String id = signIn(verifiedAccount()).user().id();

        assertThatThrownBy(() -> identities.ban(id, new BanUserCommand(BanReasonType.SPAM, "x", null))).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> identities.ban(id, new BanUserCommand(BanReasonType.SPAM, "x", 8))).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> identities.ban(id, new BanUserCommand(BanReasonType.INSULT, "x", 366))).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> identities.ban(id, new BanUserCommand(BanReasonType.POLICY_ABUSE, "x", 0))).isInstanceOf(BadRequestException.class);
        assertThat(identities.findAccount(id).status()).isEqualTo(IdentityStatus.ACTIVE);

        assertThat(identities.ban(id, new BanUserCommand(BanReasonType.SPAM, "x", 7)).status()).isEqualTo(IdentityStatus.BANNED);
        assertThat(identities.ban(id, new BanUserCommand(BanReasonType.INSULT, "x", 365)).status()).isEqualTo(IdentityStatus.BANNED);
    }

    @Test
    @Tag("TC-ADM-05-01")
    void aBanThatHasNotEndedIsNotLiftedByTheExpiryJobPath() {
        String id = signIn(verifiedAccount()).user().id();
        identities.ban(id, new BanUserCommand(BanReasonType.SPAM, "x", 7));

        identities.liftExpiredBan(id);

        assertThat(identities.findAccount(id).status()).isEqualTo(IdentityStatus.BANNED);
        assertThat(identities.findExpiredBans(1000)).doesNotContain(id);
    }

    @Test
    @Tag("TC-ADM-05-02")
    void anAccountThatNeverVerifiedItsEmailStaysUnverifiedWhenReactivated() {
        String email = "it-" + UUID.randomUUID() + "@cinx.test";
        accounts.register(new RegisterCommand(email, PASSWORD, "Pending", "vi"));
        String id = accountRepository.findByEmailNormalized(email).orElseThrow().getId();

        assertThat(identities.unban(id).status()).isEqualTo(IdentityStatus.PENDING_VERIFICATION);
    }

    @Test
    @Tag("TC-ADM-05-01")
    void anUnknownAccountIsNotFoundForEveryAdminAction() {
        String missing = "missing-" + UUID.randomUUID();

        assertThatThrownBy(() -> identities.findAccount(missing)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> identities.ban(missing, new BanUserCommand(BanReasonType.SPAM, "x", 1))).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> identities.unban(missing)).isInstanceOf(NotFoundException.class);
        assertThatThrownBy(() -> identities.promoteInstructor(missing)).isInstanceOf(NotFoundException.class);
    }

    @Test
    @Tag("TC-AUTH-04-03")
    void promotingAnInstructorTwiceKeepsOneRoleAndTerminatingTwiceIsANoOp() {
        String id = signIn(verifiedAccount()).user().id();

        assertThat(identities.promoteInstructor(id).roles()).contains("INSTRUCTOR");
        assertThat(identities.promoteInstructor(id).roles()).filteredOn("INSTRUCTOR"::equals).hasSize(1);

        assertThat(identities.terminateInstructor(id).roles()).doesNotContain("INSTRUCTOR").contains("LEARNER");
        assertThat(identities.terminateInstructor(id).roles()).doesNotContain("INSTRUCTOR");
    }

    @Test
    @Tag("TC-ADM-05-01")
    void aPermissionOutsideTheRecipientAllowlistIsRefused() {
        assertThatThrownBy(() -> identities.findUserIdsByPermission("auth.account.suspend.any")).isInstanceOf(IllegalArgumentException.class);
        assertThat(identities.findUserIdsByPermission("user.instructor.review.any")).isNotNull();
    }

    private IssuedTokens signIn(String email) {
        return ((com.cinx.auth.session.application.AuthOutcome.Authenticated) accounts.login(new LoginCommand(email, PASSWORD, Client.WEB, "it"))).tokens();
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
