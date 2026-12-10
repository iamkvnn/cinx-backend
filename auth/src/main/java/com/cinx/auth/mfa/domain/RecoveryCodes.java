package com.cinx.auth.mfa.domain;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/** Recovery codes: {@code xxxx-xxxx} from an alphabet without look-alike characters (no 0, O, 1, I, L). */
public final class RecoveryCodes {
    public static final int COUNT = 10;
    private static final String ALPHABET = "23456789ABCDEFGHJKMNPQRSTUVWXYZ";
    private static final SecureRandom RANDOM = new SecureRandom();

    private RecoveryCodes() {
    }

    public static List<String> generate() {
        List<String> codes = new ArrayList<>(COUNT);
        for (int i = 0; i < COUNT; i++) {
            StringBuilder code = new StringBuilder(9);
            for (int j = 0; j < 8; j++) {
                if (j == 4) code.append('-');
                code.append(ALPHABET.charAt(RANDOM.nextInt(ALPHABET.length())));
            }
            codes.add(code.toString());
        }
        return codes;
    }

    /** Dashes, spaces and case do not matter when a person types one. */
    public static String normalize(String code) {
        return code.replace("-", "").replace(" ", "").toUpperCase(Locale.ROOT);
    }

    public static boolean looksLikeRecoveryCode(String code) {
        return normalize(code).length() == 8;
    }
}
