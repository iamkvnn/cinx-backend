package com.cinx.reporting.reporting.api.dto;

import com.cinx.reporting.reporting.application.query.AdminDashboard;

import java.math.BigDecimal;
import java.util.List;

public record AdminDashboardResponse(
        BigDecimal totalGrossRevenue,
        BigDecimal totalPlatformFeeRevenue,
        long totalOrders,
        long paidOrdersInRange,
        long distinctLearnersInRange,
        long enrollmentsInRange,
        List<RevenuePoint> platformRevenueByTime,
        List<EnrollmentPoint> enrollmentsByTime,
        List<TopCourse> topCoursesByRevenue,
        List<TopCourse> topCoursesByEnrollment) {

    public static AdminDashboardResponse of(AdminDashboard d) {
        return new AdminDashboardResponse(
                d.grossRevenue(), d.platformFee(), d.totalOrders(), d.paidOrders(), d.distinctBuyers(), d.enrollments(),
                d.revenueByTime().stream().map(p -> new RevenuePoint(p.label(), p.grossRevenue(), p.platformFee())).toList(),
                d.enrollmentsByTime().stream().map(p -> new EnrollmentPoint(p.label(), p.enrollmentCount())).toList(),
                d.topCoursesByRevenue().stream().map(c -> new TopCourse(c.courseId(), c.title(), c.revenue(), c.enrollmentCount())).toList(),
                d.topCoursesByEnrollment().stream().map(c -> new TopCourse(c.courseId(), c.title(), c.revenue(), c.enrollmentCount())).toList());
    }

    public record RevenuePoint(String timeLabel, BigDecimal grossRevenue, BigDecimal netRevenue) {
    }

    public record EnrollmentPoint(String label, long enrollmentCount) {
    }

    public record TopCourse(String courseId, String title, BigDecimal revenue, long enrollmentCount) {
    }
}
