package com.cinx.learning.engagement.application;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class CampusActivityService implements ICampusActivityService {
    static final int QUIZ_BASE_XP = 10;
    static final int QUIZ_XP_PER_CORRECT = 5;
    static final int QUIZ_MAX_CORRECT = 10;
    static final int LECTURE_MIN_MINUTES = 5;
    static final int LECTURE_MAX_XP = 30;

    private final UserExperienceService experience;
    private final IStreakService streaks;

    @Override
    @Transactional
    public int credit(String userId, String activity, Integer correct, Integer minutes) {
        int xp = xpFor(activity, correct, minutes);
        if (xp <= 0) {
            return 0;
        }
        experience.award(userId, xp);
        streaks.updateStreakOnActivity(userId);
        return xp;
    }

    /** Learning owns the XP rules; the campus only reports what happened. */
    static int xpFor(String activity, Integer correct, Integer minutes) {
        if (activity == null) {
            return 0;
        }
        return switch (activity) {
            case "QUIZ_GAME" -> QUIZ_BASE_XP + QUIZ_XP_PER_CORRECT * Math.min(QUIZ_MAX_CORRECT, Math.max(0, correct == null ? 0 : correct));
            case "LECTURE" -> minutes == null || minutes < LECTURE_MIN_MINUTES ? 0 : Math.min(LECTURE_MAX_XP, minutes);
            default -> 0;
        };
    }
}
