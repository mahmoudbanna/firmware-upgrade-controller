package com.example.fwc.web;

import com.example.fwc.core.CampaignEngine;
import com.example.fwc.core.DeviceState;
import com.example.fwc.core.Model.CampaignRequest;
import com.example.fwc.core.Model.CampaignStatus;
import com.example.fwc.core.Model.CampaignView;
import com.example.fwc.persistence.FleetQueries;
import com.example.fwc.persistence.FleetQueries.*;
import com.example.fwc.simulator.SimulatorClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

/** Operator API: create, inspect, pause and resume campaigns. */
@ConditionalOnProperty("fwc.api-enabled")
@RestController
@RequestMapping("/campaigns")
class CampaignController {
    private final CampaignEngine engine;
    private final SimulatorClient simulator;
    private final FleetQueries queries;

    CampaignController(CampaignEngine engine, SimulatorClient simulator, FleetQueries queries) {
        this.queries = queries;
        this.engine = engine;
        this.simulator = simulator;
    }

    /**
     * {@code POST /campaigns}: validates the request, asks the simulator for the devices on
     * {@code deviceFilter.currentVersion}, and saves the campaign, which also publishes it to Kafka
     * for the scheduler. Returns 201 with the first view.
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

    /** {@code GET /campaigns}: every campaign with its definition and progress, newest first. */
    @GetMapping
    Page<CampaignSummary> list(@RequestParam(name = "status", required = false) CampaignStatus status,
                               @RequestParam(name = "page", defaultValue = "0") int page,
                               @RequestParam(name = "size", defaultValue = "50") int size) {
        return queries.campaigns(status, page, size);
    }

    /** {@code GET /campaigns/{id}/summary}: the same as one entry of the list. */
    @GetMapping("/{id}/summary")
    CampaignSummary summary(@PathVariable("id") String id) {
        return queries.campaign(id);
    }

    /** {@code GET /campaigns/{id}/devices}: state and version of each device in the campaign. */
    @GetMapping("/{id}/devices")
    Page<CampaignDevice> devices(@PathVariable("id") String id,
                                 @RequestParam(name = "state", required = false) DeviceState state,
                                 @RequestParam(name = "search", required = false) String search,
                                 @RequestParam(name = "page", defaultValue = "0") int page,
                                 @RequestParam(name = "size", defaultValue = "50") int size) {
        return queries.campaignDevices(id, state, search, page, size);
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }
}
