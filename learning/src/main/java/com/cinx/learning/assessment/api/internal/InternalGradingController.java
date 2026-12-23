package com.cinx.learning.assessment.api.internal;

import com.cinx.common.dto.ApiResponse;
import com.cinx.learning.assessment.application.IAssignmentGradingService;
import com.cinx.learning.assessment.application.query.GradingSnapshot;
import io.swagger.v3.oas.annotations.Hidden;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** One submission for the assistant's background grading suggestion, after assignment.submission.created. */
@Hidden
@RestController
@RequestMapping("/internal/assessments")
@RequiredArgsConstructor
public class InternalGradingController {
    private final IAssignmentGradingService gradingService;

    @GetMapping("/submissions/{id}/grading-snapshot")
    @PreAuthorize("hasAuthority('PERM_learning.internal.grading.read') "
            + "and @cinxServiceClient.is(authentication, 'cinx-assistant-service')")
    public ApiResponse<GradingSnapshot> getGradingSnapshot(@PathVariable String id) {
        return ApiResponse.success("Grading snapshot fetched", gradingService.gradingSnapshot(id));
    }

    @GetMapping(value = "/submissions/{id}/attachments/{attachmentId}/content",
            produces = MediaType.APPLICATION_OCTET_STREAM_VALUE)
    @PreAuthorize("hasAuthority('PERM_learning.internal.grading.read') "
            + "and @cinxServiceClient.is(authentication, 'cinx-assistant-service')")
    public ResponseEntity<byte[]> getSubmissionPdf(@PathVariable String id, @PathVariable String attachmentId) {
        return ResponseEntity.ok().contentType(MediaType.APPLICATION_OCTET_STREAM)
                .body(gradingService.submissionPdf(id, attachmentId));
    }
}
