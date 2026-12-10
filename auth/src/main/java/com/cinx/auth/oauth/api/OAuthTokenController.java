package com.cinx.auth.oauth.api;

import com.cinx.auth.oauth.application.OAuthException;
import com.cinx.auth.oauth.application.OAuthTokenService;
import com.cinx.auth.oauth.application.TokenGrant;
import com.cinx.auth.oauth.application.TokenRequest;
import lombok.RequiredArgsConstructor;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * POST /oauth/token for services only (the gateway denies /oauth/**). Bodies are bare RFC 6749 JSON, not ApiResponse.
 * The client authenticates with form fields or HTTP Basic.
 */
@RestController
@RequiredArgsConstructor
public class OAuthTokenController {
    private final OAuthTokenService tokens;

    @PostMapping(value = "/oauth/token", consumes = MediaType.APPLICATION_FORM_URLENCODED_VALUE)
    ResponseEntity<Map<String, Object>> token(@RequestParam Map<String, String> form,
                                              @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        String clientId = form.get("client_id");
        String clientSecret = form.get("client_secret");
        if (authorization != null && authorization.regionMatches(true, 0, "Basic ", 0, 6)) {
            String[] pair = basic(authorization.substring(6).strip());
            if (pair != null) {
                clientId = pair[0];
                clientSecret = pair[1];
            }
        }
        TokenGrant grant = tokens.token(new TokenRequest(form.get("grant_type"), clientId, clientSecret, form.get("audience"),
                form.get("subject_token"), form.get("subject_token_type"), form.get("requested_token_type")));
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("access_token", grant.accessToken());
        body.put("token_type", "Bearer");
        body.put("expires_in", grant.expiresIn());
        if (grant.issuedTokenType() != null) body.put("issued_token_type", grant.issuedTokenType());
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).header(HttpHeaders.PRAGMA, "no-cache").body(body);
    }

    @ExceptionHandler(OAuthException.class)
    ResponseEntity<Map<String, String>> failed(OAuthException failure) {
        ResponseEntity.BodyBuilder response = ResponseEntity.status(failure.status()).cacheControl(CacheControl.noStore())
                .contentType(MediaType.APPLICATION_JSON);
        if (failure.status() == HttpStatus.UNAUTHORIZED) response.header(HttpHeaders.WWW_AUTHENTICATE, "Basic realm=\"cinx-auth\"");
        return response.body(Map.of("error", failure.error(), "error_description", failure.getMessage()));
    }

    private static String[] basic(String encoded) {
        try {
            String decoded = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
            int colon = decoded.indexOf(':');
            return colon < 0 ? null : new String[]{decoded.substring(0, colon), decoded.substring(colon + 1)};
        } catch (IllegalArgumentException malformed) {
            return null;
        }
    }
}
