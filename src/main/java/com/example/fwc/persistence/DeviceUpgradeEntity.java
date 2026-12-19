package com.example.fwc.persistence;

import com.example.fwc.core.CampaignStore.StoredDevice;
import com.example.fwc.core.DeviceState;
import com.example.fwc.core.Model.DeviceUpgrade;
import jakarta.persistence.*;
import java.io.Serializable;
import java.util.Objects;
import org.springframework.data.domain.Persistable;

/**
 * Row of the {@code device_upgrades} table: one device in one campaign, keyed by
 * (campaignId, deviceId). Converted to and from {@link DeviceUpgrade}.
 */
@Entity
@Table(name = "device_upgrades")
@IdClass(DeviceUpgradeEntity.Key.class)
public class DeviceUpgradeEntity implements Persistable<DeviceUpgradeEntity.Key> {
    /** Composite primary key: (campaignId, deviceId). */
    public static class Key implements Serializable {
        private String campaignId;
        private String deviceId;

        protected Key() {}

        public Key(String campaignId, String deviceId) {
            this.campaignId = campaignId;
            this.deviceId = deviceId;
        }

        @Override
        public boolean equals(Object o) {
            return o instanceof Key k && campaignId.equals(k.campaignId) && deviceId.equals(k.deviceId);
        }

        @Override
        public int hashCode() {
            return Objects.hash(campaignId, deviceId);
        }
    }

    @Id
    private String campaignId;
    @Id
    private String deviceId;
    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private DeviceState state;
    private String commandKey;
    private int attempts;
    private long stateSince;
    private long notBefore;
    private String reason;
    private Integer faultCode;

    /** Lets Spring Data persist new rows without a SELECT, and merge existing ones. */
    @Transient
    private boolean fresh;

    protected DeviceUpgradeEntity() {}

    /** @param fresh true for a new row (INSERT), false for an existing one (UPDATE) */
    static DeviceUpgradeEntity from(String campaignId, DeviceUpgrade d, boolean fresh) {
        var e = new DeviceUpgradeEntity();
        e.campaignId = campaignId;
        e.deviceId = d.deviceId();
        e.state = d.state();
        e.commandKey = d.commandKey();
        e.attempts = d.attempts();
        e.stateSince = d.stateSince();
        e.notBefore = d.notBefore();
        e.reason = d.reason();
        e.faultCode = d.faultCode();
        e.fresh = fresh;
        return e;
    }

    /** Converts back to the engine's record, with its campaign ID. */
    StoredDevice toModel() {
        return new StoredDevice(campaignId,
                new DeviceUpgrade(deviceId, state, commandKey, attempts, stateSince, notBefore, reason, faultCode));
    }

    @Override
    public Key getId() {
        return new Key(campaignId, deviceId);
    }

    @Override
    public boolean isNew() {
        return fresh;
    }
}
