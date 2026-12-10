package com.cinx.learning.lab.application;

import com.cinx.learning.lab.domain.LabRecipe;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** A recipe stored before phase E has no boot, learnerRestarts or app; it must read as it behaved and keep its hash */
class LabRecipeJsonTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void anOldServiceReadsAsStartedAtBootAndRestartable() throws Exception {
        LabRecipe old = json.readValue("""
                {"packages":["curl"],"services":[{"id":"nginx","learnerEditable":false}],"files":[],"learnerScript":""}""", LabRecipe.class);

        assertThat(old.services()).containsExactly(new LabRecipe.Service("nginx", false, true, true));
        assertThat(old.app()).isNull();
        assertThat(LabRecipeHash.canonical(old)).doesNotContain("boot").doesNotContain("learnerRestarts").doesNotContain("app");
    }

    @Test
    void theFlagsAndTheAppSurviveARoundTripAndChangeTheHash() throws Exception {
        LabRecipe recipe = new LabRecipe(List.of(), List.of(new LabRecipe.Service("nginx", true, false, false)), List.of(), "",
                new LabRecipe.App("node server.js", "app/", 3000));

        LabRecipe back = json.readValue(json.writeValueAsString(recipe), LabRecipe.class);

        assertThat(back).isEqualTo(new LabRecipe(List.of(), List.of(new LabRecipe.Service("nginx", true, false, false)), List.of(), "",
                new LabRecipe.App("node server.js", "app", 3000)));
        assertThat(LabRecipeHash.of("ubuntu-node", back)).isNotEqualTo(LabRecipeHash.of("ubuntu-node",
                new LabRecipe(List.of(), List.of(new LabRecipe.Service("nginx", true)), List.of(), "")));
    }
}
