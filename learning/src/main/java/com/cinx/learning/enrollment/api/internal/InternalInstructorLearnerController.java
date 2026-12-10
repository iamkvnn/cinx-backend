package com.cinx.learning.enrollment.api.internal;

import com.cinx.common.dto.ApiResponse;
import com.cinx.learning.enrollment.api.dto.response.CourseLearnerIdsResponse;
import com.cinx.learning.enrollment.api.dto.response.InstructorCoursesResponse;
import com.cinx.learning.enrollment.api.dto.response.InstructorLearnerAccessResponse;
import com.cinx.learning.enrollment.api.dto.response.InstructorLearnerCountResponse;
import com.cinx.learning.enrollment.api.dto.response.InstructorLearnerIdsResponse;
import com.cinx.learning.enrollment.application.IInstructorLearnerAccessService;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal")
@RequiredArgsConstructor
public class InternalInstructorLearnerController {
    private final IInstructorLearnerAccessService service;

    @GetMapping("/instructors/{instructorId}/learners/{userId}/access")
    @PreAuthorize("hasAuthority('PERM_learning.internal.enrollment.read') "
            + "and @cinxServiceClient.is(authentication, 'cinx-campus-service')")
    public ResponseEntity<ApiResponse<InstructorLearnerAccessResponse>> access(@PathVariable String instructorId, @PathVariable String userId) {
        return ResponseEntity.ok(ApiResponse.success("Instructor learner access fetched",
                new InstructorLearnerAccessResponse(service.holdsCourseOf(instructorId, userId))));
    }

    @GetMapping("/instructors/{instructorId}/learners/count")
    @PreAuthorize("hasAuthority('PERM_learning.internal.enrollment.read') "
            + "and @cinxServiceClient.is(authentication, 'cinx-campus-service')")
    public ResponseEntity<ApiResponse<InstructorLearnerCountResponse>> count(@PathVariable String instructorId) {
        return ResponseEntity.ok(ApiResponse.success("Instructor learner count fetched",
                new InstructorLearnerCountResponse(service.learnerCountOf(instructorId))));
    }

    @GetMapping("/instructors/{instructorId}/learners")
    @PreAuthorize("hasAuthority('PERM_learning.internal.enrollment.read') "
            + "and @cinxServiceClient.is(authentication, 'cinx-campus-service')")
    public ResponseEntity<ApiResponse<InstructorLearnerIdsResponse>> learners(@PathVariable String instructorId) {
        return ResponseEntity.ok(ApiResponse.success("Instructor learners fetched",
                new InstructorLearnerIdsResponse(service.learnerIdsOf(instructorId))));
    }

    @GetMapping("/instructors/{instructorId}/courses")
    @PreAuthorize("hasAuthority('PERM_learning.internal.course.read') "
            + "and @cinxServiceClient.is(authentication, 'cinx-campus-service')")
    public ResponseEntity<ApiResponse<InstructorCoursesResponse>> courses(@PathVariable String instructorId,
                                                                          @RequestParam String userId) {
        return ResponseEntity.ok(ApiResponse.success("Instructor courses fetched",
                new InstructorCoursesResponse(service.coursesOf(instructorId, userId).stream()
                        .map(c -> new InstructorCoursesResponse.Course(c.courseId(), c.title(), c.thumbnailUrl(), c.enrolled()))
                        .toList())));
    }

    @GetMapping("/courses/{courseId}/learners")
    @PreAuthorize("hasAuthority('PERM_learning.internal.enrollment.read') "
            + "and @cinxServiceClient.is(authentication, 'cinx-campus-service')")
    public ResponseEntity<ApiResponse<CourseLearnerIdsResponse>> courseLearners(@PathVariable String courseId) {
        return ResponseEntity.ok(ApiResponse.success("Course learners fetched",
                new CourseLearnerIdsResponse(service.learnerIdsOfCourse(courseId))));
    }
}
