package com.cinx.learning.catalog.api.internal;

import com.cinx.common.dto.ApiResponse;
import com.cinx.learning.catalog.api.dto.response.CourseResponse;
import com.cinx.learning.catalog.api.dto.response.CourseReviewSnapshotResponse;
import com.cinx.learning.catalog.api.mapper.CatalogApiMapper;
import com.cinx.learning.catalog.application.ICourseChangeService;
import com.cinx.learning.catalog.application.ICourseService;
import com.cinx.learning.catalog.application.ICurriculumService;
import io.swagger.v3.oas.annotations.Hidden;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** A submitted course as the admin review screens read it, for the assistant's background course check. */
@Hidden
@RestController
@RequestMapping("/internal")
@RequiredArgsConstructor
public class InternalCourseReviewController {
    private final ICourseService courseService;
    private final ICurriculumService curriculumService;
    private final ICourseChangeService courseChangeService;
    private final CatalogApiMapper catalogApiMapper;

    @GetMapping("/courses/{id}/review-snapshot")
    @PreAuthorize("hasAuthority('PERM_learning.internal.course-review.read') "
            + "and @cinxServiceClient.is(authentication, 'cinx-assistant-service')")
    public ApiResponse<CourseReviewSnapshotResponse> getReviewSnapshot(@PathVariable String id) {
        CourseResponse draft = catalogApiMapper.toResponse(courseService.getDraftForReview(id)).withoutInstructorEmail();
        return ApiResponse.success("Review snapshot fetched", new CourseReviewSnapshotResponse(
                id,
                draft.instructor() == null ? null : draft.instructor().id(),
                draft,
                catalogApiMapper.toResponse(curriculumService.getDraftCurriculumForReview(id)),
                catalogApiMapper.toResponse(courseChangeService.getDraftChangesForReview(id)),
                catalogApiMapper.toResponse(courseService.getReadinessForReview(id))));
    }
}
