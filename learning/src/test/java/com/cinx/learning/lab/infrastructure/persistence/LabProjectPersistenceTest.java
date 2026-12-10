package com.cinx.learning.lab.infrastructure.persistence;

import com.cinx.learning.lab.application.query.LabBundle;
import com.cinx.learning.lab.domain.LabAttempt;
import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabCheck;
import com.cinx.learning.lab.domain.LabCheckStatus;
import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabProjectFile;
import com.cinx.learning.lab.domain.LabRunOutcome;
import com.cinx.learning.lab.domain.LabRunResult;
import com.cinx.learning.lab.domain.LabTestStatus;
import com.cinx.learning.lab.domain.LabWorkspace;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class LabProjectPersistenceTest {
    private final LabLessonPersistenceMapper lessons = Mappers.getMapper(LabLessonPersistenceMapper.class);
    private final LabAttemptPersistenceMapper attemptMapper = Mappers.getMapper(LabAttemptPersistenceMapper.class);
    private final LabWorkspacePersistenceMapper workspaceMapper = Mappers.getMapper(LabWorkspacePersistenceMapper.class);
    private final LabFilesConverter filesConverter = new LabFilesConverter();

    @Test
    void aProjectDraftKeepsItsStackAndFilesThroughTheEntity() {
        LabLesson lab = LabLesson.builder().lessonId("l1").kind(LabKind.PROJECT).stackId("node-api")
                .files(new ArrayList<>(List.of(
                        LabProjectFile.builder().id("f1").path("src/a.js").role(LabFileRole.EDITABLE).solutionContent("sol").starterContent("start")
                                .starterEdited(true).position(0).build(),
                        LabProjectFile.builder().id("f2").path("tests/h.test.js").role(LabFileRole.HIDDEN_TEST).solutionContent("hidden").position(1).build())))
                .build();

        LabLesson back = lessons.toDomain(lessons.toEntity(lab));

        assertThat(back.getKind()).isEqualTo(LabKind.PROJECT);
        assertThat(back.getStackId()).isEqualTo("node-api");
        assertThat(back.getFiles()).extracting(LabProjectFile::getPath).containsExactly("src/a.js", "tests/h.test.js");
        assertThat(back.getFiles().getFirst().getStarterContent()).isEqualTo("start");
        assertThat(back.getFiles().getFirst().isStarterEdited()).isTrue();
        assertThat(back.getFiles().get(1).getRole()).isEqualTo(LabFileRole.HIDDEN_TEST);
        assertThat(back.getFiles().get(1).getStarterContent()).isNull();
    }

    @Test
    void aCodeDraftKeepsNoStackAndNoFiles() {
        LabLesson back = lessons.toDomain(lessons.toEntity(LabLesson.builder().lessonId("l1").build()));

        assertThat(back.getStackId()).isNull();
        assertThat(back.getFiles()).isEmpty();
    }

    @Test
    void attemptAndWorkspaceFilesSurviveTheMappersAndTheJsonColumn() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("src/a.js", "line1\nline \"2\"");
        files.put("src/b.js", "tiếng Việt");

        LabAttempt attempt = attemptMapper.toDomain(attemptMapper.toEntity(LabAttempt.builder().lessonId("l1").purpose(LabAttemptPurpose.RUN).files(files).build()));
        LabWorkspace workspace = workspaceMapper.toDomain(workspaceMapper.toEntity(LabWorkspace.builder().userId("u").lessonId("l1").runtimeId("node-api")
                .source("").files(files).updatedAt(LocalDateTime.now()).build()));

        assertThat(attempt.getFiles()).isEqualTo(files);
        assertThat(workspace.getFiles()).isEqualTo(files);
        assertThat(filesConverter.convertToEntityAttribute(filesConverter.convertToDatabaseColumn(files))).isEqualTo(files).containsKeys("src/a.js", "src/b.js");
        assertThat(List.copyOf(filesConverter.convertToEntityAttribute(filesConverter.convertToDatabaseColumn(files)).keySet())).containsExactly("src/a.js", "src/b.js");
        assertThat(filesConverter.convertToDatabaseColumn(null)).isNull();
        assertThat(filesConverter.convertToEntityAttribute(null)).isNull();
    }

    @Test
    void aProjectRunResultSurvivesItsJsonColumn() {
        LabRunResultConverter converter = new LabRunResultConverter();
        LabRunResult result = new LabRunResult(LabRunOutcome.BUILD_ERROR, null, null, List.of(), Instant.parse("2026-11-15T08:00:00Z"),
                Instant.parse("2026-11-15T08:00:05Z"),
                List.of(new LabRunResult.Test("a::b", "a", "b", LabTestStatus.ERROR, 3, "boom")), "log");

        assertThat(converter.convertToEntityAttribute(converter.convertToDatabaseColumn(result))).isEqualTo(result);
    }

    @Test
    void aResultStoredBeforeProjectsStillReads() {
        LabRunResultConverter converter = new LabRunResultConverter();
        String old = "{\"outcome\":\"OK\",\"compileOutput\":null,\"customOutput\":null,\"cases\":[],\"startedAt\":\"2026-11-15T08:00:00Z\",\"finishedAt\":\"2026-11-15T08:00:01Z\"}";

        LabRunResult result = converter.convertToEntityAttribute(old);

        assertThat(result.tests()).isEmpty();
        assertThat(result.buildLog()).isNull();
    }

    @Test
    void aProjectCheckSurvivesItsJsonColumnAndAnOldCheckStillReads() {
        LabCheckConverter converter = new LabCheckConverter();
        LabCheck.ProjectRun solution = new LabCheck.ProjectRun(LabRunOutcome.OK, "ok", 900,
                List.of(new LabCheck.ProjectRunTest("a::b", "a", "b", true, LabTestStatus.PASSED, null)));
        LabCheck check = new LabCheck(LabCheckStatus.RUNNING, List.of(), List.of(), LocalDateTime.of(2026, 11, 15, 8, 0), null,
                new LabCheck.Project(solution, null));

        LabCheck back = converter.convertToEntityAttribute(converter.convertToDatabaseColumn(check));

        assertThat(back).isEqualTo(check);
        assertThat(back.project().solution().tests()).singleElement().satisfies(t -> assertThat(t.hidden()).isTrue());

        String old = "{\"status\":\"PASSED\",\"issues\":[],\"languages\":[],\"startedAt\":\"2026-11-15T08:00:00\",\"finishedAt\":\"2026-11-15T08:01:00\"}";
        assertThat(converter.convertToEntityAttribute(old).project()).isNull();
    }

    @Test
    void aBundleStoredBeforeProjectsReadsAsCodeAndAProjectBundleKeepsItsFiles() throws Exception {
        ObjectMapper json = new ObjectMapper();
        String old = "{\"mode\":\"FUNCTION\",\"signature\":null,\"statement\":\"s\",\"estimatedMinutes\":20,\"passScore\":5.00,\"maxSubmissions\":null,"
                + "\"solutionAfterFails\":null,\"timeLimitMs\":2000,\"memoryLimitMb\":256,\"comparator\":\"VALUE\",\"floatTolerance\":1.0E-6,"
                + "\"sqlSetup\":null,\"referenceRuntimeId\":null,\"languages\":[],\"cases\":[],\"hints\":[]}";
        LabBundle code = json.readValue(old, LabBundle.class);
        assertThat(code.kind()).isEqualTo(LabKind.CODE);
        assertThat(code.files()).isEmpty();
        assertThat(code.tests()).isNull();

        LabLesson lab = LabLesson.builder().lessonId("l1").kind(LabKind.PROJECT).stackId("node-api")
                .files(new ArrayList<>(List.of(LabProjectFile.builder().id("f1").path("a.js").role(LabFileRole.EDITABLE).solutionContent("sol")
                        .starterContent("start").build()))).build();
        LabBundle project = json.readValue(json.writeValueAsString(LabBundle.of(lab)), LabBundle.class);
        assertThat(project.kind()).isEqualTo(LabKind.PROJECT);
        assertThat(project.stackId()).isEqualTo("node-api");
        assertThat(project.files()).singleElement().satisfies(f -> {
            assertThat(f.content()).isEqualTo("sol");
            assertThat(f.starter()).isEqualTo("start");
        });
    }
}
