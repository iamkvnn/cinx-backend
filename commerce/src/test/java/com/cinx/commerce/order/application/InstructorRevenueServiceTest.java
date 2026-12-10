package com.cinx.commerce.order.application;

import com.cinx.commerce.order.application.query.InstructorRevenue;
import com.cinx.commerce.order.application.query.InstructorRevenueQueries;
import com.cinx.commerce.order.application.query.InstructorRevenueQueries.RevenueLine;
import com.cinx.common.exception.BadRequestException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.test.util.ReflectionTestUtils;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

/** Instructor revenue: fee rounding to whole dong, the previous-period comparison and the date-range limits. */
@ExtendWith(MockitoExtension.class)
class InstructorRevenueServiceTest {
    @Mock private InstructorRevenueQueries queries;
    private InstructorRevenueService service;

    @BeforeEach
    void setUp() {
        service = new InstructorRevenueService(queries, Clock.fixed(Instant.parse("2026-12-10T00:00:00Z"), ZoneId.of("Asia/Ho_Chi_Minh")));
        ReflectionTestUtils.setField(service, "platformFeePercent", new BigDecimal("30"));
    }

    private static RevenueLine line(String course, String price, String allocated, String percent, LocalDateTime paidAt, String order) {
        return new RevenueLine(course, "T-" + course, new BigDecimal(price), allocated == null ? null : new BigDecimal(allocated),
                percent == null ? null : new BigDecimal(percent), paidAt, order);
    }

    @Test
    void feeOf_roundsHalfUpToWholeDong() {
        // 1001 * 30% = 300.3 -> 300; 1005 * 30% = 301.5 -> 302
        assertThat(InstructorRevenueService.feeOf(new BigDecimal("1001"), new BigDecimal("30"))).isEqualByComparingTo("300");
        assertThat(InstructorRevenueService.feeOf(new BigDecimal("1005"), new BigDecimal("30"))).isEqualByComparingTo("302");
    }

    @Test
    void revenue_rejectsMissingInvertedAndTooLargeRanges() {
        LocalDate d = LocalDate.of(2026, 12, 1);
        assertThatThrownBy(() -> service.revenue("i", null, d, null)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.revenue("i", d, null, null)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.revenue("i", d, d.minusDays(1), null)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.revenue("i", d, d.plusDays(400), null)).isInstanceOf(BadRequestException.class);
    }

    @Test
    void revenue_exactlyMaxDaysIsAllowed() {
        LocalDate d = LocalDate.of(2026, 1, 1);
        when(queries.findPaidLines(any(), any(), any(), any())).thenReturn(List.of());

        InstructorRevenue result = service.revenue("i", d, d.plusDays(399), null);

        assertThat(result.byDay()).hasSize(400);
        assertThat(result.gross()).isEqualByComparingTo("0");
    }

    @Test
    void revenue_splitsGrossFeeAndNetAndSeparatesThePreviousPeriod() {
        LocalDate from = LocalDate.of(2026, 12, 2);
        LocalDate to = LocalDate.of(2026, 12, 3);
        // line a: allocated 70000 at the default 30% -> fee 21000, net 49000
        // line b: price 100000 at its own 10% -> fee 10000, net 90000, same order as a
        // line c: paid before the window -> only previous gross
        when(queries.findPaidLines("i", LocalDateTime.of(2026, 11, 30, 0, 0), LocalDateTime.of(2026, 12, 4, 0, 0), "c1"))
                .thenReturn(List.of(
                        line("c1", "100000", "70000", null, LocalDateTime.of(2026, 12, 2, 10, 0), "o1"),
                        line("c2", "100000", null, "10", LocalDateTime.of(2026, 12, 3, 9, 0), "o1"),
                        line("c1", "50000", null, null, LocalDateTime.of(2026, 12, 1, 9, 0), "o0")));

        InstructorRevenue r = service.revenue("i", from, to, "c1");

        assertThat(r.gross()).isEqualByComparingTo("170000");
        assertThat(r.fee()).isEqualByComparingTo("31000");
        assertThat(r.net()).isEqualByComparingTo("139000");
        assertThat(r.previousGross()).isEqualByComparingTo("50000");
        assertThat(r.orders()).isEqualTo(1);
        assertThat(r.byDay()).hasSize(2);
        assertThat(r.byDay().get(0).gross()).isEqualByComparingTo("70000");
        assertThat(r.byCourse()).extracting(InstructorRevenue.Course::courseId).containsExactly("c2", "c1");
    }

    @Test
    void revenue_allOrBlankCourseMeansNoCourseFilter() {
        when(queries.findPaidLines(any(), any(), any(), org.mockito.ArgumentMatchers.isNull())).thenReturn(List.of());
        LocalDate d = LocalDate.of(2026, 12, 2);

        assertThat(service.revenue("i", d, d, "all").orders()).isZero();
        assertThat(service.revenue("i", d, d, " ").orders()).isZero();
    }
}
