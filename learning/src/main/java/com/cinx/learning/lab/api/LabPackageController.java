package com.cinx.learning.lab.api;

import com.cinx.common.dto.ApiResponse;
import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.common.utils.AuthenticationUtil;
import com.cinx.learning.lab.api.dto.request.CreateLabRequest;
import com.cinx.learning.lab.api.dto.request.SaveLabDraftRequest;
import com.cinx.learning.lab.api.dto.response.LabAuthoringPayload;
import com.cinx.learning.lab.api.kind.LabKindApis;
import com.cinx.learning.lab.api.mapper.LabPackageCodec;
import com.cinx.learning.lab.application.ILabAuthoringService;
import com.cinx.learning.lab.application.ILabProjectAuthoringService;
import com.cinx.learning.lab.domain.LabKind;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * A lab as one YAML package (BR-LAB-37) and the templates cinx ships (BR-LAB-38). An import or a template is read into the
 * draft save's own request and saved through the same services, so it meets the same validators and plan checks, replaces
 * the draft, and never releases anything.
 */
@RestController
@RequestMapping("/api/v1/courses")
@RequiredArgsConstructor
public class LabPackageController {
    private static final String CAN_EDIT = "hasAuthority('PERM_learning.curriculum.update.own') or hasAuthority('PERM_learning.course.update.any')";

    private final ILabAuthoringService authoring;
    private final ILabProjectAuthoringService projects;
    private final LabKindApis kinds;
    private final LabPackageCodec codec;
    private final LabTemplates templates;

    /** A template as the gallery lists it */
    public record TemplateResponse(String id, LabKind kind, String title, String summary, String stack, int count, int minutes) {
    }

    /** What an import would put in the draft, read before it does */
    public record ImportPreview(LabKind kind, String imageId, String profile, String stackId, int items, List<String> services,
                                List<Integer> ports, Integer sessionMinutes) {
    }

    @Operation(summary = "The lab templates cinx ships, for the gallery under the kind choice")
    @GetMapping("/lab-templates")
    public ResponseEntity<ApiResponse<List<TemplateResponse>>> templates() {
        return ResponseEntity.ok(ApiResponse.success("Success", templates.all().stream()
                .map(t -> new TemplateResponse(t.id(), t.kind(), t.title(), t.summary(), t.stack(), t.count(), t.minutes())).toList()));
    }

    @Operation(summary = "The lab draft as a YAML package (<lesson>.lab.yaml)", security = @SecurityRequirement(name = "bearer-jwt"))
    @GetMapping(value = "/{courseId}/lessons/{lessonId}/lab/export", produces = "application/yaml")
    @PreAuthorize(CAN_EDIT)
    public ResponseEntity<byte[]> export(@PathVariable String courseId, @PathVariable String lessonId) {
        String userId = AuthenticationUtil.extractUserId();
        String yaml = codec.export(current(userId, courseId, lessonId));
        return ResponseEntity.ok()
                .contentType(MediaType.parseMediaType("application/yaml; charset=utf-8"))
                .header(HttpHeaders.CONTENT_DISPOSITION, ContentDisposition.attachment().filename(lessonId + ".lab.yaml").build().toString())
                .body(yaml.getBytes(StandardCharsets.UTF_8));
    }

    @Operation(summary = "Replace the lab draft with a YAML package; dryRun=true only reads it and says what it holds. A package of another kind than the lab is 400 LAB_PACKAGE_KIND",
            security = @SecurityRequirement(name = "bearer-jwt"))
    @PostMapping(value = "/{courseId}/lessons/{lessonId}/lab/import", consumes = {"application/yaml", "application/x-yaml", MediaType.TEXT_PLAIN_VALUE})
    @PreAuthorize(CAN_EDIT)
    public ResponseEntity<ApiResponse<Object>> importPackage(@PathVariable String courseId, @PathVariable String lessonId,
                                                             @RequestParam(defaultValue = "false") boolean dryRun, @RequestBody String body) {
        String userId = AuthenticationUtil.extractUserId();
        LabKind current = kindOrCode(userId, courseId, lessonId);
        LabPackageCodec.Parsed parsed = codec.read(body);
        if (parsed.kind() != current) {
            throw new BadRequestException(ErrorCode.LAB_PACKAGE_KIND, "The package is a " + parsed.kind() + " lab and this lesson's lab is " + current);
        }
        if (dryRun) {
            return ResponseEntity.ok(ApiResponse.success("Success", preview(parsed)));
        }
        return ResponseEntity.ok(ApiResponse.success("Imported", save(userId, courseId, lessonId, parsed.draft())));
    }

    @Operation(summary = "Start this lesson's lab from a template: the lab is created with the template's kind and its draft filled; 409 when the lesson has a lab",
            security = @SecurityRequirement(name = "bearer-jwt"))
    @PostMapping("/{courseId}/lessons/{lessonId}/lab/from-template/{templateId}")
    @PreAuthorize(CAN_EDIT)
    public ResponseEntity<ApiResponse<LabAuthoringPayload>> fromTemplate(@PathVariable String courseId, @PathVariable String lessonId,
                                                                         @PathVariable String templateId) {
        String userId = AuthenticationUtil.extractUserId();
        LabTemplates.Template template = templates.find(templateId).orElseThrow(() -> new NotFoundException("No lab template " + templateId));
        SaveLabDraftRequest draft = codec.read(template.yaml()).draft();
        kinds.of(template.kind()).create(userId, courseId, lessonId,
                new CreateLabRequest(draft.mode(), template.kind(), draft.stackId(), draft.imageId()));
        return ResponseEntity.status(HttpStatus.CREATED).body(ApiResponse.success("Created", save(userId, courseId, lessonId, draft)));
    }

    /** The same save as the editor's, without starting a check: the instructor runs Kiểm tra before releasing */
    private LabAuthoringPayload save(String userId, String courseId, String lessonId, SaveLabDraftRequest draft) {
        if (draft.tutorEnabled() != null) {
            authoring.setTutorEnabled(userId, courseId, lessonId, draft.tutorEnabled());
        }
        return kinds.of(draft.kind()).save(userId, courseId, lessonId, draft, false, null);
    }

    private LabAuthoringPayload current(String userId, String courseId, String lessonId) {
        return kinds.of(kindOrCode(userId, courseId, lessonId)).draft(userId, courseId, lessonId);
    }

    private ImportPreview preview(LabPackageCodec.Parsed parsed) {
        SaveLabDraftRequest d = parsed.draft();
        int items = kinds.of(parsed.kind()).itemCount(d);
        List<String> services = d.recipe() == null || d.recipe().services() == null ? List.of()
                : d.recipe().services().stream().map(s -> s.id()).toList();
        List<Integer> ports = d.previewPorts() == null ? List.of() : d.previewPorts().stream().map(SaveLabDraftRequest.PreviewPort::port).toList();
        return new ImportPreview(parsed.kind(), d.imageId(), d.profile() == null ? null : d.profile().name(), d.stackId(), items, services, ports,
                d.sessionMinutes());
    }

    private LabKind kindOrCode(String userId, String courseId, String lessonId) {
        LabKind kind = projects.kindOf(userId, courseId, lessonId);
        return kind == null ? LabKind.CODE : kind;
    }
}
