package com.cinx.learning.lab.api;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.dto.PaginatedApiResponse;
import com.cinx.common.mapper.PaginationWrapper;
import com.cinx.common.paging.PageResult;
import com.cinx.common.utils.AuthenticationUtil;
import com.cinx.learning.lab.api.dto.request.RejectLabReviewRequest;
import com.cinx.learning.lab.api.dto.response.LabReviewResponse;
import com.cinx.learning.lab.api.mapper.LabApiMapper;
import com.cinx.learning.lab.application.ILabReviewService;
import com.cinx.learning.lab.domain.LabReviewStatus;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The review queue of ROOT lab releases: an admin reads the scripts, then approves (publishes) or rejects with a reason. */
@RestController
@RequestMapping("/api/v1/admin/lab-reviews")
@RequiredArgsConstructor
public class AdminLabReviewController {
    private final ILabReviewService reviews;
    private final LabApiMapper mapper;

    @Operation(summary = "ROOT lab releases in one review status (PENDING_REVIEW unless given)", security = @SecurityRequirement(name = "bearer-jwt"))
    @GetMapping
    @PreAuthorize("hasAuthority('PERM_learning.course.review.any')")
    public ResponseEntity<PaginatedApiResponse<LabReviewResponse>> list(
            @RequestParam(defaultValue = "PENDING_REVIEW") LabReviewStatus status,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        PageResult<LabReviewResponse> result = reviews.list(status, page, size).map(mapper::toResponse);
        return ResponseEntity.ok(PaginationWrapper.wrap(result));
    }

    @Operation(summary = "A ROOT lab release with its scripts, recipe and tasks", security = @SecurityRequirement(name = "bearer-jwt"))
    @GetMapping("/{releaseId}")
    @PreAuthorize("hasAuthority('PERM_learning.course.review.any')")
    public ResponseEntity<ApiResponse<LabReviewResponse>> get(@PathVariable String releaseId) {
        return ResponseEntity.ok(ApiResponse.success("Success", mapper.toResponse(reviews.get(releaseId))));
    }

    @Operation(summary = "Approve a ROOT lab release: it publishes and the one learners had retires", security = @SecurityRequirement(name = "bearer-jwt"))
    @PostMapping("/{releaseId}/approve")
    @PreAuthorize("hasAuthority('PERM_learning.course.review.any') and hasAuthority('PERM_learning.course.publish.any') and @cinxMfaVerifier.requireSatisfied(authentication)")
    public ResponseEntity<ApiResponse<LabReviewResponse>> approve(@PathVariable String releaseId) {
        return ResponseEntity.ok(ApiResponse.success("Lab release approved successfully",
                mapper.toResponse(reviews.approve(AuthenticationUtil.extractUserId(), releaseId))));
    }

    @Operation(summary = "Reject a ROOT lab release with a reason", security = @SecurityRequirement(name = "bearer-jwt"))
    @PostMapping("/{releaseId}/reject")
    @PreAuthorize("hasAuthority('PERM_learning.course.review.any') and @cinxMfaVerifier.requireSatisfied(authentication)")
    public ResponseEntity<ApiResponse<LabReviewResponse>> reject(@PathVariable String releaseId, @Valid @RequestBody RejectLabReviewRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Lab release rejected successfully",
                mapper.toResponse(reviews.reject(AuthenticationUtil.extractUserId(), releaseId, request.reason()))));
    }
}
