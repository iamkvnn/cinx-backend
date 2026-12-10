package com.cinx.auth.oauth.application;

import org.springframework.security.oauth2.jwt.Jwt;

import java.util.Optional;

/** Port: a user access token this service issued, verified like any resource server would; empty when it is not one. */
public interface SubjectTokenVerifier {
    Optional<Jwt> verify(String token);
}
