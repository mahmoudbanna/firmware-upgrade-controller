package com.example.fwc.web;

import com.example.fwc.core.CampaignEngine;
import com.example.fwc.core.CampaignStore;
import com.example.fwc.core.DeviceState;
import com.example.fwc.core.EngineLock;
import com.example.fwc.core.LiveState;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.binder.MeterBinder;
import java.time.Clock;
import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wires the engine to its Spring beans and exposes the per-state device gauges. */
@Configuration
class EngineConfig {
    /** Store: MySQL (JpaCampaignStore). Live state and lock: Redis, shared by all instances. */
    @Bean
    CampaignEngine engine(CampaignStore store, LiveState state, EngineLock lock, FwcProperties props) {
        return new CampaignEngine(store, state, lock, props.settings(), Clock.systemUTC());
    }

    /** One totals() call per scrape, not one per state. The values are the same on every instance. */
    @Bean
    MeterBinder deviceStateGauges(CampaignEngine engine) {
        var cache = new Object() {
            long at;
            Map<DeviceState, Long> totals = Map.of();

            synchronized long get(DeviceState state) {
                long now = System.currentTimeMillis();
                if (now - at > 1000) {
                    totals = engine.totals();
                    at = now;
                }
                return totals.getOrDefault(state, 0L);
            }
        };
        return registry -> {
            for (DeviceState state : DeviceState.values()) {
                Gauge.builder("fwc.devices", () -> cache.get(state))
                        .tag("state", state.name())
                        .register(registry);
            }
        };
    }
}
