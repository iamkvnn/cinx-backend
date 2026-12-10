package com.cinx.auth.config;

import com.cinx.auth.token.application.SigningKeys;
import com.cinx.auth.token.infrastructure.LocalJwtDecoders;
import com.cinx.common.security.CinxJwtAuthenticationConverter;
import com.cinx.common.security.JwtAccessDeniedHandler;
import com.cinx.common.security.JwtAuthenticationEntryPoint;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

import java.util.Set;

/** auth verifies its own tokens with its own public keys; the sign-in endpoints are the only public ones. */
@RequiredArgsConstructor
@Configuration
@EnableMethodSecurity
public class SecurityConfig {
    private static final String[] PUBLIC = {
            "/api/v1/auth/register", "/api/v1/auth/verify-email", "/api/v1/auth/resend-code",
            "/api/v1/auth/login", "/api/v1/auth/login/mfa", "/api/v1/auth/google",
            "/api/v1/auth/refresh", "/api/v1/auth/logout",
            // setup and confirm take a bearer token or a MFA_SETUP_REQUIRED challenge; /oauth/token authenticates the client itself
            "/api/v1/auth/mfa/totp/setup", "/api/v1/auth/mfa/totp/confirm", "/oauth/token",
            "/api/v1/auth/password/forgot", "/api/v1/auth/password/reset",
            "/.well-known/jwks.json", "/.well-known/openid-configuration"};

    @Value("${security.jwt.issuer-uri}") private String issuer;
    @Value("${security.jwt.audience:cinx-api}") private String userAudience;
    private final SigningKeys keys;
    private final JwtAuthenticationEntryPoint entryPoint;
    private final JwtAccessDeniedHandler deniedHandler;

    @Bean
    @Order(1)
    SecurityFilterChain internalSecurity(HttpSecurity http) throws Exception {
        http.securityMatcher("/internal/**")
                .csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth.anyRequest().authenticated())
                .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt
                                .decoder(internalDecoder())
                                .jwtAuthenticationConverter(new CinxJwtAuthenticationConverter(Set.of())))
                        .authenticationEntryPoint(entryPoint).accessDeniedHandler(deniedHandler))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
        return http.build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain userSecurity(HttpSecurity http) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(PUBLIC).permitAll()
                        .requestMatchers("/actuator/**", "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html", "/webjars/**").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt.decoder(userDecoder())
                                .jwtAuthenticationConverter(new CinxJwtAuthenticationConverter()))
                        .authenticationEntryPoint(entryPoint).accessDeniedHandler(deniedHandler))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
        return http.build();
    }

    JwtDecoder userDecoder() {
        return LocalJwtDecoders.user(keys, issuer, userAudience);
    }

    JwtDecoder internalDecoder() {
        return LocalJwtDecoders.service(keys, issuer, "cinx-auth-internal",
                Set.of("cinx-gateway-service", "cinx-user-service", "cinx-commerce-service",
                        "cinx-learning-service", "cinx-notification-service", "cinx-reporting-service",
                        "cinx-recommendation-service", "cinx-assistant-service"));
    }
}
