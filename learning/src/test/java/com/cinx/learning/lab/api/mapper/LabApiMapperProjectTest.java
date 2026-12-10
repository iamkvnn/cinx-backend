package com.cinx.learning.lab.api.mapper;

import com.cinx.learning.lab.api.dto.request.SaveLabDraftRequest;
import com.cinx.learning.lab.api.dto.response.LabBundleResponse;
import com.cinx.learning.lab.api.dto.response.LabProjectAttemptResponse;
import com.cinx.learning.lab.api.dto.response.LabProjectAuthoringResponse;
import com.cinx.learning.lab.api.dto.response.LabProjectViewResponse;
import com.cinx.learning.lab.application.command.SaveLabProjectCommand;
import com.cinx.learning.lab.application.query.LabProjectAttemptView;
import com.cinx.learning.lab.application.query.LabProjectAuthoringView;
import com.cinx.learning.lab.application.query.LabProjectDraftView;
import com.cinx.learning.lab.application.query.LabProjectLearnerView;
import com.cinx.learning.lab.application.query.LabProjectValidationView;
import com.cinx.learning.lab.application.query.LabRunnerBundle;
import com.cinx.learning.lab.domain.LabAttemptPurpose;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabCheck;
import com.cinx.learning.lab.domain.LabCheckStatus;
import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabRunOutcome;
import com.cinx.learning.lab.domain.LabTestStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class LabApiMapperProjectTest {
    private final LabApiMapper mapper = Mappers.getMapper(LabApiMapper.class);
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    @Test
    void theLearnersViewKeepsTheFieldNamesTheWebBuildsTo() throws Exception {
        LabProjectLearnerView view = new LabProjectLearnerView("l1", "r1", LabKind.PROJECT, "Đề", new LabProjectLearnerView.Stack("node-api", "Node", "Vitest", "none", List.of("express 5.1")),
                30, new BigDecimal("5.00"), 120, 1024, List.of(new LabProjectLearnerView.File("src/a.js", LabFileRole.EDITABLE, "start")),
                List.of(new LabProjectLearnerView.TestRef("t::a", "t", "a")), 2, List.of("hint"), null, 1, null, false, Map.of("src/a.js", "mine"),
                null, new LabProjectLearnerView.OwnFiles(20, 1024), true);

        LabProjectViewResponse response = mapper.toResponse(view);
        JsonNode node = json.valueToTree(response);

        assertThat(node.fieldNames()).toIterable().containsExactlyInAnyOrder("lessonId", "releaseId", "kind", "statement", "stack", "estimatedMinutes",
                "passScore", "timeLimitSec", "memoryLimitMb", "files", "visibleTests", "hiddenTestCount", "hints", "maxSubmissions", "submissionsUsed",
                "bestScore", "passed", "workspace", "runsLeftThisMonth", "ownFiles", "tutorEnabled");
        assertThat(node.get("kind").asText()).isEqualTo("PROJECT");
        assertThat(node.at("/files/0/role").asText()).isEqualTo("EDITABLE");
        assertThat(node.at("/stack/libraries/0").asText()).isEqualTo("express 5.1");
        assertThat(node.at("/ownFiles/maxTotalKb").asInt()).isEqualTo(1024);
        assertThat(node.at("/visibleTests/0/id").asText()).isEqualTo("t::a");
        assertThat(node.at("/workspace/src~1a.js").asText()).isEqualTo("mine");
    }

    @Test
    void anAttemptKeepsItsTestsAndCounts() throws Exception {
        LabProjectAttemptResponse response = mapper.toResponse(new LabProjectAttemptView("a1", "l1", LabAttemptPurpose.SUBMIT, LabAttemptStatus.DONE,
                LabRunOutcome.OK, null, List.of(new LabProjectAttemptView.Test("t::a", "t", "a", LabTestStatus.PASSED, 4, null)), 1, 3,
                new BigDecimal("3.33"), false, 900L, null, null));
        JsonNode node = json.valueToTree(response);

        assertThat(node.get("passedTests").asInt()).isEqualTo(1);
        assertThat(node.get("totalTests").asInt()).isEqualTo(3);
        assertThat(node.at("/tests/0/status").asText()).isEqualTo("PASSED");
        assertThat(node.get("buildLog").isNull()).isTrue();
        assertThat(node.get("durationMs").asLong()).isEqualTo(900);
    }

    @Test
    void theAuthoringBodyCarriesDraftValidationAndReleases() throws Exception {
        LabProjectDraftView draft = new LabProjectDraftView(LabKind.PROJECT, "node-api", "s", 30, new BigDecimal("5.00"), null, 120, 1024, List.of(),
                List.of(new LabProjectDraftView.File("src/a.js", LabFileRole.EDITABLE, "sol", "start", false)), "hash", true);
        LabProjectValidationView validation = new LabProjectValidationView("r1", "hash", LabCheckStatus.FAILED,
                List.of(new LabProjectValidationView.Test("t::a", "t", "a", true, LabTestStatus.PASSED, null, null)), LabRunOutcome.OK, null, "log",
                List.of(new LabProjectValidationView.Issue(LabCheck.IssueCode.STARTER_PASSES, null, null, null)), 1200L, null, null);

        LabProjectAuthoringResponse response = mapper.toResponse(new LabProjectAuthoringView(draft, validation, List.of()));
        JsonNode node = json.valueToTree(response);

        assertThat(node.at("/draft/kind").asText()).isEqualTo("PROJECT");
        assertThat(node.at("/draft/draftHash").asText()).isEqualTo("hash");
        assertThat(node.at("/draft/files/0/starterEdited").asBoolean()).isFalse();
        assertThat(node.at("/validation/tests/0/hidden").asBoolean()).isTrue();
        assertThat(node.at("/validation/issues/0/code").asText()).isEqualTo("STARTER_PASSES");
        assertThat(node.at("/validation/solutionOutcome").asText()).isEqualTo("OK");
        assertThat(node.at("/validation/buildLog").asText()).isEqualTo("log");
    }

    @Test
    void aProjectSaveRequestMapsToTheCommand() {
        SaveLabProjectCommand command = mapper.toProjectCommand(new SaveLabDraftRequest(null, null, "s", 30, new BigDecimal("6"), null, 512, null, 4,
                null, null, null, List.of("h"), LabKind.PROJECT, "node-api", 90,
                List.of(new SaveLabDraftRequest.File("src/a.js", LabFileRole.EDITABLE, "sol", "start", true))));

        assertThat(command.stackId()).isEqualTo("node-api");
        assertThat(command.timeLimitSec()).isEqualTo(90);
        assertThat(command.memoryLimitMb()).isEqualTo(512);
        assertThat(command.maxSubmissions()).isEqualTo(4);
        assertThat(command.files()).singleElement().satisfies(f -> {
            assertThat(f.starter()).isEqualTo("start");
            assertThat(f.starterEdited()).isTrue();
            assertThat(f.role()).isEqualTo(LabFileRole.EDITABLE);
        });
    }

    @Test
    void theRunnersBundleOmitsCodeOnlyFieldsForAProjectAndKeepsTestIdsNull() throws Exception {
        LabBundleResponse response = mapper.toResponse(new LabRunnerBundle("r1", "l1", "hash", null, null, null, 1e-6, 120000, 1024, null, List.of(), List.of(),
                LabKind.PROJECT, "node-api", List.of(new LabRunnerBundle.ProjectFile("tests/a.test.js", LabFileRole.HIDDEN_TEST, "src")), List.of("src/a.js"), null));
        JsonNode node = json.valueToTree(response);

        assertThat(node.has("mode")).isFalse();
        assertThat(node.has("comparator")).isFalse();
        assertThat(node.has("signature")).isFalse();
        assertThat(node.get("kind").asText()).isEqualTo("PROJECT");
        assertThat(node.get("stackId").asText()).isEqualTo("node-api");
        assertThat(node.at("/files/0/role").asText()).isEqualTo("HIDDEN_TEST");
        assertThat(node.get("editablePaths").get(0).asText()).isEqualTo("src/a.js");
        assertThat(node.has("testIds")).isTrue();
        assertThat(node.get("testIds").isNull()).isTrue();
    }

    @Test
    void aCodeDraftAlsoCarriesItsKindSoTheWebCanPickTheEditor() throws Exception {
        var lab = com.cinx.learning.lab.domain.LabLesson.builder().lessonId("l1").build();
        var view = Mappers.getMapper(com.cinx.learning.lab.application.mapper.LabDraftViewMapper.class).toView(lab);

        JsonNode node = json.valueToTree(mapper.toResponse(view));

        assertThat(node.get("kind").asText()).isEqualTo("CODE");
    }
}
