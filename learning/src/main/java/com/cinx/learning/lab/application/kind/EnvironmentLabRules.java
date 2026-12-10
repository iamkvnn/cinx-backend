package com.cinx.learning.lab.application.kind;

import com.cinx.learning.lab.application.LabRecipeHash;
import com.cinx.learning.lab.application.query.LabBundle;
import com.cinx.learning.lab.application.query.LabRunnerBundle;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabPreviewPort;
import com.cinx.learning.lab.domain.LabRecipe;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabRunResult;
import com.cinx.learning.lab.domain.LabScore;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

/** ENVIRONMENT: a machine recipe and a list of steps, each with a check and a solve script. */
final class EnvironmentLabRules implements LabKindRules {
    @Override
    public LabKind kind() {
        return LabKind.ENVIRONMENT;
    }

    @Override
    public LabBundle bundle(LabLesson lab) {
        return new LabBundle(null, null, lab.getStatement(), lab.getEstimatedMinutes(), lab.getPassScore(), lab.getMaxSubmissions(),
                lab.getTimeLimitMs(), lab.getMemoryLimitMb(), null, lab.getFloatTolerance(), null, null,
                List.of(), List.of(), List.of(), LabKind.ENVIRONMENT, null, List.of(), null,
                new LabBundle.Environment(lab.getEnvironmentId(), lab.getMachineProfile(), lab.getRecipe(),
                        LabRecipeHash.of(lab.getEnvironmentId(), lab.getRecipe()), lab.getSetupScript() == null ? "" : lab.getSetupScript(),
                        lab.getSessionMinutes() == null ? 60 : lab.getSessionMinutes(), lab.getPreviewPorts(), lab.getWorkDir()),
                lab.getSteps().stream().map(s -> new LabBundle.Step(s.getId(), s.getTitle(), s.getBody(), s.getCheckScript(), s.getSolveScript(),
                        s.getHints())).toList());
    }

    @Override
    public void hashContent(LabLesson lab, Map<String, Object> content) {
        content.put("environmentId", lab.getEnvironmentId());
        content.put("setupScript", lab.getSetupScript());
        content.put("machineProfile", lab.getMachineProfile());
        content.put("recipe", LabRecipeHash.canonical(lab.getRecipe() == null ? LabRecipe.EMPTY : lab.getRecipe()));
        content.put("sessionMinutes", lab.getSessionMinutes());
        content.put("previewPorts", lab.getPreviewPorts().stream().map(p -> p.port() + ":" + p.label()).toList());
        content.put("workDir", lab.getWorkDir());
        content.put("steps", lab.getSteps().stream().map(st -> new Object[]{
                st.getId(), st.getPosition(), st.getTitle(), st.getBody(), st.getCheckScript(), st.getSolveScript(), st.getHints()}).toList());
    }

    @Override
    public LabRunnerBundle runnerBundle(LabRelease release, LabBundle bundle) {
        LabBundle.Environment env = bundle.environment();
        return new LabRunnerBundle(release.getId(), release.getLessonId(), release.getContentHash(), null, null, null, bundle.floatTolerance(),
                bundle.timeLimitMs(), bundle.memoryLimitMb(), null, List.of(), List.of(), LabKind.ENVIRONMENT, null, List.of(), List.of(), null,
                new LabRunnerBundle.Environment(env.imageId(), env.profile(), env.recipe(), env.recipeHash(), env.setupScript(), env.workDir(),
                        env.firstPort(), env.previewPorts().stream().map(LabPreviewPort::port).toList()),
                bundle.steps().stream().map(s -> new LabRunnerBundle.Step(s.id(), s.checkScript(), s.solveScript())).toList());
    }

    @Override
    public BigDecimal score(LabBundle bundle, LabRunResult result) {
        return LabScore.ofSteps(bundle.steps().stream().map(LabBundle.Step::id).toList(), result);
    }
}
