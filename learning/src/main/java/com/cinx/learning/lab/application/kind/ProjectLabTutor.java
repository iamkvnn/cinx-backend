package com.cinx.learning.lab.application.kind;

import com.cinx.learning.lab.application.ILabProjectAttemptService;
import com.cinx.learning.lab.application.query.LabProjectLearnerView;
import com.cinx.learning.lab.application.query.LabTutorContextView;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import com.cinx.learning.lab.domain.LabTestStatus;

import static com.cinx.learning.lab.application.LabTutorContextService.LOG_CHARS;
import static com.cinx.learning.lab.application.LabTutorContextService.MAX_FAILURES;
import static com.cinx.learning.lab.application.LabTutorContextService.MESSAGE_CHARS;
import static com.cinx.learning.lab.application.LabTutorContextService.STATEMENT_CHARS;
import static com.cinx.learning.lab.application.LabTutorContextService.cut;

/** PROJECT: the visible tests and the latest finished attempt's failing tests. */
@Component
@RequiredArgsConstructor
public class ProjectLabTutor implements LabKindTutor {
    private final ILabProjectAttemptService attempts;

    @Override
    public LabKind kind() {
        return LabKind.PROJECT;
    }

    @Override
    public LabTutorContextView context(String userId, LabLesson lab, String title) {
        LabProjectLearnerView view = attempts.view(userId, lab.getLessonId());
        LabTutorContextView.Attempt latest = attempts.attempts(userId, lab.getLessonId()).stream()
                .filter(a -> a.status() == LabAttemptStatus.DONE).findFirst()
                .map(a -> attempts.attempt(userId, a.id()))
                .map(a -> new LabTutorContextView.Attempt(a.id(), a.purpose(), a.score(), a.passed(), cut(a.buildLog(), LOG_CHARS),
                        a.tests().stream().filter(t -> t.status() != LabTestStatus.PASSED && t.status() != LabTestStatus.SKIPPED)
                                .limit(MAX_FAILURES)
                                .map(t -> new LabTutorContextView.Failure(t.file() + " › " + t.name(), t.status().name(), cut(t.message(), MESSAGE_CHARS)))
                                .toList(),
                        a.createdAt()))
                .orElse(null);
        return new LabTutorContextView(lab.getLessonId(), lab.getCourseId(), title, lab.getKind(), cut(view.statement(), STATEMENT_CHARS),
                view.visibleTests().stream().map(t -> t.file() + " › " + t.name()).toList(), latest);
    }
}
