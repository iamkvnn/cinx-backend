package com.cinx.learning.lab.application;

import com.cinx.learning.lab.application.event.LabSessionRequested;

/** Port: tells the runner to start or stop a machine, in the caller's transaction (the outbox). */
public interface LabSessionEvents {
    void request(LabSessionRequested request);
}
