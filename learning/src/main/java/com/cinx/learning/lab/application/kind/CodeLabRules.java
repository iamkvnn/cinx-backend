package com.cinx.learning.lab.application.kind;

import com.cinx.learning.lab.application.query.LabBundle;
import com.cinx.learning.lab.application.query.LabRunnerBundle;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabRunResult;
import com.cinx.learning.lab.domain.LabScore;

import java.math.BigDecimal;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** CODE: test cases per language; also what a lab with no kind gets. */
final class CodeLabRules implements LabKindRules {
    @Override
    public LabKind kind() {
        return LabKind.CODE;
    }

    @Override
    public LabBundle bundle(LabLesson lab) {
        return new LabBundle(lab.getMode(), lab.getSignature(), lab.getStatement(), lab.getEstimatedMinutes(), lab.getPassScore(),
                lab.getMaxSubmissions(), lab.getTimeLimitMs(), lab.getMemoryLimitMb(), lab.getComparator(),
                lab.getFloatTolerance(), lab.getSqlSetup(), lab.getReferenceRuntimeId(),
                lab.getLanguages().stream().map(l -> new LabBundle.Language(l.getRuntimeId(), l.getStarterCode(), l.getSolutionCode())).toList(),
                lab.getTestCases().stream().map(c -> new LabBundle.TestCase(c.getId(), c.getName(), c.getInput(), c.getExpected(), c.isVisible(), c.getWeight())).toList(),
                lab.getHints().stream().map(h -> h.getBody()).toList(), LabKind.CODE, null, List.of(), null);
    }

    @Override
    public LabRunnerBundle runnerBundle(LabRelease release, LabBundle bundle) {
        return new LabRunnerBundle(release.getId(), release.getLessonId(), release.getContentHash(), bundle.mode(), bundle.signature(),
                bundle.comparator(), bundle.floatTolerance(), bundle.timeLimitMs(), bundle.memoryLimitMb(), bundle.sqlSetup(),
                bundle.languages().stream().map(l -> new LabRunnerBundle.Language(l.runtimeId(), l.starterCode(), null)).toList(),
                bundle.cases().stream().map(c -> new LabRunnerBundle.TestCase(c.id(), c.input(), c.expected(), c.visible(), c.weight())).toList());
    }

    @Override
    public BigDecimal score(LabBundle bundle, LabRunResult result) {
        Map<String, Integer> weights = bundle.cases().stream()
                .collect(Collectors.toMap(LabBundle.TestCase::id, LabBundle.TestCase::weight, (a, b) -> a, LinkedHashMap::new));
        return LabScore.of(weights, result);
    }
}
