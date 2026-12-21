package com.cinx.learning.lab.application;

import com.cinx.common.exception.BadRequestException;
import com.cinx.learning.lab.api.LabTemplates;
import com.cinx.learning.lab.api.dto.request.SaveLabDraftRequest;
import com.cinx.learning.lab.api.mapper.LabApiMapper;
import com.cinx.learning.lab.api.mapper.LabPackageCodec;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabMachineProfile;
import com.cinx.learning.lab.domain.LabRecipe;
import org.junit.jupiter.api.Test;
import org.mapstruct.factory.Mappers;

import java.time.Clock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;

/** Every template cinx ships is read by the package codec and passes the draft validators of its kind (BR-LAB-38) */
class LabTemplatesTest {
    private final LabPackageCodec codec = new LabPackageCodec(Clock.systemUTC());
    private final LabTemplates templates = new LabTemplates(codec);
    private final LabApiMapper mapper = Mappers.getMapper(LabApiMapper.class);
    private final LabStackCatalog stacks = new LabStackCatalog();
    private final LabEnvironmentCatalog environments = new LabEnvironmentCatalog();

    @Test
    void seedPackagesUseSupportedStacksAndPassDraftValidation() throws java.io.IOException {
        Path directory = Path.of("../scripts/seed-prod/labs");
        if (!Files.isDirectory(directory)) {
            directory = Path.of("scripts/seed-prod/labs");
        }
        try (var paths = Files.list(directory)) {
            var packages = paths.filter(p -> p.toString().endsWith(".lab.yaml")).toList();
            assertThat(packages).isNotEmpty();
            for (Path path : packages) {
                var parsed = codec.read(Files.readString(path));
                assertThatCode(() -> validate(parsed.kind(), parsed.draft())).as(path.toString()).doesNotThrowAnyException();
            }
        }
    }

    @Test
    void sevenTemplatesTwoCodeTwoProjectThreeEnvironment() {
        Map<LabKind, Long> byKind = templates.all().stream().collect(Collectors.groupingBy(LabTemplates.Template::kind, Collectors.counting()));
        assertThat(byKind).containsEntry(LabKind.CODE, 2L).containsEntry(LabKind.PROJECT, 2L).containsEntry(LabKind.ENVIRONMENT, 3L);
        assertThat(templates.all()).allSatisfy(t -> {
            assertThat(t.title()).isNotBlank();
            assertThat(t.summary()).isNotBlank();
            assertThat(t.stack()).isNotBlank();
            assertThat(t.minutes()).isPositive();
            assertThat(t.count()).isPositive();
        });
    }

    @Test
    void everyTemplatePassesTheValidatorsOfItsKind() {
        for (LabTemplates.Template t : templates.all()) {
            SaveLabDraftRequest draft = codec.read(t.yaml()).draft();
            assertThatCode(() -> validate(t.kind(), draft)).as(t.id()).doesNotThrowAnyException();
        }
    }

    @Test
    void theEnvironmentTemplatesAreStandardMachinesAndTheAppOnesRunTheirProgramAsTheLearner() {
        for (LabTemplates.Template t : templates.all()) {
            if (t.kind() != LabKind.ENVIRONMENT) {
                continue;
            }
            SaveLabDraftRequest draft = codec.read(t.yaml()).draft();
            assertThat(draft.profile()).as(t.id()).isEqualTo(LabMachineProfile.STANDARD);
            assertThat(draft.setupScript()).as(t.id()).isNullOrEmpty();
        }
        assertThat(codec.read(templates.find("env-node-broken-app").orElseThrow().yaml()).draft().recipe().app().command()).isEqualTo("node server.js");
    }

    private void validate(LabKind kind, SaveLabDraftRequest draft) {
        switch (kind) {
            case ENVIRONMENT -> {
                var command = mapper.toEnvironmentCommand(draft);
                LabRecipe recipe = command.recipe() == null ? LabRecipe.EMPTY : command.recipe();
                new LabEnvironmentValidator(environments).validate(command, command.profile(), command.imageId(), recipe);
            }
            case PROJECT -> {
                var command = mapper.toProjectCommand(draft);
                new LabProjectValidator(stacks).validate(stacks.find(command.stackId()).orElseThrow(), command.stackId(), command);
            }
            default -> new LabDraftValidator(new LabRuntimeCatalog()).validate(mapper.toCommand(draft));
        }
    }

    @Test
    void aPackageThatIsNotOneIsRefusedWithItsFields() {
        assertThatCode(() -> codec.read("format: other\nversion: 2\nkind: SOMETHING\n")).isInstanceOf(BadRequestException.class);
        assertThatCode(() -> codec.read("not: [yaml")).isInstanceOf(BadRequestException.class);
        assertThatCode(() -> codec.read("")).isInstanceOf(BadRequestException.class);
    }
}
