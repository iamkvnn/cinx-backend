package com.cinx.learning.catalog.api;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.utils.AuthenticationUtil;
import com.cinx.learning.catalog.api.dto.request.CreateInstructorVoiceUploadRequest;
import com.cinx.learning.catalog.api.dto.request.SaveInstructorVoiceRequest;
import com.cinx.learning.catalog.api.dto.response.InstructorVoiceResponse;
import com.cinx.learning.catalog.api.dto.response.InstructorVoiceUploadResponse;
import com.cinx.learning.catalog.api.mapper.InstructorVoiceApiMapper;
import com.cinx.learning.catalog.application.IInstructorVoiceService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The caller's own recorded voice (UC-AIC-07). There is no id in the path: the subject is always the JWT user. */
@RestController
@RequestMapping("/api/v1/learning/instructor/voice")
@RequiredArgsConstructor
public class InstructorVoiceController {
    private static final String CURRICULUM_EDITOR =
            "hasAuthority('PERM_learning.curriculum.update.own') or hasAuthority('PERM_learning.course.update.any')";

    private final IInstructorVoiceService voiceService;
    private final InstructorVoiceApiMapper mapper;

    @GetMapping
    @PreAuthorize(CURRICULUM_EDITOR)
    public ResponseEntity<ApiResponse<InstructorVoiceResponse>> get() {
        return ResponseEntity.ok(ApiResponse.success("Success", mapper.toResponse(voiceService.get(AuthenticationUtil.extractUserId()))));
    }

    @PostMapping("/upload-url")
    @PreAuthorize(CURRICULUM_EDITOR)
    public ResponseEntity<ApiResponse<InstructorVoiceUploadResponse>> uploadUrl(@Valid @RequestBody CreateInstructorVoiceUploadRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Success",
                mapper.toResponse(voiceService.createUploadUrl(AuthenticationUtil.extractUserId(), request.contentType()))));
    }

    @PutMapping
    @PreAuthorize(CURRICULUM_EDITOR)
    public ResponseEntity<ApiResponse<InstructorVoiceResponse>> save(@Valid @RequestBody SaveInstructorVoiceRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Success",
                mapper.toResponse(voiceService.save(AuthenticationUtil.extractUserId(), mapper.toCommand(request)))));
    }

    @DeleteMapping
    @PreAuthorize(CURRICULUM_EDITOR)
    public ResponseEntity<Void> delete() {
        voiceService.delete(AuthenticationUtil.extractUserId());
        return ResponseEntity.noContent().build();
    }
}
