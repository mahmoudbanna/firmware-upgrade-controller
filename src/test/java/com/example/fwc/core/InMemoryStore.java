package com.example.fwc.core;

import com.example.fwc.core.Model.Campaign;
import com.example.fwc.core.Model.DeviceUpgrade;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Test double: keeps rows in maps so a second engine can be built from the same "database". */
class InMemoryStore implements CampaignStore {
    private final Map<String, Campaign> campaigns = new LinkedHashMap<>();
    private final Map<List<String>, StoredDevice> devices = new LinkedHashMap<>();

    @Override
    public void create(Campaign campaign, List<DeviceUpgrade> targets) {
        save(campaign);
        targets.forEach(d -> save(campaign.id(), d));
    }

    @Override
    public void save(Campaign campaign) {
        campaigns.put(campaign.id(), campaign);
    }

    @Override
    public void save(String campaignId, DeviceUpgrade device) {
        devices.put(List.of(campaignId, device.deviceId()), new StoredDevice(campaignId, device));
    }

    @Override
    public List<Campaign> campaigns() {
        return new ArrayList<>(campaigns.values());
    }

    @Override
    public List<StoredDevice> devices() {
        return new ArrayList<>(devices.values());
    }
}
