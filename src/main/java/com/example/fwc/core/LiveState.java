package com.example.fwc.core;

import com.example.fwc.core.CampaignStore.StoredDevice;
import com.example.fwc.core.Model.Campaign;
import com.example.fwc.core.Model.DeviceUpgrade;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * The live campaign and device state the engine reads and changes. It is a copy of the
 * {@link CampaignStore}: the engine writes the store first, then this. Implementations: in memory
 * (one instance) or Redis (shared by all instances).
 */
public interface LiveState {
    /** False when empty or possibly behind the store (an operation died midway); then reload. */
    boolean isClean();

    /** Replaces everything with the store's rows and marks the state clean. */
    void reload(List<Campaign> campaigns, List<StoredDevice> devices);

    /** Set before a write operation and cleared after it, so a crash in between is detected. */
    void markDirty();

    void markClean();

    /** All campaigns, oldest first. */
    List<Campaign> campaigns();

    /** Null if unknown. */
    Campaign campaign(String id);

    Collection<DeviceUpgrade> devices(String campaignId);

    /** Null if the device is not in the campaign. */
    DeviceUpgrade device(String campaignId, String deviceId);

    /** Number of devices per state in the campaign; states with no devices may be missing. */
    Map<DeviceState, Long> counts(String campaignId);

    void put(Campaign campaign);

    void put(String campaignId, DeviceUpgrade device);

    /** Adds a new campaign with all its devices. */
    void create(Campaign campaign, List<DeviceUpgrade> devices);
}
