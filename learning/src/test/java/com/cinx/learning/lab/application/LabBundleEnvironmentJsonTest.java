package com.cinx.learning.lab.application;

import com.cinx.learning.lab.application.query.LabBundle;
import com.cinx.learning.lab.domain.LabPreviewPort;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Releases stored before phase E carry one {@code previewPort}; they must keep their preview after the upgrade */
class LabBundleEnvironmentJsonTest {
    private final ObjectMapper json = new ObjectMapper().findAndRegisterModules();

    @Test
    void anOldReleasesSinglePortReadsAsOneLabelledPort() throws Exception {
        LabBundle.Environment env = json.readValue("""
                {"imageId":"ubuntu-node","setupScript":"","sessionMinutes":60,"previewPort":3000,"workDir":"/home/learner/lab"}""",
                LabBundle.Environment.class);

        assertThat(env.previewPorts()).containsExactly(new LabPreviewPort(3000, LabPreviewPort.DEFAULT_LABEL));
        assertThat(env.firstPort()).isEqualTo(3000);
    }

    @Test
    void anOldReleaseWithoutAPortHasNone() throws Exception {
        LabBundle.Environment env = json.readValue("""
                {"imageId":"ubuntu-base","sessionMinutes":60,"previewPort":null}""", LabBundle.Environment.class);

        assertThat(env.previewPorts()).isEmpty();
        assertThat(env.firstPort()).isNull();
    }

    @Test
    void aNewBundleWritesThePortListOnlyAndReadsItBack() throws Exception {
        LabBundle.Environment env = new LabBundle.Environment("ubuntu-node", "", 60,
                List.of(new LabPreviewPort(80, "Trang web"), new LabPreviewPort(3000, "API")), "/home/learner/lab");

        String written = json.writeValueAsString(env);

        assertThat(json.readTree(written).has("previewPort")).isFalse();
        assertThat(json.readTree(written).has("firstPort")).isFalse();
        assertThat(json.readValue(written, LabBundle.Environment.class).previewPorts()).isEqualTo(env.previewPorts());
    }
}
