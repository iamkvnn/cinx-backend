package com.cinx.notification.notification.infrastructure.client;

public class UserServiceFeignConfig extends ServiceTokenFeignConfig {
    public UserServiceFeignConfig() {
        super("cinx-user-internal");
    }
}
