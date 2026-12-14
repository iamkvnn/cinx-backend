package com.cinx.commerce.config;

import com.cinx.common.security.CinxJwtAuthenticationConverter;
import com.cinx.common.security.CinxJwtDecoderFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.*;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

import java.util.Set;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {
    @Bean
    JwtDecoder jwtDecoder(@Value("${security.jwt.issuer-uri}") String issuer,
                          @Value("${security.jwt.jwk-set-uri}") String jwks,
                          @Value("${security.jwt.audience:cinx-api}") String audience) {
        return CinxJwtDecoderFactory.user(issuer, jwks, audience);
    }

    @Bean
    @Order(1)
    SecurityFilterChain internalSecurityFilterChain(HttpSecurity http) throws Exception {
        return http.securityMatcher("/internal/**")
                .csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(a -> a.requestMatchers("/internal/entitlements/users/**").authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(o -> o.jwt(j -> j.decoder(internalJwtDecoder())
                        .jwtAuthenticationConverter(new CinxJwtAuthenticationConverter(Set.of()))))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .build();
    }

    JwtDecoder internalJwtDecoder() {
        return CinxJwtDecoderFactory.service(issuerForInternal, jwksForInternal,
                "cinx-commerce-internal", Set.of("cinx-learning-service", "cinx-recommendation-service", "cinx-assistant-service",
                        "cinx-campus-service"));
    }

    @Value("${security.jwt.issuer-uri:http://localhost:8888}")
    private String issuerForInternal;

    @Value("${security.jwt.jwk-set-uri:http://localhost:8888/.well-known/jwks.json}")
    private String jwksForInternal;

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, JwtDecoder decoder) throws Exception {
        return http.csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(a -> a.requestMatchers("/actuator/**", "/api/v1/payments/webhooks/**",
                                "/api/v1/billing/webhooks/**").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html", "/webjars/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/plans", "/api/v1/plans/*").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(o -> o.jwt(j -> j.decoder(decoder)
                        .jwtAuthenticationConverter(new CinxJwtAuthenticationConverter())))
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS)).build();
    }
}
