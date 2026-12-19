package com.cinx.reporting.reporting.api.dto;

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
        List<TopCourse> topCoursesByEnrollments) {

    public record RevenuePoint(String timeLabel, BigDecimal grossRevenue, BigDecimal netRevenue) {
    }

    public record EnrollmentPoint(String label, long enrollmentCount) {
    }

    public record TopCourse(String courseId, String title, BigDecimal revenue, long enrollmentCount) {
    }
}
