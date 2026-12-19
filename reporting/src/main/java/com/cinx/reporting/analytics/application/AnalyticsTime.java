package com.cinx.reporting.analytics.application;

import com.cinx.common.utils.BusinessTime;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;

/** Rows are UTC; days, as the admin reads them, are Vietnam days. */
public final class AnalyticsTime {
    public static final ZoneId ZONE = BusinessTime.ZONE;

    private AnalyticsTime() {
    }

    /** The UTC moment a Vietnam day starts. */
    public static LocalDateTime startOf(LocalDate day) {
        return day.atStartOfDay(ZONE).withZoneSameInstant(ZoneOffset.UTC).toLocalDateTime();
    }
}
