package com.cinx.learning.lab.application;

import com.cinx.common.exception.ErrorCode;
import com.cinx.common.exception.ForbiddenException;
import com.cinx.learning.catalog.application.CatalogLookup;
import com.cinx.learning.catalog.application.query.LessonInfo;
import com.cinx.learning.lab.application.kind.LabKindTutors;
import com.cinx.learning.lab.application.query.LabTutorContextView;
import com.cinx.learning.lab.domain.LabLesson;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Builds the tutor's context from the learner's own views (the lab page and its attempts), which already leave out hidden tests,
 * scripts and solutions; nothing here reads a bundle. Long text is cut so one turn stays small.
 */
@Service
@RequiredArgsConstructor
public class LabTutorContextService implements ILabTutorContextService {
    public static final int STATEMENT_CHARS = 8000;
    public static final int MESSAGE_CHARS = 1000;
    public static final int LOG_CHARS = 2000;
    public static final int MAX_FAILURES = 10;

    private final LabAttemptService base;
    private final LabKindTutors tutors;
    private final CatalogLookup catalog;

    @Override
    @Transactional(readOnly = true)
    public LabTutorContextView context(String userId, String lessonId) {
        LabLesson lab = base.access(userId, lessonId);
        if (!lab.isTutorEnabled()) {
            throw new ForbiddenException(ErrorCode.LAB_TUTOR_DISABLED, "CozX is turned off for this lab");
        }
        String title = catalog.readableLessonsByStableId(lab.getCourseId(), lessonId).stream().findFirst().map(LessonInfo::getTitle).orElse(null);
        return tutors.of(lab.getKind()).context(userId, lab, title);
    }

    public static String cut(String text, int max) {
        if (text == null) {
            return null;
        }
        return text.length() <= max ? text : text.substring(0, max) + "…";
    }
}
