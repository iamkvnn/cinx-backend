package com.cinx.user.config;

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
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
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
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder(10);
    }

    @Bean
    @Order(1)
    public SecurityFilterChain internalSecurity(HttpSecurity http) throws Exception {
        http.securityMatcher("/internal/**")
                .csrf(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.GET, "/internal/users/*", "/internal/user-ids",
                                "/internal/users/*/instructor-verified", "/internal/users/*/friends").authenticated()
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
                    .requestMatchers(HttpMethod.GET, "/api/v1/policies/versions").authenticated()
                    .requestMatchers(HttpMethod.GET, "/api/v1/policies/detail/*").authenticated()
                    .requestMatchers(HttpMethod.GET, "/api/v1/policies", "/api/v1/policies/*").permitAll()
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
                "cinx-user-internal", Set.of("cinx-learning-service", "cinx-notification-service", "cinx-campus-service"));
    }
}
