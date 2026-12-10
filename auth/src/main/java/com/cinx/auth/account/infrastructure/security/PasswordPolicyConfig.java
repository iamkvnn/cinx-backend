package com.cinx.auth.account.infrastructure.security;

import com.cinx.auth.account.domain.PasswordPolicy;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.ClassPathResource;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

@Configuration
class PasswordPolicyConfig {

    /** Loads common-passwords.txt (one per line, # for comments), compared lower-case. */
    @Bean
    PasswordPolicy passwordPolicy() throws IOException {
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new ClassPathResource("common-passwords.txt").getInputStream(), StandardCharsets.UTF_8))) {
            Set<String> common = reader.lines().map(String::strip).filter(line -> !line.isEmpty() && !line.startsWith("#"))
                    .map(line -> line.toLowerCase(Locale.ROOT)).collect(Collectors.toSet());
            return new PasswordPolicy(common);
        }
    }
}
