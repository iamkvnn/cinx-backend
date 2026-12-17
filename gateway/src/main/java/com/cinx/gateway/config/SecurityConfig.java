package com.cinx.gateway.config;

import com.cinx.common.security.CinxJwtAuthenticationConverter;
import java.util.List;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtAuthenticationConverterAdapter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.config.web.server.SecurityWebFiltersOrder;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import java.time.Clock;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsConfigurationSource;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

@Configuration
@EnableWebFluxSecurity
public class SecurityConfig {
    @Value("${security.jwt.issuer-uri:http://localhost:8888}")
    private String jwtIssuer;
    @Value("${security.jwt.jwk-set-uri:http://localhost:8888/.well-known/jwks.json}")
    private String jwtJwkSetUri;
    @Value("${security.jwt.audience:cinx-api}")
    private String jwtAudience;

    @Value("${cors.allowed-origins:http://localhost:*}")
    private List<String> allowedOrigins;

    @Bean
    SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http, ReactiveStringRedisTemplate redis) {
        http
            .csrf(ServerHttpSecurity.CsrfSpec::disable)
            .authorizeExchange(exchanges -> exchanges
                .pathMatchers("/internal/**").denyAll()
                .pathMatchers("/actuator/**").permitAll()
                .pathMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html", "/webjars/**").permitAll()
                // the token endpoint is for services on the internal network only
                .pathMatchers("/oauth/**").denyAll()
                // what needs a signed-in caller; the rest of /api/v1/auth/** is public and auth checks its own bodies
                .pathMatchers("/api/v1/auth/me/**", "/api/v1/auth/sessions/**", "/api/v1/auth/password/change",
                        "/api/v1/auth/step-up").authenticated()
                .pathMatchers(HttpMethod.DELETE, "/api/v1/auth/mfa/totp").authenticated()
                .pathMatchers("/api/v1/auth/**",
                        "/.well-known/jwks.json", "/.well-known/openid-configuration").permitAll()
                .pathMatchers(HttpMethod.GET,
                        "/api/v1/courses/mine",
                        "/api/v1/courses/upload",
                        "/api/v1/courses/mine",
                        "/api/v1/policies/versions").authenticated()
                .pathMatchers(HttpMethod.GET,
                        "/api/v1/courses",
                        "/api/v1/courses/{courseId}",
                        "/api/v1/instructors/{instructorId}",
                        "/api/v1/courses/ids",
                        "/api/v1/courses/*/curriculum",
                        "/api/v1/courses/*/lessons/*/articles",
                        "/api/v1/courses/*/lessons/*/videos",
                        "/api/v1/courses/categories/**",
                        "/api/v1/courses/stats/public",
                        "/api/v1/learning/featured-paths",
                        "/api/v1/learning/featured-paths/*",
                        "/api/v1/assessments/daily-quiz",
                        "/api/v1/community/reviews/**",
                        "/api/v1/policies",
                        "/api/v1/policies/*",
                        "/api/v1/plans",
                        "/api/v1/plans/*",
                        "/api/v1/recommendations/search").permitAll()
                // campus checks the bearer token itself when a seat is reserved; the room socket that follows carries none
                // a lab machine's socket carries a ticket in its URL, which the runner verifies before it upgrades
                // Stripe signs these calls and carries no bearer token; commerce verifies the signature
                .pathMatchers("/api/v1/payments/webhooks/**", "/api/v1/billing/webhooks/**",
                        "/ws/**", "/sockjs/**", "/campus/**", "/lab-sessions/**").permitAll()
                .anyExchange().authenticated()
            )
            .oauth2ResourceServer(oauth2 -> oauth2
                .bearerTokenConverter(new AuthPublicBearerTokenConverter())
                .jwt(jwt -> jwt
                        .jwtDecoder(reactiveJwtDecoder())
                        .jwtAuthenticationConverter(new ReactiveJwtAuthenticationConverterAdapter(
                                new CinxJwtAuthenticationConverter())))
                .authenticationEntryPoint((exchange, ex) -> GatewayProblemDetailWriter.write(
                         exchange,
                         org.springframework.http.HttpStatus.UNAUTHORIZED,
                         "UNAUTHORIZED",
                         "Unauthorized",
                         "Please login and try again"))
                .accessDeniedHandler((exchange, ex) -> GatewayProblemDetailWriter.write(
                         exchange,
                         org.springframework.http.HttpStatus.FORBIDDEN,
                         "FORBIDDEN",
                         "Forbidden",
                         "Access denied"))
            ).cors(cors -> cors.configurationSource(corsConfigurationSource()))
            .addFilterAfter(new AuthorizationFreshnessWebFilter(redis, Clock.systemUTC()), SecurityWebFiltersOrder.AUTHENTICATION);
        return http.build();
    }

    @Bean
    ReactiveJwtDecoder reactiveJwtDecoder() {
        return CinxReactiveJwtDecoder.create(jwtIssuer, jwtJwkSetUri, jwtAudience);
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOriginPatterns(allowedOrigins);
        config.setAllowedMethods(List.of("GET","POST","PUT","PATCH","DELETE","OPTIONS"));
        config.setAllowedHeaders(List.of("*"));
        config.setAllowCredentials(true);

        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/api/v1/**", config);
        // the campus SDK's matchmaking requests (the room socket that follows is not subject to CORS)
        source.registerCorsConfiguration("/campus/**", config);
        source.registerCorsConfiguration("/lab-sessions/**", config);
        return source;
    }
}
