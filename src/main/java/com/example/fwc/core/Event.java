package com.example.fwc.core;

import com.example.fwc.core.Model.Campaign;
import com.example.fwc.core.Model.CampaignStatus;
import com.example.fwc.core.Model.DeviceUpgrade;
import java.util.UUID;

/**
 * Something that changed. Published to Kafka through the outbox, and from there to the scheduler,
 * Apache Pinot and the live stream. Delivery is at least once; {@code eventId} identifies repeats.
 */
public sealed interface Event {
    String CAMPAIGNS_TOPIC = "fwc.campaigns";
    String DEVICE_EVENTS_TOPIC = "fwc.device-events";
    String DEVICE_VERSIONS_TOPIC = "fwc.device-versions";

    String topic();

    /** Kafka message key. Events with the same key keep their order. */
    String key();

    enum CampaignEventType { CREATED, STATUS_CHANGED }

    /** A campaign was created or changed status. Carries the whole campaign definition. */
    record CampaignEvent(String eventId, CampaignEventType type, String campaignId, CampaignStatus status,
                         CampaignStatus previousStatus, String targetVersion, String imageUrl,
                         String currentVersion, int maxConcurrent, double failureThresholdPercent,
                         int totalDevices, long ts) implements Event {
        static CampaignEvent created(Campaign c, int devices) {
            return of(CampaignEventType.CREATED, c, null, devices, c.createdAt());
        }

        static CampaignEvent statusChanged(Campaign c, CampaignStatus previous, int devices, long now) {
            return of(CampaignEventType.STATUS_CHANGED, c, previous, devices, now);
        }

        private static CampaignEvent of(CampaignEventType type, Campaign c, CampaignStatus previous, int devices, long ts) {
            var r = c.request();
            return new CampaignEvent(UUID.randomUUID().toString(), type, c.id(), c.status(), previous, r.targetVersion(),
                    r.imageUrl(), r.deviceFilter().currentVersion(), r.maxConcurrent(), r.failureThresholdPercent(),
                    devices, ts);
        }

        @Override public String topic() { return CAMPAIGNS_TOPIC; }
        @Override public String key() { return campaignId; }
    }

    /**
     * A device moved from one state to another in a campaign.
     *
     * @param durationMs time spent in {@code fromState}
     */
    record DeviceEvent(String eventId, String campaignId, String deviceId, DeviceState fromState,
                       DeviceState toState, String reason, Integer faultCode, int attempts,
                       String targetVersion, long durationMs, long ts) implements Event {
        static DeviceEvent of(Campaign c, DeviceUpgrade before, DeviceUpgrade after) {
            return new DeviceEvent(UUID.randomUUID().toString(), c.id(), after.deviceId(), before.state(), after.state(),
                    after.reason(), after.faultCode(), after.attempts(), c.request().targetVersion(),
                    after.stateSince() - before.stateSince(), after.stateSince());
        }

        @Override public String topic() { return DEVICE_EVENTS_TOPIC; }
        @Override public String key() { return deviceId; }
    }

    /** A device was first seen, or reported a version different from the last one. */
    record VersionEvent(String eventId, String deviceId, String firmwareVersion, String previousVersion,
                        String source, long ts) implements Event {
        static VersionEvent of(String deviceId, String version, String previous, String source, long now) {
            return new VersionEvent(UUID.randomUUID().toString(), deviceId, version, previous, source, now);
        }

        @Override public String topic() { return DEVICE_VERSIONS_TOPIC; }
        @Override public String key() { return deviceId; }
    }
}
