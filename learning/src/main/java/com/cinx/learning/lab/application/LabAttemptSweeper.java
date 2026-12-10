package com.cinx.learning.lab.application;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Ends attempts the runner lost (a crash between consume and publish), so no learner waits forever or keeps a held run. */
@Component
@RequiredArgsConstructor
public class LabAttemptSweeper {
    private final ILabAttemptService attempts;

    @Scheduled(fixedDelayString = "${app.lab.sweep-delay-ms:60000}")
    public void sweep() {
        attempts.sweep();
    }
}
