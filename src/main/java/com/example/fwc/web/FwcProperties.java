package com.example.fwc.web;

import com.example.fwc.core.Settings;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Settings bound from {@code fwc.*} in application.yml (or {@code FWC_*} environment variables).
 * {@code fwc.tick-interval} is read directly by {@link Scheduler}.
 *
 * @param simulatorUrl base URL of the device simulator
 * @see Settings for the meaning of the timings
 */
@ConfigurationProperties("fwc")
public record FwcProperties(String simulatorUrl, Duration nudgeTimeout, Duration ackTimeout,
                            Duration upgradeTimeout, Duration retryBackoff, int maxNudgeAttempts,
                            int minSampleSize) {
    /** The engine's view of these settings. */
    Settings settings() {
        return new Settings(nudgeTimeout, ackTimeout, upgradeTimeout, retryBackoff, maxNudgeAttempts, minSampleSize);
    }
}
