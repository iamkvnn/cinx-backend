package com.cinx.auth.account.domain;

import java.text.Normalizer;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;

/**
 * BR-OA-03: 8 to 128 characters, any characters, not the email, not a common password. No composition rules and no
 * expiry (NIST SP 800-63B).
 */
public class PasswordPolicy {
    public static final int MIN_LENGTH = 8;
    public static final int MAX_LENGTH = 128;
    public static final String LENGTH = "LENGTH";
    public static final String COMMON = "COMMON";
    public static final String MATCHES_EMAIL = "MATCHES_EMAIL";

    private final Set<String> commonPasswords;

    public PasswordPolicy(Set<String> common) {
        this.commonPasswords = Set.copyOf(common);
    }

    /** NFKC, so a Vietnamese password typed composed or decomposed is the same password. */
    public static String normalize(String password) {
        return Normalizer.normalize(password, Normalizer.Form.NFKC);
    }

    /** The first rule the password breaks, if any. */
    public Optional<String> violation(String password, String emailNormalized) {
        String value = normalize(password);
        int length = value.codePointCount(0, value.length());
        if (length < MIN_LENGTH || length > MAX_LENGTH) return Optional.of(LENGTH);
        String lower = value.toLowerCase(Locale.ROOT);
        if (lower.equals(emailNormalized)) return Optional.of(MATCHES_EMAIL);
        if (commonPasswords.contains(lower)) return Optional.of(COMMON);
        return Optional.empty();
    }
}
