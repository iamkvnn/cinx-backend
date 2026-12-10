package com.cinx.learning.lab.api.mapper;

import com.cinx.learning.lab.api.dto.request.LabRecipeRequest;
import com.cinx.learning.lab.api.dto.request.SaveLabDraftRequest;
import com.cinx.learning.lab.application.command.SaveLabEnvironmentCommand;
import com.cinx.learning.lab.application.query.LabEnvironmentAuthoringView;
import com.cinx.learning.lab.application.query.LabEnvironmentCatalogView;
import com.cinx.learning.lab.application.query.LabEnvironmentDraftView;
import com.cinx.learning.lab.application.query.LabEnvironmentLearnerView;
import com.cinx.learning.lab.application.query.LabReleaseView;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabPreviewPort;
import com.cinx.learning.lab.domain.LabMachineProfile;
import com.cinx.learning.lab.domain.LabRecipe;
import com.cinx.learning.lab.domain.LabReleaseStatus;
import com.cinx.learning.lab.domain.LabReviewStatus;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LabApiMapperEnvironmentProfileTest {
    private final LabApiMapper mapper = Mappers.getMapper(LabApiMapper.class);
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    private static SaveLabDraftRequest request(LabMachineProfile profile, LabRecipeRequest recipe) {
        return new SaveLabDraftRequest(null, null, "s", 20, null, null, null, null, null, null, null, null, null, LabKind.ENVIRONMENT, null, null,
                null, "ubuntu-base", "", 60, List.of(new SaveLabDraftRequest.PreviewPort(80, "Trang web")), "/home/learner/lab", List.of(), profile, recipe,
                null);
    }

    @Test
    void aSaveRequestCarriesTheProfileAndTheRecipeIntoTheCommandWithLearnerEditableDefaultingToTrue() {
        var recipe = new LabRecipeRequest(List.of("curl"), List.of(new LabRecipeRequest.Service("nginx", null), new LabRecipeRequest.Service("redis", false)),
                List.of(new LabRecipeRequest.File("a.txt", "hi", true)), "echo");

        SaveLabEnvironmentCommand command = mapper.toEnvironmentCommand(request(LabMachineProfile.STANDARD, recipe));

        assertThat(command.profile()).isEqualTo(LabMachineProfile.STANDARD);
        assertThat(command.recipe().packages()).containsExactly("curl");
        assertThat(command.recipe().services()).containsExactly(new LabRecipe.Service("nginx", true), new LabRecipe.Service("redis", false));
        assertThat(command.recipe().files()).containsExactly(new LabRecipe.File("a.txt", "hi", true));
        assertThat(command.recipe().learnerScript()).isEqualTo("echo");
    }

    @Test
    void aRequestWithoutAProfileOrARecipeLeavesBothNullSoTheStoredOnesStay() {
        SaveLabEnvironmentCommand command = mapper.toEnvironmentCommand(request(null, null));

        assertThat(command.profile()).isNull();
        assertThat(command.recipe()).isNull();
        assertThat(command.setupScript()).isEmpty();
    }

    @Test
    void theAuthoringResponseKeepsTheNamesTheWebBuildsTo() throws Exception {
        var recipe = new LabRecipe(List.of("curl"), List.of(new LabRecipe.Service("nginx", true)), List.of(), "echo");
        var draft = new LabEnvironmentDraftView(LabKind.ENVIRONMENT, "ubuntu-base", "s", "", LabMachineProfile.STANDARD, recipe, List.of(), 20, 60,
                List.of(new LabPreviewPort(80, "Trang web")), "/home/learner/lab", new BigDecimal("5.00"), null, "hash", true);
        var release = new LabReleaseView("r1", 2, "h", LabReleaseStatus.REJECTED, LocalDateTime.now(), null, 0, LabReviewStatus.REJECTED, "Unsafe");

        JsonNode node = json.valueToTree(mapper.toResponse(new LabEnvironmentAuthoringView(draft, null, List.of(release), null, true, 90L)));

        assertThat(node.get("rootAllowed").asBoolean()).isTrue();
        assertThat(node.get("testMachineMinutesLeft").asLong()).isEqualTo(90);
        assertThat(node.at("/draft/profile").asText()).isEqualTo("STANDARD");
        assertThat(node.at("/draft/recipe/services/0/learnerEditable").asBoolean()).isTrue();
        assertThat(node.at("/draft/recipe/learnerScript").asText()).isEqualTo("echo");
        assertThat(node.at("/releases/0/reviewStatus").asText()).isEqualTo("REJECTED");
        assertThat(node.at("/releases/0/reviewReason").asText()).isEqualTo("Unsafe");
        JsonNode unlimited = json.valueToTree(mapper.toResponse(new LabEnvironmentAuthoringView(draft, null, List.of(), null, false, null)));
        assertThat(unlimited.get("testMachineMinutesLeft").isNull()).isTrue();
    }

    @Test
    void theCatalogResponseHasImagesAndTheRecipeAllowLists() throws Exception {
        var view = new LabEnvironmentCatalogView(List.of(), new LabEnvironmentCatalogView.Recipe(List.of("curl"),
                List.of(new LabEnvironmentCatalogView.Service("postgresql", "PostgreSQL 16", "Cơ sở dữ liệu quan hệ", List.of("ubuntu-postgres"), List.of("/etc/x"), List.of(5432), "true"),
                        new LabEnvironmentCatalogView.Service("nginx", "nginx", "Máy chủ web", null, List.of(), List.of(80), "nginx -t")),
                new LabEnvironmentCatalogView.Limits(30, 50, 262144, 32768, 500),
                List.of(new LabEnvironmentCatalogView.Package("curl", "network", "Gửi yêu cầu HTTP", List.of("ubuntu-base")))));

        JsonNode node = json.valueToTree(mapper.toResponse(view));

        assertThat(node.fieldNames()).toIterable().containsExactlyInAnyOrder("images", "recipe");
        assertThat(node.at("/recipe/packages/0").asText()).isEqualTo("curl");
        assertThat(node.at("/recipe/services/0/images/0").asText()).isEqualTo("ubuntu-postgres");
        assertThat(node.at("/recipe/services/1/images").isNull()).isTrue();
        assertThat(node.at("/recipe/services/0/ports/0").asInt()).isEqualTo(5432);
        assertThat(node.at("/recipe/limits/maxFileBytes").asInt()).isEqualTo(262144);
        assertThat(node.at("/recipe/limits").fieldNames()).toIterable().containsExactlyInAnyOrder("maxPackages", "maxFiles", "maxFileBytes", "maxLearnerScriptBytes", "maxAppCommandChars");
        assertThat(node.at("/recipe/packageInfo/0/category").asText()).isEqualTo("network");
        assertThat(node.at("/recipe/packageInfo/0/preinstalled/0").asText()).isEqualTo("ubuntu-base");
        assertThat(node.at("/recipe/services/1/description").asText()).isEqualTo("Máy chủ web");
    }

    @Test
    void theLearnerViewAddsServicesAndSudoAndNothingOfTheRecipe() throws Exception {
        var view = new LabEnvironmentLearnerView("l1", "r1", LabKind.ENVIRONMENT, "s", null, List.of(), 20, 60, 15, List.of(new LabPreviewPort(80, "Trang web")), "/home/learner/lab",
                new BigDecimal("5.00"), null, 0, null, false, 100L, null, List.of(new LabEnvironmentLearnerView.Service("nginx", "nginx")), false, true);

        JsonNode node = json.valueToTree(mapper.toResponse(view));

        assertThat(node.get("sudo").asBoolean()).isFalse();
        assertThat(node.at("/services/0/id").asText()).isEqualTo("nginx");
        assertThat(node.at("/services/0/label").asText()).isEqualTo("nginx");
        assertThat(node.at("/services/0").fieldNames()).toIterable().containsExactlyInAnyOrder("id", "label");
        assertThat(node.has("recipe")).isFalse();
        assertThat(node.has("setupScript")).isFalse();
    }
}
