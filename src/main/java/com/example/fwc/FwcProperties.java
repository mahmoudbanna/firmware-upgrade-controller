package com.example.fwc;

import com.example.fwc.core.Settings;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Engine settings bound from {@code fwc.*} in application.yml (or {@code FWC_*} environment
 * variables). The other {@code fwc} values are read by the components that use them.
 *
 * @see Settings for the meaning of the timings
 */
@ConfigurationProperties("fwc")
public record FwcProperties(Duration nudgeTimeout, Duration ackTimeout,
                            Duration upgradeTimeout, Duration retryBackoff, int maxNudgeAttempts,
                            int minSampleSize) {
    /** The engine's view of these settings. */
    Settings settings() {
        return new Settings(nudgeTimeout, ackTimeout, upgradeTimeout, retryBackoff, maxNudgeAttempts, minSampleSize);
    }
}
