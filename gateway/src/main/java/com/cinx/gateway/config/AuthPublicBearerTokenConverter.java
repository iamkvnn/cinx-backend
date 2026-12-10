package com.cinx.gateway.config;

import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.server.resource.web.server.authentication.ServerBearerTokenAuthenticationConverter;
import org.springframework.security.web.server.authentication.ServerAuthenticationConverter;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.Set;

/**
 * Ignores the Authorization header on the sign-in family of auth routes. A client that renews or
 * signs in with an expired access token still attached would otherwise be refused 401 before
 * the route is reached; auth reads the credentials in the body.
 */
final class AuthPublicBearerTokenConverter implements ServerAuthenticationConverter {
    static final Set<String> IGNORED_PATHS = Set.of(
            "/api/v1/auth/register", "/api/v1/auth/verify-email", "/api/v1/auth/resend-code",
            "/api/v1/auth/login", "/api/v1/auth/login/mfa", "/api/v1/auth/google",
            "/api/v1/auth/refresh", "/api/v1/auth/logout",
            "/api/v1/auth/password/forgot", "/api/v1/auth/password/reset");

    private final ServerAuthenticationConverter delegate = new ServerBearerTokenAuthenticationConverter();

    @Override
    public Mono<Authentication> convert(ServerWebExchange exchange) {
        if (IGNORED_PATHS.contains(exchange.getRequest().getPath().value())) {
            return Mono.empty();
        }
        return delegate.convert(exchange);
    }
}
