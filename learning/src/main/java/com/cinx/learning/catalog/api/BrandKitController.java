package com.cinx.learning.catalog.api;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.utils.AuthenticationUtil;
import com.cinx.learning.catalog.api.dto.request.CreateBrandKitUploadRequest;
import com.cinx.learning.catalog.api.dto.request.ImportBrandTemplateRequest;
import com.cinx.learning.catalog.api.dto.request.SaveBrandKitRequest;
import com.cinx.learning.catalog.api.dto.request.SaveTemplateMappingRequest;
import com.cinx.learning.catalog.api.dto.response.BrandKitResponse;
import com.cinx.learning.catalog.api.dto.response.BrandKitUploadResponse;
import com.cinx.learning.catalog.api.dto.response.BrandTemplateResponse;
import com.cinx.learning.catalog.api.mapper.BrandKitApiMapper;
import com.cinx.learning.catalog.application.IBrandKitService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The caller's own brand kit (UC-AIS-01, 02). There is no user id in the path: the subject is always the JWT user. */
@RestController
@RequestMapping("/api/v1/learning/instructor/brand-kit")
@RequiredArgsConstructor
public class BrandKitController {
    private static final String CURRICULUM_EDITOR =
            "hasAuthority('PERM_learning.curriculum.update.own') or hasAuthority('PERM_learning.course.update.any')";

    private final IBrandKitService brandKitService;
    private final BrandKitApiMapper mapper;

    @GetMapping
    @PreAuthorize(CURRICULUM_EDITOR)
    public ResponseEntity<ApiResponse<BrandKitResponse>> get() {
        return ResponseEntity.ok(ApiResponse.success("Success", mapper.toResponse(brandKitService.get(AuthenticationUtil.extractUserId()))));
    }

    @PutMapping
    @PreAuthorize(CURRICULUM_EDITOR)
    public ResponseEntity<ApiResponse<BrandKitResponse>> save(@Valid @RequestBody SaveBrandKitRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Success",
                mapper.toResponse(brandKitService.save(AuthenticationUtil.extractUserId(), mapper.toCommand(request)))));
    }

    @PostMapping("/uploads")
    @PreAuthorize(CURRICULUM_EDITOR)
    public ResponseEntity<ApiResponse<BrandKitUploadResponse>> createUpload(@Valid @RequestBody CreateBrandKitUploadRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Success",
                mapper.toResponse(brandKitService.createUpload(AuthenticationUtil.extractUserId(), mapper.toCommand(request)))));
    }

    @PostMapping("/templates")
    @PreAuthorize(CURRICULUM_EDITOR)
    public ResponseEntity<ApiResponse<BrandTemplateResponse>> importTemplate(@Valid @RequestBody ImportBrandTemplateRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Success",
                mapper.toResponse(brandKitService.importTemplate(AuthenticationUtil.extractUserId(), mapper.toCommand(request)))));
    }

    @PutMapping("/templates/{templateId}/mapping")
    @PreAuthorize(CURRICULUM_EDITOR)
    public ResponseEntity<ApiResponse<BrandTemplateResponse>> saveMapping(@PathVariable String templateId,
                                                                          @Valid @RequestBody SaveTemplateMappingRequest request) {
        return ResponseEntity.ok(ApiResponse.success("Success",
                mapper.toResponse(brandKitService.saveMapping(AuthenticationUtil.extractUserId(), templateId, mapper.toCommand(request)))));
    }

    @DeleteMapping("/templates/{templateId}")
    @PreAuthorize(CURRICULUM_EDITOR)
    public ResponseEntity<Void> deleteTemplate(@PathVariable String templateId) {
        brandKitService.deleteTemplate(AuthenticationUtil.extractUserId(), templateId);
        return ResponseEntity.noContent().build();
    }
}
