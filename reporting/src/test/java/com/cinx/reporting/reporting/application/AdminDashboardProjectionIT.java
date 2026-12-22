package com.cinx.reporting.reporting.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.utils.BusinessTime;
import com.cinx.reporting.AbstractMySqlContainerTest;
import com.cinx.reporting.reporting.application.query.AdminDashboard;
import com.cinx.reporting.reporting.application.query.AdminOverview;
import com.cinx.reporting.reporting.infrastructure.messaging.ReportingEventListener;
import jakarta.persistence.EntityManager;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * The admin dashboard and overview built from the events other services publish, over real MySQL: a paid order's
 * lines and platform fee, a late "pending" event that cannot undo a payment, a repeated delivery, and the date
 * range limits. The listener is called directly as the broker would; nothing is mocked.
 */
@Transactional
class AdminDashboardProjectionIT extends AbstractMySqlContainerTest {
    @Autowired ReportingEventListener listener;
    @Autowired AdminDashboardService dashboard;
    @Autowired ReportingQueryService overview;
    @Autowired EntityManager em;

    @Test
    @Tag("TC-ADM-02-01")
    void aPaidOrderAddsItsGrossRevenueItsFeeAndEachLineToTheRankings() {
        String course = id("course");
        AdminDashboard before = week();
        AdminOverview overviewBefore = overview.adminOverview();

        listener.commerce(paidOrder(id("order"), id("buyer"), "300000", "50000", course, "Course A", "250000", "30"), id("msg"));
        em.flush();
        em.clear();

        AdminDashboard after = week();
        assertThat(after.grossRevenue().subtract(before.grossRevenue())).isEqualByComparingTo("250000");
        assertThat(after.platformFee().subtract(before.platformFee())).isEqualByComparingTo("75000.00");
        assertThat(after.paidOrders() - before.paidOrders()).isEqualTo(1);
        assertThat(after.topCoursesByRevenue()).filteredOn(rank -> rank.courseId().equals(course)).singleElement()
                .satisfies(rank -> {
                    assertThat(rank.revenue()).isEqualByComparingTo("250000");
                    assertThat(rank.title()).isEqualTo("Course A");
                });
        AdminOverview overviewAfter = overview.adminOverview();
        assertThat(overviewAfter.paidOrders() - overviewBefore.paidOrders()).isEqualTo(1);
        assertThat(overviewAfter.paidRevenue().subtract(overviewBefore.paidRevenue())).isEqualByComparingTo("250000");
    }

    @Test
    @Tag("TC-ADM-02-01")
    void aLineWithoutAFeeRecordedLeavesTheOrdersFeeUnknownInsteadOfGuessing() {
        AdminDashboard before = week();

        listener.commerce(paidOrder(id("order"), id("buyer"), "100000", "0", id("course"), "No fee", "100000", null), id("msg"));
        em.flush();
        em.clear();

        AdminDashboard after = week();
        assertThat(after.paidOrders() - before.paidOrders()).isEqualTo(1);
        assertThat(after.platformFee()).isEqualByComparingTo(before.platformFee());
    }

    @Test
    @Tag("TC-ADM-02-01")
    void aRepeatedDeliveryOfTheSameMessageCountsTheOrderOnce() {
        AdminDashboard before = week();
        String message = id("msg");
        Map<String, Object> order = paidOrder(id("order"), id("buyer"), "100000", "0", id("course"), "A", "100000", "30");

        listener.commerce(order, message);
        listener.commerce(order, message);
        em.flush();
        em.clear();

        assertThat(week().paidOrders() - before.paidOrders()).isEqualTo(1);
    }

    @Test
    @Tag("TC-ADM-02-01")
    void aLatePendingOrCancelledEventNeverTakesAPaidOrderBackButCountsAnUnpaidOneAsPlaced() {
        String paid = id("order");
        String unpaid = id("order");
        AdminDashboard before = week();
        listener.commerce(paidOrder(paid, id("buyer"), "100000", "0", id("course"), "A", "100000", "30"), id("msg"));
        listener.orderStatus(Map.of("orderId", paid, "userId", "u", "status", "PENDING", "totalAmount", "100000"), id("msg"));
        listener.orderStatus(Map.of("orderId", unpaid, "userId", "u", "status", "PENDING", "totalAmount", "50000"), id("msg"));
        em.flush();
        em.clear();

        AdminDashboard after = week();

        assertThat(after.paidOrders() - before.paidOrders()).isEqualTo(1);
        assertThat(after.totalOrders() - before.totalOrders()).isEqualTo(2);
        assertThat(after.grossRevenue().subtract(before.grossRevenue())).isEqualByComparingTo("100000");
    }

    @Test
    @Tag("TC-ADM-02-01")
    void distinctBuyersCountsAPersonOnceAndEnrollmentsFeedTheEnrollmentRanking() {
        String buyer = id("buyer");
        String course = id("course");
        AdminDashboard before = week();
        listener.commerce(paidOrder(id("order"), buyer, "100000", "0", course, "A", "100000", "30"), id("msg"));
        listener.commerce(paidOrder(id("order"), buyer, "100000", "0", course, "A", "100000", "30"), id("msg"));
        listener.enrollment(Map.of("userId", buyer, "courseId", course), id("msg"));
        listener.enrollment(Map.of("userId", id("other"), "courseId", course), id("msg"));
        em.flush();
        em.clear();

        AdminDashboard after = week();

        assertThat(after.distinctBuyers() - before.distinctBuyers()).isEqualTo(1);
        assertThat(after.enrollments() - before.enrollments()).isEqualTo(2);
        assertThat(after.topCoursesByEnrollment()).filteredOn(rank -> rank.courseId().equals(course)).singleElement()
                .satisfies(rank -> assertThat(rank.enrollmentCount()).isEqualTo(2));
    }

    @Test
    @Tag("TC-ADM-02-01")
    void aCourseTitleEventRenamesTheCourseInTheRankingsAndTheSeriesCoversEveryBucketOfTheRange() {
        String course = id("course");
        listener.commerce(paidOrder(id("order"), id("buyer"), "100000", "0", course, "Old title", "100000", "30"), id("msg"));
        listener.courseTitle(Map.of("courseId", course, "title", "New title"), id("msg"));
        em.flush();
        em.clear();

        AdminDashboard days = dashboard.dashboard(today().minusDays(2), today().plusDays(1), false);
        AdminDashboard months = dashboard.dashboard(today().minusMonths(11), today(), true);

        assertThat(days.topCoursesByRevenue()).filteredOn(rank -> rank.courseId().equals(course)).singleElement()
                .satisfies(rank -> assertThat(rank.title()).isEqualTo("New title"));
        assertThat(days.revenueByTime()).hasSize(4);
        assertThat(months.revenueByTime()).hasSize(12);
        assertThat(days.revenueByTime().stream().map(AdminDashboard.RevenuePoint::grossRevenue).reduce(BigDecimal.ZERO, BigDecimal::add))
                .isEqualByComparingTo(days.grossRevenue());
    }

    @Test
    @Tag("TC-ADM-02-02")
    void aRangeOfMoreThanAYearOrOneThatEndsBeforeItStartsIsRefused() {
        assertThatThrownBy(() -> dashboard.dashboard(today().minusDays(400), today(), false)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> dashboard.dashboard(today(), today().minusDays(1), false)).isInstanceOf(BadRequestException.class);
        assertThatThrownBy(() -> dashboard.dashboard(null, today(), false)).isInstanceOf(BadRequestException.class);
        assertThat(dashboard.dashboard(today(), today(), false).revenueByTime()).hasSize(1);
    }

    @Test
    @Tag("TC-ADM-02-01")
    void anOlderAuthEventDoesNotOverwriteANewerAccountState() {
        long before = overview.adminOverview().activeAccounts();
        String user = id("user");

        listener.auth(Map.of("userId", user, "status", "ACTIVE", "changedAt", "2026-12-20T10:00:00Z", "roles", List.of("LEARNER")), id("msg"));
        listener.auth(Map.of("userId", user, "status", "BANNED", "changedAt", "2026-12-19T10:00:00Z", "roles", List.of("LEARNER")), id("msg"));
        em.flush();
        em.clear();

        assertThat(overview.adminOverview().activeAccounts() - before).isEqualTo(1);
    }

    private AdminDashboard week() {
        return dashboard.dashboard(today().minusDays(1), today().plusDays(1), false);
    }

    private static LocalDate today() {
        return BusinessTime.today();
    }

    private static Map<String, Object> paidOrder(String orderId, String userId, String original, String discount, String courseId,
                                                 String title, String allocated, String feePercent) {
        Map<String, Object> item = new java.util.HashMap<>();
        item.put("courseId", courseId);
        item.put("title", title);
        item.put("price", original);
        item.put("allocatedAmount", allocated);
        if (feePercent != null) item.put("platformFeePercent", feePercent);
        Map<String, Object> order = new java.util.HashMap<>();
        order.put("orderId", orderId);
        order.put("userId", userId);
        order.put("originalAmount", original);
        order.put("discountAmount", discount);
        order.put("totalAmount", new BigDecimal(original).subtract(new BigDecimal(discount)).toPlainString());
        order.put("items", List.of(item));
        return order;
    }

    private static String id(String prefix) {
        return prefix + "-" + UUID.randomUUID();
    }
}
