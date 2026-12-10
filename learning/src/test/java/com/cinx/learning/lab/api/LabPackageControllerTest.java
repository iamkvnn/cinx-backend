package com.cinx.learning.lab.api;

import com.cinx.common.exception.BadRequestException;
import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.NotFoundException;
import com.cinx.learning.lab.api.dto.request.CreateLabRequest;
import com.cinx.learning.lab.api.dto.request.SaveLabDraftRequest;
import com.cinx.learning.lab.api.dto.response.LabAuthoringPayload;
import com.cinx.learning.lab.api.kind.LabKindApi;
import com.cinx.learning.lab.api.kind.LabKindApis;
import com.cinx.learning.lab.api.mapper.LabPackageCodec;
import com.cinx.learning.lab.application.ILabAuthoringService;
import com.cinx.learning.lab.application.ILabProjectAuthoringService;
import com.cinx.learning.lab.domain.LabKind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class LabPackageControllerTest {
    @Mock
    private ILabAuthoringService authoring;
    @Mock
    private ILabProjectAuthoringService projects;
    @Mock
    private LabKindApis kinds;
    @Mock
    private LabPackageCodec codec;
    @Mock
    private LabTemplates templates;
    @Mock
    private LabKindApi api;

    @InjectMocks
    private LabPackageController controller;

    @BeforeEach
    void signIn() {
        Jwt jwt = Jwt.withTokenValue("token").header("alg", "none").subject("teacher").build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
        when(kinds.of(any())).thenReturn(api);
    }

    @AfterEach
    void signOut() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void theGalleryListsTemplatesWithoutTheirYaml() {
        when(templates.all()).thenReturn(List.of(new LabTemplates.Template("t1", LabKind.CODE, "Sum", "s", "java", 3, 10, "yaml")));

        var listed = controller.templates().getBody().data();

        assertThat(listed).containsExactly(new LabPackageController.TemplateResponse("t1", LabKind.CODE, "Sum", "s", "java", 3, 10));
    }

    @Test
    void exportDownloadsTheDraftOfALessonWithNoKindAsCode() {
        LabAuthoringPayload payload = mock(LabAuthoringPayload.class);
        when(api.draft("teacher", "c", "l")).thenReturn(payload);
        when(codec.export(payload)).thenReturn("format: x");

        var response = controller.export("c", "l");

        verify(kinds).of(LabKind.CODE);
        assertThat(new String(response.getBody(), StandardCharsets.UTF_8)).isEqualTo("format: x");
        assertThat(response.getHeaders().getFirst(HttpHeaders.CONTENT_DISPOSITION)).contains("l.lab.yaml");
    }

    @Test
    void aPackageOfAnotherKindIsRefused() {
        when(projects.kindOf("teacher", "c", "l")).thenReturn(LabKind.PROJECT);
        SaveLabDraftRequest draft = mock(SaveLabDraftRequest.class);
        when(codec.read("y")).thenReturn(new LabPackageCodec.Parsed(LabKind.CODE, null, draft));

        assertThatThrownBy(() -> controller.importPackage("c", "l", false, "y"))
                .isInstanceOf(BadRequestException.class).extracting("errorCode").isEqualTo(ErrorCode.LAB_PACKAGE_KIND);
        verify(api, never()).save(any(), any(), any(), any(), anyBoolean(), any());
    }

    @Test
    void aDryRunOnlyDescribesThePackage() {
        SaveLabDraftRequest draft = mock(SaveLabDraftRequest.class);
        when(draft.imageId()).thenReturn("img");
        when(draft.previewPorts()).thenReturn(List.of(new SaveLabDraftRequest.PreviewPort(80, null)));
        when(codec.read("y")).thenReturn(new LabPackageCodec.Parsed(LabKind.CODE, null, draft));
        when(api.itemCount(draft)).thenReturn(4);

        var data = (LabPackageController.ImportPreview) controller.importPackage("c", "l", true, "y").getBody().data();

        assertThat(data.items()).isEqualTo(4);
        assertThat(data.imageId()).isEqualTo("img");
        assertThat(data.ports()).containsExactly(80);
        assertThat(data.services()).isEmpty();
        verify(api, never()).save(any(), any(), any(), any(), anyBoolean(), any());
    }

    @Test
    void importSavesTheDraftAndItsTutorSettingWithoutStartingACheck() {
        SaveLabDraftRequest draft = mock(SaveLabDraftRequest.class);
        when(draft.kind()).thenReturn(LabKind.CODE);
        when(draft.tutorEnabled()).thenReturn(false);
        when(codec.read("y")).thenReturn(new LabPackageCodec.Parsed(LabKind.CODE, null, draft));
        LabAuthoringPayload saved = mock(LabAuthoringPayload.class);
        when(api.save("teacher", "c", "l", draft, false, null)).thenReturn(saved);

        var body = controller.importPackage("c", "l", false, "y").getBody();

        assertThat(body.data()).isSameAs(saved);
        verify(authoring).setTutorEnabled("teacher", "c", "l", false);
    }

    @Test
    void aTemplateCreatesTheLabThenSavesItsDraft() {
        SaveLabDraftRequest draft = mock(SaveLabDraftRequest.class);
        when(draft.kind()).thenReturn(LabKind.CODE);
        when(draft.stackId()).thenReturn("java");
        when(draft.tutorEnabled()).thenReturn(null);
        when(templates.find("t1")).thenReturn(Optional.of(
                new LabTemplates.Template("t1", LabKind.CODE, "Sum", "s", "java", 3, 10, "yaml")));
        when(codec.read("yaml")).thenReturn(new LabPackageCodec.Parsed(LabKind.CODE, null, draft));

        var response = controller.fromTemplate("c", "l", "t1");

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
        ArgumentCaptor<CreateLabRequest> created = ArgumentCaptor.forClass(CreateLabRequest.class);
        verify(api).create(org.mockito.ArgumentMatchers.eq("teacher"), org.mockito.ArgumentMatchers.eq("c"),
                org.mockito.ArgumentMatchers.eq("l"), created.capture());
        assertThat(created.getValue().stackId()).isEqualTo("java");
        verify(api).save("teacher", "c", "l", draft, false, null);
        verify(authoring, never()).setTutorEnabled(any(), any(), any(), anyBoolean());
        assertThatThrownBy(() -> controller.fromTemplate("c", "l", "gone")).isInstanceOf(NotFoundException.class);
    }
}
