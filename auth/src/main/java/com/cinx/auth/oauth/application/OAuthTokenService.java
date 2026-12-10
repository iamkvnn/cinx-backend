package com.cinx.auth.oauth.application;

import com.cinx.auth.account.application.IAccountDirectory;
import com.cinx.auth.account.application.query.AccountView;
import com.cinx.auth.account.domain.AccountStatus;
import com.cinx.auth.oauth.domain.ServiceClient;
import com.cinx.auth.oauth.domain.ServiceClientRepository;
import com.cinx.auth.session.application.ISessionService;
import com.cinx.auth.shared.application.AuthException;
import com.cinx.auth.token.application.AccessTokenIssuer;
import com.cinx.auth.token.application.AccessTokenSpec;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * The internal token endpoint: client_credentials for service tokens (BR-OA-12) and RFC 8693 token exchange, where a
 * trusted client trades a user's access token for one aimed at another audience.
 */
@Service
@RequiredArgsConstructor
public class OAuthTokenService {
    public static final String GRANT_CLIENT_CREDENTIALS = "client_credentials";
    public static final String GRANT_TOKEN_EXCHANGE = "urn:ietf:params:oauth:grant-type:token-exchange";
    public static final String ACCESS_TOKEN_TYPE = "urn:ietf:params:oauth:token-type:access_token";
    private static final Set<String> USER_CLIENTS = Set.of("web", "mobile", "admin");

    private final ServiceClientRepository clients;
    private final ClientSecretHasher hasher;
    private final AccessTokenIssuer issuer;
    private final SubjectTokenVerifier subjects;
    private final ISessionService sessions;
    private final IAccountDirectory accounts;
    private final Clock clock;
    private volatile String dummyHash;

    public TokenGrant token(TokenRequest request) {
        if (request.grantType() == null || request.grantType().isBlank()) {
            throw error(HttpStatus.BAD_REQUEST, "invalid_request", "grant_type is required");
        }
        boolean credentials = GRANT_CLIENT_CREDENTIALS.equals(request.grantType());
        boolean exchange = GRANT_TOKEN_EXCHANGE.equals(request.grantType());
        if (!credentials && !exchange) {
            throw error(HttpStatus.BAD_REQUEST, "unsupported_grant_type", "Unsupported grant_type");
        }
        ServiceClient client = authenticate(request.clientId(), request.clientSecret());
        if (!client.allows(credentials ? ServiceClient.CLIENT_CREDENTIALS : ServiceClient.TOKEN_EXCHANGE)) {
            throw error(HttpStatus.BAD_REQUEST, "unauthorized_client", "This client may not use this grant");
        }
        if (request.audience() == null || request.audience().isBlank()) {
            throw error(HttpStatus.BAD_REQUEST, "invalid_request", "audience is required");
        }
        return credentials ? clientCredentials(client, request.audience()) : exchange(client, request);
    }

    private TokenGrant clientCredentials(ServiceClient client, String audience) {
        Set<String> permissions = client.permissionsByAudience().get(audience);
        if (permissions == null) {
            throw error(HttpStatus.BAD_REQUEST, "invalid_target", "This client may not ask for that audience");
        }
        Duration ttl = issuer.serviceTtl();
        var token = issuer.issue(new AccessTokenSpec(client.clientId(), client.clientId(), List.of(audience), null,
                List.of(), new ArrayList<>(new TreeSet<>(permissions)), null, null, AccessTokenSpec.ACR_LEVEL_1,
                List.of("client_secret"), clock.instant()), ttl);
        return new TokenGrant(token.token(), ttl.toSeconds(), null);
    }

    private TokenGrant exchange(ServiceClient client, TokenRequest request) {
        if (request.subjectToken() == null || request.subjectToken().isBlank()) {
            throw error(HttpStatus.BAD_REQUEST, "invalid_request", "subject_token is required");
        }
        if (request.subjectTokenType() != null && !ACCESS_TOKEN_TYPE.equals(request.subjectTokenType())) {
            throw error(HttpStatus.BAD_REQUEST, "invalid_request", "Unsupported subject_token_type");
        }
        if (request.requestedTokenType() != null && !ACCESS_TOKEN_TYPE.equals(request.requestedTokenType())) {
            throw error(HttpStatus.BAD_REQUEST, "invalid_request", "Unsupported requested_token_type");
        }
        if (!client.exchangeAudiences().contains(request.audience())) {
            throw error(HttpStatus.BAD_REQUEST, "invalid_target", "This client may not ask for that audience");
        }
        Jwt subject = subjects.verify(request.subjectToken()).filter(jwt -> USER_CLIENTS.contains(jwt.getClaimAsString("client_id")))
                .orElseThrow(() -> error(HttpStatus.BAD_REQUEST, "invalid_grant", "The subject token is not valid"));
        requireLiveUser(subject);

        Instant now = clock.instant();
        Duration ttl = Duration.ofSeconds(Math.min(issuer.serviceTtl().toSeconds(), Duration.between(now, subject.getExpiresAt()).toSeconds()));
        if (ttl.isZero() || ttl.isNegative()) throw error(HttpStatus.BAD_REQUEST, "invalid_grant", "The subject token has expired");
        var token = issuer.issue(new AccessTokenSpec(subject.getSubject(), client.clientId(), List.of(request.audience()),
                subject.getClaimAsString("sid"), strings(subject, "roles"), strings(subject, "entitlements"),
                subject.getClaimAsString("email"), subject.getClaimAsString("name"), subject.getClaimAsString("acr"),
                strings(subject, "amr"), authTime(subject)), ttl);
        return new TokenGrant(token.token(), ttl.toSeconds(), ACCESS_TOKEN_TYPE);
    }

    /** The user's session must still be open and their account active: signing out ends what the assistant can do. */
    private void requireLiveUser(Jwt subject) {
        try {
            sessions.requireActive(subject.getSubject(), subject.getClaimAsString("sid"));
        } catch (AuthException ended) {
            throw error(HttpStatus.BAD_REQUEST, "invalid_grant", "The user's session has ended");
        }
        AccountView view = accounts.find(subject.getSubject()).orElse(null);
        if (view == null || view.status() != AccountStatus.ACTIVE) {
            throw error(HttpStatus.BAD_REQUEST, "invalid_grant", "The user's account is not active");
        }
    }

    private ServiceClient authenticate(String clientId, String secret) {
        ServiceClient client = clientId == null || clientId.isBlank() ? null : clients.find(clientId).orElse(null);
        boolean known = client != null && client.enabled();
        boolean matches = hasher.matches(secret == null ? "" : secret, known ? client.secretHash() : dummyHash());
        if (!known || !matches) throw error(HttpStatus.UNAUTHORIZED, "invalid_client", "Client authentication failed");
        return client;
    }

    private static List<String> strings(Jwt jwt, String claim) {
        List<String> values = jwt.getClaimAsStringList(claim);
        return values == null ? List.of() : values;
    }

    private static Instant authTime(Jwt jwt) {
        Object value = jwt.getClaims().get("auth_time");
        if (value instanceof Instant instant) return instant;
        if (value instanceof Number number) return Instant.ofEpochSecond(number.longValue());
        return jwt.getIssuedAt();
    }

    private String dummyHash() {
        String hash = dummyHash;
        if (hash == null) {
            hash = hasher.hash("timing-equalizer");
            dummyHash = hash;
        }
        return hash;
    }

    private static OAuthException error(HttpStatus status, String error, String description) {
        return new OAuthException(status, error, description);
    }
}
