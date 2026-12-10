package com.cinx.learning.lab.application;

import com.cinx.learning.lab.application.event.LabRunRequested;

/** Port: hands an attempt to the runner, in the caller's transaction (the outbox). */
public interface LabRuns {
    void request(LabRunRequested run);
}
