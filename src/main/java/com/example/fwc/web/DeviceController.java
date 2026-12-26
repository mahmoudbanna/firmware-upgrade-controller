package com.example.fwc.web;

import com.example.fwc.core.CampaignEngine;
import com.example.fwc.core.Model.CommandResponse;
import com.example.fwc.core.Model.Inform;
import com.example.fwc.core.Model.InformResponse;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Device callbacks. Both are safe to repeat: duplicates do not change state. */
@ConditionalOnProperty("fwc.api-enabled")
@RestController
@RequestMapping("/devices/{deviceId}")
class DeviceController {
    private final CampaignEngine engine;

    DeviceController(CampaignEngine engine) {
        this.engine = engine;
    }

    /** {@code POST /devices/{deviceId}/inform}: returns the commands for the device, usually none. */
    @PostMapping("/inform")
    InformResponse inform(@PathVariable("deviceId") String deviceId, @RequestBody Inform body) {
        return engine.inform(deviceId, body);
    }

    /** {@code POST /devices/{deviceId}/command-response}: ACCEPTED or REJECTED for a Download. */
    @PostMapping("/command-response")
    void commandResponse(@PathVariable("deviceId") String deviceId, @RequestBody CommandResponse body) {
        engine.commandResponse(deviceId, body);
    }
}
