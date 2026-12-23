package com.cinx.learning.catalog.application.command;

import com.cinx.learning.catalog.domain.AiBuildKind;

/** Export an AI lesson draft; {@code voice} is for a VIDEO and falls back to the draft's own. */
public record StartAiLessonBuildCommand(AiBuildKind kind, String draftId, String voice, String chatTurnId,
                                        boolean attachWhenReady) {
    public StartAiLessonBuildCommand(AiBuildKind kind, String draftId, String voice) {
        this(kind, draftId, voice, null, false);
    }
}
