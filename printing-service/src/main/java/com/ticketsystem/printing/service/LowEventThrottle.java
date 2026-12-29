package com.ticketsystem.printing.service;

import java.time.Duration;

/**
 * Decides when a low-resource event may be sent for one resource.
 *
 * The first event of a depletion is due immediately. After that, another one
 * is due only once a wait has passed: a short one if the publish failed, a
 * longer one if it succeeded but the resource was never refilled (for example
 * because the event was dead-lettered). A refill resets it.
 *
 * Not thread-safe: callers must hold PrintingMachineService's lock.
 */
class LowEventThrottle {

    private final Duration retryAfterFailure;
    private final Duration resendIfNotRefilled;

    private boolean attempted;
    private long lastAttemptNanos;
    private long waitNanos;

    LowEventThrottle(Duration retryAfterFailure, Duration resendIfNotRefilled) {
        this.retryAfterFailure = retryAfterFailure;
        this.resendIfNotRefilled = resendIfNotRefilled;
    }

    boolean isDue() {
        return !attempted || System.nanoTime() - lastAttemptNanos >= waitNanos;
    }

    void attempted(boolean published) {
        attempted = true;
        lastAttemptNanos = System.nanoTime();
        waitNanos = (published ? resendIfNotRefilled : retryAfterFailure).toNanos();
    }

    void reset() {
        attempted = false;
    }
}
