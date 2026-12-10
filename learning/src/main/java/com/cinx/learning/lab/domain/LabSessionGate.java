package com.cinx.learning.lab.domain;

/** Port: the one lock that serialises admitting, queueing and ending sessions, so the machine cap is never over-admitted. */
public interface LabSessionGate {
    /** Blocks until this transaction holds the lock; it is released at commit or rollback */
    void lock();
}
