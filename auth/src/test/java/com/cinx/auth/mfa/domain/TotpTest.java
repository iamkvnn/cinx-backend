package com.cinx.auth.mfa.domain;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class TotpTest {
    /** RFC 6238 appendix B secret for SHA-1; its 8-digit vectors end in the 6-digit codes below. */
    private static final byte[] SECRET = "12345678901234567890".getBytes(StandardCharsets.US_ASCII);

    @Test
    void matchesTheRfc6238TestVectors() {
        assertThat(Totp.generate(SECRET, Totp.stepAt(Instant.ofEpochSecond(59)))).isEqualTo("287082");
        assertThat(Totp.generate(SECRET, Totp.stepAt(Instant.ofEpochSecond(1111111109L)))).isEqualTo("081804");
        assertThat(Totp.generate(SECRET, Totp.stepAt(Instant.ofEpochSecond(1111111111L)))).isEqualTo("050471");
        assertThat(Totp.generate(SECRET, Totp.stepAt(Instant.ofEpochSecond(1234567890L)))).isEqualTo("005924");
        assertThat(Totp.generate(SECRET, Totp.stepAt(Instant.ofEpochSecond(2000000000L)))).isEqualTo("279037");
    }

    @Test
    void acceptsTheCurrentAndTheAdjacentSteps() {
        Instant now = Instant.ofEpochSecond(1111111111L);
        long step = Totp.stepAt(now);
        assertThat(Totp.match(SECRET, Totp.generate(SECRET, step), now, null)).hasValue(step);
        assertThat(Totp.match(SECRET, Totp.generate(SECRET, step - 1), now, null)).hasValue(step - 1);
        assertThat(Totp.match(SECRET, Totp.generate(SECRET, step + 1), now, null)).hasValue(step + 1);
    }

    @Test
    void refusesCodesTwoStepsAwayAndWrongCodes() {
        Instant now = Instant.ofEpochSecond(1111111111L);
        long step = Totp.stepAt(now);
        assertThat(Totp.match(SECRET, Totp.generate(SECRET, step - 2), now, null)).isEmpty();
        assertThat(Totp.match(SECRET, Totp.generate(SECRET, step + 2), now, null)).isEmpty();
        assertThat(Totp.match(SECRET, "000000", now, null)).isEmpty();
        assertThat(Totp.match(SECRET, "", now, null)).isEmpty();
    }

    @Test
    void neverAcceptsTheSameOrAnEarlierStepAgain() {
        Instant now = Instant.ofEpochSecond(1111111111L);
        long step = Totp.stepAt(now);
        String code = Totp.generate(SECRET, step);
        assertThat(Totp.match(SECRET, code, now, step)).isEmpty();
        assertThat(Totp.match(SECRET, code, now, step + 1)).isEmpty();
        assertThat(Totp.match(SECRET, Totp.generate(SECRET, step - 1), now, step)).isEmpty();
        assertThat(Totp.match(SECRET, Totp.generate(SECRET, step + 1), now, step)).hasValue(step + 1);
    }

    @Test
    void base32RoundTripsAndMatchesTheRfcVector() {
        assertThat(Base32.encode("foobar".getBytes(StandardCharsets.US_ASCII))).isEqualTo("MZXW6YTBOI");
        assertThat(Base32.encode(SECRET)).isEqualTo("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ");
        assertThat(Base32.decode("GEZDGNBVGY3TQOJQGEZDGNBVGY3TQOJQ")).isEqualTo(SECRET);
        byte[] random = new byte[20];
        new java.security.SecureRandom().nextBytes(random);
        assertThat(Base32.decode(Base32.encode(random))).isEqualTo(random);
        assertThat(Base32.encode(random)).hasSize(32).matches("[A-Z2-7]+");
    }

    @Test
    void recoveryCodesAreTenUniqueDashedCodesWithoutLookAlikeCharacters() {
        List<String> codes = RecoveryCodes.generate();
        assertThat(codes).hasSize(10).doesNotHaveDuplicates();
        assertThat(codes).allMatch(code -> code.matches("[2-9A-HJKMNP-Z]{4}-[2-9A-HJKMNP-Z]{4}"));
        assertThat(codes).noneMatch(code -> code.chars().anyMatch(c -> "01OIL".indexOf(c) >= 0));
    }

    @Test
    void recoveryCodesIgnoreCaseDashesAndSpacesWhenTyped() {
        assertThat(RecoveryCodes.normalize("ab3d-k9mn")).isEqualTo("AB3DK9MN");
        assertThat(RecoveryCodes.normalize(" AB3D K9MN ")).isEqualTo("AB3DK9MN".replace(" ", ""));
        assertThat(RecoveryCodes.looksLikeRecoveryCode("ab3d-k9mn")).isTrue();
        assertThat(RecoveryCodes.looksLikeRecoveryCode("123456")).isFalse();
    }
}
