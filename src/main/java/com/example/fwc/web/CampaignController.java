package com.example.fwc.web;

import com.example.fwc.core.CampaignEngine;
import com.example.fwc.core.Model.CampaignRequest;
import com.example.fwc.core.Model.CampaignView;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/** Operator API: create, inspect, pause and resume campaigns. */
@RestController
@RequestMapping("/campaigns")
class CampaignController {
    private final CampaignEngine engine;
    private final SimulatorClient simulator;

    CampaignController(CampaignEngine engine, SimulatorClient simulator) {
        this.engine = engine;
        this.simulator = simulator;
    }

    /**
     * {@code POST /campaigns}: validates the request, asks the simulator for the devices on
     * {@code deviceFilter.currentVersion}, and starts the campaign. Returns 201 with the first view.
     */
    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    CampaignView create(@RequestBody CampaignRequest r) {
        if (isBlank(r.targetVersion()) || isBlank(r.imageUrl()) || r.deviceFilter() == null
                || isBlank(r.deviceFilter().currentVersion()) || r.maxConcurrent() < 1
                || r.failureThresholdPercent() < 0 || r.failureThresholdPercent() > 100) {
            throw new IllegalArgumentException("Invalid campaign request");
        }
        return engine.create(r, simulator.deviceIds(r.deviceFilter().currentVersion()));
    }

    /** {@code GET /campaigns/{id}}: status, counts per state, failure rate and reasons. */
    @GetMapping("/{id}")
    CampaignView get(@PathVariable("id") String id) {
        return engine.view(id);
    }

    /** {@code POST /campaigns/{id}/pause}: 409 unless RUNNING. */
    @PostMapping("/{id}/pause")
    CampaignView pause(@PathVariable("id") String id) {
        return engine.pause(id);
    }

    /** {@code POST /campaigns/{id}/resume}: 409 unless PAUSED or HALTED. */
    @PostMapping("/{id}/resume")
    CampaignView resume(@PathVariable("id") String id) {
        return engine.resume(id);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
