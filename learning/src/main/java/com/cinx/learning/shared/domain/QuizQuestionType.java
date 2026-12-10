package com.cinx.learning.shared.domain;

/** How a quiz question is answered and marked; the rules that differ by type live here, not in each caller. */
public enum QuizQuestionType {
    SINGLE_CHOICE,
    MULTI_CHOICE,
    SHORT_TEXT,
    ORDERING,
    MATCHING,
    ESSAY;

    /** An instructor marks it by hand: it stores no options and the quiz never scores it. */
    public boolean isManuallyGraded() {
        return this == ESSAY;
    }

    /** The options are the accepted answers, scored by text match, and a learner is never shown them. */
    public boolean matchesAcceptedTexts() {
        return this == SHORT_TEXT;
    }

    /** The options' order is the answer key. */
    public boolean orderIsAnswerKey() {
        return this == ORDERING;
    }

    /** Each option's match text is the answer key. */
    public boolean matchTextIsAnswerKey() {
        return this == MATCHING;
    }
}
