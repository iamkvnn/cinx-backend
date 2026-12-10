package com.cinx.auth.account.domain;

import org.junit.jupiter.api.Test;

import java.util.Optional;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class PasswordPolicyTest {
    private final PasswordPolicy policy = new PasswordPolicy(Set.of("matkhau123", "anhyeuem", "password1"));

    @Test
    void rejectsShortAndOverlongPasswords() {
        assertThat(policy.violation("short7!", "a@b.vn")).contains(PasswordPolicy.LENGTH);
        assertThat(policy.violation("x".repeat(129), "a@b.vn")).contains(PasswordPolicy.LENGTH);
        assertThat(policy.violation("x".repeat(128), "a@b.vn")).isEmpty();
        assertThat(policy.violation("12345678", "a@b.vn")).isEmpty();
    }

    @Test
    void rejectsCommonPasswordsCaseInsensitively() {
        assertThat(policy.violation("MatKhau123", "a@b.vn")).contains(PasswordPolicy.COMMON);
        assertThat(policy.violation("anhyeuem", "a@b.vn")).contains(PasswordPolicy.COMMON);
    }

    @Test
    void rejectsThePasswordThatIsTheEmail() {
        assertThat(policy.violation("An@Example.com", "an@example.com")).contains(PasswordPolicy.MATCHES_EMAIL);
    }

    @Test
    void acceptsAnyCharactersWithoutCompositionRules() {
        assertThat(policy.violation("cái này dài và có khoảng trắng", "a@b.vn")).isEqualTo(Optional.empty());
        assertThat(policy.violation("alllowercaseletters", "a@b.vn")).isEmpty();
    }

    @Test
    void countsCharactersNotBytesAndNormalizesVietnameseDiacritics() {
        String composed = "mậtkhẩu";
        String decomposed = java.text.Normalizer.normalize(composed, java.text.Normalizer.Form.NFD);
        assertThat(PasswordPolicy.normalize(decomposed)).isEqualTo(PasswordPolicy.normalize(composed));
        assertThat(policy.violation("mậtkhẩu", "a@b.vn")).contains(PasswordPolicy.LENGTH);
        assertThat(policy.violation("mậtkhẩuđẹp", "a@b.vn")).isEmpty();
    }

    @Test
    void theShippedStarterListBlocksTheVietnameseClassics() throws Exception {
        Set<String> list;
        try (var lines = new java.io.BufferedReader(new java.io.InputStreamReader(
                getClass().getResourceAsStream("/common-passwords.txt"), java.nio.charset.StandardCharsets.UTF_8))) {
            list = new java.util.HashSet<>(lines.lines().filter(l -> !l.isBlank() && !l.startsWith("#"))
                    .map(String::toLowerCase).toList());
        }
        PasswordPolicy shipped = new PasswordPolicy(list);
        for (String weak : new String[]{"matkhau", "123456789", "anhyeuem", "Password123", "qwertyuiop"}) {
            assertThat(shipped.violation(weak, "a@b.vn")).as(weak).isPresent();
        }
        assertThat(list.size()).isGreaterThan(300);
    }
}
