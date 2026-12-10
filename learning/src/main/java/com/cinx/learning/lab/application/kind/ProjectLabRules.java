package com.cinx.learning.lab.application.kind;

import com.cinx.learning.lab.application.query.LabBundle;
import com.cinx.learning.lab.application.query.LabRunnerBundle;
import com.cinx.learning.lab.domain.LabFileRole;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabRunResult;
import com.cinx.learning.lab.domain.LabScore;

import java.math.BigDecimal;
import java.util.List;

/** PROJECT: a file tree with a test list that the first passing check writes into the bundle. */
final class ProjectLabRules implements LabKindRules {
    @Override
    public LabKind kind() {
        return LabKind.PROJECT;
    }

    @Override
    public LabBundle bundle(LabLesson lab) {
        return new LabBundle(null, null, lab.getStatement(), lab.getEstimatedMinutes(), lab.getPassScore(), lab.getMaxSubmissions(),
                lab.getTimeLimitMs(), lab.getMemoryLimitMb(), null, lab.getFloatTolerance(), null, null,
                List.of(), List.of(), lab.getHints().stream().map(h -> h.getBody()).toList(), LabKind.PROJECT, lab.getStackId(),
                lab.getFiles().stream().map(f -> new LabBundle.ProjectFile(f.getPath(), f.getRole(), f.getSolutionContent(),
                        f.getRole() == LabFileRole.EDITABLE ? f.getStarterContent() : null)).toList(), null);
    }

    @Override
    public LabRunnerBundle runnerBundle(LabRelease release, LabBundle bundle) {
        return new LabRunnerBundle(release.getId(), release.getLessonId(), release.getContentHash(), null, null, null, bundle.floatTolerance(),
                bundle.timeLimitMs(), bundle.memoryLimitMb(), null, List.of(), List.of(), LabKind.PROJECT, bundle.stackId(),
                bundle.files().stream().filter(f -> f.role().isFixed())
                        .map(f -> new LabRunnerBundle.ProjectFile(f.path(), f.role(), f.content())).toList(),
                bundle.files().stream().filter(f -> f.role() == LabFileRole.EDITABLE).map(LabBundle.ProjectFile::path).toList(),
                bundle.tests() == null ? null : bundle.tests().stream().map(LabBundle.ProjectTest::id).toList());
    }

    @Override
    public BigDecimal score(LabBundle bundle, LabRunResult result) {
        return LabScore.ofTests(bundle.tests() == null ? List.of() : bundle.tests().stream().map(LabBundle.ProjectTest::id).toList(), result);
    }
}
