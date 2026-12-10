package com.cinx.auth.account.infrastructure.security;

import com.cinx.auth.account.application.port.CodeGenerator;
import org.springframework.stereotype.Component;

import java.security.SecureRandom;

@Component
class SecureCodeGenerator implements CodeGenerator {
    private final SecureRandom random = new SecureRandom();

    @Override
    public String next() {
        return String.format("%06d", random.nextInt(1_000_000));
    }
}
