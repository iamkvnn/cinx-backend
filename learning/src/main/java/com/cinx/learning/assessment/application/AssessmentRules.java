package com.cinx.learning.assessment.application;

/** The score scale every graded item uses, and the mark that passes it. */
public final class AssessmentRules {
    public static final double MAX_SCORE = 10.0;
    public static final double PASS_SCORE = 5.0;

    private AssessmentRules() {
    }

    public static boolean passes(double score) {
        return score >= PASS_SCORE;
    }
}
