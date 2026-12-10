package com.cinx.learning.lab.application.kind;

import com.cinx.learning.lab.application.ILabAttemptService;
import com.cinx.learning.lab.application.query.LabAttemptView;
import com.cinx.learning.lab.application.query.LabLearnerView;
import com.cinx.learning.lab.application.query.LabTutorContextView;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabCaseStatus;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import static com.cinx.learning.lab.application.LabTutorContextService.LOG_CHARS;
import static com.cinx.learning.lab.application.LabTutorContextService.MAX_FAILURES;
import static com.cinx.learning.lab.application.LabTutorContextService.MESSAGE_CHARS;
import static com.cinx.learning.lab.application.LabTutorContextService.STATEMENT_CHARS;
import static com.cinx.learning.lab.application.LabTutorContextService.cut;

/** CODE: the visible cases and the latest finished attempt's failing cases. */
@Component
@RequiredArgsConstructor
public class CodeLabTutor implements LabKindTutor {
    private final ILabAttemptService attempts;

    @Override
    public LabKind kind() {
        return LabKind.CODE;
    }

    @Override
    public LabTutorContextView context(String userId, LabLesson lab, String title) {
        LabLearnerView view = attempts.view(userId, lab.getLessonId());
        LabTutorContextView.Attempt latest = attempts.attempts(userId, lab.getLessonId()).stream()
                .filter(a -> a.status() == LabAttemptStatus.DONE).findFirst()
                .map(a -> attempts.attempt(userId, a.id()))
                .map(a -> new LabTutorContextView.Attempt(a.id(), a.purpose(), a.score(), a.passed(), cut(a.compileOutput(), LOG_CHARS),
                        a.cases().stream().filter(c -> c.status() != LabCaseStatus.PASSED).limit(MAX_FAILURES)
                                .map(c -> new LabTutorContextView.Failure(c.name(), c.status().name(), caseMessage(c))).toList(),
                        a.createdAt()))
                .orElse(null);
        return new LabTutorContextView(lab.getLessonId(), lab.getCourseId(), title, lab.getKind(), cut(view.statement(), STATEMENT_CHARS),
                view.visibleCases().stream().map(LabLearnerView.VisibleCase::name).toList(), latest);
    }

    /** A visible case's failure as the learner's page shows it: what was expected, what came out, and stderr */
    private static String caseMessage(LabAttemptView.CaseResult c) {
        StringBuilder text = new StringBuilder();
        if (c.expected() != null) {
            text.append("expected: ").append(cut(c.expected(), MESSAGE_CHARS / 3)).append('\n');
        }
        if (c.stdout() != null) {
            text.append("actual: ").append(cut(c.stdout(), MESSAGE_CHARS / 3)).append('\n');
        }
        if (c.stderr() != null && !c.stderr().isBlank()) {
            text.append("stderr: ").append(cut(c.stderr(), MESSAGE_CHARS / 3));
        }
        return text.toString().strip();
    }
}
