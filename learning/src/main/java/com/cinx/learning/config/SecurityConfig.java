package com.cinx.learning.config;

import com.cinx.common.security.CinxJwtAuthenticationConverter;
import com.cinx.common.security.CinxJwtDecoderFactory;
import com.cinx.common.security.JwtAccessDeniedHandler;
import com.cinx.common.security.JwtAuthenticationEntryPoint;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.http.HttpMethod;

import java.util.Set;

@RequiredArgsConstructor
@Configuration
@EnableWebSecurity
@EnableMethodSecurity
public class SecurityConfig {
    @Value("${security.jwt.issuer-uri:http://localhost:8888}")
    private String jwtIssuer;
    @Value("${security.jwt.jwk-set-uri:http://localhost:8888/.well-known/jwks.json}")
    private String jwtJwkSetUri;
    @Value("${security.jwt.audience:cinx-api}")
    private String jwtAudience;

    private final JwtAuthenticationEntryPoint jwtAuthenticationEntryPoint;
    private final JwtAccessDeniedHandler jwtAccessDeniedHandler;

    @Bean
    @Order(1)
    public SecurityFilterChain internalSecurity(HttpSecurity http) throws Exception {
        http.securityMatcher("/internal/**")
                .csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers("/internal/courses/**", "/internal/lessons/**",
                                "/internal/enrollments/**", "/internal/community/**", "/internal/instructors/**",
                                "/internal/qna/**", "/internal/assessments/**", "/internal/labs/**").authenticated()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(oauth2 -> oauth2
                        .jwt(jwt -> jwt.decoder(internalJwtDecoder())
                                .jwtAuthenticationConverter(new CinxJwtAuthenticationConverter(Set.of())))
                        .authenticationEntryPoint(jwtAuthenticationEntryPoint)
                        .accessDeniedHandler(jwtAccessDeniedHandler))
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS));
        return http.build();
    }

    @Bean
    @Order(2)
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http.csrf(AbstractHttpConfigurer::disable)
             .authorizeHttpRequests(
                auth -> auth
                        .requestMatchers("/actuator/**").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html", "/webjars/**").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/courses", "/api/v1/courses/*", "/api/v1/instructors/*").permitAll()
                        // public home/catalog content (featured paths/courses/reviews, platform figures, daily quiz)
                        .requestMatchers(HttpMethod.GET,
                                "/api/v1/courses/stats/public",
                                "/api/v1/learning/featured-paths",
                                "/api/v1/learning/featured-paths/*",
                                "/api/v1/community/reviews/featured",
                                "/api/v1/assessments/daily-quiz").permitAll()
                        // public course page: outline, preview lessons (the service still gates non-preview content), reviews
                        .requestMatchers(HttpMethod.GET,
                                "/api/v1/courses/*/curriculum",
                                "/api/v1/courses/*/lessons/*/videos",
                                "/api/v1/courses/*/lessons/*/articles",
                                "/api/v1/community/reviews",
                                "/api/v1/community/reviews/statistics/courses/*").permitAll()
                        .anyRequest().authenticated()
              )
            .oauth2ResourceServer(oauth2 -> oauth2
                .jwt(jwt -> jwt.decoder(jwtDecoder())
                    .jwtAuthenticationConverter(jwtAuthenticationConverter())
                )
                .authenticationEntryPoint(jwtAuthenticationEntryPoint)
                .accessDeniedHandler(jwtAccessDeniedHandler)
            )
            .sessionManagement(session -> session
                .sessionCreationPolicy(SessionCreationPolicy.STATELESS));

        return http.build();
    }

    @Bean
    public CinxJwtAuthenticationConverter jwtAuthenticationConverter(){
        return new CinxJwtAuthenticationConverter();
    }

    @Bean
    public JwtDecoder jwtDecoder(){
        return CinxJwtDecoderFactory.user(jwtIssuer, jwtJwkSetUri, jwtAudience);
    }

    JwtDecoder internalJwtDecoder() {
        return CinxJwtDecoderFactory.service(jwtIssuer, jwtJwkSetUri,
                "cinx-learning-internal", Set.of("cinx-commerce-service", "cinx-notification-service",
                        "cinx-recommendation-service", "cinx-reporting-service", "cinx-assistant-service",
                        "cinx-campus-service", "cinx-runner-service"));
    }
}
