package com.cinx.notification.notification.infrastructure.client;

public class IdentityServiceFeignConfig extends ServiceTokenFeignConfig {
    public IdentityServiceFeignConfig() {
        super("cinx-auth-internal");
    }
}
