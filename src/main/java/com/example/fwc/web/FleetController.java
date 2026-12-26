package com.example.fwc.web;

import com.example.fwc.analytics.Analytics;
import com.example.fwc.analytics.Analytics.*;
import com.example.fwc.persistence.FleetQueries;
import com.example.fwc.persistence.FleetQueries.*;
import java.util.List;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.*;

/** Read-only views of the fleet: current state from MySQL, history and trends from Pinot. */
@ConditionalOnProperty("fwc.api-enabled")
@RestController
class FleetController {
    private final FleetQueries queries;
    private final Analytics analytics;

    FleetController(FleetQueries queries, Analytics analytics) {
        this.queries = queries;
        this.analytics = analytics;
    }

    /** {@code GET /devices}: every known device with its version. */
    @GetMapping("/devices")
    Page<DeviceSummary> devices(@RequestParam(name = "version", required = false) String version,
                                @RequestParam(name = "search", required = false) String search,
                                @RequestParam(name = "page", defaultValue = "0") int page,
                                @RequestParam(name = "size", defaultValue = "50") int size) {
        return queries.devices(version, search, page, size);
    }

    /** {@code GET /devices/{deviceId}}: one device with its version and campaign history. */
    @GetMapping("/devices/{deviceId}")
    DeviceDetails device(@PathVariable("deviceId") String deviceId) {
        return queries.device(deviceId);
    }

    /** {@code GET /versions}: number of devices per firmware version. */
    @GetMapping("/versions")
    List<VersionCount> versions() {
        return queries.versions();
    }

    /** {@code GET /analytics/overview}: activity of all campaigns; 503 while Pinot is down. */
    @GetMapping("/analytics/overview")
    Overview overview(@RequestParam(name = "minutes", defaultValue = "60") int minutes) {
        return analytics.overview(minutes);
    }

    /** {@code GET /analytics/campaigns/{id}}: timeline and time per state; 503 while Pinot is down. */
    @GetMapping("/analytics/campaigns/{id}")
    CampaignAnalytics campaign(@PathVariable("id") String id) {
        return analytics.campaign(id);
    }
}
