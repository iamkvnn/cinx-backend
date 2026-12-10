package com.cinx.learning.lab.application.command;

/** A learner's run or submission; {@code customInput} is for a RUN only, and grades nothing. */
public record StartLabAttemptCommand(String runtimeId, String source, String customInput) {
}
