package com.example.fwc.scheduler;

import com.example.fwc.core.CampaignEngine;
import com.example.fwc.simulator.SimulatorClient;
import java.io.UncheckedIOException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Adds devices from the inventory that never informed, so the whole fleet is visible from the start.
 * It never changes a known version: what the device itself reports wins.
 */
@Component
@ConditionalOnProperty("fwc.scheduler-enabled")
class InventorySync {
    private static final Logger log = LoggerFactory.getLogger(InventorySync.class);

    private final CampaignEngine engine;
    private final SimulatorClient simulator;

    InventorySync(CampaignEngine engine, SimulatorClient simulator) {
        this.engine = engine;
        this.simulator = simulator;
    }

    @Scheduled(fixedDelayString = "${fwc.inventory-interval}")
    void sync() {
        try {
            engine.register(simulator.inventory(), "INVENTORY");
        } catch (UncheckedIOException e) {
            log.warn("Inventory unavailable, retried later: {}", e.getMessage());
        }
    }
}
