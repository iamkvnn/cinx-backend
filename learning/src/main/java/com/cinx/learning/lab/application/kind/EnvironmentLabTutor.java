package com.cinx.learning.lab.application.kind;

import com.cinx.learning.lab.application.ILabEnvironmentAttemptService;
import com.cinx.learning.lab.application.query.LabEnvironmentAttemptView;
import com.cinx.learning.lab.application.query.LabEnvironmentLearnerView;
import com.cinx.learning.lab.application.query.LabTutorContextView;
import com.cinx.learning.lab.domain.LabAttemptStatus;
import com.cinx.learning.lab.domain.LabKind;
import com.cinx.learning.lab.domain.LabLesson;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static com.cinx.learning.lab.application.LabTutorContextService.LOG_CHARS;
import static com.cinx.learning.lab.application.LabTutorContextService.MAX_FAILURES;
import static com.cinx.learning.lab.application.LabTutorContextService.MESSAGE_CHARS;
import static com.cinx.learning.lab.application.LabTutorContextService.STATEMENT_CHARS;
import static com.cinx.learning.lab.application.LabTutorContextService.cut;

/** ENVIRONMENT: the task titles and the latest finished attempt's failing steps. */
@Component
@RequiredArgsConstructor
public class EnvironmentLabTutor implements LabKindTutor {
    private final ILabEnvironmentAttemptService attempts;

    @Override
    public LabKind kind() {
        return LabKind.ENVIRONMENT;
    }

    @Override
    public LabTutorContextView context(String userId, LabLesson lab, String title) {
        LabEnvironmentLearnerView view = attempts.view(userId, lab.getLessonId());
        Map<String, String> titles = view.steps().stream()
                .collect(Collectors.toMap(LabEnvironmentLearnerView.Step::id, LabEnvironmentLearnerView.Step::title, (a, b) -> a));
        LabTutorContextView.Attempt latest = attempts.attempts(userId, lab.getLessonId()).stream()
                .filter(a -> a.status() == LabAttemptStatus.DONE).findFirst()
                .map(a -> attempts.attempt(userId, a.id()))
                .map(a -> new LabTutorContextView.Attempt(a.id(), a.purpose(), a.score(), a.passed(), null,
                        failedSteps(a, titles), a.createdAt()))
                .orElse(null);
        return new LabTutorContextView(lab.getLessonId(), lab.getCourseId(), title, lab.getKind(), cut(view.statement(), STATEMENT_CHARS),
                view.steps().stream().map(LabEnvironmentLearnerView.Step::title).toList(), latest);
    }

    private static List<LabTutorContextView.Failure> failedSteps(LabEnvironmentAttemptView attempt, Map<String, String> titles) {
        List<LabTutorContextView.Failure> failures = new ArrayList<>();
        for (LabEnvironmentAttemptView.StepResult s : attempt.steps()) {
            if (!s.passed() && failures.size() < MAX_FAILURES) {
                failures.add(new LabTutorContextView.Failure(titles.getOrDefault(s.stepId(), s.stepId()), "FAILED", cut(s.message(), MESSAGE_CHARS)));
            }
        }
        return failures;
    }
}
