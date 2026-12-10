package com.cinx.auth.google.application;

/** Port: checks a Google ID token and returns who it names; any failure is 401 GOOGLE_TOKEN_INVALID. */
public interface GoogleIdTokenVerifier {
    GoogleIdentity verify(String idToken);
}
