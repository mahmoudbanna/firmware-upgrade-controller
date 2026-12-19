package com.example.fwc.core;

import java.util.EnumSet;
import java.util.Set;

/**
 * Where a device is in its upgrade. {@link #next()} is the complete transition table; the engine
 * refuses any other move. See the state machine diagram in the README.
 */
public enum DeviceState {
    /** Waiting for a free slot (and for the retry backoff, after an unanswered nudge). */
    PENDING,
    /** Nudged with a connection request; waiting for the device to inform. */
    NOTIFIED,
    /** Download returned in an inform response; waiting for ACCEPTED or REJECTED. */
    DOWNLOAD_SENT,
    /** Accepted (or ack timed out); downloading, flashing and rebooting. Waiting for evidence. */
    UPGRADING,
    /** Reported the target version, or TransferComplete with fault code 0. Final. */
    SUCCEEDED,
    /** Rejected, fault code, or rebooted on the old version. Final. */
    FAILED,
    /** No evidence before the upgrade timeout. Late evidence can still change it. */
    TIMED_OUT,
    /** Never answered a nudge. Never got the image, so it is not counted as a failure. */
    UNREACHABLE;

    private Set<DeviceState> next() {
        return switch (this) {
            case PENDING -> EnumSet.of(NOTIFIED, SUCCEEDED, FAILED, UNREACHABLE);
            case NOTIFIED -> EnumSet.of(PENDING, DOWNLOAD_SENT, SUCCEEDED, UNREACHABLE);
            case DOWNLOAD_SENT -> EnumSet.of(UPGRADING, SUCCEEDED, FAILED);
            case UPGRADING -> EnumSet.of(SUCCEEDED, FAILED, TIMED_OUT);
            // late evidence corrects a timeout
            case TIMED_OUT, UNREACHABLE -> EnumSet.of(SUCCEEDED, FAILED);
            case SUCCEEDED, FAILED -> EnumSet.noneOf(DeviceState.class);
        };
    }

    /** Whether the transition table allows moving from this state to {@code target}. */
    public boolean canMoveTo(DeviceState target) {
        return next().contains(target);
    }

    /** Occupies one of the maxConcurrent slots. */
    public boolean inFlight() {
        return this == NOTIFIED || this == DOWNLOAD_SENT || this == UPGRADING;
    }

    /**
     * Nothing left to do for the campaign: not pending and not in flight. Includes TIMED_OUT and
     * UNREACHABLE, which late evidence can still move to SUCCEEDED or FAILED.
     */
    public boolean terminal() {
        return this != PENDING && !inFlight();
    }
}
