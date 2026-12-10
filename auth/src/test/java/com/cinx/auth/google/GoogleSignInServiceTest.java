package com.cinx.auth.google;

import com.cinx.auth.account.application.AccountService;
import com.cinx.auth.account.application.IExternalAccounts;
import com.cinx.auth.account.application.query.AccountView;
import com.cinx.auth.account.domain.AccountStatus;
import com.cinx.auth.google.application.GoogleIdTokenVerifier;
import com.cinx.auth.google.application.GoogleIdentity;
import com.cinx.auth.google.application.GoogleSignInService;
import com.cinx.auth.session.application.AuthOutcome;
import com.cinx.auth.shared.application.AuthException;
import com.cinx.auth.shared.domain.Client;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class GoogleSignInServiceTest {
    private final GoogleIdTokenVerifier verifier = mock(GoogleIdTokenVerifier.class);
    private final IExternalAccounts externals = mock(IExternalAccounts.class);
    private final AccountService accounts = mock(AccountService.class);
    private final GoogleSignInService service = new GoogleSignInService(verifier, externals, accounts);
    private final AccountView view = new AccountView("a1", "an@example.com", "An", AccountStatus.ACTIVE, null, false, false,
            List.of("LEARNER"), List.of());

    @Test
    void aVerifiedTokenResolvesTheAccountAndSignsInWithGoogleAsTheFirstFactor() {
        AuthOutcome outcome = new AuthOutcome.Challenged(com.cinx.auth.session.domain.MfaChallenge.Kind.MFA_REQUIRED, "c", 300);
        when(verifier.verify("id-token")).thenReturn(new GoogleIdentity("g-1", "an@example.com", true, "An"));
        when(externals.resolve("google", "g-1", "an@example.com", "An")).thenReturn(view);
        when(accounts.signInExternal(view, Client.WEB, "Chrome", "google")).thenReturn(outcome);

        assertThat(service.signIn("id-token", Client.WEB, "Chrome")).isSameAs(outcome);
    }

    @Test
    void anUnverifiedGoogleEmailIsRefusedBeforeAnyAccountIsTouched() {
        when(verifier.verify("id-token")).thenReturn(new GoogleIdentity("g-1", "an@example.com", false, "An"));

        assertThatThrownBy(() -> service.signIn("id-token", Client.WEB, null)).isInstanceOfSatisfying(AuthException.class, e -> {
            assertThat(e.code()).isEqualTo("GOOGLE_EMAIL_UNVERIFIED");
            assertThat(e.status().value()).isEqualTo(403);
        });
        verifyNoInteractions(externals);
        verify(accounts, never()).signInExternal(any(), any(), any(), any());
    }

    @Test
    void aTokenTheVerifierRefusesNeverReachesAccounts() {
        when(verifier.verify("bad")).thenThrow(new AuthException(org.springframework.http.HttpStatus.UNAUTHORIZED,
                "GOOGLE_TOKEN_INVALID", "no"));

        assertThatThrownBy(() -> service.signIn("bad", Client.MOBILE, null)).isInstanceOf(AuthException.class);
        verifyNoInteractions(externals, accounts);
    }
}
