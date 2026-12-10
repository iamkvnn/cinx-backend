package com.cinx.learning.community.api.internal;

import com.cinx.common.dto.ApiResponse;
import com.cinx.learning.community.api.dto.response.QuestionSnapshotResponse;
import com.cinx.learning.community.application.IQuestionSnapshotService;
import io.swagger.v3.oas.annotations.Hidden;
import lombok.RequiredArgsConstructor;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** A learner's question for the assistant's background Q&A draft, after question.created. */
@Hidden
@RestController
@RequestMapping("/internal/qna")
@RequiredArgsConstructor
public class InternalQuestionController {
    private final IQuestionSnapshotService questionSnapshotService;

    @GetMapping("/questions/{id}")
    @PreAuthorize("hasAuthority('PERM_learning.internal.qna.read') "
            + "and @cinxServiceClient.is(authentication, 'cinx-assistant-service')")
    public ApiResponse<QuestionSnapshotResponse> getQuestion(@PathVariable String id) {
        return ApiResponse.success("Question fetched", QuestionSnapshotResponse.from(questionSnapshotService.snapshot(id)));
    }
}
