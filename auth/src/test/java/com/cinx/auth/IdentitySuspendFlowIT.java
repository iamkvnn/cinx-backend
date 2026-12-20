package com.cinx.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.cinx.auth.account.application.AccountService;
import com.cinx.auth.account.application.command.RegisterCommand;
import com.cinx.auth.account.application.command.VerifyEmailCommand;
import com.cinx.auth.account.application.port.MailCodeSender;
import com.cinx.auth.identity.application.IIdentityService;
import com.cinx.auth.identity.domain.IdentityStatus;
import com.cinx.auth.shared.domain.Client;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/** Suspend by an admin who signed in with TOTP: allowed with no second OTP, and refused without the permission. */
@AutoConfigureMockMvc
class IdentitySuspendFlowIT extends AbstractMySqlContainerTest {
    private static final String PASSWORD = "Str0ng-Pass-2026!";
    private static final String PERMISSION = "PERM_auth.account.suspend.any";
    private static final String BODY = "{\"reasonType\":\"SPAM\",\"details\":\"it spam links\",\"durationDays\":7}";

    @Autowired MockMvc mvc;
    @Autowired AccountService accounts;
    @Autowired IIdentityService identities;
    @MockitoBean MailCodeSender mail;

    @Test
    @Tag("TC-ADM-01-03.1")
    void anAdminWhoSignedInWithTotpSuspendsWithoutAnotherOtpPrompt() throws Exception {
        String userId = verifiedAccount();

        mvc.perform(post("/api/v1/identity/accounts/{id}/suspend", userId)
                        .contentType(MediaType.APPLICATION_JSON).content(BODY)
                        .with(totpAdmin(PERMISSION)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true));

        assertThat(identities.findAccount(userId).status()).isEqualTo(IdentityStatus.BANNED);
    }

    @Test
    @Tag("TC-ADM-01-03.1")
    void anAdminWithoutTheSuspendPermissionIsRefusedAndTheAccountStaysActive() throws Exception {
        String userId = verifiedAccount();

        mvc.perform(post("/api/v1/identity/accounts/{id}/suspend", userId)
                        .contentType(MediaType.APPLICATION_JSON).content(BODY)
                        .with(totpAdmin("PERM_auth.account.read.any")))
                .andExpect(status().isForbidden());

        assertThat(identities.findAccount(userId).status()).isNotEqualTo(IdentityStatus.BANNED);
    }

    private static org.springframework.test.web.servlet.request.RequestPostProcessor totpAdmin(String authority) {
        return jwt().jwt(token -> token.subject("admin-it")
                        .claim("acr", "urn:cinx:loa:2")
                        .claim("amr", List.of("pwd", "otp"))
                        .claim("auth_time", Instant.now().getEpochSecond()))
                .authorities(new SimpleGrantedAuthority(authority));
    }

    private String verifiedAccount() {
        String email = "it-" + UUID.randomUUID() + "@cinx.test";
        accounts.register(new RegisterCommand(email, PASSWORD, "Test Learner", "vi"));
        return accounts.verifyEmail(new VerifyEmailCommand(email, lastCode(email), Client.WEB, "it")).user().id();
    }

    private String lastCode(String email) {
        var code = ArgumentCaptor.forClass(String.class);
        verify(mail, atLeastOnce()).send(any(), eq(email), any(), any(), code.capture(), any(), any());
        return code.getValue();
    }
}
