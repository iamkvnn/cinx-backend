package com.cinx.auth.mfa.application;

import com.cinx.auth.session.application.IssuedTokens;

import java.util.List;

/** Recovery codes, shown once; {@code tokens} is set when enrolment finished a MFA_SETUP_REQUIRED sign-in. */
public record TotpEnrolledView(List<String> recoveryCodes, IssuedTokens tokens) {
}
