package com.cinx.reporting.config;

import com.cinx.common.security.CinxJwtAuthenticationConverter;
import com.cinx.common.security.CinxJwtDecoderFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import java.util.Set;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@EnableMethodSecurity
public class SecurityConfig {
    @Value("${security.jwt.issuer-uri:http://localhost:8888}")
    private String jwtIssuer;
    @Value("${security.jwt.jwk-set-uri:http://localhost:8888/.well-known/jwks.json}")
    private String jwtJwkSetUri;
    @Value("${security.jwt.audience:cinx-api}")
    private String jwtAudience;

    /** Service-to-service reads (the assistant's admin metrics); only service tokens of allowed clients. */
    @Bean
    @Order(1)
    SecurityFilterChain internalSecurity(HttpSecurity http) throws Exception {
        return http
                .securityMatcher("/internal/**")
                .csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers("/internal/reporting/**").authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt
                        .decoder(CinxJwtDecoderFactory.service(jwtIssuer, jwtJwkSetUri,
                "cinx-reporting-internal", Set.of("cinx-assistant-service")))
                        .jwtAuthenticationConverter(new CinxJwtAuthenticationConverter(Set.of()))))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        return http
                .csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers("/actuator/**").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html", "/webjars/**").permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(oauth -> oauth.jwt(jwt -> jwt
                        .decoder(jwtDecoder())
                        .jwtAuthenticationConverter(new CinxJwtAuthenticationConverter())))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .build();
    }

    @Bean
    JwtDecoder jwtDecoder() {
        return CinxJwtDecoderFactory.user(jwtIssuer, jwtJwkSetUri, jwtAudience);
    }
}
