package com.cinx.auth.session.application;

import com.cinx.auth.session.domain.MfaChallenge;

/** Where a sign-in ended: signed in, or waiting for a second-factor step. */
public sealed interface AuthOutcome {
    record Authenticated(IssuedTokens tokens) implements AuthOutcome {
    }

    record Challenged(MfaChallenge.Kind kind, String challengeToken, long expiresIn) implements AuthOutcome {
    }
}
