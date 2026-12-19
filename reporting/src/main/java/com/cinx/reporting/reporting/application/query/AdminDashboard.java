package com.cinx.reporting.reporting.application.query;

import java.math.BigDecimal;
import java.util.List;

/** The admin dashboard's figures for a date range, in business days or months. */
public record AdminDashboard(
        BigDecimal grossRevenue,
        BigDecimal platformFee,
        long totalOrders,
        long paidOrders,
        long distinctBuyers,
        long enrollments,
        List<RevenuePoint> revenueByTime,
        List<EnrollmentPoint> enrollmentsByTime,
        List<CourseRank> topCoursesByRevenue,
        List<CourseRank> topCoursesByEnrollments) {

    public record RevenuePoint(String label, BigDecimal grossRevenue, BigDecimal platformFee) {
    }

    public record EnrollmentPoint(String label, long enrollmentCount) {
    }

    /** A course in a ranking; the figure that does not rank it is zero. */
    public record CourseRank(String courseId, String title, BigDecimal revenue, long enrollmentCount) {
    }
}
