package com.cinx.learning.enrollment.api.internal;

import com.cinx.common.dto.ApiResponse;
import com.cinx.learning.enrollment.application.IEnrolledVideoLessonService;
import com.cinx.learning.enrollment.application.query.EnrolledVideoLessonsView;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/internal")
@RequiredArgsConstructor
public class InternalEnrolledVideoLessonController {
    private final IEnrolledVideoLessonService service;

    @GetMapping("/enrollments/users/{userId}/video-lessons")
    @PreAuthorize("hasAuthority('PERM_learning.internal.enrollment.read') "
            + "and @cinxServiceClient.is(authentication, 'cinx-campus-service')")
    public ResponseEntity<ApiResponse<EnrolledVideoLessonsView>> videoLessons(@PathVariable String userId) {
        return ResponseEntity.ok(ApiResponse.success("Enrolled video lessons fetched", service.videoLessonsOf(userId)));
    }

    @GetMapping("/instructors/{instructorId}/video-lessons")
    @PreAuthorize("hasAuthority('PERM_learning.internal.enrollment.read') "
            + "and @cinxServiceClient.is(authentication, 'cinx-campus-service')")
    public ResponseEntity<ApiResponse<EnrolledVideoLessonsView>> taughtVideoLessons(@PathVariable String instructorId) {
        return ResponseEntity.ok(ApiResponse.success("Taught video lessons fetched", service.taughtVideoLessonsOf(instructorId)));
    }
}
