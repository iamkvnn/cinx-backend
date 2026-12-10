package com.cinx.learning.lab.application;

import com.cinx.learning.lab.application.query.LabTutorContextView;

/** The lab context the CozX lab tutor reads, as the learner (BR-LAB-32) */
public interface ILabTutorContextService {
    /** 403 LAB_TUTOR_DISABLED when the instructor turned CozX off for this lab */
    LabTutorContextView context(String userId, String lessonId);
}
