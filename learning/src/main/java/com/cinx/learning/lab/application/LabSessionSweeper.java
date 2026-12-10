package com.cinx.learning.lab.application;

import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Every few seconds: starts queued learners when a slot is free and ends sessions the runner lost or that were left behind. */
@Component
@RequiredArgsConstructor
public class LabSessionSweeper {
    private final ILabSessionService sessions;

    @Scheduled(fixedDelayString = "${app.lab.session-tick-ms:10000}")
    public void tick() {
        sessions.tick();
    }
}
