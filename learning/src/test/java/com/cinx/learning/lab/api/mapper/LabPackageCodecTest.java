package com.cinx.learning.lab.api.mapper;

import com.cinx.learning.lab.api.dto.response.LabEnvironmentAuthoringResponse;
import com.cinx.learning.lab.api.dto.response.LabEnvironmentDraftResponse;
import com.cinx.learning.lab.api.dto.response.LabRecipeResponse;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabMachineProfile;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class LabPackageCodecTest {
    private final LabPackageCodec codec = new LabPackageCodec(Clock.fixed(Instant.parse("2026-11-16T09:00:00Z"), ZoneOffset.UTC));

    @Test
    void anExportedEnvironmentLabReadsBackAsTheSameDraftWithoutItsIdsOrHash() {
        var recipe = new LabRecipeResponse(List.of("curl"), List.of(new LabRecipeResponse.Service("nginx", true, false, true)), List.of(), "echo hi",
                new LabRecipeResponse.App("node server.js", "api", 3000));
        var draft = new LabEnvironmentDraftResponse(LabKind.ENVIRONMENT, "ubuntu-node", "Đề", "", LabMachineProfile.STANDARD, recipe,
                List.of(new LabEnvironmentDraftResponse.Step("step-uuid", "Cài nginx", "b", "check", "solve", List.of("h"))), 30, 60,
                List.of(new LabEnvironmentDraftResponse.PreviewPort(80, "Trang web")), "/home/learner/lab", new BigDecimal("8.00"), null,
                "draft-hash", false);
        String yaml = codec.export(new LabEnvironmentAuthoringResponse(draft, null, List.of(), null, false, null));

        assertThat(yaml).startsWith("format: cinx-lab-package").contains("exportedAt: 2026-11-16T09:00:00Z")
                .doesNotContain("step-uuid").doesNotContain("draft-hash").doesNotContain("draftHash");
        var back = codec.read(yaml);
        assertThat(back.kind()).isEqualTo(LabKind.ENVIRONMENT);
        var d = back.draft();
        assertThat(d.imageId()).isEqualTo("ubuntu-node");
        assertThat(d.tutorEnabled()).isFalse();
        assertThat(d.steps()).singleElement().satisfies(s -> {
            assertThat(s.id()).isNull();
            assertThat(s.title()).isEqualTo("Cài nginx");
        });
        assertThat(d.recipe().services()).singleElement().satisfies(s -> assertThat(s.boot()).isFalse());
        assertThat(d.recipe().app().port()).isEqualTo(3000);
        assertThat(d.previewPorts()).singleElement().satisfies(p -> assertThat(p.label()).isEqualTo("Trang web"));
    }
}
