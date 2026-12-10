package com.cinx.auth.mfa.domain;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.OptionalLong;

/** RFC 6238 time-based codes: HMAC-SHA1, 6 digits, 30-second steps, a window of one step either side. */
public final class Totp {
    public static final int STEP_SECONDS = 30;
    public static final int DIGITS = 6;
    private static final int WINDOW = 1;

    private Totp() {
    }

    public static long stepAt(Instant time) {
        return time.getEpochSecond() / STEP_SECONDS;
    }

    // RFC 6238: authenticator apps only agree on HMAC-SHA1
    @SuppressWarnings("java:S4790")
    public static String generate(byte[] secret, long step) {
        try {
            Mac mac = Mac.getInstance("HmacSHA1");
            mac.init(new SecretKeySpec(secret, "HmacSHA1"));
            byte[] hash = mac.doFinal(ByteBuffer.allocate(8).putLong(step).array());
            int offset = hash[hash.length - 1] & 0x0f;
            int binary = ((hash[offset] & 0x7f) << 24) | ((hash[offset + 1] & 0xff) << 16)
                    | ((hash[offset + 2] & 0xff) << 8) | (hash[offset + 3] & 0xff);
            return String.format("%0" + DIGITS + "d", binary % 1_000_000);
        } catch (GeneralSecurityException failure) {
            throw new IllegalStateException(failure);
        }
    }

    /**
     * The step whose code matches, within one step of {@code now}, and later than {@code lastUsedStep} so a code is
     * never accepted twice. Empty when none matches.
     */
    public static OptionalLong match(byte[] secret, String code, Instant now, Long lastUsedStep) {
        long current = stepAt(now);
        byte[] candidate = code.getBytes(StandardCharsets.UTF_8);
        OptionalLong found = OptionalLong.empty();
        for (long step = current - WINDOW; step <= current + WINDOW; step++) {
            boolean equal = MessageDigest.isEqual(generate(secret, step).getBytes(StandardCharsets.UTF_8), candidate);
            if (equal && (lastUsedStep == null || step > lastUsedStep)) found = OptionalLong.of(step);
        }
        return found;
    }
}
