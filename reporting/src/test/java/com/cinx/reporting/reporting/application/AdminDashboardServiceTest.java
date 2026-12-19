package com.cinx.reporting.reporting.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.reporting.reporting.application.query.AdminDashboard;
import com.cinx.reporting.reporting.infrastructure.persistence.CourseTitleProjection;
import com.cinx.reporting.reporting.infrastructure.persistence.CourseTitleProjectionRepository;
import com.cinx.reporting.reporting.infrastructure.persistence.EnrollmentProjection;
import com.cinx.reporting.reporting.infrastructure.persistence.EnrollmentProjectionRepository;
import com.cinx.reporting.reporting.infrastructure.persistence.OrderLineProjection;
import com.cinx.reporting.reporting.infrastructure.persistence.OrderLineProjectionRepository;
import com.cinx.reporting.reporting.infrastructure.persistence.OrderProjection;
import com.cinx.reporting.reporting.infrastructure.persistence.OrderProjectionRepository;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AdminDashboardServiceTest {
    private final OrderProjectionRepository orders = mock(OrderProjectionRepository.class);
    private final OrderLineProjectionRepository lines = mock(OrderLineProjectionRepository.class);
    private final EnrollmentProjectionRepository enrollments = mock(EnrollmentProjectionRepository.class);
    private final CourseTitleProjectionRepository titles = mock(CourseTitleProjectionRepository.class);
    private final AdminDashboardService service = new AdminDashboardService(orders, lines, enrollments, titles);

    private static OrderProjection paid(String id, String user, String price, String discount, String fee, LocalDateTime paidAt) {
        return OrderProjection.builder().orderId(id).userId(user).status("PAID").totalPrice(new BigDecimal(price))
                .discounted(new BigDecimal(discount)).platformFee(fee == null ? null : new BigDecimal(fee)).paidAt(paidAt).placedAt(paidAt).build();
    }

    @Test
    void totalsSeriesAndRankingsForARange() {
        // 17:30 UTC on 19 Dec is already 20 Dec in Vietnam
        var o1 = paid("o1", "u1", "200", "30", "51", LocalDateTime.of(2026, 12, 19, 17, 30));
        var o2 = paid("o2", "u1", "100", "0", "30", LocalDateTime.of(2026, 12, 21, 3, 0));
        var pending = OrderProjection.builder().orderId("o3").userId("u2").status("PENDING").placedAt(LocalDateTime.of(2026, 12, 21, 4, 0)).build();
        when(orders.findByPlacedAtGreaterThanEqualAndPlacedAtLessThan(any(), any())).thenReturn(List.of(o1, o2, pending));
        when(orders.findByStatusAndPaidAtGreaterThanEqualAndPaidAtLessThan(any(), any(), any())).thenReturn(List.of(o1, o2));
        when(lines.findByOrderIdIn(anyCollection())).thenReturn(List.of(
                OrderLineProjection.builder().id("o1:c1").orderId("o1").courseId("c1").title("Old title").allocatedAmount(new BigDecimal("70")).platformFeePercent(new BigDecimal("30")).build(),
                OrderLineProjection.builder().id("o1:c2").orderId("o1").courseId("c2").title("Two").allocatedAmount(new BigDecimal("100")).platformFeePercent(new BigDecimal("30")).build(),
                OrderLineProjection.builder().id("o2:c2").orderId("o2").courseId("c2").title("Two").allocatedAmount(new BigDecimal("100")).platformFeePercent(new BigDecimal("30")).build()));
        when(enrollments.findByGrantedAtGreaterThanEqualAndGrantedAtLessThan(any(), any())).thenReturn(List.of(
                EnrollmentProjection.builder().id("u1:c1").userId("u1").courseId("c1").grantedAt(LocalDateTime.of(2026, 12, 20, 1, 0)).build(),
                EnrollmentProjection.builder().id("u2:c1").userId("u2").courseId("c1").grantedAt(LocalDateTime.of(2026, 12, 21, 1, 0)).build(),
                EnrollmentProjection.builder().id("u1:c2").userId("u1").courseId("c2").grantedAt(LocalDateTime.of(2026, 12, 21, 2, 0)).build()));
        when(lines.findByCourseIdIn(anyCollection())).thenReturn(List.of(
                OrderLineProjection.builder().id("o2:c2").orderId("o2").courseId("c2").title("Two").allocatedAmount(BigDecimal.TEN).platformFeePercent(BigDecimal.ZERO).build()));
        when(titles.findAllById(anyCollection())).thenReturn(List.of(CourseTitleProjection.builder().courseId("c1").title("One").build()));

        AdminDashboard d = service.dashboard(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 22), false);

        assertThat(d.grossRevenue()).isEqualByComparingTo("270");
        assertThat(d.platformFee()).isEqualByComparingTo("81");
        assertThat(d.totalOrders()).isEqualTo(3);
        assertThat(d.paidOrders()).isEqualTo(2);
        assertThat(d.distinctBuyers()).isEqualTo(1);
        assertThat(d.enrollments()).isEqualTo(3);
        assertThat(d.revenueByTime()).extracting("label").containsExactly("2026-12-20", "2026-12-21", "2026-12-22");
        assertThat(d.revenueByTime().get(0).grossRevenue()).isEqualByComparingTo("170");
        assertThat(d.revenueByTime().get(1).grossRevenue()).isEqualByComparingTo("100");
        assertThat(d.revenueByTime().get(2).grossRevenue()).isEqualByComparingTo("0");
        assertThat(d.enrollmentsByTime()).extracting("enrollmentCount").containsExactly(1L, 2L, 0L);
        assertThat(d.topCoursesByRevenue()).extracting("courseId").containsExactly("c2", "c1");
        assertThat(d.topCoursesByRevenue().get(1).title()).isEqualTo("One");
        assertThat(d.topCoursesByEnrollment()).extracting("courseId").containsExactly("c1", "c2");
        // c2 has no title row but an order line that sold it
        assertThat(d.topCoursesByEnrollment().get(1).title()).isEqualTo("Two");
        assertThat(d.topCoursesByEnrollment().get(0).enrollmentCount()).isEqualTo(2);
    }

    @Test
    void byMonthGroupsLabelsAsYearMonth() {
        AdminDashboard d = service.dashboard(LocalDate.of(2026, 10, 5), LocalDate.of(2026, 12, 20), true);

        assertThat(d.revenueByTime()).extracting("label").containsExactly("2026-10", "2026-11", "2026-12");
    }

    @Test
    void aReversedOrTooLongRangeIsABadRequest() {
        assertThatThrownBy(() -> service.dashboard(LocalDate.of(2026, 12, 20), LocalDate.of(2026, 12, 1), false)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> service.dashboard(LocalDate.of(2024, 1, 1), LocalDate.of(2026, 12, 1), false)).isInstanceOf(BadRequestException.class);
    }
}
