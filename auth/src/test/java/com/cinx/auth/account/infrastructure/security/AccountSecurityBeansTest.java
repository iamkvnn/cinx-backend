package com.cinx.auth.account.infrastructure.security;

import static org.assertj.core.api.Assertions.assertThat;

import com.cinx.auth.account.domain.EmailCodePurpose;
import com.cinx.auth.token.infrastructure.FileSigningKeys;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class AccountSecurityBeansTest {
    @Test
    void aCodeHashIsBoundToTheAccountThePurposeAndTheCode() {
        HmacCodeHasher hasher = new HmacCodeHasher(FileSigningKeys.load("", "", "", "", true));
        EmailCodePurpose purpose = EmailCodePurpose.values()[0];
        String hash = hasher.hash("a1", purpose, "123456");

        assertThat(hash).hasSize(64).isEqualTo(hasher.hash("a1", purpose, "123456"))
                .isNotEqualTo(hasher.hash("a2", purpose, "123456"))
                .isNotEqualTo(hasher.hash("a1", EmailCodePurpose.values()[1], "123456"))
                .isNotEqualTo(hasher.hash("a1", purpose, "654321"));
    }

    @Test
    void codesAreAlwaysSixDigits() {
        SecureCodeGenerator generator = new SecureCodeGenerator();

        assertThat(IntStream.range(0, 200).mapToObj(i -> generator.next()).toList())
                .hasSize(200)
                .allMatch(code -> code.matches("[0-9]{6}"));
    }
}
