package com.cinx.auth.google.application;

import com.cinx.auth.account.application.AccountService;
import com.cinx.auth.account.application.IExternalAccounts;
import com.cinx.auth.account.application.query.AccountView;
import com.cinx.auth.session.application.AuthOutcome;
import com.cinx.auth.shared.application.AuthException;
import com.cinx.auth.shared.domain.Client;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.List;

/** UC-OA-03: a Google ID token becomes a Cinx sign-in. amr is {@code google}. */
@Service
@RequiredArgsConstructor
public class GoogleSignInService {
    public static final String PROVIDER = "google";

    private final GoogleIdTokenVerifier verifier;
    private final IExternalAccounts externals;
    private final AccountService accounts;

    public AuthOutcome signIn(String idToken, Client client, String deviceName) {
        GoogleIdentity identity = verifier.verify(idToken);
        if (!identity.emailVerified()) {
            throw new AuthException(HttpStatus.FORBIDDEN, "GOOGLE_EMAIL_UNVERIFIED",
                    "Google has not verified this email. Use your email and password instead");
        }
        AccountView view = externals.resolve(PROVIDER, identity.subject(), identity.email(), identity.name());
        return accounts.signInExternal(view, client, deviceName, PROVIDER);
    }
}
