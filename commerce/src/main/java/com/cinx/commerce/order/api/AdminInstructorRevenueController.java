package com.cinx.commerce.order.api;

import com.cinx.commerce.order.api.dto.InstructorRevenueResponse;
import com.cinx.commerce.order.api.mapper.InstructorRevenueMapper;
import com.cinx.commerce.order.application.IInstructorRevenueService;
import com.cinx.common.dto.ApiResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/**
 * One instructor's course revenue for the admin console: the same figures the instructor sees for themselves,
 * read by an admin who holds commerce.order.read.any.
 */
@RestController
@RequestMapping("/api/v1/orders/admin/instructors")
@RequiredArgsConstructor
@SecurityRequirement(name = "bearer-jwt")
public class AdminInstructorRevenueController {
    private final IInstructorRevenueService revenueService;
    private final InstructorRevenueMapper mapper;

    @Operation(summary = "Revenue of one instructor's courses for a period, after vouchers and the platform fee")
    @GetMapping("/{instructorId}/revenue")
    @PreAuthorize("hasAuthority('PERM_commerce.order.read.any')")
    ResponseEntity<ApiResponse<InstructorRevenueResponse>> revenue(
            @PathVariable String instructorId,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
            @RequestParam(required = false) String courseId) {
        return ResponseEntity.ok(ApiResponse.success("", mapper.toResponse(revenueService.revenue(instructorId, from, to, courseId))));
    }
}
