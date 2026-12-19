package com.cinx.reporting.reporting.api;

import com.cinx.common.dto.ApiResponse;
import com.cinx.reporting.reporting.api.dto.AdminDashboardResponse;
import com.cinx.reporting.reporting.api.dto.FinanceOverviewResponse;
import com.cinx.reporting.reporting.application.AdminDashboardService;
import com.cinx.reporting.reporting.application.query.AdminDashboard;
import com.cinx.reporting.reporting.api.dto.ReportingOverviewResponse;
import com.cinx.reporting.reporting.api.mapper.ReportingOverviewMapper;
import com.cinx.reporting.reporting.application.ReportingQueryService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;

@RestController
@RequestMapping("/api/v1/reporting")
@RequiredArgsConstructor
public class ReportingController {
    private final ReportingQueryService reportingQueryService;
    private final AdminDashboardService dashboardService;
    private final ReportingOverviewMapper mapper;

    @GetMapping("/overview")
    @PreAuthorize("hasAuthority('PERM_reporting.dashboard.read')")
    public ApiResponse<ReportingOverviewResponse> overview() {
        return new ApiResponse<>(true, "Reporting overview fetched successfully",
                mapper.toDto(reportingQueryService.dashboardOverview()));
    }

    @GetMapping("/finance/overview")
    @PreAuthorize("hasAuthority('PERM_reporting.finance.read')")
    public ApiResponse<FinanceOverviewResponse> financeOverview() {
        return new ApiResponse<>(true, "Finance overview fetched successfully",
                mapper.toDto(reportingQueryService.financeOverview()));
    }

    /** The admin dashboard for a range of business days, 366 days at most; {@code groupBy} is DAY or MONTH. */
    @GetMapping("/admin/overview")
    @PreAuthorize("hasAuthority('PERM_reporting.finance.read')")
    public ApiResponse<AdminDashboardResponse> adminOverview(
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate startDate,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate endDate,
            @RequestParam(defaultValue = "DAY") String groupBy) {
        AdminDashboard d = dashboardService.dashboard(startDate, endDate, "MONTH".equalsIgnoreCase(groupBy));
        return new ApiResponse<>(true, "Admin dashboard fetched successfully", new AdminDashboardResponse(
                d.grossRevenue(), d.platformFee(), d.totalOrders(), d.paidOrders(), d.distinctBuyers(), d.enrollments(),
                d.revenueByTime().stream().map(p -> new AdminDashboardResponse.RevenuePoint(p.label(), p.grossRevenue(), p.platformFee())).toList(),
                d.enrollmentsByTime().stream().map(p -> new AdminDashboardResponse.EnrollmentPoint(p.label(), p.enrollmentCount())).toList(),
                d.topCoursesByRevenue().stream().map(c -> new AdminDashboardResponse.TopCourse(c.courseId(), c.title(), c.revenue(), c.enrollmentCount())).toList(),
                d.topCoursesByEnrollments().stream().map(c -> new AdminDashboardResponse.TopCourse(c.courseId(), c.title(), c.revenue(), c.enrollmentCount())).toList()));
    }
}
