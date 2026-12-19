package com.example.fwc.web;

import com.example.fwc.core.CampaignEngine;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Drives the engine. Every {@code fwc.tick-interval} after the previous tick ends, it applies
 * timeouts, fills free slots, and sends the nudges. Nudges are sent after {@code tick()} returns,
 * so no network call happens while the engine lock is held. Each instance ticks; the lock makes
 * the extra ticks harmless.
 */
@Component
class Scheduler {
    private final CampaignEngine engine;
    private final SimulatorClient simulator;

    Scheduler(CampaignEngine engine, SimulatorClient simulator) {
        this.engine = engine;
        this.simulator = simulator;
    }

    @Scheduled(fixedDelayString = "${fwc.tick-interval}")
    void tick() {
        engine.tick().forEach(simulator::nudge);
    }
}
