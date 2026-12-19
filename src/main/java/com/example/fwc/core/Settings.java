package com.example.fwc.core;

import java.time.Duration;

/**
 * Engine timings and thresholds, from {@code fwc.*} in application.yml.
 *
 * @param nudgeTimeout how long a NOTIFIED device has to inform before the nudge is retried
 * @param ackTimeout how long a DOWNLOAD_SENT device has to accept; then it is assumed to be upgrading
 * @param upgradeTimeout how long an UPGRADING device has to show evidence before TIMED_OUT
 * @param retryBackoff wait before the next nudge, multiplied by the number of attempts so far
 * @param maxNudgeAttempts unanswered nudges before a device is UNREACHABLE
 * @param minSampleSize finished devices needed before the failure threshold can halt a campaign
 */
public record Settings(Duration nudgeTimeout, Duration ackTimeout, Duration upgradeTimeout,
                       Duration retryBackoff, int maxNudgeAttempts, int minSampleSize) {}
