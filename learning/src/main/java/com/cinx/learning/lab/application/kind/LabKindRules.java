package com.cinx.learning.lab.application.kind;

import com.cinx.learning.lab.application.query.LabBundle;
import com.cinx.learning.lab.application.query.LabRunnerBundle;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import com.cinx.learning.lab.domain.LabRelease;
import com.cinx.learning.lab.domain.LabRunResult;

import java.math.BigDecimal;
import java.util.Map;

/**
 * What the lab application does differently for one {@link LabKind}, apart from the services that need state: the release
 * bundle, the content hash, the runner's bundle and the score of a submission. A new kind is one more implementation, listed
 * in {@link LabKinds}; the rules hold no state.
 */
public interface LabKindRules {
    LabKind kind();

    /** The bundle a release freezes from the lab's draft. */
    LabBundle bundle(LabLesson lab);

    /** Adds what only this kind puts into the draft's content hash, after the fields every kind hashes. */
    default void hashContent(LabLesson lab, Map<String, Object> content) {
    }

    /** What the runner is given of a release. */
    LabRunnerBundle runnerBundle(LabRelease release, LabBundle bundle);

    /** The score of a finished submission against its release's bundle. */
    BigDecimal score(LabBundle bundle, LabRunResult result);
}
