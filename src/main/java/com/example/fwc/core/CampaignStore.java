package com.example.fwc.core;

import com.example.fwc.core.Model.Campaign;
import com.example.fwc.core.Model.DeviceUpgrade;
import java.util.List;

/** Write-through persistence for the engine. Callers serialise access (see CampaignEngine). */
public interface CampaignStore {
    /** A stored device together with the campaign it belongs to. */
    record StoredDevice(String campaignId, DeviceUpgrade device) {}

    /** Inserts a new campaign and its devices in one transaction. */
    void create(Campaign campaign, List<DeviceUpgrade> devices);

    /** Updates an existing campaign. */
    void save(Campaign campaign);

    /** Updates an existing device of a campaign. */
    void save(String campaignId, DeviceUpgrade device);

    /** Every campaign, in any order. Used to rebuild the live state. */
    List<Campaign> campaigns();

    /** Every device of every campaign. Used to rebuild the live state. */
    List<StoredDevice> devices();
}
