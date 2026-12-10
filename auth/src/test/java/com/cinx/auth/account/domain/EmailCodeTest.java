package com.cinx.auth.account.domain;

import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class EmailCodeTest {
    private static final Instant T0 = Instant.parse("2026-11-24T10:00:00Z");

    private EmailCode code() {
        return EmailCode.issue("c1", "a1", EmailCodePurpose.VERIFY_EMAIL, "hash-ok", T0);
    }

    @Test
    void theRightCodeConsumesItself() {
        EmailCode code = code();
        assertThat(code.check("hash-ok", T0.plusSeconds(30))).isEqualTo(EmailCode.Check.OK);
        assertThat(code.check("hash-ok", T0.plusSeconds(31))).isEqualTo(EmailCode.Check.EXPIRED);
    }

    @Test
    void aWrongCodeCostsOneOfFiveAttempts() {
        EmailCode code = code();
        assertThat(code.check("nope", T0)).isEqualTo(EmailCode.Check.WRONG);
        assertThat(code.attemptsLeft()).isEqualTo(4);
        assertThat(code.check("hash-ok", T0)).isEqualTo(EmailCode.Check.OK);
    }

    @Test
    void afterFiveWrongAttemptsEvenTheRightCodeIsDead() {
        EmailCode code = code();
        for (int i = 0; i < 5; i++) assertThat(code.check("nope", T0)).isEqualTo(EmailCode.Check.WRONG);
        assertThat(code.attemptsLeft()).isZero();
        assertThat(code.check("hash-ok", T0)).isEqualTo(EmailCode.Check.EXPIRED);
    }

    @Test
    void expiresAfterTenMinutes() {
        EmailCode code = code();
        assertThat(code.isLive(T0.plus(Duration.ofMinutes(10)).minusSeconds(1))).isTrue();
        assertThat(code.check("hash-ok", T0.plus(Duration.ofMinutes(10)))).isEqualTo(EmailCode.Check.EXPIRED);
    }

    @Test
    void aNewCodeVoidsTheOldOneAndResetsAttempts() {
        EmailCode code = code();
        code.check("nope", T0);
        Instant later = T0.plusSeconds(90);
        code.replace("hash-new", later);
        assertThat(code.attemptsLeft()).isEqualTo(5);
        assertThat(code.check("hash-ok", later)).isEqualTo(EmailCode.Check.WRONG);
        assertThat(code.check("hash-new", later)).isEqualTo(EmailCode.Check.OK);
    }

    @Test
    void resendIsAllowedOncePerSixtySeconds() {
        EmailCode code = code();
        assertThat(code.resendWaitSeconds(T0.plusSeconds(10))).isEqualTo(50);
        assertThat(code.resendWaitSeconds(T0.plusSeconds(60))).isZero();
    }
}
