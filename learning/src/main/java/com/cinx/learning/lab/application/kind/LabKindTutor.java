package com.cinx.learning.lab.application.kind;

import com.cinx.learning.lab.application.query.LabTutorContextView;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;

/** Builds the tutor's context of a lab of one {@link LabKind} from the learner's own views of it. */
public interface LabKindTutor {
    LabKind kind();

    LabTutorContextView context(String userId, LabLesson lab, String title);
}
