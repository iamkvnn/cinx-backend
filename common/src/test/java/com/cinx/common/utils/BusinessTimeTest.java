package com.cinx.common.utils;

import org.junit.jupiter.api.Test;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.TimeZone;

import static org.assertj.core.api.Assertions.assertThat;

class BusinessTimeTest {
    static Clock at(String instant) {
        return Clock.fixed(Instant.parse(instant), ZoneOffset.UTC);
    }

    @Test
    void aDayStartsAtMidnightInVietnamNotInUtc() {
        assertThat(BusinessTime.today(at("2026-12-19T20:30:00Z"))).isEqualTo(LocalDate.of(2026, 12, 20));
        assertThat(BusinessTime.today(at("2026-12-19T17:00:00Z"))).isEqualTo(LocalDate.of(2026, 12, 20));
    }

    @Test
    void theLastSecondBeforeVietnamMidnightIsStillTheSameDay() {
        assertThat(BusinessTime.today(at("2026-12-19T16:59:59Z"))).isEqualTo(LocalDate.of(2026, 12, 19));
    }

    @Test
    void theZoneOfTheMachineDoesNotMatter() {
        TimeZone saved = TimeZone.getDefault();
        try {
            for (String zone : List.of("UTC", "America/Los_Angeles", "Pacific/Kiritimati")) {
                TimeZone.setDefault(TimeZone.getTimeZone(zone));
                assertThat(BusinessTime.today(at("2026-12-19T20:30:00Z"))).as(zone).isEqualTo(LocalDate.of(2026, 12, 20));
                assertThat(BusinessTime.dayOf(Instant.parse("2026-12-19T20:30:00Z"))).as(zone).isEqualTo(LocalDate.of(2026, 12, 20));
            }
        } finally {
            TimeZone.setDefault(saved);
        }
    }

    @Test
    void aDayAndItsFirstInstantMapBothWays() {
        LocalDate day = LocalDate.of(2026, 12, 20);
        Instant start = BusinessTime.startOf(day);

        assertThat(start).isEqualTo(Instant.parse("2026-12-19T17:00:00Z"));
        assertThat(BusinessTime.dayOf(start)).isEqualTo(day);
        assertThat(BusinessTime.dayOf(start.minusNanos(1))).isEqualTo(day.minusDays(1));
    }
}
