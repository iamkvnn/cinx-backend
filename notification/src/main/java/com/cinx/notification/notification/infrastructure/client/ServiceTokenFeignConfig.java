package com.cinx.notification.notification.infrastructure.client;

import com.cinx.common.security.CinxServiceTokenRequestInterceptor;
import feign.RequestInterceptor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.web.client.RestClient;

import java.time.Clock;

/** Feign config that signs internal calls with a service token for one audience; a subclass names the audience. */
abstract class ServiceTokenFeignConfig {
    private final String audience;

    ServiceTokenFeignConfig(String audience) {
        this.audience = audience;
    }

    @Bean
    RequestInterceptor serviceTokenInterceptor(
            RestClient.Builder builder,
            @Value("${cinx.security.authorization-freshness.token-uri:http://localhost:8888/oauth/token}") String tokenUri,
            @Value("${cinx.security.authorization-freshness.client-id:cinx-notification-service}") String clientId,
            @Value("${cinx.security.authorization-freshness.client-secret:}") String clientSecret) {
        return new CinxServiceTokenRequestInterceptor(builder, tokenUri, clientId, clientSecret, audience, Clock.systemUTC());
    }
}
