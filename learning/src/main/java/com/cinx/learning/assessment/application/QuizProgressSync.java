package com.cinx.learning.assessment.application;

import com.cinx.learning.engagement.application.IDailyGoalService;
import com.cinx.learning.shared.domain.DailyGoalType;
import com.cinx.learning.progress.application.ILearningProgressService;
import com.cinx.learning.progress.application.command.UpdateLearningItemCommand;
import com.cinx.learning.progress.application.LearningItemProgressUpdateResult;

/**
 * What follows a quiz's effective score, wherever it was computed (a submit, an essay grade, a regrade after the quiz
 * changed, a new scoring mode): the lesson's progress takes the score, and the first pass counts toward the daily goal.
 */
public final class QuizProgressSync {
    private QuizProgressSync() {
    }

    public static LearningItemProgressUpdateResult record(ILearningProgressService progress, IDailyGoalService goals,
                                                          String userId, String quizLessonId, double effectiveScore) {
        LearningItemProgressUpdateResult result = progress.updateLearningItemProgress(userId, quizLessonId,
                new UpdateLearningItemCommand(true, AssessmentRules.passes(effectiveScore), effectiveScore));
        if (result.passedTransition()) {
            goals.recordProgress(userId, DailyGoalType.QUIZZES_PASSED, 1);
        }
        return result;
    }
}
